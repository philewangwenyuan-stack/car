package com.sinelynx.bricktransporter.core.data.filedata

import com.sinelynx.bricktransporter.core.model.response.project.ProjectRemoteFile
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectBundleWorkspaceRepositoryTest {
    @Test
    fun selectRemoteProjectIndex_usesFileReferencedByTree() {
        val selected = selectRemoteProjectIndex(
            treeFileId = "current-index",
            folderFiles = listOf(
                ProjectRemoteFile(
                    id = "old-index",
                    fileFullName = "project_index.json",
                    downloadUrl = "https://example.invalid/old",
                ),
                ProjectRemoteFile(
                    id = "current-index",
                    fileFullName = "project_index.json",
                    downloadUrl = "https://example.invalid/current",
                ),
            ),
        )

        assertEquals("current-index", selected.id)
    }

    @Test
    fun selectRemoteProjectIndex_rejectsFolderResultThatDoesNotMatchTree() {
        assertThrows(IllegalStateException::class.java) {
            selectRemoteProjectIndex(
                treeFileId = "current-index",
                folderFiles = listOf(
                    ProjectRemoteFile(id = "old-index", fileFullName = "project_index.json"),
                ),
            )
        }
    }

    @Test
    fun planCreateMapWorkspace_remoteIndexExists_keepsIndexedRefreshFlow() {
        val plan = planCreateMapWorkspace(
            remoteRelativePaths = listOf("project_index.json"),
            mapId = "map_current",
        )

        assertSame(CreateMapWorkspacePlan.RefreshIndexedBundle, plan)
    }

    @Test
    fun planCreateMapWorkspace_remoteIndexMissing_downloadsOnlyCurrentMap() {
        val plan = planCreateMapWorkspace(
            remoteRelativePaths = listOf(
                "map_states/map_old/raw_grid/map.yaml",
                "map_states/map_old/raw_grid/map.pgm",
                "map_states/map_current/raw_grid/map.yaml",
                "map_states/map_current/raw_grid/map.pgm",
                "map_states/map_current/preview_raw.jpg",
                "Android/task_index.json",
            ),
            mapId = "map_current",
        )

        assertTrue(plan is CreateMapWorkspacePlan.InitializeEmptyProject)
        assertEquals(
            listOf(
                "map_states/map_current/raw_grid/map.yaml",
                "map_states/map_current/raw_grid/map.pgm",
                "map_states/map_current/preview_raw.jpg",
            ),
            (plan as CreateMapWorkspacePlan.InitializeEmptyProject).relativePaths,
        )
    }

    @Test
    fun planCreateMapWorkspace_remoteIndexMissingAndCurrentMapComplete_succeedsWithoutLocalBaseline() {
        val plan = planCreateMapWorkspace(
            remoteRelativePaths = listOf(
                "map_states/map_current/raw_grid/map.yaml",
                "map_states/map_current/raw_grid/map.pgm",
            ),
            mapId = "map_current",
        )

        assertTrue(plan is CreateMapWorkspacePlan.InitializeEmptyProject)
    }

    @Test
    fun planCreateMapWorkspace_currentMapUploadIncomplete_reportsMissingFiles() {
        val exception = assertThrows(IllegalStateException::class.java) {
            planCreateMapWorkspace(
                remoteRelativePaths = listOf("map_states/map_current/raw_grid/map.yaml"),
                mapId = "map_current",
            )
        }

        assertTrue(exception.message.orEmpty().contains("本次地图上传不完整"))
        assertTrue(exception.message.orEmpty().contains("map.pgm"))
    }

    @Test
    fun clearCreateMapWorkspaceContents_removesCopiedLocalIndexMapsAndTasks() {
        val workspace = Files.createTempDirectory("create-map-workspace-test").toFile()
        try {
            workspace.resolve("project_index.json").writeText("stale")
            workspace.resolve("map_states/map_old/raw_grid").mkdirs()
            workspace.resolve("map_states/map_old/raw_grid/map.yaml").writeText("stale")
            workspace.resolve("Android").mkdirs()
            workspace.resolve("Android/task_index.json").writeText("stale")

            workspace.clearCreateMapWorkspaceContents()

            assertTrue(workspace.isDirectory)
            assertFalse(workspace.listFiles().orEmpty().any())
        } finally {
            workspace.deleteRecursively()
        }
    }
}
