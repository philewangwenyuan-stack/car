package com.sinelynx.bricktransporter.feature.map.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.sinelynx.bricktransporter.core.model.entity.ProjectTreeNode
import com.sinelynx.bricktransporter.core.data.filedata.ProjectFileSyncMode
import com.sinelynx.bricktransporter.feature.map.viewmodel.CloudMapManageUiState
import com.sinelynx.bricktransporter.feature.map.viewmodel.MapHomeListItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CloudMapManageScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun operatorCanEditButCannotDeleteOrCreate() {
        var editedMapId: String? = null
        composeRule.setContent {
            MaterialTheme {
                CloudMapManageScreen(
                    uiState = state(),
                    onFloorSelect = {},
                    onEnter = {},
                    onEditMap = { mapId, _, _ -> editedMapId = mapId },
                    onDeleteMap = {},
                    onShowSyncDialog = {},
                    onDismissSyncDialog = {},
                    onSyncModeSelect = {},
                    onConfirmSync = {},
                    isAdmin = false,
                )
            }
        }

        composeRule.onNodeWithTag("cloud_manage_floor_tree")
        composeRule.onNodeWithContentDescription("编辑云端地图").performClick()
        composeRule.runOnIdle { assertEquals("map-1", editedMapId) }
        assertTrue(composeRule.onAllNodesWithContentDescription("删除云端地图").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("新建地图").fetchSemanticsNodes().isEmpty())
        assertEquals(1, composeRule.onAllNodesWithText("同步到本机").fetchSemanticsNodes().size)
    }

    @Test
    fun administratorCanConfirmCloudDeletion() {
        var deletedMapId: String? = null
        composeRule.setContent {
            MaterialTheme {
                CloudMapManageScreen(
                    uiState = state(),
                    onFloorSelect = {},
                    onEnter = {},
                    onEditMap = { _, _, _ -> },
                    onDeleteMap = { deletedMapId = it },
                    onShowSyncDialog = {},
                    onDismissSyncDialog = {},
                    onSyncModeSelect = {},
                    onConfirmSync = {},
                    isAdmin = true,
                )
            }
        }

        composeRule.onNodeWithContentDescription("删除云端地图").performClick()
        composeRule.onAllNodesWithText("确认删除")[0].performClick()
        composeRule.runOnIdle { assertEquals("map-1", deletedMapId) }
    }

    @Test
    fun syncDialogAllowsSelectingFullSync() {
        var selectedMode: ProjectFileSyncMode? = null
        var syncRequested = false
        composeRule.setContent {
            MaterialTheme {
                CloudMapManageScreen(
                    uiState = state().copy(isSyncDialogVisible = true),
                    onFloorSelect = {},
                    onEnter = {},
                    onEditMap = { _, _, _ -> },
                    onDeleteMap = {},
                    onShowSyncDialog = {},
                    onDismissSyncDialog = {},
                    onSyncModeSelect = { selectedMode = it },
                    onConfirmSync = { syncRequested = true },
                    isAdmin = true,
                )
            }
        }

        composeRule.onNodeWithText("增量同步").assertExists()
        composeRule.onNodeWithText("全量同步").performClick()
        composeRule.onNodeWithText("开始同步").performClick()
        composeRule.runOnIdle {
            assertEquals(ProjectFileSyncMode.FULL, selectedMode)
            assertTrue(syncRequested)
        }
    }

    @Test
    fun syncingKeepsMapVisibleAndDisablesSyncEntry() {
        composeRule.setContent {
            MaterialTheme {
                CloudMapManageScreen(
                    uiState = state().copy(isSyncing = true),
                    onFloorSelect = {},
                    onEnter = {},
                    onEditMap = { _, _, _ -> },
                    onDeleteMap = {},
                    onShowSyncDialog = {},
                    onDismissSyncDialog = {},
                    onSyncModeSelect = {},
                    onConfirmSync = {},
                    isAdmin = true,
                )
            }
        }

        composeRule.onNodeWithTag("cloud_sync_button").assertIsNotEnabled()
        composeRule.onNodeWithText("同步中…").assertExists()
        composeRule.onNodeWithText("1楼地图").assertExists()
    }

    private fun state() = CloudMapManageUiState(
        maps = listOf(
            MapHomeListItem(
                mapId = "map-1",
                mapName = "1楼地图",
                createTime = "123",
                thumbnailPath = null,
                thumbnailVersion = 123L,
                floorId = "floor-1",
                floorName = "A栋 / 1楼",
            ),
        ),
        isLoading = false,
        projectTree = listOf(
            ProjectTreeNode(
                no = "building-a",
                name = "A栋",
                parentNo = "0",
                children = listOf(ProjectTreeNode("floor-1", "1楼", "building-a")),
            ),
        ),
    )
}
