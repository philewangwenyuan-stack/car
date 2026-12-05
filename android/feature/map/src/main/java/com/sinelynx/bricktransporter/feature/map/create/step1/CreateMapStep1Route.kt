package com.sinelynx.bricktransporter.feature.map.create.step1

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sinelynx.bricktransporter.core.util.toast.ToastUtils

/**
 * 步骤 1 有状态路由包装器 (Route)。
 *
 * 核心职责：
 * 1. 声明式注入并管理 [CreateMapStep1ViewModel] 生命期。
 * 2. 通过 [collectAsStateWithLifecycle] 收集 UI 状态流，确保生命周期安全。
 * 3. 关联并调用 [DisposableEffect] 处理页面的进入与离开事件（清理地图缓存、重置遥控指令和轮询）。
 * 4. 利用 [LaunchedEffect] 监听单次消费型消息，通过 ToastUtils 反馈给用户。
 * 5. 将事件 Lambda 映射分发给无状态的 [CreateMapStep1Screen]，保持 UI 的 Stateless 纯净性。
 *
 * @param projectTreeNo 当前进入建图流程所绑定的项目树节点编码
 */
@Composable
fun CreateMapStep1Route(
    deviceId: String,
    projectTreeNo: String?,
    mapId: String?,
    mapName: String?,
    modifier: Modifier = Modifier,
    viewModel: CreateMapStep1ViewModel = hiltViewModel()
) {
    val uiState = viewModel.uiState.collectAsStateWithLifecycle().value

    // 处理页面生命周期的初始化与销毁回调
    DisposableEffect(viewModel, deviceId, projectTreeNo, mapId, mapName) {
        viewModel.onEnter(deviceId, projectTreeNo, mapId, mapName)
        onDispose(viewModel::onLeave)
    }

    // 监听 ViewModel 抛出的提示消息，并在展示后立即标记消费
    LaunchedEffect(uiState.userMessage) {
        val message = uiState.userMessage ?: return@LaunchedEffect
        ToastUtils.show(message)
        viewModel.consumeMessage()
    }

    Box(modifier = modifier.fillMaxSize()) {
        CreateMapStep1Screen(
            uiState = uiState,
            onCancelClick = viewModel::requestCancelBuild,
            onConfirmCancel = viewModel::confirmCancelBuild,
            onDismissDialog = viewModel::dismissDialog,
            onJoystickChanged = viewModel::onJoystickChanged,
            onRequestManualControl = viewModel::requestManualControl,
            onRadarCommandClick = viewModel::onRadarCommandClick,
            // 将 Step 1 新增的人工重定位编辑流程事件统一透传给 ViewModel，
            // Screen 仅消费回调，不再持有任何业务状态。
            onBeginRelocalizationPointSelection = viewModel::beginRelocalizationPointSelection,
            onRelocalizationPositionChanged = viewModel::updateRelocalizationPosition,
            onRelocalizationHeadingChanged = viewModel::updateRelocalizationHeading,
            onCancelRelocalization = viewModel::cancelRelocalization,
            onSaveRelocalization = viewModel::saveRelocalization,
            onEmergencyStopClick = viewModel::requestEmergencyStop,
            onConfirmEmergencyStop = viewModel::confirmEmergencyStop,
            onNextClick = viewModel::saveMap
        )
    }
}
