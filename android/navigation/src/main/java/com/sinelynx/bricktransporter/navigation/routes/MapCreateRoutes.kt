package com.sinelynx.bricktransporter.navigation.routes

import kotlinx.serialization.Serializable

/** 新版建图向导路由，与待淘汰的旧 MapRoutes.Step1~Step4 完全隔离。 */
object MapCreateRoutes {
    @Serializable
    data class Step1(
        val deviceId: String,
        val projectTreeNo: String? = null,
        val mapId: String? = null,
        val mapName: String? = null,
    )

    @Serializable
    data class Step2(
        val mapId: String,
    )

    @Serializable
    data class Step3(
        val mapId: String,
    )

    @Serializable
    data class Step4(
        val mapId: String,
    )
}
