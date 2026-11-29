package com.sinelynx.bricktransporter.feature.debug.viewmodel

import androidx.lifecycle.viewModelScope
import com.sinelynx.bricktransporter.core.common.base.viewmodel.BaseViewModel
import com.sinelynx.bricktransporter.core.data.repository.LocalMapRepository
import com.sinelynx.bricktransporter.core.data.state.AppState
import com.sinelynx.bricktransporter.core.mqtt.MqttConnectionState
import com.sinelynx.bricktransporter.core.util.toast.ToastUtils
import com.sinelynx.bricktransporter.feature.debug.data.DebugDirection
import com.sinelynx.bricktransporter.feature.debug.data.DebugEvent
import com.sinelynx.bricktransporter.feature.debug.data.DebugEventType
import com.sinelynx.bricktransporter.feature.debug.data.DeviceStatusSnapshot
import com.sinelynx.bricktransporter.feature.debug.data.MqttDebugRepository
import com.sinelynx.bricktransporter.feature.debug.data.MqttDebugSnapshot
import com.sinelynx.bricktransporter.feature.debug.data.ProjectTestCleanupCoordinator
import com.sinelynx.bricktransporter.navigation.AppNavigator
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MqttDebugUiState(
    val enabled: Boolean = false,
    val paused: Boolean = false,
    val connectionState: MqttConnectionState = MqttConnectionState.Disconnected,
    val events: List<DebugEvent> = emptyList(),
    val deviceStatuses: List<DeviceStatusSnapshot> = emptyList(),
    val directionFilter: DebugDirection = DebugDirection.ALL,
    val typeFilter: DebugEventType? = null,
    val deviceFilter: String? = null,
    val topicQuery: String = "",
    val filtersExpanded: Boolean = false,
    val expandedEventIds: Set<Long> = emptySet(),
    val isCleanupDialogVisible: Boolean = false,
    val cleanProjectIndex: Boolean = false,
    val cleanTaskIndex: Boolean = false,
    val isCleaningOrphanMaps: Boolean = false,
) {
    val activeFilterCount: Int
        get() = listOf(
            directionFilter != DebugDirection.ALL,
            typeFilter != null,
            deviceFilter != null,
            topicQuery.isNotBlank(),
        ).count { it }

    val availableDeviceIds: List<String>
        get() = (events.mapNotNull(DebugEvent::deviceId) + deviceStatuses.map(DeviceStatusSnapshot::deviceId))
            .distinct()
            .sorted()

    val visibleEvents: List<DebugEvent>
        get() {
            val normalizedQuery = topicQuery.trim()
            return events.filter { event ->
                (directionFilter == DebugDirection.ALL || event.direction == directionFilter) &&
                    (typeFilter == null || event.type == typeFilter) &&
                    (deviceFilter == null || event.deviceId == deviceFilter) &&
                    (
                        normalizedQuery.isEmpty() ||
                            event.topic?.contains(normalizedQuery, ignoreCase = true) == true ||
                            event.detail?.contains(normalizedQuery, ignoreCase = true) == true
                        )
            }
        }
}

@HiltViewModel
class MqttDebugViewModel @Inject constructor(
    private val repository: MqttDebugRepository,
    private val localMapRepository: LocalMapRepository,
    private val testCleanupCoordinator: ProjectTestCleanupCoordinator,
    navigator: AppNavigator,
    appState: AppState,
) : BaseViewModel(navigator, appState) {

    private val _uiState = MutableStateFlow(MqttDebugUiState())
    val uiState: StateFlow<MqttDebugUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            repository.snapshot.collect(::applyRepositorySnapshot)
        }
    }

    fun setEnabled(enabled: Boolean) {
        repository.setEnabled(enabled)
    }

    fun showCleanupDialog() {
        if (_uiState.value.isCleaningOrphanMaps) return
        _uiState.update {
            it.copy(
                isCleanupDialogVisible = true,
                cleanProjectIndex = false,
                cleanTaskIndex = false,
            )
        }
    }

    fun dismissCleanupDialog() {
        if (_uiState.value.isCleaningOrphanMaps) return
        _uiState.update { it.copy(isCleanupDialogVisible = false) }
    }

    fun setCleanProjectIndex(checked: Boolean) {
        _uiState.update { it.copy(cleanProjectIndex = checked) }
    }

    fun setCleanTaskIndex(checked: Boolean) {
        _uiState.update { it.copy(cleanTaskIndex = checked) }
    }

    fun cleanOrphanRemoteMaps() {
        val state = _uiState.value
        if (state.isCleaningOrphanMaps) return
        val userId = appState.userId.value.trim()
        val token = appState.auth.value?.token.orEmpty().trim()
        val projectId = appState.projectTree.value.projectId.orEmpty().trim()
        if (userId.isBlank() || token.isBlank() || projectId.isBlank()) {
            ToastUtils.show("用户或项目信息不完整，无法清理残留地图")
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isCleanupDialogVisible = false, isCleaningOrphanMaps = true) }
            try {
                val activeMapIds = localMapRepository.observeMaps(userId, projectId)
                    .first()
                    .mapTo(mutableSetOf()) { it.mapId }
                testCleanupCoordinator.clean(
                    userId = userId,
                    token = token,
                    projectId = projectId,
                    activeMapIds = activeMapIds,
                    cleanProjectIndex = state.cleanProjectIndex,
                    cleanTaskIndex = state.cleanTaskIndex,
                ).onSuccess { result ->
                    ToastUtils.show(result.toUserMessage())
                }.onFailure { error ->
                    ToastUtils.show(error.message?.takeIf(String::isNotBlank) ?: "清理残留地图失败")
                }
            } finally {
                _uiState.update { it.copy(isCleaningOrphanMaps = false) }
            }
        }
    }

    fun setPaused(paused: Boolean) {
        if (!paused) {
            val latest = repository.snapshot.value
            _uiState.update {
                it.copy(
                    paused = false,
                    enabled = latest.enabled,
                    connectionState = latest.connectionState,
                    events = latest.events,
                    deviceStatuses = latest.deviceStatuses,
                )
            }
        } else {
            _uiState.update { it.copy(paused = true) }
        }
    }

    fun clear() {
        repository.clear()
        _uiState.update {
            it.copy(
                events = emptyList(),
                deviceStatuses = emptyList(),
                expandedEventIds = emptySet(),
            )
        }
    }

    fun setDirectionFilter(direction: DebugDirection) {
        _uiState.update { it.copy(directionFilter = direction) }
    }

    fun setTypeFilter(type: DebugEventType?) {
        _uiState.update { it.copy(typeFilter = type) }
    }

    fun setDeviceFilter(deviceId: String?) {
        _uiState.update { it.copy(deviceFilter = deviceId) }
    }

    fun setTopicQuery(query: String) {
        _uiState.update { it.copy(topicQuery = query) }
    }

    fun toggleFiltersExpanded() {
        _uiState.update { it.copy(filtersExpanded = !it.filtersExpanded) }
    }

    fun toggleEventExpanded(eventId: Long) {
        _uiState.update { state ->
            state.copy(
                expandedEventIds = if (eventId in state.expandedEventIds) {
                    state.expandedEventIds - eventId
                } else {
                    state.expandedEventIds + eventId
                },
            )
        }
    }

    private fun applyRepositorySnapshot(snapshot: MqttDebugSnapshot) {
        _uiState.update { current ->
            when {
                !snapshot.enabled -> current.copy(
                    enabled = false,
                    connectionState = snapshot.connectionState,
                    events = emptyList(),
                    deviceStatuses = emptyList(),
                    expandedEventIds = emptySet(),
                )
                current.paused -> current.copy(
                    enabled = true,
                    connectionState = snapshot.connectionState,
                )
                else -> current.copy(
                    enabled = true,
                    connectionState = snapshot.connectionState,
                    events = snapshot.events,
                    deviceStatuses = snapshot.deviceStatuses,
                )
            }
        }
    }
}
