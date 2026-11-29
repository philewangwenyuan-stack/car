package com.sinelynx.bricktransporter.core.model.entity

import kotlinx.serialization.Serializable

/**
 * 当前登录用户的本地身份信息。
 *
 * @property id 服务端用户 UUID，对应 GetAppUserInfo 的 `data.user.id`。
 * @property userName 登录账号，对应 GetAppUserInfo 的 `data.user.userName`。
 * @property name 用户显示名称，对应 GetAppUserInfo 的 `data.user.name`。
 * @property role App 内部权限角色，由 GetAppUserInfo 的 roles 计算得到。
 */
@Serializable
data class User(
    val id: String = "",
    val userName: String = "",
    val name: String = "",
    val role: String = "operator",
)
