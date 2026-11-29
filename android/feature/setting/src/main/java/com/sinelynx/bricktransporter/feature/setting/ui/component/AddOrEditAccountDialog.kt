package com.sinelynx.bricktransporter.feature.setting.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sinelynx.bricktransporter.core.model.entity.Account

@Composable
fun AddOrEditAccountDialog(
    account: Account?,
    accounts: List<Account>,
    onDismiss: () -> Unit,
    onConfirm: (String, String, String, String) -> Boolean
) {
    val isEdit = account != null
    var username by remember { mutableStateOf(account?.username ?: "") }
    var password by remember { mutableStateOf(account?.password ?: "") }
    var confirmPassword by remember { mutableStateOf(account?.password ?: "") }
    val role by remember { mutableStateOf(account?.role ?: "operator") }
    val nickName by remember { mutableStateOf(account?.nickName ?: "") }

    var isPasswordVisible by remember { mutableStateOf(false) }
    var isConfirmPasswordVisible by remember { mutableStateOf(false) }

    var errorMessage by remember { mutableStateOf<String?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(640f / 960f)
                .fillMaxHeight(440f / 600f)
                .clip(RoundedCornerShape(32.dp))
                .background(Color.White)
                .padding(horizontal = 48.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 顶部标题和关闭按钮
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (isEdit) "编辑账号" else "添加账号",
                    color = Color(0xFF262626),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )

                // 右上角关闭按钮
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFD9D9D9))
                        .clickable { onDismiss() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "关闭",
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            // 用户名输入框
            OutlinedTextField(
                value = username,
                onValueChange = {
                    if (!isEdit) {
                        username = it
                        errorMessage = null
                    }
                },
                placeholder = { Text("请输入用户名/工号/手机号", color = Color(0xFF9DA3AF), fontSize = 15.sp) },
                readOnly = isEdit,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Person,
                        contentDescription = null,
                        tint = Color(0xFF9DA3AF),
                        modifier = Modifier.size(20.dp)
                    )
                },
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Color(0xFFE2E8F0),
                    unfocusedBorderColor = Color(0xFFE2E8F0),
                    focusedContainerColor = if (isEdit) Color(0xFFF1F5F9) else Color.White,
                    unfocusedContainerColor = if (isEdit) Color(0xFFF1F5F9) else Color.White,
                    focusedTextColor = Color(0xFF262626),
                    unfocusedTextColor = Color(0xFF262626)
                ),
                modifier = Modifier.fillMaxWidth()
            )

            // 密码及确认密码（连排大卡片，带有中间分割线）
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, Color(0xFFE2E8F0), RoundedCornerShape(12.dp))
                    .background(Color.White)
            ) {
                // 输入密码
                OutlinedTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        errorMessage = null
                    },
                    placeholder = { Text("请输入密码", color = Color(0xFF9DA3AF), fontSize = 15.sp) },
                    visualTransformation = if (isPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = null,
                            tint = Color(0xFF9DA3AF),
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    trailingIcon = {
                        IconButton(onClick = { isPasswordVisible = !isPasswordVisible }) {
                            Icon(
                                imageVector = if (isPasswordVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                contentDescription = "切换密码可见性",
                                tint = Color(0xFF9DA3AF),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color.Transparent,
                        unfocusedBorderColor = Color.Transparent,
                        focusedContainerColor = Color.White,
                        unfocusedContainerColor = Color.White,
                        focusedTextColor = Color(0xFF262626),
                        unfocusedTextColor = Color(0xFF262626)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                // 中间分割线
                HorizontalDivider(
                    color = Color(0xFFF1F5F9),
                    thickness = 1.dp,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )

                // 再次输入密码
                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = {
                        confirmPassword = it
                        errorMessage = null
                    },
                    placeholder = { Text("请再次输入密码", color = Color(0xFF9DA3AF), fontSize = 15.sp) },
                    visualTransformation = if (isConfirmPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = null,
                            tint = Color(0xFF9DA3AF),
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    trailingIcon = {
                        IconButton(onClick = { isConfirmPasswordVisible = !isConfirmPasswordVisible }) {
                            Icon(
                                imageVector = if (isConfirmPasswordVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                contentDescription = "切换密码可见性",
                                tint = Color(0xFF9DA3AF),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color.Transparent,
                        unfocusedBorderColor = Color.Transparent,
                        focusedContainerColor = Color.White,
                        unfocusedContainerColor = Color.White,
                        focusedTextColor = Color(0xFF262626),
                        unfocusedTextColor = Color(0xFF262626)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // 错误提示红字
            errorMessage?.let { error ->
                Text(
                    text = error,
                    color = Color(0xFFD82B2A),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.align(Alignment.Start)
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            // 底部两个胶囊按钮
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onDismiss,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE2E8F0), contentColor = Color(0xFF64748B)),
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier
                        .width(140.dp)
                        .height(40.dp)
                ) {
                    Text(text = "取消", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }

                Button(
                    onClick = {
                        val nameClean = username.trim()
                        val passClean = password.trim()
                        val confClean = confirmPassword.trim()
                        val nickClean = nickName.trim().ifBlank { nameClean }

                        if (nameClean.isEmpty()) {
                            errorMessage = "用户名不能为空"
                            return@Button
                        }
                        if (!isEdit && accounts.any { it.username == nameClean }) {
                            errorMessage = "用户名已存在，请换用其他工号/账号"
                            return@Button
                        }
                        if (passClean.isEmpty()) {
                            errorMessage = "密码不能为空"
                            return@Button
                        }
                        if (passClean != confClean) {
                            errorMessage = "两次输入的密码不一致，请防呆校验"
                            return@Button
                        }

                        val success = onConfirm(nameClean, passClean, role, nickClean)
                        if (!success) {
                            errorMessage = "操作失败，可能用户名已重复"
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0091FF), contentColor = Color.White),
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier
                        .width(140.dp)
                        .height(40.dp)
                ) {
                    Text(text = "确定", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
