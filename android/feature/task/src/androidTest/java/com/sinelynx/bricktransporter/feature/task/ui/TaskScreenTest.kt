package com.sinelynx.bricktransporter.feature.task.ui

import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.sinelynx.bricktransporter.core.model.entity.TaskItem
import com.sinelynx.bricktransporter.feature.task.viewmodel.TaskUiState
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** 纯 UI 测试：不创建业务 ViewModel，不访问 Room、网络或机器人。 */
class TaskScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val longId = "task_20260827_012345678901234567890123456789"
    private var state by mutableStateOf(TaskUiState(tasks = listOf(
        TaskItem(longId, listOf("SL03122336845", "SL06266523265"), "2026-08-27", "-", "执行中"),
        TaskItem("task-empty-devices", emptyList(), "2026-08-26", "2026-08-27", "已完成"),
    )))

    private fun showScreen() {
        compose.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        compose.setContent {
            MaterialTheme {
                Box(Modifier.fillMaxSize().background(Color(0xFFDDE5ED)).padding(start = 96.dp, top = 80.dp, end = 16.dp, bottom = 20.dp)) {
                    TaskScreen(state, {}, {}, {},
                        onTaskToggle = { state = state.toggleTask(it) },
                        onToggleAll = { state = state.toggleAll() },
                        onDevicesClick = { state = state.copy(expandedDeviceTaskId = it) },
                        onDevicesDismiss = { state = state.copy(expandedDeviceTaskId = null) },
                        onReissueClick = { state = state.copy(reissueTaskId = it) },
                        onReissueConfirm = {},
                        onReissueDismiss = { state = state.copy(reissueTaskId = null) },
                        onDeleteClick = { state = state.copy(isDeleteConfirmationVisible = true, deletionTaskIds = state.selectedTaskIds) },
                        onDeleteConfirm = { state = state.copy(isDeleting = true) },
                        onDeleteDismiss = { state = state.copy(isDeleteConfirmationVisible = false) })
                }
            }
        }
    }

    @Test fun selectionConfirmationAndDevicePopup() {
        showScreen()
        compose.onNodeWithText("批量删除").assertIsNotEnabled()
        compose.onNodeWithContentDescription("选择任务 $longId").performClick()
        compose.onNodeWithText("批量删除").assertIsEnabled()
        compose.onNodeWithContentDescription("全选当前筛选结果").performClick()
        compose.runOnIdle { assertEquals(2, state.selectedTaskIds.size) }
        saveScreenshot("task-list.png")
        val anchor = compose.onNodeWithText("2").fetchSemanticsNode().boundsInWindow
        compose.onNodeWithText("2").performClick()
        compose.onNodeWithText("SL03122336845").assertIsDisplayed()
        val devices = compose.onNodeWithText("SL06266523265").fetchSemanticsNode().boundsInWindow
        assertTrue(devices.bottom <= anchor.top)
        compose.runOnIdle { state = state.copy(expandedDeviceTaskId = null) }
        compose.onNodeWithText("0").assertIsNotEnabled()
        compose.onNodeWithText("批量删除").performClick()
        compose.onNodeWithText("删除 2 个任务？").assertIsDisplayed()
        compose.onNodeWithText("仅删除任务记录，不会停止设备正在执行的任务。").assertIsDisplayed()
        compose.onNodeWithText("确认删除").performClick()
        compose.onNodeWithText("取消").assertIsNotEnabled()
    }

    @Test fun longIdsStaySingleLineAndReissueRequiresConfirmation() {
        showScreen()
        var layout: androidx.compose.ui.text.TextLayoutResult? = null
        compose.onNodeWithText(longId, useUnmergedTree = true).performSemanticsAction(
            androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult,
        ) { action -> val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>(); action(results); layout = results.single() }
        assertEquals(1, layout!!.lineCount)
        assertTrue(layout!!.isLineEllipsized(0))
        compose.onNodeWithContentDescription("重新下发任务 $longId").performClick()
        compose.onNodeWithText("确认重新下发任务？").assertIsDisplayed()
        compose.onNodeWithText("确认下发").assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("确认重新下发任务？").assertDoesNotExist()
    }

    private fun saveScreenshot(name: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.getExternalFilesDir(null), name)
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
