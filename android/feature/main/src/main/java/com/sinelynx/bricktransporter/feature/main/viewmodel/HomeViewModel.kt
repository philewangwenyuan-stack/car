package com.sinelynx.bricktransporter.feature.main.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sinelynx.bricktransporter.core.data.repository.LocalMapRepository
import com.sinelynx.bricktransporter.core.data.state.AppState
import com.sinelynx.bricktransporter.core.model.entity.ProjectTreeNode
import com.sinelynx.bricktransporter.core.model.local.LocalMap
import com.sinelynx.bricktransporter.core.mqtt.client.PlatformMqttClient
import com.sinelynx.bricktransporter.core.util.toast.ToastUtils
import com.sinelynx.bricktransporter.feature.main.ui.component.FloorOptionUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class HomeModuleTab(val label: String) {
    DeviceHome("设备监控"),
    CloudMap("云端地图管理"),
    Map("设备地图管理"),
    Task("任务列表"),
    Robot("系统设置")
}

enum class AccountPermission(val roleValue: String) {
    Admin("admin"),
    Operator("operator"),
}

data class HomeUiState(
    val selectedTab: HomeModuleTab = HomeModuleTab.DeviceHome,
    val accountName: String = "",
    val permission: AccountPermission = AccountPermission.Operator,
) {
    val isAdmin: Boolean
        get() = permission == AccountPermission.Admin
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val appState: AppState,
    private val platformMqttClient: PlatformMqttClient,
    private val localMapRepository: LocalMapRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    val deviceLocationDialogState: StateFlow<AppState.DeviceLocationDialogState> = appState.deviceLocationDialogState

    val floorOptions: StateFlow<List<FloorOptionUiState>> = combine(
        appState.userId,
        appState.projectTree,
    ) { userId, tree -> userId to tree }
        .flatMapLatest { (userId, tree) ->
            val projectId = tree.projectId
            if (userId.isBlank() || projectId.isNullOrBlank()) {
                flowOf(emptyList())
            } else {
                localMapRepository.observeMaps(userId, projectId).map { maps ->
                    buildDeviceLocationFloorOptions(tree.roots, maps)
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        viewModelScope.launch {
            appState.userInfo.collect { user ->
                _uiState.update {
                    it.copy(
                        accountName = user?.name.orEmpty(),
                        permission = if (user?.role == AccountPermission.Admin.roleValue) {
                            AccountPermission.Admin
                        } else {
                            AccountPermission.Operator
                        },
                    )
                }
            }
        }
    }

    fun onTabSelected(tab: HomeModuleTab) {
        _uiState.update { it.copy(selectedTab = tab) }
    }


    fun setEmergencyStop() {
        viewModelScope.launch {
            platformMqttClient.emergencyStopAllDevices().fold(
                onSuccess = { ToastUtils.show("急停命令已向全部设备下发") },
                onFailure = { error ->
                    ToastUtils.show(error.message?.takeIf(String::isNotBlank) ?: "急停命令发送失败")
                },
            )
        }
    }

    fun toggleDeviceLocationItemExpanded(devCode: String) {
        appState.toggleDeviceLocationItemExpanded(devCode)
    }

    fun selectDeviceFloor(devCode: String, floorId: String, floorName: String) {
        appState.selectDeviceFloor(devCode, floorId, floorName)
    }

    fun dismissDeviceLocationDialog() {
        appState.dismissDeviceLocationDialog()
    }

    fun confirmDeviceLocations() {
        val floors = floorOptions.value
        if (deviceLocationDialogState.value.devices.any {
            it.selectedFloorId?.let { id -> resolveDeviceLocationFloorOption(id, floors) == null } == true
        }) {
            ToastUtils.showWarning("所选楼层暂无可用地图，请重新选择")
            return
        }
        appState.confirmDeviceLocations()
    }

}

/** 按项目树顺序生成仅包含有效地图的设备定位楼层选项。 */
internal fun buildDeviceLocationFloorOptions(
    roots: List<ProjectTreeNode>,
    maps: List<LocalMap>,
): List<FloorOptionUiState> {
    val latestMapsByFloor = maps.asSequence()
        .filter { it.mapId.isNotBlank() }
        .groupBy(LocalMap::floorId)
        .mapValues { (_, floorMaps) -> floorMaps.maxBy(LocalMap::mapOrder) }

    return buildList {
        fun collect(nodes: List<ProjectTreeNode>, path: List<String>) {
            nodes.forEach { node ->
                val currentPath = path + node.name
                if (node.children.isEmpty()) {
                    latestMapsByFloor[node.no]?.let { map ->
                        add(
                            FloorOptionUiState(
                                id = node.no,
                                name = currentPath.joinToString(" / "),
                                mapId = map.mapId,
                            ),
                        )
                    }
                } else {
                    collect(node.children, currentPath)
                }
            }
        }
        collect(roots, emptyList())
    }
}

/** 提交前再次确认所选楼层仍关联有效地图。 */
internal fun resolveDeviceLocationFloorOption(
    floorId: String,
    floorOptions: List<FloorOptionUiState>,
): FloorOptionUiState? = floorOptions.firstOrNull {
    it.id == floorId && it.mapId.isNotBlank()
}

internal fun resolveAccountPermission(roleNames: List<String?>): AccountPermission {
    return if (roleNames.any { it?.contains("管理员") == true }) {
        AccountPermission.Admin
    } else {
        AccountPermission.Operator
    }
}
