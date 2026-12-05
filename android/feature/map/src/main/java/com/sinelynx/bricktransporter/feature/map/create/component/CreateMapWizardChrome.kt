package com.sinelynx.bricktransporter.feature.map.create.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sinelynx.bricktransporter.feature.common.component.DeviceStatusBar
import com.sinelynx.bricktransporter.feature.common.component.EmergencyStopTopBar

private val editorSteps = listOf("编辑地图", "区域设置", "保存地图")

@Composable
fun CreateMapWizardTopBar(
    currentStep: Int,
    onEmergencyStopClick: () -> Unit,
    modifier: Modifier = Modifier,
    steps: List<String> = editorSteps,
    showStepNumbers: Boolean = true,
) {
    EmergencyStopTopBar(
        onEmergencyStopClick = onEmergencyStopClick,
        modifier = modifier,
        endContent = { DeviceStatusBar() },
        startContent = {
            Row(
                modifier = Modifier
                    .height(42.dp)
                    .shadow(2.dp, RoundedCornerShape(1000.dp))
                    .clip(RoundedCornerShape(1000.dp))
                    .background(Color(0xFFE5EAF1))
                    .border(1.dp, Color.White.copy(alpha = 0.5f), RoundedCornerShape(1000.dp))
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (showStepNumbers) {
                    Box(
                        modifier = Modifier.size(24.dp).background(Color(0xFF00A0E9), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = currentStep.coerceIn(1, steps.size).toString(),
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    steps.forEachIndexed { index, label ->
                        if (index > 0) WizardStepText(">", active = index < currentStep)
                        WizardStepText(text = "${index + 1}.$label", active = index < currentStep)
                    }
                } else {
                    WizardStepText(text = steps.singleOrNull().orEmpty(), active = true)
                }
            }
        },
    )
}

@Composable
private fun WizardStepText(text: String, active: Boolean) {
    Text(
        text = text,
        color = if (active) Color(0xFF00A0E9) else Color(0xFF9DA3AF),
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium
    )
}

@Composable
fun CreateMapWizardBottomBar(
    onCancelClick: () -> Unit,
    onPreviousClick: (() -> Unit)? = null,
    onNextClick: () -> Unit,
    nextText: String = "下一步",
    nextEnabled: Boolean = true,
    isLoading: Boolean = false,
    modifier: Modifier = Modifier,
    centerContent: (@Composable RowScope.() -> Unit)? = null,
    cancelText: String = "取消",
    cancelEnabled: Boolean = true,
    cancelLoading: Boolean = false,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        CreateMapWizardActionButton(
            text = cancelText,
            leading = "✕",
            background = Color(0xFFD82B2A),
            contentColor = Color.White,
            enabled = cancelEnabled && !isLoading && !cancelLoading,
            isLoading = cancelLoading,
            onClick = onCancelClick
        )
        centerContent?.invoke(this)
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            onPreviousClick?.let { previous ->
                CreateMapWizardActionButton(
                    text = "上一步",
                    leading = "◀",
                    background = Color(0xFFF6F8FB),
                    contentColor = Color(0xFF202937),
                    enabled = !isLoading,
                    onClick = previous
                )
            }
            CreateMapWizardActionButton(
                text = nextText,
                leading = "▶",
                background = Color(0xFF00A0E9),
                contentColor = Color.White,
                enabled = nextEnabled && !isLoading,
                isLoading = isLoading,
                onClick = onNextClick
            )
        }
    }
}

@Composable
fun CreateMapWizardActionButton(
    text: String,
    leading: String,
    background: Color,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isLoading: Boolean = false,
) {
    val buttonBackground = when {
        isLoading -> background
        enabled -> background
        else -> Color(0xFFC5C9D0)
    }
    val buttonContentColor = when {
        isLoading -> contentColor
        enabled -> contentColor
        else -> Color.White.copy(alpha = 0.7f)
    }
    Box(
        modifier = modifier
            .size(width = 200.dp, height = 56.dp)
            .clip(RoundedCornerShape(1000.dp))
            .background(buttonBackground)
            .clickable(enabled = enabled && !isLoading, onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        if (isLoading) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    color = buttonContentColor,
                    strokeWidth = 2.5.dp
                )
                Text(
                    text = text,
                    color = buttonContentColor,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        } else {
            Text(
                text = "$leading  $text",
                color = buttonContentColor,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                style = TextStyle(
                    shadow = Shadow(
                        color = Color(0x1A000000),
                        blurRadius = 4f
                    )
                )
            )
        }
    }
}
