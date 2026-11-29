package com.sinelynx.bricktransporter.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import com.sinelynx.bricktransporter.feature.login.navigation.loginScreen
import com.sinelynx.bricktransporter.feature.main.navigation.mainHomeGraph
import com.sinelynx.bricktransporter.feature.map.create.navigation.createMapGraph
import com.sinelynx.bricktransporter.feature.map.navigation.cloudMapDownloadScreen
import com.sinelynx.bricktransporter.feature.task.navigation.newTaskWizardScreen
import com.sinelynx.bricktransporter.navigation.routes.LaunchRoutes
import com.sinelynx.bricktransporter.navigation.routes.MapRoutes
import kotlinx.coroutines.flow.collectLatest

/**
 *
 * @param navigator
 * @param modifier
 * @author Dreamj
 */
@Composable
fun AppNavHost(
    navigator: AppNavigator,
    isLoggedIn: Boolean,
    modifier: Modifier = Modifier
) {
    val navController = rememberNavController()

    LaunchedEffect(navController) {
        navigator.navigationEvents.collectLatest { event ->
            navController.handleNavigationEvent(event)
        }
    }

    val startRoute = remember {
        if (isLoggedIn) MapRoutes.Home else LaunchRoutes.Login
    }

    NavHost(
        navController = navController,
        startDestination = startRoute,
        modifier = modifier
    ) {
        loginScreen()
        mainHomeGraph(navController = navController)
        cloudMapDownloadScreen()
        createMapGraph()
        newTaskWizardScreen()
    }
}
