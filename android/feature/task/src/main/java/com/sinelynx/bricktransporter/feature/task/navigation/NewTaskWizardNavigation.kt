package com.sinelynx.bricktransporter.feature.task.navigation

import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import com.sinelynx.bricktransporter.feature.task.ui.NewTaskWizardRoute
import com.sinelynx.bricktransporter.feature.task.viewmodel.NewTaskWizardViewModel
import com.sinelynx.bricktransporter.navigation.routes.TaskRoutes

fun NavGraphBuilder.newTaskWizardScreen() {
    composable<TaskRoutes.NewTaskWizard> {
        val viewModel: NewTaskWizardViewModel = hiltViewModel()
        NewTaskWizardRoute(viewModel = viewModel)
    }
}
