package com.sinelynx.bricktransporter.feature.map.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.sinelynx.bricktransporter.feature.map.viewmodel.CloudMapFloorOption
import com.sinelynx.bricktransporter.feature.map.viewmodel.CloudMapListUiState
import com.sinelynx.bricktransporter.feature.map.viewmodel.MapHomeListItem
import com.sinelynx.bricktransporter.feature.map.viewmodel.MapHomeUiState
import com.sinelynx.bricktransporter.feature.map.viewmodel.CreateMapDialogStage
import com.sinelynx.bricktransporter.feature.map.data.MapBuildDevice
import com.sinelynx.bricktransporter.feature.map.viewmodel.toggleCloudMapSelection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CloudMapListScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun mapHomeCloudEntryDispatchesNavigationAction() {
        var opened = false
        composeRule.setContent {
            MaterialTheme {
                MapHomeScreen(
                    uiState = MapHomeUiState(
                        devices = listOf(MapBuildDevice("device-1", "设备 1", true)),
                        selectedDeviceId = "device-1",
                        createDialogStage = CreateMapDialogStage.SOURCE,
                    ),
                    onDeviceSelect = {},
                    onToggleFloorMenu = {},
                    onDismissFloorMenu = {},
                    onCloudDownload = { opened = true },
                    onFloorSelect = {},
                    onEnter = {},
                    onLeave = {},
                    onRequestCreateMap = {},
                    onRequestLocalCreate = {},
                    onDismissCreateDialog = {},
                    onCreateFloorSelected = {},
                    onSyncMap = {},
                    onDeleteMap = {},
                    isAdmin = true,
                )
            }
        }

        composeRule.onNodeWithTag("create_cloud").performClick()
        composeRule.runOnIdle { assertTrue(opened) }
    }

    @Test
    fun floorMenuStartsAtAllAndDispatchesSelectedFloor() {
        var selectedFloorId: String? = "not-selected"
        var expanded by mutableStateOf(false)
        val state = state().copy(isFloorMenuExpanded = expanded)

        composeRule.setContent {
            MaterialTheme {
                CloudMapListScreen(
                    uiState = state.copy(isFloorMenuExpanded = expanded),
                    onToggleFloorMenu = { expanded = !expanded },
                    onDismissFloorMenu = { expanded = false },
                    onFloorSelected = { selectedFloorId = it; expanded = false },
                    onMapSelectionChanged = {},
                    onCancel = {},
                    onDownload = {},
                )
            }
        }

        composeRule.onNodeWithTag("cloud_floor_filter").assertTextEquals("全部").performClick()
        composeRule.onNodeWithText("A栋 - 1F").performClick()
        composeRule.runOnIdle { assertEquals("floor-1", selectedFloorId) }
    }

    @Test
    fun selectingMapEnablesDownloadAndDispatchesAction() {
        var uiState by mutableStateOf(state())
        var downloadClicked = false

        composeRule.setContent {
            MaterialTheme {
                CloudMapListScreen(
                    uiState = uiState,
                    onToggleFloorMenu = {},
                    onDismissFloorMenu = {},
                    onFloorSelected = {},
                    onMapSelectionChanged = { mapId ->
                        uiState = uiState.copy(
                            selectedMapIds = toggleCloudMapSelection(uiState.selectedMapIds, mapId),
                        )
                    },
                    onCancel = {},
                    onDownload = { downloadClicked = true },
                )
            }
        }

        composeRule.onNodeWithText("下载").assertExists()
        composeRule.onNodeWithTag("下载所选地图").assertIsNotEnabled()
        composeRule.onNodeWithTag("cloud_map_map-1").performClick()
        composeRule.onNodeWithTag("下载所选地图").assertIsEnabled().performClick()
        composeRule.runOnIdle { assertTrue(downloadClicked) }
    }

    @Test
    fun downloadingShowsLoadingAndDisablesDownloadAction() {
        composeRule.setContent {
            MaterialTheme {
                CloudMapListScreen(
                    uiState = state().copy(
                        selectedMapIds = setOf("map-1"),
                        isDownloading = true,
                    ),
                    onToggleFloorMenu = {},
                    onDismissFloorMenu = {},
                    onFloorSelected = {},
                    onMapSelectionChanged = {},
                    onCancel = {},
                    onDownload = {},
                )
            }
        }

        composeRule.onNodeWithText("下载中").assertExists()
        composeRule.onNodeWithTag("下载所选地图").assertIsNotEnabled()
    }

    @Test
    fun cancelDispatchesBackAction() {
        var cancelled = false
        composeRule.setContent {
            MaterialTheme {
                CloudMapListScreen(
                    uiState = state(),
                    onToggleFloorMenu = {},
                    onDismissFloorMenu = {},
                    onFloorSelected = {},
                    onMapSelectionChanged = {},
                    onCancel = { cancelled = true },
                    onDownload = {},
                )
            }
        }

        composeRule.onNodeWithTag("取消云端下载").performClick()
        composeRule.runOnIdle { assertTrue(cancelled) }
    }

    private fun state() = CloudMapListUiState(
        maps = listOf(
            MapHomeListItem(
                mapId = "map-1",
                mapName = "A区-1楼 - 施工图",
                createTime = "2026-01-16",
                thumbnailPath = null,
                thumbnailVersion = 0,
                floorId = "floor-1",
                floorName = "A栋 - 1F",
            ),
        ),
        floorOptions = listOf(
            CloudMapFloorOption(null, "全部"),
            CloudMapFloorOption("floor-1", "A栋 - 1F"),
        ),
        isLoading = false,
    )
}
