package com.sinelynx.bricktransporter.feature.main.navigation

import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import com.sinelynx.bricktransporter.feature.main.ui.HomeScreen
import com.sinelynx.bricktransporter.feature.main.viewmodel.HomeViewModel
import com.sinelynx.bricktransporter.navigation.routes.MapCreateRoutes
import com.sinelynx.bricktransporter.navigation.routes.MapRoutes

/**
 * 应用主壳（顶栏、左侧模块切换）与地图首页入口。
 */
fun NavGraphBuilder.mainHomeGraph(navController: NavHostController) {
    composable<MapRoutes.Home> {
        val homeViewModel: HomeViewModel = hiltViewModel()
        HomeScreen(
            viewModel = homeViewModel,
            onCloudDownload = { deviceId ->
                navController.navigate(MapRoutes.CloudDownload(deviceId))
            },
            onAddMap = { projectTreeNo, deviceId ->
                if (!projectTreeNo.isNullOrBlank()) {
                    navController.navigate(
                        MapCreateRoutes.Step1(
                            deviceId = deviceId,
                            projectTreeNo = projectTreeNo,
                            mapId = "map_${System.currentTimeMillis()}",
                        )
                    )
                }
            },
            onEditMap = { mapId, _, _ ->
                navController.navigate(
                    MapCreateRoutes.Step2(
                        mapId = mapId,
                    ),
                )
            },
        )
    }
}
