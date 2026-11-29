package com.sinelynx.bricktransporter.feature.setting.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sinelynx.bricktransporter.core.model.entity.Account
import com.sinelynx.bricktransporter.core.model.entity.User
import com.sinelynx.bricktransporter.feature.setting.ui.component.AddOrEditAccountDialog

@Composable
fun AccountInfoContent(
    currentUser: User?,
    accounts: List<Account>,
    isAdmin: Boolean,
    isLoggingOut: Boolean,
    onLogout: () -> Unit,
    onAddAccount: (Account) -> Boolean,
    onEditAccount: (Account) -> Boolean,
    onDeleteAccount: (String) -> Unit
) {
    var showAddOrEditDialog by remember { mutableStateOf(false) }
    var editingAccount by remember { mutableStateOf<Account?>(null) }
    var deletingAccountUsername by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        // 头像居中，支持根据当前人角色动态渲染默认头像
        val avatarRes = if (currentUser?.role == "admin") {
            com.sinelynx.bricktransporter.core.ui.R.drawable.ic_avatar_admin
        } else {
            com.sinelynx.bricktransporter.core.ui.R.drawable.ic_avatar_operator
        }
        Image(
            painter = painterResource(id = avatarRes),
            contentDescription = "当前用户头像",
            modifier = Modifier
                .size(90.dp)
                .clip(CircleShape)
        )

        // 退出登录通栏按钮：白底，圆角，灰色描边
        Button(
            onClick = onLogout,
            enabled = !isLoggingOut,
            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF262626)),
            shape = RoundedCornerShape(12.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFE2E8F0)),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Text(
                text = if (isLoggingOut) "退出中…" else "退出登录",
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            )
        }

        // 下半部分：多账号管理（仅管理员可见）
        /*if (isAdmin) {
            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "管理账号",
                    color = Color(0xFF262626),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium
                )

                // 蓝色 + 新增按钮
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF0091FF))
                        .clickable {
                            editingAccount = null
                            showAddOrEditDialog = true
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "新增账号",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // 成员账号列表
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                accounts.forEach { account ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White)
                            .border(1.dp, Color(0xFFF1F5F9), RoundedCornerShape(12.dp))
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = account.nickName.ifBlank { account.username },
                            color = Color(0xFF262626),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
                        )

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // 删除图标
                            if (account.username != currentUser?.userName) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = "删除",
                                    tint = Color(0xFF94A3B8),
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clickable {
                                            deletingAccountUsername = account.username
                                        }
                                )
                            }
                            // 编辑图标
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = "编辑",
                                tint = Color(0xFF94A3B8),
                                modifier = Modifier
                                    .size(20.dp)
                                    .clickable {
                                        editingAccount = account
                                        showAddOrEditDialog = true
                                    }
                            )
                        }
                    }
                }
            }
        }*/
    }

    // 账号新增/编辑 Dialog
    if (showAddOrEditDialog) {
        AddOrEditAccountDialog(
            account = editingAccount,
            accounts = accounts,
            onDismiss = { showAddOrEditDialog = false },
            onConfirm = { username, password, role, nickName ->
                val newAcc = Account(username = username, password = password, role = role, nickName = nickName)
                val success = if (editingAccount == null) {
                    onAddAccount(newAcc)
                } else {
                    onEditAccount(newAcc)
                }
                if (success) {
                    showAddOrEditDialog = false
                }
                success
            }
        )
    }

    // 删除账号确认 Dialog
    deletingAccountUsername?.let { username ->
        AlertDialog(
            onDismissRequest = { deletingAccountUsername = null },
            title = { Text(text = "确认删除账号", fontWeight = FontWeight.Bold, fontSize = 18.sp) },
            text = { Text(text = "确定要删除账号 `${username}` 吗？该操作不可撤销且将同步移除该账号在数据库中的所有登录凭证。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteAccount(username)
                        deletingAccountUsername = null
                    }
                ) {
                    Text(text = "确认", color = Color(0xFFD82B2A), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingAccountUsername = null }) {
                    Text(text = "取消", color = Color(0xFF64748B))
                }
            },
            shape = RoundedCornerShape(16.dp),
            containerColor = Color.White
        )
    }
}

@Composable
private fun AccountDetailItem(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(text = label, color = Color(0xFF64748B), fontSize = 15.sp, fontWeight = FontWeight.Medium)
        Text(text = value, color = Color(0xFF1E293B), fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}
