package com.sinelynx.bricktransporter.feature.map.create.step1

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRadarCommand
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapStep1UiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CreateMapStep1ScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun mappingStartsOnlyWhenUserClicksButton() {
        val dispatchedCommands = mutableListOf<CreateMapRadarCommand>()

        composeRule.setContent {
            MaterialTheme {
                CreateMapStep1Screen(
                    uiState = CreateMapStep1UiState(),
                    onCancelClick = {},
                    onConfirmCancel = {},
                    onDismissDialog = {},
                    onJoystickChanged = {},
                    onRadarCommandClick = dispatchedCommands::add,
                    onEmergencyStopClick = {},
                    onConfirmEmergencyStop = {},
                    onNextClick = {},
                )
            }
        }

        composeRule.runOnIdle { assertTrue(dispatchedCommands.isEmpty()) }
        composeRule.onNodeWithText("开启建图").performClick()
        composeRule.runOnIdle {
            assertEquals(listOf(CreateMapRadarCommand.ENTER_MAPPING), dispatchedCommands)
        }
    }

    @Test
    fun joystickVisibilityFollowsControlPermission() {
        composeRule.setContent {
            MaterialTheme {
                CreateMapStep1Screen(
                    uiState = CreateMapStep1UiState(isJoystickControlAllowed = false),
                    onCancelClick = {},
                    onConfirmCancel = {},
                    onDismissDialog = {},
                    onJoystickChanged = {},
                    onRadarCommandClick = {},
                    onEmergencyStopClick = {},
                    onConfirmEmergencyStop = {},
                    onNextClick = {},
                )
            }
        }

        assertTrue(
            composeRule.onAllNodesWithContentDescription("方向摇杆")
                .fetchSemanticsNodes()
                .isEmpty(),
        )
    }
}
