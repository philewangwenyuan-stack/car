package com.sinelynx.bricktransporter.feature.map.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sinelynx.bricktransporter.core.util.toast.ToastUtils
import com.sinelynx.bricktransporter.feature.map.viewmodel.CloudMapListViewModel

/** 云端地图页的有状态路由层。 */
@Composable
fun CloudMapListRoute(
    deviceId: String,
    modifier: Modifier = Modifier,
    viewModel: CloudMapListViewModel = hiltViewModel(),
) {
    val uiState = viewModel.uiState.collectAsStateWithLifecycle().value

    LaunchedEffect(deviceId) {
        viewModel.bindDevice(deviceId)
    }

    LaunchedEffect(uiState.userMessage) {
        val message = uiState.userMessage ?: return@LaunchedEffect
        ToastUtils.show(message)
        viewModel.consumeMessage()
    }

    CloudMapListScreen(
        uiState = uiState,
        onToggleFloorMenu = viewModel::toggleFloorMenu,
        onDismissFloorMenu = viewModel::dismissFloorMenu,
        onFloorSelected = viewModel::selectFloor,
        onMapSelectionChanged = viewModel::toggleMapSelection,
        onCancel = viewModel::cancel,
        onDownload = viewModel::requestDownload,
        modifier = modifier,
    )
}
