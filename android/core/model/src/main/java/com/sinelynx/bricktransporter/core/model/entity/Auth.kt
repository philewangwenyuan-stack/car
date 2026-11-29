package com.sinelynx.bricktransporter.core.model.entity

import kotlinx.serialization.Serializable

/**
 * 认证令牌模型
 * 与后端登录返回的token数据对应
 *
 * @param token token
 * @param refreshToken 刷新token
 * @param expire token过期时间(秒)
 * @param refreshExpire 刷新令牌过期时间
 * @param createdAt 令牌创建时间(不来自服务端)
 * @author Dreamj
 */
@Serializable
data class Auth(

    /**
     * token
     */
    val token: String = "",

    /**
     * 刷新 token
     */
    val refreshToken: String = "",

    /**
     * token 过期时间(秒)
     */
    val expire: Long = 0,

    /**
     * 刷新令牌过期时间
     */
    val refreshExpire: Long = 0,

    /**
     * 令牌创建时间(不来自服务端)
     */
    val createdAt: Long = System.currentTimeMillis()
) {
    /**
     * 检查访问令牌是否过期
     *
     * @return 是否过期
     * @author Dreamj
     */
    fun isExpired(): Boolean {
        if (expire <= 0) return false
        val currentTime = System.currentTimeMillis()
        val expirationTime = createdAt + (expire * 1000)
        return currentTime >= expirationTime
    }

    /**
     * 检查刷新令牌是否过期
     *
     * @return 是否过期
     * @author Dreamj
     */
    fun isRefreshTokenExpired(): Boolean {
        val currentTime = System.currentTimeMillis()
        val expirationTime = createdAt + (refreshExpire * 1000)
        return currentTime >= expirationTime
    }

    /**
     * 检查令牌是否需要刷新（过期前15分钟）
     *
     * @return 是否需要刷新
     * @author Dreamj
     */
    fun shouldRefresh(): Boolean {
        val currentTime = System.currentTimeMillis()
        val refreshTime = createdAt + (expire * 1000) - (15 * 60 * 1000) // 提前15分钟刷新
        return currentTime >= refreshTime && !isRefreshTokenExpired()
    }
}
