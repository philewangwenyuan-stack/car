package com.sinelynx.bricktransporter.feature.common.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun EmergencyStopTopBar(
    onEmergencyStopClick: () -> Unit,
    startContent: @Composable () -> Unit,
    endContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    emergencyStopText: String = "紧急制动",
) {
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.weight(1f).padding(end = 8.dp).clipToBounds(),
            contentAlignment = Alignment.CenterStart,
        ) { startContent() }
        EmergencyStopButton(onClick = onEmergencyStopClick, text = emergencyStopText)
        Box(
            modifier = Modifier.weight(1f).padding(start = 8.dp).clipToBounds(),
            contentAlignment = Alignment.CenterEnd,
        ) { endContent() }
    }
}

@Composable
fun EmergencyStopButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    text: String = "紧急制动"
) {
    Row(
        modifier = modifier
            .width(108.dp)
            .height(36.dp)
            .clip(RoundedCornerShape(1000.dp))
            .background(Color(0x1AD82B2A))
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        OctagonIcon(
            modifier = Modifier.size(14.dp),
            color = Color(0xFFD82B2A)
        )
        Spacer(modifier = Modifier.size(4.dp))
        Text(
            text = text,
            color = Color(0xFFD82B2A),
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold
        )
    }
}
