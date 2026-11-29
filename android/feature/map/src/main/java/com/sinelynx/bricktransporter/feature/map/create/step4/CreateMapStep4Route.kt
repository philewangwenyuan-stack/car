package com.sinelynx.bricktransporter.feature.map.create.step4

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
 * 步骤 4 有状态路由包装层 (Route)。
 *
 * 核心职责：
 * 1. 注入并托管终期保存的 [CreateMapStep4ViewModel]。
 * 2. 对 uiState 里的 Toast 消息进行生命周期处理。
 * 3. 转发地图名称、取消和保存等交互到无状态 UI 页面 [CreateMapStep4Screen]。
 */
@Composable
fun CreateMapStep4Route(
    mapId: String,
    modifier: Modifier = Modifier,
    viewModel: CreateMapStep4ViewModel = hiltViewModel(),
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
    
    Box(modifier.fillMaxSize()) {
        CreateMapStep4Screen(
            uiState = uiState,
            onMapNameChanged = viewModel::onMapNameChanged,
            onCancelClick = viewModel::requestCancelBuild,
            onPreviousClick = viewModel::previousStep,
            onSaveClick = viewModel::saveMap,
            onEmergencyStopClick = viewModel::requestEmergencyStop,
            onConfirmCancel = viewModel::confirmCancelBuild,
            onConfirmEmergencyStop = viewModel::confirmEmergencyStop,
            onDismissDialog = viewModel::dismissDialog,
        )
    }
}
