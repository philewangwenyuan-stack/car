package com.sinelynx.bricktransporter.navigation.routes

import kotlinx.serialization.Serializable

/**
 * 任务模块相关的安全路由
 */
object TaskRoutes {
    /**
     * 新建任务向导页面路由
     */
    @Serializable
    data object NewTaskWizard
}
