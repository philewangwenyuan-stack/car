package com.sinelynx.bricktransporter.navigation.routes

import kotlinx.serialization.Serializable

/**
 * 地图模块主入口路由
 */
object MapRoutes {
    @Serializable
    data object Home

    /** 云端地图多选下载页，绑定下载目标设备。 */
    @Serializable
    data class CloudDownload(val deviceId: String)
}
