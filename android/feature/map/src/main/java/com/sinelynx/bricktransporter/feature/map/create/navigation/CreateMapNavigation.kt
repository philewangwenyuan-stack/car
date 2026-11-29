package com.sinelynx.bricktransporter.feature.map.create.navigation

import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import com.sinelynx.bricktransporter.feature.map.create.step1.CreateMapStep1Route
import com.sinelynx.bricktransporter.feature.map.create.step2.CreateMapStep2Route
import com.sinelynx.bricktransporter.feature.map.create.step3.CreateMapStep3Route
import com.sinelynx.bricktransporter.feature.map.create.step4.CreateMapStep4Route
import com.sinelynx.bricktransporter.navigation.routes.MapCreateRoutes

/**
 * 注册新版建图向导流程的 Jetpack Compose Navigation 导航子图。
 *
 * 包含：
 * - 步骤 1：实时遥控机器人雷达扫描建图 (Step 1)
 * - 步骤 2：地图局部噪点/障碍物擦除 (Step 2)
 * - 步骤 3：路网多边形边界绘制、控制区域（禁区/减速/单向道）及目标任务点位设置 (Step 3)
 * - 步骤 4：填写/选择地图元数据（楼栋/楼层），提交固化并保存点位 (Step 4)
 *
 * 不依赖旧版的 MapNavigation 机制，完全采用基于 Kotlin Serialization 的类型安全路由对象。
 */
fun NavGraphBuilder.createMapGraph() {
    // 步骤 1：开始扫图。projectTreeNo 作为设备本地地图的固定楼层 ID。
    composable<MapCreateRoutes.Step1> { backStackEntry ->
        val route = backStackEntry.toRoute<MapCreateRoutes.Step1>()
        CreateMapStep1Route(
            deviceId = route.deviceId,
            projectTreeNo = route.projectTreeNo,
            mapId = route.mapId,
            mapName = route.mapName,
        )
    }
    
    // 步骤 2：障碍物清除擦除编辑。
    composable<MapCreateRoutes.Step2> { backStackEntry ->
        val route = backStackEntry.toRoute<MapCreateRoutes.Step2>()
        CreateMapStep2Route(mapId = route.mapId)
    }
    
    // 步骤 3：路网、控制区及定标点位编辑。
    composable<MapCreateRoutes.Step3> { backStackEntry ->
        val route = backStackEntry.toRoute<MapCreateRoutes.Step3>()
        CreateMapStep3Route(mapId = route.mapId)
    }
    
    // 步骤 4：地图元数据选择并固化保存。
    composable<MapCreateRoutes.Step4> { backStackEntry ->
        val route = backStackEntry.toRoute<MapCreateRoutes.Step4>()
        CreateMapStep4Route(mapId = route.mapId)
    }
}
