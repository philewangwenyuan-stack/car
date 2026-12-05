package com.sinelynx.bricktransporter.feature.monitor.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Button
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.core.model.state.MapImagePayload
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRadarCommand
import com.sinelynx.bricktransporter.feature.map.create.model.MapWorldPoint
import com.sinelynx.bricktransporter.feature.map.ui.MapDataLoadingPage
import com.sinelynx.bricktransporter.feature.map.ui.RadarRelocalizationPanel
import com.sinelynx.bricktransporter.feature.monitor.viewmodel.FloorOptionUiState
import com.sinelynx.bricktransporter.feature.monitor.viewmodel.filterMapManagementFloorOptions

/**
 * 监控页「地图管理」全屏弹窗。
 *
 * 弹窗左侧为可缩放/平移的实时地图，顶部叠加楼层选择器与四个雷达控制按钮；右侧在进入人工重定位
 * 编辑态时展示共享的 [RadarRelocalizationPanel]。除地图与控件外，右上角固定一个关闭按钮。
 *
 * 关闭按钮和系统返回键始终可用。已发出的设备请求由设备继续处理。
 *
 * @param floorOptions 当前项目全部可选楼层。
 * @param selectedFloorId 弹窗内当前选中的楼层 ID（用于楼层下拉与地图对应）。
 * @param mapBitmap 已解码的地图预览。
 * @param mapImagePayload 地图几何元数据，供坐标换算与重定位渲染使用。
 * @param robotPose 弹窗绑定设备的实时位姿，用于在地图上绘制机器人标记。
 * @param controlsEnabled 楼层切换与雷达按钮的总体可用开关（含楼层切换中/指令下发中等条件）。
 * @param isRelocalizationEditing 是否处于人工重定位编辑态。
 * @param relocalizationPosition 当前选定的重定位世界坐标。
 * @param relocalizationHeadingDeg 当前选定的重定位航向角（度）。
 * @param isWaitingForRelocalizationPoint 是否等待用户下一次地图点选。
 * @param isRelocalizationSubmitting 重定位请求是否正在下发中。
 * @param canSaveRelocalization 「保存」按钮是否可用（由 ViewModel 校验得出）。
 * @param onFloorSelected 楼层选择回调。
 * @param onRadarCommandClick 雷达控制按钮点击回调（含进入重定位编辑）。
 * @param onBeginRelocalizationPointSelection 请求进入地图点选模式。
 * @param onRelocalizationPositionChanged 重定位坐标变更回调。
 * @param onRelocalizationHeadingChanged 重定位航向变更回调。
 * @param onCancelRelocalization 取消重定位编辑。
 * @param onSaveRelocalization 提交重定位请求。
 * @param onDismissRequest 关闭弹窗。
 */
@Composable
internal fun MapManagementDialog(
    floorOptions: List<FloorOptionUiState>,
    selectedFloorId: String?,
    mapBitmap: ImageBitmap?,
    mapImagePayload: MapImagePayload?,
    robotPose: DevicePosePayload?,
    controlsEnabled: Boolean,
    initialPoseAllowed: Boolean = false,
    localizationStatus: String = "",
    previewLoading: Boolean = false,
    previewError: String? = null,
    onRetryPreview: () -> Unit = {},
    isRelocalizationEditing: Boolean,
    relocalizationPosition: MapWorldPoint?,
    relocalizationHeadingDeg: Float,
    isWaitingForRelocalizationPoint: Boolean,
    isRelocalizationSubmitting: Boolean,
    canSaveRelocalization: Boolean,
    onFloorSelected: (String) -> Unit,
    onLoadMap: () -> Unit = {},
    onRadarCommandClick: (CreateMapRadarCommand) -> Unit,
    onBeginRelocalizationPointSelection: () -> Unit,
    onRelocalizationPositionChanged: (MapWorldPoint) -> Unit,
    onRelocalizationHeadingChanged: (Float) -> Unit,
    onCancelRelocalization: () -> Unit,
    onSaveRelocalization: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
        ),
    ) {
        MapManagementDialogContent(
            floorOptions = floorOptions,
            selectedFloorId = selectedFloorId,
            mapBitmap = mapBitmap,
            mapImagePayload = mapImagePayload,
            robotPose = robotPose,
            controlsEnabled = controlsEnabled,
            initialPoseAllowed = initialPoseAllowed,
            localizationStatus = localizationStatus,
            previewLoading = previewLoading,
            previewError = previewError,
            onRetryPreview = onRetryPreview,
            isRelocalizationEditing = isRelocalizationEditing,
            relocalizationPosition = relocalizationPosition,
            relocalizationHeadingDeg = relocalizationHeadingDeg,
            isWaitingForRelocalizationPoint = isWaitingForRelocalizationPoint,
            isRelocalizationSubmitting = isRelocalizationSubmitting,
            canSaveRelocalization = canSaveRelocalization,
            onFloorSelected = onFloorSelected,
            onLoadMap = onLoadMap,
            onRadarCommandClick = onRadarCommandClick,
            onBeginRelocalizationPointSelection = onBeginRelocalizationPointSelection,
            onRelocalizationPositionChanged = onRelocalizationPositionChanged,
            onRelocalizationHeadingChanged = onRelocalizationHeadingChanged,
            onCancelRelocalization = onCancelRelocalization,
            onSaveRelocalization = onSaveRelocalization,
            onDismissRequest = onDismissRequest,
        )
    }
}

/**
 * [MapManagementDialog] 的实际内容实现。
 *
 * 拆分为独立函数的原因：
 * 1. 便于在 `@Preview` 中直接渲染内容（避免为 Dialog 提供宿主 Activity）；
 * 2. `MapManagementDialog` 只负责 Dialog 属性与传递，本函数专注布局。
 *
 * 布局结构：
 * - 最外层 `Row` 划分为「地图区（weight=1f）」与「重定位侧栏（固定 336dp）」；
 * - 地图区左上角是楼层选择器，右上角是雷达控制按钮组；
 * - 地图与侧栏之上叠加右上角的圆形关闭按钮（`zIndex(1f)` 保证其始终在最上层）。
 *
 * 参数含义与 [MapManagementDialog] 完全一致。
 */
@Composable
private fun MapManagementDialogContent(
    floorOptions: List<FloorOptionUiState>,
    selectedFloorId: String?,
    mapBitmap: ImageBitmap?,
    mapImagePayload: MapImagePayload?,
    robotPose: DevicePosePayload?,
    controlsEnabled: Boolean,
    initialPoseAllowed: Boolean = false,
    localizationStatus: String = "",
    previewLoading: Boolean = false,
    previewError: String? = null,
    onRetryPreview: () -> Unit = {},
    isRelocalizationEditing: Boolean,
    relocalizationPosition: MapWorldPoint?,
    relocalizationHeadingDeg: Float,
    isWaitingForRelocalizationPoint: Boolean,
    isRelocalizationSubmitting: Boolean,
    canSaveRelocalization: Boolean,
    onFloorSelected: (String) -> Unit,
    onLoadMap: () -> Unit = {},
    onRadarCommandClick: (CreateMapRadarCommand) -> Unit,
    onBeginRelocalizationPointSelection: () -> Unit,
    onRelocalizationPositionChanged: (MapWorldPoint) -> Unit,
    onRelocalizationHeadingChanged: (Float) -> Unit,
    onCancelRelocalization: () -> Unit,
    onSaveRelocalization: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    // 仅保留拥有有效地图 ID 的楼层：无地图楼层无法下发 setCurrentFloor，也无预览可看，
    // 因此在弹窗中直接过滤掉，避免用户选择后必然失败。
    val validFloorOptions = remember(floorOptions) {
        filterMapManagementFloorOptions(floorOptions)
    }
    Surface(
            shape = RectangleShape,
            color = Color.White,
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                Row(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    ) {
                        // 地图尚未返回时展示统一的加载页；就绪后使用可缩放的实时地图面板。
                        // 仅当处于重定位编辑且等待点选时，才把 `pointSelectionEnabled` 置 true，
                        // 让画布拦截点击并回传世界坐标，其余时刻保持手势缩放/平移能力。
                        if (mapBitmap == null || mapImagePayload == null) {
                            if (previewLoading && previewError == null) {
                                MapDataLoadingPage(modifier = Modifier.fillMaxSize())
                            } else {
                                Column(
                                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Text(previewError ?: "暂无地图预览")
                                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Button(onClick = onRetryPreview) { Text("重试预览") }
                                        Button(onClick = onDismissRequest) { Text("关闭") }
                                    }
                                }
                            }
                        } else {
                            ZoomableMapPanel(
                                mapBitmap = mapBitmap,
                                mapImagePayload = mapImagePayload,
                                robotPoses = listOfNotNull(robotPose),
                                relocalizationPosition = relocalizationPosition
                                    .takeIf { isRelocalizationEditing },
                                relocalizationHeadingDeg = relocalizationHeadingDeg,
                                pointSelectionEnabled = isRelocalizationEditing &&
                                    isWaitingForRelocalizationPoint,
                                onRelocalizationPositionSelected =
                                    onRelocalizationPositionChanged,
                                shape = RoundedCornerShape(0.dp),
                                showBorder = false,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }

                        // 重定位编辑期间锁定楼层切换，防止用户中途改楼层导致选点坐标与地图不匹配。
                        val mapControlsEnabled = controlsEnabled && !isRelocalizationEditing
                        FloorSelector(
                            floorOptions = validFloorOptions,
                            selectedFloorId = selectedFloorId,
                            onFloorSelected = onFloorSelected,
                            width = 192.dp,
                            enabled = mapControlsEnabled,
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(start = 24.dp, top = 24.dp)
                                .alpha(if (mapControlsEnabled) 1f else 0.5f),
                        )

                        Row(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(
                                    top = 24.dp,
                                    end = if (isRelocalizationEditing) 24.dp else 80.dp,
                                ),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            if (!isRelocalizationEditing) {
                                Button(
                                    onClick = onLoadMap,
                                    enabled = controlsEnabled && selectedFloorId != null,
                                ) { Text("加载地图") }
                                Button(
                                    onClick = { onRadarCommandClick(CreateMapRadarCommand.ENTER_LOCALIZATION) },
                                    enabled = controlsEnabled && initialPoseAllowed && mapBitmap != null &&
                                        mapImagePayload != null,
                                ) { Text("开启重定位") }
                            }
                        }
                    }

                    // 重定位编辑态下右侧固定展示共享重定位面板，容器圆角设为 0 以贴合弹窗侧边。
                    if (isRelocalizationEditing) {
                        RadarRelocalizationPanel(
                            position = relocalizationPosition,
                            headingDeg = relocalizationHeadingDeg,
                            isWaitingForPoint = isWaitingForRelocalizationPoint,
                            isSubmitting = isRelocalizationSubmitting,
                            saveEnabled = canSaveRelocalization,
                            onBeginPointSelection = onBeginRelocalizationPointSelection,
                            onPositionChanged = onRelocalizationPositionChanged,
                            onHeadingChanged = onRelocalizationHeadingChanged,
                            onCancel = onCancelRelocalization,
                            onSave = onSaveRelocalization,
                            containerShape = RoundedCornerShape(0.dp),
                            modifier = Modifier.width(336.dp),
                        )
                    }
                }

                Text(
                    text = localizationStatus,
                    color = Color(0xFF263238),
                    modifier = Modifier.align(Alignment.BottomStart)
                        .background(Color.White.copy(alpha = 0.95f)).padding(16.dp),
                )
                // 关闭只退出页面，已下发的请求由设备继续处理。
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(24.dp)
                        .zIndex(1f)
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFB8B8B8))
                        .semantics { contentDescription = "关闭地图管理" }
                        .clickable(onClick = onDismissRequest),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "×",
                        color = Color.White,
                        fontSize = 24.sp,
                        lineHeight = 24.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
    }
}

/** 预览：地图管理弹窗默认态（右侧无重定位面板）。 */
@Preview(name = "地图管理-默认态", widthDp = 960, heightDp = 600, showBackground = true)
@Composable
private fun MapManagementDialogPreview() {
    MapManagementDialogPreviewContent(isRelocalizationEditing = false)
}

/** 预览：地图管理弹窗重定位编辑态（右侧展示重定位面板）。 */
@Preview(name = "地图管理-重定位态", widthDp = 960, heightDp = 600, showBackground = true)
@Composable
private fun MapManagementRelocalizationPreview() {
    MapManagementDialogPreviewContent(isRelocalizationEditing = true)
}

/**
 * 两个预览共用的模拟数据构造，通过 [isRelocalizationEditing] 切换默认态与重定位态。
 * 使用内存中生成的空 Bitmap 与占位地图元数据，避免依赖真实设备数据。
 */
@Composable
private fun MapManagementDialogPreviewContent(isRelocalizationEditing: Boolean) {
    val mapBitmap = remember { ImageBitmap(800, 600) }
    val position = MapWorldPoint(x = 2.4f, y = 3.2f)
    MapManagementDialogContent(
        floorOptions = listOf(
            FloorOptionUiState(id = "floor-1", name = "A栋 - 1楼", mapId = "map-1"),
            FloorOptionUiState(id = "floor-2", name = "A栋 - 2楼", mapId = "map-2"),
        ),
        selectedFloorId = "floor-1",
        mapBitmap = mapBitmap,
        mapImagePayload = MapImagePayload(
            imageBytes = byteArrayOf(),
            mapWidth = 800,
            mapHeight = 600,
            resolution = 0.05f,
            originX = 0.0,
            originY = 0.0,
            headingDeg = 0f,
            sourceWidth = 800,
            sourceHeight = 600,
        ),
        robotPose = DevicePosePayload(x = 1.5f, y = 2.5f, headingDeg = 30f),
        controlsEnabled = true,
        isRelocalizationEditing = isRelocalizationEditing,
        relocalizationPosition = position.takeIf { isRelocalizationEditing },
        relocalizationHeadingDeg = 90f,
        isWaitingForRelocalizationPoint = false,
        isRelocalizationSubmitting = false,
        canSaveRelocalization = isRelocalizationEditing,
        onFloorSelected = {},
        onRadarCommandClick = {},
        onBeginRelocalizationPointSelection = {},
        onRelocalizationPositionChanged = {},
        onRelocalizationHeadingChanged = {},
        onCancelRelocalization = {},
        onSaveRelocalization = {},
        onDismissRequest = {},
    )
}
