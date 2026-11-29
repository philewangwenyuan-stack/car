package com.sinelynx.bricktransporter.feature.map.create.step2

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
 * 步骤 2 有状态路由包装层 (Route)。
 *
 * 核心职责：
 * 1. 声明式注入并管理 [CreateMapStep2ViewModel] 生命期。
 * 2. 收集并提供 UI 状态，生命周期感知型。
 * 3. 建立生命周期监听（DisposableEffect），在进入与切出当前擦除页面时，开启或销毁对底座遥测更新与地图快照的监听。
 * 4. 监听 ViewModel 反馈的用户提示消息并消费展示。
 * 5. 将丰富的交互事件动作（选擦除框工具、双指画布缩放平移、单击建立擦除区、修改擦除大小、撤销重做等 Lambda）分发绑定到 [CreateMapStep2Screen]。
 */
@Composable
fun CreateMapStep2Route(
    mapId: String,
    modifier: Modifier = Modifier,
    viewModel: CreateMapStep2ViewModel = hiltViewModel()
) {
    val uiState = viewModel.uiState.collectAsStateWithLifecycle().value

    // 管理页面进入和离开时的生命周期事件
    DisposableEffect(viewModel, mapId) {
        viewModel.onEnter(mapId)
        onDispose(viewModel::onLeave)
    }

    // 观察并呈现 Toast 信息
    LaunchedEffect(uiState.userMessage) {
        val message = uiState.userMessage ?: return@LaunchedEffect
        ToastUtils.show(message)
        viewModel.consumeMessage()
    }

    Box(modifier = modifier.fillMaxSize()) {
        CreateMapStep2Screen(
            uiState = uiState,
            onToolSelected = viewModel::selectTool,
            onTransform = viewModel::updateTransform,
            onCreateArea = viewModel::createAreaAt,
            onResizeActiveArea = viewModel::resizeActiveAreaTo,
            onMoveActiveAreaBy = viewModel::moveActiveAreaBy,
            onConfirmArea = viewModel::confirmActiveArea,
            onRemoveArea = viewModel::removeActiveArea,
            onUndo = viewModel::undo,
            onRedo = viewModel::redo,
            onCancelClick = viewModel::requestCancelBuild,
            onNextClick = viewModel::onNextStep,
            onEmergencyStopClick = viewModel::requestEmergencyStop,
            onConfirmCancel = viewModel::confirmCancelBuild,
            onConfirmEmergencyStop = viewModel::confirmEmergencyStop,
            onDismissDialog = viewModel::dismissDialog
        )
    }
}
