package com.sinelynx.bricktransporter.core.model.entity

import kotlinx.serialization.Serializable

/**
 * 本地多账号模型
 *
 * @param username 唯一登录ID
 * @param password 登录密码
 * @param role 角色：admin(管理员) / operator(普通操作员)
 * @param nickName 用户昵称
 */
@Serializable
data class Account(
    val username: String,
    val password: String,
    val role: String,
    val nickName: String = username
)
