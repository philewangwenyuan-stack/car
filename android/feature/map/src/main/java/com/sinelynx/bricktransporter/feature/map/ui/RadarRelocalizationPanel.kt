package com.sinelynx.bricktransporter.feature.map.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sinelynx.bricktransporter.feature.map.R
import com.sinelynx.bricktransporter.feature.map.create.model.MapWorldPoint
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Step1 与监控地图共用的人工重定位编辑面板。
 *
 * 从 Step1 的 `RelocalizationPanel` 抽取而成，使建图页与监控页「地图管理」弹窗能够复用同一套
 * UI 与交互约定。面板本身不持有任何业务状态，全部以参数 + 回调的方式与调用方交互。
 *
 * 参数分为两类：
 * - 只读状态：[position]、[headingDeg]、[isWaitingForPoint]、[isSubmitting]、[saveEnabled]；
 * - 用户事件：[onBeginPointSelection]、[onPositionChanged]、[onHeadingChanged]、
 *   [onCancel]、[onSave]。
 *
 * 通过 [containerShape] 允许调用方定制圆角（Step1 使用默认 16dp，地图管理弹窗传入 0dp 以铺满侧栏）。
 *
 * @param position 当前选定的重定位世界坐标；为 `null` 时 X/Y 输入行整体置灰。
 * @param headingDeg 当前航向角，单位度，约定范围 `-180f..180f`。
 * @param isWaitingForPoint 是否处于「等待地图点选」中间态，为 true 时位置栏显示「请点击地图」。
 * @param isSubmitting 是否正在等待设备回复，为 true 时禁用所有交互。
 * @param saveEnabled 「保存」按钮是否可用，由调用方基于业务校验结果传入。
 * @param onBeginPointSelection 用户请求进入地图点选模式的回调。
 * @param onPositionChanged 单选坐标 +/- 或 X/Y 输入框修改后的回调。
 * @param onHeadingChanged 航向滑块或角度输入框修改后的回调。
 * @param onCancel 用户取消编辑的回调。
 * @param onSave 用户提交重定位请求的回调。
 * @param containerShape 面板容器圆角形状。
 */
@Composable
fun RadarRelocalizationPanel(
    position: MapWorldPoint?,
    headingDeg: Float,
    isWaitingForPoint: Boolean,
    isSubmitting: Boolean,
    saveEnabled: Boolean,
    onBeginPointSelection: () -> Unit,
    onPositionChanged: (MapWorldPoint) -> Unit,
    onHeadingChanged: (Float) -> Unit,
    onCancel: () -> Unit,
    onSave: () -> Unit,
    containerShape: RoundedCornerShape = RoundedCornerShape(16.dp),
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxHeight()
            .shadow(2.dp, containerShape)
            .clip(containerShape)
            .background(Color(0xFFFEFEFF))
            .border(2.dp, Color.White, containerShape)
            .padding(24.dp),
    ) {
        Text("重定位", color = Color(0xFF202937), fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0x14000000)))
        Spacer(Modifier.height(16.dp))

        // 「位置」行：左侧文案 + 中间状态胶囊（未设置/已设置/请点击地图）+ 右侧点选按钮。
        // 状态胶囊的颜色随是否已有坐标变化，给用户明确的视觉反馈。
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("位置", color = Color(0xFF6D737D), fontSize = 14.sp, modifier = Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .width(80.dp)
                    .height(36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFFF3F4F6)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    when {
                        isWaitingForPoint -> "请点击地图"
                        position != null -> "已设置"
                        else -> "未设置"
                    },
                    color = if (position != null) Color(0xFF00A0E9) else Color(0xFF9DA3AF),
                    fontSize = 14.sp,
                )
            }
            Spacer(Modifier.width(12.dp))
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF00A0E9))
                    .clickable(enabled = !isSubmitting, onClick = onBeginPointSelection),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_create_map_record_point),
                    contentDescription = "设置重定位位置",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        Spacer(Modifier.height(12.dp))

        RelocalizationCoordinateRow(
            label = "X",
            value = position?.x,
            onValueChange = { x -> position?.let { onPositionChanged(it.copy(x = x)) } },
        )
        Spacer(Modifier.height(8.dp))
        RelocalizationCoordinateRow(
            label = "Y",
            value = position?.y,
            onValueChange = { y -> position?.let { onPositionChanged(it.copy(y = y)) } },
        )
        Spacer(Modifier.height(12.dp))

        // 「方向（°）」行：左侧标签 + 可拖拽/点击的滑块 + 右侧角度输入框。
        // 输入框仅接受数字，非法输入会被 `toFloatOrNull()` 静默丢弃。
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("方向（°）", color = Color(0xFF6D737D), fontSize = 14.sp, modifier = Modifier.width(100.dp))
            RelocalizationDirectionSlider(
                value = headingDeg,
                onValueChange = onHeadingChanged,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(16.dp))
            Box(
                modifier = Modifier
                    .size(width = 52.dp, height = 36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White)
                    .border(1.dp, Color(0xFFE6E6E6), RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center,
            ) {
                BasicTextField(
                    value = headingDeg.roundToInt().toString(),
                    onValueChange = { value -> value.toFloatOrNull()?.let(onHeadingChanged) },
                    enabled = !isSubmitting,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = Color(0xFF202937),
                        fontSize = 16.sp,
                        textAlign = TextAlign.Center,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // 底部提示文案，提醒用户点位需落在栅格有效范围内；
        // Spacer(weight=1f) 把操作按钮推到面板最底部。
        Spacer(Modifier.height(14.dp))
        Text("注：请在地图有效范围内选择点位", color = Color(0xFF9DA3AF), fontSize = 14.sp)
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            RelocalizationActionButton(
                text = "取消",
                enabled = !isSubmitting,
                primary = false,
                onClick = onCancel,
                modifier = Modifier.weight(1f),
            )
            RelocalizationActionButton(
                text = if (isSubmitting) "保存中..." else "保 存",
                enabled = saveEnabled,
                primary = true,
                onClick = onSave,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * 重定位坐标单行编辑器（X 或 Y）。
 *
 * 由三部分组成：左侧标签、[-] 微调按钮、可输入数值的文本框、[+] 微调按钮。
 *
 * 交互细节：
 * - [value] 为 `null`（尚未设置位置）时，输入框与 ± 按钮整体置灰不可用；
 * - 输入框仅在失去焦点（`onFocusChanged`）或按下完成键时回写状态，避免每次按键都触发上层校验；
 * - 使用 `remember(value)` 在外部值变化时同步内部文本，防止与上层状态脱节；
 * - 提交前用 `toFloatOrNull()` + `isFinite()` 过滤非法输入，并统一按 [POSITION_STEP_M] 步长微调。
 */
@Composable
private fun RelocalizationCoordinateRow(
    label: String,
    value: Float?,
    onValueChange: (Float) -> Unit,
) {
    val enabled = value != null
    val formattedValue = value?.let { String.format(Locale.US, "%.2f", it) }.orEmpty()
    var inputText by remember(value) { mutableStateOf(formattedValue) }
    val focusManager = LocalFocusManager.current

    fun commitInput() {
        inputText.toFloatOrNull()?.takeIf(Float::isFinite)?.let(onValueChange)
        inputText = formattedValue
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, color = Color(0xFF6D737D), fontSize = 16.sp, fontWeight = FontWeight.Medium)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RelocalizationAdjustButton("-", enabled) { value?.let { onValueChange(it - POSITION_STEP_M) } }
            Box(
                modifier = Modifier
                    .size(width = 84.dp, height = 36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White)
                    .border(1.dp, Color(0xFFE6E6E6), RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center,
            ) {
                BasicTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    enabled = enabled,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                    textStyle = TextStyle(
                        color = if (enabled) Color(0xFF202937) else Color(0xFF9DA3AF),
                        fontSize = 16.sp,
                        textAlign = TextAlign.Center,
                    ),
                    modifier = Modifier.fillMaxWidth().onFocusChanged { if (!it.isFocused) commitInput() },
                )
            }
            RelocalizationAdjustButton("+", enabled) { value?.let { onValueChange(it + POSITION_STEP_M) } }
        }
    }
}

/**
 * 通用 ± 微调按钮，用于 [RelocalizationCoordinateRow] 中以固定步长调整坐标。
 *
 * 不可用时背景变浅灰并禁用点击，避免用户误以为可以操作。
 */
@Composable
private fun RelocalizationAdjustButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (enabled) Color.White else Color(0xFFF3F4F6))
            .border(1.dp, Color(0xFFE6E6E6), RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (enabled) Color(0xFF202937) else Color(0xFF9DA3AF), fontSize = 20.sp)
    }
}

/**
 * 重定位航向角滑块（自绘，非 Material Slider）。
 *
 * 将滑轨像素位置 (x, width) 线性映射到 `-180°..180°`：
 * - 最左侧对应 `-180°`；
 * - 正中央对应 `0°`（指向地图 +X 方向）；
 * - 最右侧对应 `180°`。
 *
 * 同时支持点击定位（[detectTapGestures]）与拖拽（[detectDragGestures]），
 * 两者共用 [updateFromPosition] 完成像素到角度的换算，并 `coerceIn` 到合法范围，
 * 避免浮点误差导致越界值。滑块 thumb 位置由 `(value + 180) / 360` 反算得到。
 */
@Composable
private fun RelocalizationDirectionSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val updateFromPosition: (Float, Float) -> Unit = { x, width ->
        if (width > 0f) currentOnValueChange((x / width * 360f - 180f).coerceIn(-180f, 180f))
    }
    Canvas(
        modifier = modifier
            .height(36.dp)
            .pointerInput(Unit) {
                detectTapGestures { updateFromPosition(it.x, size.width.toFloat()) }
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { updateFromPosition(it.x, size.width.toFloat()) },
                    onDrag = { change, _ ->
                        change.consume()
                        updateFromPosition(change.position.x, size.width.toFloat())
                    },
                )
            },
    ) {
        val trackStart = 4.dp.toPx()
        val trackEnd = size.width - 4.dp.toPx()
        val trackY = size.height / 2f
        val thumbCenterX = trackStart +
            ((value.coerceIn(-180f, 180f) + 180f) / 360f) * (trackEnd - trackStart)
        drawLine(
            Color(0xFFD7D9DC),
            Offset(trackStart, trackY),
            Offset(trackEnd, trackY),
            strokeWidth = 4.dp.toPx(),
        )
        drawRoundRect(
            color = Color(0xFF202937),
            topLeft = Offset(thumbCenterX - 11.dp.toPx(), trackY - 7.dp.toPx()),
            size = Size(22.dp.toPx(), 14.dp.toPx()),
            cornerRadius = CornerRadius(3.dp.toPx()),
        )
    }
}

/**
 * 重定位面板底部主操作按钮（取消 / 保存）。
 *
 * 通过 [primary] 区分样式：
 * - `true`：品牌色填充（亮蓝），禁用时降低透明度，避免视觉上「仍可点击」；
 * - `false`：白底描边样式，用于次要操作（取消）。
 */
@Composable
private fun RelocalizationActionButton(
    text: String,
    enabled: Boolean,
    primary: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val background = when {
        primary && enabled -> Color(0xFF00A0E9)
        primary -> Color(0x4D00A0E9)
        else -> Color.White
    }
    Box(
        modifier = modifier
            .height(52.dp)
            .shadow(4.dp, RoundedCornerShape(1000.dp))
            .clip(RoundedCornerShape(1000.dp))
            .background(background)
            .then(
                if (!primary) {
                    Modifier.border(1.dp, Color(0xFFE6E6E6), RoundedCornerShape(1000.dp))
                } else {
                    Modifier
                },
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (primary) Color.White else Color(0xFF1F1F1F),
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

/**
 * 地图上用于区分当前机器人和待提交初始位姿的方向标记。
 *
 * 视觉构成：蓝色实心圆点（内嵌白色小点强调中心）+ 黑色方向线 + 末端实心小圆。
 * 屏幕 Y 轴向下为正，因此方向端点用 `-sin(radians)` 计算，保证 `0°` 指向屏幕右侧、
 * `90°` 指向屏幕上方，与地图坐标系及 [RadarRelocalizationPanel] 滑块约定一致。
 *
 * @param center 标记圆心在画布坐标系中的位置（像素）。
 * @param headingDeg 航向角，单位度。
 */
@Composable
fun RadarRelocalizationPoseMarker(center: Offset, headingDeg: Float) {
    Canvas(Modifier.fillMaxSize()) {
        val radians = Math.toRadians(headingDeg.toDouble())
        val direction = Offset(
            x = center.x + cos(radians).toFloat() * 22f,
            y = center.y - sin(radians).toFloat() * 22f,
        )
        drawCircle(Color(0xFF00A0E9), radius = 5f, center = center)
        drawCircle(Color.White, radius = 2f, center = center)
        drawLine(Color(0xFF202937), center, direction, strokeWidth = 2f)
        drawCircle(Color(0xFF202937), radius = 3f, center = direction)
    }
}

/** X/Y 坐标 ± 微调按钮的单次步长，单位米。与 Step1 的取整精度（0.01m）保持匹配。 */
private const val POSITION_STEP_M = 0.1f
