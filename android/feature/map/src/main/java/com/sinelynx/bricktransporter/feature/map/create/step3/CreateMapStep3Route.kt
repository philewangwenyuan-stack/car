package com.sinelynx.bricktransporter.feature.map.create.step3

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
 * 步骤 3 有状态路由包装层 (Route)。
 *
 * 核心职责：
 * 1. 注入并保管 [CreateMapStep3ViewModel] 生命期状态。
 * 2. 响应 lifecycle，在组件挂载/卸载时管理 MQTT 底盘数据推送和快照轮询的协程订阅生命期。
 * 3. 收集 UI 状态流，并以 Toast 呈现 ViewModel 发出的各种边界合法性碰撞校验错误提示（如路网自交、区域溢出、定标距离过近等）。
 * 4. 将极其丰富的交互 Lambda（路网定标点移动、多边形角点插入、控制区平移/拉伸/反转、任务点位增删等）传导至 Stateless 的 [CreateMapStep3Screen]。
 */
@Composable
fun CreateMapStep3Route(
    mapId: String,
    modifier: Modifier = Modifier,
    viewModel: CreateMapStep3ViewModel = hiltViewModel()
) {
    val uiState = viewModel.uiState.collectAsStateWithLifecycle().value

    DisposableEffect(viewModel, mapId) {
        viewModel.onEnter(mapId)
        onDispose(viewModel::onLeave)
    }
    LaunchedEffect(uiState.userMessage) {
        val message = uiState.userMessage ?: return@LaunchedEffect
        ToastUtils.show(message)
        viewModel.consumeMessage()
    }

    Box(modifier = modifier.fillMaxSize()) {
        CreateMapStep3Screen(
            uiState = uiState,
            onOpenEditor = viewModel::openEditor,
            onCloseEditor = viewModel::closeEditor,
            onShapeSelected = viewModel::selectShape,
            onCanvasTap = viewModel::onCanvasTap,
            onOpenRoadPathEditor = viewModel::openRoadPathEditor,
            onCloseRoadPathEditor = viewModel::closeRoadPathEditor,
            onRoadWidthChanged = viewModel::updateRoadWidth,
            onRoadWidthEditStarted = viewModel::beginRoadWidthEdit,
            onRoadWidthEditFinished = viewModel::endRoadWidthEdit,
            onResetRoadPath = viewModel::resetRoadPath,
            onSaveRoadPath = viewModel::saveRoadPath,
            onMoveRoadAnchor = viewModel::moveRoadAnchor,
            onBeginRoadAnchorMove = viewModel::beginRoadAnchorMove,
            onEndRoadAnchorMove = viewModel::endRoadAnchorMove,
            onSaveRoadNetwork = viewModel::saveRoadNetwork,
            onMoveActive = viewModel::moveActiveRegion,
            onResizeActive = viewModel::resizeActiveRegion,
            onRotateActive = viewModel::rotateActiveRegion,
            onReverseOneWay = viewModel::reverseActiveOneWay,
            onDiscardActive = viewModel::discardActiveRegion,
            onConfirmActive = viewModel::confirmActiveRegion,
            onStartAddingPoint = viewModel::startAddingPoint,
            onBeginPointSelection = viewModel::beginPointSelection,
            onPointPositionChanged = viewModel::updatePendingPointPosition,
            onPointHeadingChanged = viewModel::updatePointHeading,
            onElevatorSelected = viewModel::selectElevator,
            onElevatorPointSelected = viewModel::selectElevatorPoint,
            onRetryElevators = viewModel::retryLoadElevators,
            onSavePoint = viewModel::savePendingPoint,
            onDeletePointClick = viewModel::requestDeletePoint,
            onUndo = viewModel::undo,
            onRedo = viewModel::redo,
            onCancelClick = viewModel::requestCancelBuild,
            onPreviousClick = viewModel::requestPreviousStep,
            onNextClick = viewModel::onNextStep,
            onEmergencyStopClick = viewModel::requestEmergencyStop,
            onConfirmCancel = viewModel::confirmCancelBuild,
            onConfirmEmergencyStop = viewModel::confirmEmergencyStop,
            onConfirmDeletePoint = viewModel::confirmDeletePoint,
            onDismissDialog = viewModel::dismissDialog
        )
    }
}
