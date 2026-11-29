package com.sinelynx.bricktransporter.feature.map.navigation

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import com.sinelynx.bricktransporter.feature.map.ui.CloudMapListRoute
import com.sinelynx.bricktransporter.navigation.routes.MapRoutes

/** 注册云端地图列表独立页面。 */
fun NavGraphBuilder.cloudMapDownloadScreen() {
    composable<MapRoutes.CloudDownload> { entry ->
        val route = entry.toRoute<MapRoutes.CloudDownload>()
        CloudMapListRoute(deviceId = route.deviceId)
    }
}
