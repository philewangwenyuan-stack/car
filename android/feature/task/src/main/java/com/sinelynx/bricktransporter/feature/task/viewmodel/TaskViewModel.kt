package com.sinelynx.bricktransporter.feature.task.viewmodel

import androidx.lifecycle.viewModelScope
import com.sinelynx.bricktransporter.core.common.base.viewmodel.BaseViewModel
import com.sinelynx.bricktransporter.core.data.repository.LocalTaskRepository
import com.sinelynx.bricktransporter.feature.task.data.TaskExecutionLogSyncRepository
import com.sinelynx.bricktransporter.feature.task.data.ProjectTaskDeletionCoordinator
import com.sinelynx.bricktransporter.feature.task.data.NewTaskMessageGateway
import com.sinelynx.bricktransporter.core.util.toast.ToastUtils
import kotlinx.coroutines.CancellationException
import com.sinelynx.bricktransporter.core.data.state.AppState
import com.sinelynx.bricktransporter.core.database.entity.TaskEntity
import com.sinelynx.bricktransporter.core.model.entity.TaskItem
import com.sinelynx.bricktransporter.navigation.AppNavigator
import com.sinelynx.bricktransporter.navigation.routes.TaskRoutes
import dagger.hilt.android.lifecycle.HiltViewModel
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TaskUiState(
    val tasks: List<TaskItem> = emptyList(),
    val startDate: String? = null,
    val endDate: String? = null,
    val projectKey: Pair<String, String>? = null,
    val selectedTaskIds: Set<String> = emptySet(),
    val expandedDeviceTaskId: String? = null,
    val deletionTaskIds: Set<String> = emptySet(),
    val isDeleteConfirmationVisible: Boolean = false,
    val isDeleting: Boolean = false,
    val deletionError: String? = null,
    val deviceTaskStates: Map<String, String> = emptyMap(),
    val reissueTaskId: String? = null,
    val isReissuing: Boolean = false,
    val reissueError: String? = null,
) {
    val allSelected: Boolean get() = tasks.isNotEmpty() && tasks.all { it.id in selectedTaskIds }

    fun toggleTask(id: String): TaskUiState =
        if (isDeleting || tasks.none { it.id == id }) this else copy(
            selectedTaskIds = if (id in selectedTaskIds) selectedTaskIds - id else selectedTaskIds + id,
        )

    fun toggleAll(): TaskUiState = if (isDeleting) this else copy(
        selectedTaskIds = if (allSelected) emptySet() else tasks.map { it.id }.toSet(),
    )

    fun withTasks(items: List<TaskItem>): TaskUiState {
        val ids = items.map { it.id }.toSet()
        return copy(tasks = items, selectedTaskIds = selectedTaskIds.intersect(ids),
            expandedDeviceTaskId = expandedDeviceTaskId?.takeIf { id -> items.any { it.id == id && it.devices.isNotEmpty() } },
            reissueTaskId = reissueTaskId?.takeIf(ids::contains))
    }

    fun clearSelection(): TaskUiState = copy(
        selectedTaskIds = emptySet(), expandedDeviceTaskId = null,
        deletionTaskIds = emptySet(), isDeleteConfirmationVisible = false, deletionError = null,
        reissueTaskId = null, reissueError = null,
    )

    /**
     * 提交前最后校验：已有删除在执行、没有确认批次或用户/项目已变化时拒绝启动。
     * 这里只返回待提交状态，不执行删除；调用方必须先发布 isDeleting，再启动异步操作，
     * 才能让紧接着到来的重复确认事件看到正在执行的状态。
     */
    fun beginDeletion(currentProjectKey: Pair<String, String>): TaskUiState? =
        if (isDeleting || !isDeleteConfirmationVisible || deletionTaskIds.isEmpty() || projectKey != currentProjectKey) null
        else copy(isDeleting = true, deletionError = null)
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class TaskViewModel @Inject constructor(
    navigator: AppNavigator,
    private val globalAppState: AppState,
    private val localTaskRepository: LocalTaskRepository,
    private val taskExecutionLogSyncRepository: TaskExecutionLogSyncRepository,
    private val deletionCoordinator: ProjectTaskDeletionCoordinator,
    private val messageGateway: NewTaskMessageGateway,
) : BaseViewModel(navigator, globalAppState) {

    private val _uiState = MutableStateFlow(TaskUiState())
    val uiState: StateFlow<TaskUiState> = _uiState.asStateFlow()

    private val _queryTrigger = MutableStateFlow(0)
    private var isPageActive = false
    private var activeProjectKey: Pair<String, String>? = null
    private var syncingProjectKey: Pair<String, String>? = null
    private var taskLogSyncJob: Job? = null
    private var deviceStatusJob: Job? = null
    private val syncedProjectKeys = mutableSetOf<Pair<String, String>>()

    init {
        // 页面可见时才同步当前项目；隐藏期间只记录最新项目，避免 Tab 切换时抢占首帧资源。
        viewModelScope.launch {
            combine(globalAppState.userId, globalAppState.projectTree) { userId, projectTree ->
                Pair(userId, projectTree.projectId.orEmpty())
            }.distinctUntilChanged().collect { (userId, projectId) ->
                activeProjectKey = if (userId.isNotBlank() && projectId.isNotBlank()) {
                    userId to projectId
                } else null
                // 选择和确认批次都归属于“用户 + 项目”，切换任一项就清空旧批次。
                // clearSelection 不会结束已提交的后台删除；该操作继续使用提交时的固定参数，
                // isDeleting 由执行协程的 finally 释放，避免新项目在旧操作结束前重复提交。
                _uiState.update { state ->
                    if (state.projectKey == activeProjectKey) state else
                        state.clearSelection().copy(projectKey = activeProjectKey, tasks = emptyList())
                }
                scheduleTaskLogSyncIfNeeded()
            }
        }
        // 观察 Room 本地数据库中的任务记录并同步到 UI State
        viewModelScope.launch {
            combine(
                globalAppState.userId,
                globalAppState.projectTree,
                _uiState.map { Pair(it.startDate, it.endDate) }.distinctUntilChanged(),
                _queryTrigger,
            ) { userId, projectTree, (startDate, endDate), _ ->
                val projectId = projectTree.projectId.orEmpty()
                Triple(userId, projectId, Pair(startDate, endDate))
            }.flatMapLatest { (userId, projectId, dates) ->
                val tasks = if (userId.isBlank() || projectId.isBlank()) {
                    flowOf(emptyList())
                } else {
                    val (startMs, endMs) = parseTimeRangeMs(dates.first, dates.second)
                    localTaskRepository.getTasksByTimeRange(userId, projectId, startMs, endMs)
                }
                // 让查询结果携带其用户/项目和日期条件，不能只传任务列表。
                // 后台映射完成时筛选条件可能已经变化，收集端据此拒绝旧结果。
                tasks.mapLatest { Triple(userId to projectId, dates, mapTaskItems(it)) }
            }
                .flowOn(Dispatchers.Default)
                .collect { (key, dates, taskItems) ->
                // flatMapLatest 负责切换订阅，这里再验证结果归属，避免已在途的旧结果
                // 覆盖新项目或新日期的任务。刷新有效列表时只保留仍然存在的选择。
                if (key == currentProjectKey()) _uiState.update { state ->
                    if (dates != (state.startDate to state.endDate)) state else {
                        val scoped = if (state.projectKey == key) state else state.clearSelection().copy(projectKey = key)
                        scoped.withTasks(taskItems)
                    }
                }
            }
        }
    }

    fun onEnter() {
        isPageActive = true
        scheduleTaskLogSyncIfNeeded()
        startDeviceStatusUpdates()
    }

    fun onLeave() {
        isPageActive = false
        deviceStatusJob?.cancel()
        deviceStatusJob = null
        _uiState.update { it.copy(expandedDeviceTaskId = null, deviceTaskStates = emptyMap()) }
    }

    private fun startDeviceStatusUpdates() {
        if (deviceStatusJob?.isActive == true) return
        deviceStatusJob = viewModelScope.launch {
            val started = messageGateway.startDeviceStatusUpdates().isSuccess
            if (!started) return@launch
            try {
                messageGateway.deviceStatuses.collect { statuses ->
                    _uiState.update { state ->
                        state.copy(deviceTaskStates = statuses.mapValues { it.value.taskState })
                    }
                }
            } finally {
                messageGateway.stopDeviceStatusUpdates()
            }
        }
    }

    fun updateStartDate(date: String?) {
        _uiState.update { if (it.isDeleting || it.startDate == date) it else it.clearSelection().copy(startDate = date, tasks = emptyList()) }
    }

    fun updateEndDate(date: String?) {
        _uiState.update { if (it.isDeleting || it.endDate == date) it else it.clearSelection().copy(endDate = date, tasks = emptyList()) }
    }

    fun queryTasks() {
        _queryTrigger.update { it + 1 }
    }

    fun navigateToNewTaskWizard() {
        viewModelScope.launch {
            navigator.navigateTo(TaskRoutes.NewTaskWizard)
        }
    }

    private fun scheduleTaskLogSyncIfNeeded() {
        if (!isPageActive) return
        val projectKey = activeProjectKey ?: return
        if (projectKey in syncedProjectKeys) return
        if (taskLogSyncJob?.isActive == true && syncingProjectKey == projectKey) return

        taskLogSyncJob?.cancel()
        syncingProjectKey = projectKey
        taskLogSyncJob = viewModelScope.launch {
            try {
                val result = taskExecutionLogSyncRepository.syncUnfinishedTaskLogs(
                    userId = projectKey.first,
                    projectId = projectKey.second,
                )
                if (result.isSuccess) syncedProjectKeys += projectKey
            } finally {
                if (syncingProjectKey == projectKey) {
                    syncingProjectKey = null
                    taskLogSyncJob = null
                }
            }
        }
    }

    fun toggleTask(id: String) = _uiState.update { it.toggleTask(id) }
    fun toggleAllTasks() = _uiState.update(TaskUiState::toggleAll)

    fun toggleDevices(id: String) = _uiState.update { state ->
        if (state.tasks.none { it.id == id && it.devices.isNotEmpty() }) state else
            state.copy(expandedDeviceTaskId = id.takeUnless { state.expandedDeviceTaskId == id })
    }

    fun dismissDevices() = _uiState.update { it.copy(expandedDeviceTaskId = null) }

    fun requestReissue(taskId: String) = _uiState.update { state ->
        if (state.isDeleting || state.isReissuing || state.projectKey != currentProjectKey() ||
            state.tasks.none { it.id == taskId && it.devices.isNotEmpty() }
        ) state else state.copy(
            reissueTaskId = taskId,
            reissueError = null,
            expandedDeviceTaskId = null,
        )
    }

    fun dismissReissue() = _uiState.update { state ->
        if (state.isReissuing) state else state.copy(reissueTaskId = null, reissueError = null)
    }

    fun confirmReissue() {
        val state = _uiState.value
        val taskId = state.reissueTaskId ?: return
        val key = state.projectKey ?: return
        if (state.isReissuing || key != currentProjectKey()) return
        val task = state.tasks.firstOrNull { it.id == taskId } ?: return
        val unavailable = unavailableTaskDevices(task.devices, state.deviceTaskStates)
        if (unavailable.isNotEmpty()) {
            _uiState.update {
                it.copy(reissueError = unavailable.joinToString(separator = "\n") { (deviceId, taskState) ->
                    "设备 $deviceId 当前状态为 ${taskState ?: "未知"}，无法下发"
                })
            }
            return
        }

        _uiState.update { it.copy(isReissuing = true, reissueError = null) }
        viewModelScope.launch {
            try {
                val result = messageGateway.synchronizeTask(task.devices.toSet(), taskId)
                if (key != currentProjectKey()) return@launch
                result.onSuccess {
                    _uiState.update { it.copy(reissueTaskId = null, reissueError = null) }
                    ToastUtils.show("任务已重新下发")
                }.onFailure { error ->
                    _uiState.update {
                        it.copy(reissueError = error.message?.takeIf(String::isNotBlank) ?: "任务下发失败，请重试")
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } finally {
                _uiState.update { it.copy(isReissuing = false) }
            }
        }
    }

    /**
     * 将当前选择复制为待确认批次。确认后的删除及失败重试读取 deletionTaskIds，
     * 不再从实时 selectedTaskIds 推算，以免 Room 刷新改变选择后误删别的任务。
     */
    fun requestDelete() = _uiState.update { state ->
        if (state.isDeleting || state.selectedTaskIds.isEmpty() || state.projectKey != currentProjectKey()) state else
            state.copy(deletionTaskIds = state.selectedTaskIds.toSet(), isDeleteConfirmationVisible = true,
                deletionError = null, expandedDeviceTaskId = null)
    }

    fun dismissDelete() = _uiState.update { state ->
        if (state.isDeleting) state else state.copy(isDeleteConfirmationVisible = false,
            deletionTaskIds = emptySet(), deletionError = null)
    }

    /**
     * 删除事件的业务入口：固定提交上下文、阻止重复启动，再把执行交给协调器。
     * 本层不直接删除 Room 行或写文件；成功后的任务列表由 Room 订阅刷新。
     */
    fun confirmDelete() {
        val state = _uiState.value
        // key.first 为用户 ID，key.second 为项目 ID。页面切换不能改变本次删除的目标。
        val key = state.projectKey ?: return
        val submitting = state.beginDeletion(currentProjectKey()) ?: return
        // 使用确认批次而非当前勾选项，并在启动协程前固定凭证。
        // 重试会重新进入这里获取当前凭证，但沿用失败时保留的原批次 ID。
        val ids = state.deletionTaskIds.toSet()
        val token = globalAppState.auth.value?.token.orEmpty()
        // 事件由主线程处理；先同步标记执行中，再 launch，堵住连续点击之间的重复提交窗口。
        _uiState.value = submitting
        viewModelScope.launch {
            try {
                val result = deletionCoordinator.deleteTasks(key.first, token, key.second, ids)
                // 云端操作可能已成功，但若用户已切换账号/项目，不把旧结果写入新上下文。
                // return 仍会执行 finally，释放本 ViewModel 的删除进行中标记。
                if (key != currentProjectKey()) return@launch
                result.onSuccess { deleted ->
                    // 不在此手工过滤列表；让导入器提交后的 Room 数据成为列表唯一数据来源。
                    // 旧缓存清理警告不影响删除成功，只改变反馈文案。
                    _uiState.update { it.clearSelection() }
                    ToastUtils.show(if (deleted.cleanupWarnings.isEmpty()) "已删除 ${ids.size} 个任务" else "任务已删除，部分旧缓存清理失败")
                }.onFailure { error ->
                    // 保留原批次与失败阶段，让“重试”再次交给协调器读取最新云端索引。
                    // 不复用上次文件，也不按当前可见列表缩减批次，以覆盖部分发布成功的情况。
                    _uiState.update { it.copy(isDeleteConfirmationVisible = true, deletionTaskIds = ids,
                        deletionError = error.message ?: "删除失败，请重试") }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } finally {
                // 成功、普通失败、项目切换提前返回和协程取消都必须释放提交标记。
                _uiState.update { it.copy(isDeleting = false) }
            }
        }
    }

    private fun currentProjectKey(): Pair<String, String> =
        globalAppState.userId.value to globalAppState.projectTree.value.projectId.orEmpty()

    private fun mapTaskItems(entityList: List<TaskEntity>): List<TaskItem> {
        val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        return entityList.map { entity ->
            val startStr = if (entity.startTime > 0L) dateFormat.format(Date(entity.startTime)) else "-"
            val endStr = if (entity.endTime > 0L) dateFormat.format(Date(entity.endTime)) else "-"
            TaskItem(
                id = entity.taskId,
                devices = taskListDevices(entity.devicesJson),
                startTime = startStr,
                endTime = endStr,
                status = entity.status,
            )
        }
    }

    private fun parseTimeRangeMs(startDateStr: String?, endDateStr: String?): Pair<Long, Long> {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        val startMs = if (!startDateStr.isNullOrBlank()) {
            runCatching { sdf.parse(startDateStr.trim())?.time }.getOrNull() ?: 0L
        } else {
            0L
        }
        val endMs = if (!endDateStr.isNullOrBlank()) {
            runCatching {
                val parsed = sdf.parse(endDateStr.trim())
                if (parsed != null) {
                    val cal = Calendar.getInstance().apply {
                        time = parsed
                        set(Calendar.HOUR_OF_DAY, 23)
                        set(Calendar.MINUTE, 59)
                        set(Calendar.SECOND, 59)
                        set(Calendar.MILLISECOND, 999)
                    }
                    cal.timeInMillis
                } else Long.MAX_VALUE
            }.getOrNull() ?: Long.MAX_VALUE
        } else {
            Long.MAX_VALUE
        }
        return Pair(startMs, endMs)
    }
}

internal fun taskListDevices(devicesJson: String): List<String> = runCatching {
    kotlinx.serialization.json.Json.decodeFromString<List<String>>(devicesJson)
        .map(String::trim).filter(String::isNotEmpty).distinct()
}.getOrDefault(emptyList())

internal fun unavailableTaskDevices(
    deviceIds: List<String>,
    deviceTaskStates: Map<String, String>,
): List<Pair<String, String?>> = deviceIds.distinct().mapNotNull { deviceId ->
    val state = deviceTaskStates[deviceId]
    (deviceId to state).takeUnless { isTaskStateAssignable(state) }
}
