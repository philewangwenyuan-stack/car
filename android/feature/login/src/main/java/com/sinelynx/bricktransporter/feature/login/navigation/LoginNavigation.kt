package com.sinelynx.bricktransporter.feature.login.navigation
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import com.sinelynx.bricktransporter.feature.login.view.LoginRoute
import com.sinelynx.bricktransporter.navigation.routes.LaunchRoutes

/** 登录页面导航 */
fun NavGraphBuilder.loginScreen() {
    composable<LaunchRoutes.Login> {
        LoginRoute()
    }
}
