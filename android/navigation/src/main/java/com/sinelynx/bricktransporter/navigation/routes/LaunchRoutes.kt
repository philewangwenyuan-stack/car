package com.sinelynx.bricktransporter.navigation.routes

import kotlinx.serialization.Serializable

/**
 * 启动与登录流程路由
 */
object LaunchRoutes {
    @Serializable
    data object Login

    @Serializable
    data object Register

    @Serializable
    data object Forget
}
