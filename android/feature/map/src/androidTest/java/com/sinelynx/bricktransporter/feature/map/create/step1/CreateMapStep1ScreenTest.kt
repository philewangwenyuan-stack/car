package com.sinelynx.bricktransporter.feature.map.create.step1

import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.espresso.Espresso.pressBack
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapGeo
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRadarCommand
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRaster
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapStep1UiState
import java.io.ByteArrayOutputStream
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
                BuildMapScreen(
                    uiState = CreateMapStep1UiState(isConnected = true),
                    onRadarCommandClick = dispatchedCommands::add,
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
    fun systemBackUsesCancelFlowAndEmergencyStopIsCentered() {
        var cancelRequests = 0
        composeRule.setContent {
            MaterialTheme {
                BuildMapScreen(
                    uiState = CreateMapStep1UiState(mappingActive = true, mappingSessionId = "scan"),
                    onCancelClick = { cancelRequests++ },
                )
            }
        }

        val rootCenter = composeRule.onRoot().fetchSemanticsNode().boundsInRoot.center.x
        val emergencyCenter = composeRule.onNode(hasClickAction() and hasText("紧急制动"))
            .fetchSemanticsNode().boundsInRoot.center.x
        assertEquals(rootCenter, emergencyCenter, 1f)

        pressBack()
        composeRule.onNodeWithText("取消建图", substring = true).performClick()
        composeRule.runOnIdle { assertEquals(2, cancelRequests) }
    }

    @Test
    fun joystickVisibilityFollowsControlPermission() {
        composeRule.setContent {
            MaterialTheme {
                BuildMapScreen(
                    uiState = CreateMapStep1UiState(isJoystickControlAllowed = false),
                )
            }
        }

        assertTrue(
            composeRule.onAllNodesWithContentDescription("方向摇杆")
                .fetchSemanticsNodes()
                .isEmpty(),
        )
    }

    @Test
    fun automaticModeOffersManualRemoteControl() {
        var requests = 0
        composeRule.setContent {
            MaterialTheme {
                BuildMapScreen(
                    uiState = CreateMapStep1UiState(
                        isConnected = true,
                        isJoystickControlAllowed = false,
                        isAutomaticControl = true,
                        hasControlStatus = true,
                    ),
                    onRequestManualControl = { requests++ },
                )
            }
        }
        composeRule.onNodeWithText("切换手动遥控").performClick()
        composeRule.runOnIdle { assertEquals(1, requests) }
    }

    @Test
    fun cancellingDoesNotShowSaveProgress() {
        composeRule.setContent {
            MaterialTheme {
                BuildMapScreen(
                    uiState = CreateMapStep1UiState(isConnected = true, isCancelling = true),
                )
            }
        }
        composeRule.onNodeWithText("正在退出建图…").assertExists()
        composeRule.onNodeWithText("保存中...", substring = true).assertDoesNotExist()
    }

    @Test
    fun livePreviewKeepsLastImageUntilSessionChanges() {
        val bytes = ByteArrayOutputStream().use { output ->
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            bitmap.recycle()
            output.toByteArray()
        }
        val firstFrame = CreateMapRaster(bytes, 8, 8, CreateMapGeo(8, 8, 0.05f, 0.0, 0.0, 0f))
        val state = mutableStateOf(CreateMapStep1UiState(isConnected = true, mappingActive = true,
            mappingSessionId = "scan"))
        composeRule.setContent { MaterialTheme { BuildMapScreen(uiState = state.value) } }

        composeRule.onNodeWithText("地图加载中...").assertExists()
        composeRule.runOnIdle { state.value = state.value.copy(raster = firstFrame) }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithContentDescription("实时扫描地图").fetchSemanticsNodes().isNotEmpty()
        }

        val brokenFrame = firstFrame.copy(bytes = byteArrayOf(1, 2, 3))
        composeRule.runOnIdle { state.value = state.value.copy(raster = brokenFrame) }
        composeRule.onNodeWithContentDescription("实时扫描地图").assertExists()
        composeRule.onNodeWithText("地图加载中...").assertDoesNotExist()

        composeRule.runOnIdle { state.value = state.value.copy(mappingSessionId = "next-scan") }
        composeRule.onNodeWithText("地图加载中...").assertExists()
        composeRule.onNodeWithContentDescription("实时扫描地图").assertDoesNotExist()
    }

    @Composable
    private fun BuildMapScreen(
        uiState: CreateMapStep1UiState,
        onCancelClick: () -> Unit = {},
        onRadarCommandClick: (CreateMapRadarCommand) -> Unit = {},
        onRequestManualControl: () -> Unit = {},
    ) {
        CreateMapStep1Screen(
            uiState = uiState,
            onCancelClick = onCancelClick,
            onConfirmCancel = {},
            onDismissDialog = {},
            onJoystickChanged = {},
            onRadarCommandClick = onRadarCommandClick,
            onBeginRelocalizationPointSelection = {},
            onRelocalizationPositionChanged = {},
            onRelocalizationHeadingChanged = {},
            onCancelRelocalization = {},
            onSaveRelocalization = {},
            onEmergencyStopClick = {},
            onConfirmEmergencyStop = {},
            onNextClick = {},
            onRequestManualControl = onRequestManualControl,
        )
    }
}
