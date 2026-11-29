package com.sinelynx.bricktransporter.feature.map.create.step1

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapPointType

@Composable
internal fun RecordMapPointDialog(
    selectedType: CreateMapPointType,
    onTypeSelected: (CreateMapPointType) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnClickOutside = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(Color.White)
                .padding(28.dp)
        ) {
            Text("记录点位", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color(0xFF202937))
            Spacer(Modifier.height(20.dp))
            Text("点位类型", fontSize = 15.sp, color = Color(0xFF6D737D))
            Spacer(Modifier.height(10.dp))
            CreateMapPointType.entries.forEach { type ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onTypeSelected(type) }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .border(
                                width = 2.dp,
                                color = if (selectedType == type) Color(0xFF00A0E9) else Color(0xFFC7CDD5),
                                shape = CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (selectedType == type) {
                            Box(Modifier.size(10.dp).background(Color(0xFF00A0E9), CircleShape))
                        }
                    }
                    Text(type.label, modifier = Modifier.padding(start = 12.dp), fontSize = 16.sp)
                }
            }
            Spacer(Modifier.height(10.dp))
            Text("泊车点请严格指定车辆朝向", color = Color(0xFFD82B2A), fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text("将使用车辆当前朝向作为泊车朝向", color = Color(0xFF9DA3AF), fontSize = 13.sp)
            Spacer(Modifier.height(24.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                DialogActionButton("取消", Color(0xFFE9EDF2), Color(0xFF6D737D), onDismiss)
                Spacer(Modifier.size(12.dp))
                DialogActionButton("记录", Color(0xFF33C461), Color.White, onConfirm)
            }
        }
    }
}

@Composable
private fun DialogActionButton(
    text: String,
    background: Color,
    content: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(100.dp))
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = 28.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = content, fontWeight = FontWeight.Bold, fontSize = 16.sp)
    }
}
