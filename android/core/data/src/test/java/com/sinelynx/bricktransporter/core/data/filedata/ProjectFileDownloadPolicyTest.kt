package com.sinelynx.bricktransporter.core.data.filedata

import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileTreeNode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class ProjectFileDownloadPolicyTest {
    @Test
    fun taskIndexPathUsesOnlyOneActiveRootFolder() {
        val legacy = ProjectFileTreeNode(id = "legacy", name = "Android")
        val alternate = ProjectFileTreeNode(key = "alternate", name = "Android-root")
        val root = ProjectFileTreeNode(id = "root", children = listOf(legacy, alternate))

        assertEquals("alternate", root.children.orEmpty().androidTaskDirectory("root")?.folderId)
        assertEquals("Android/task_index.json", root.localTaskIndexPath("Android-root/task_index.json"))
        assertEquals(null, root.localTaskIndexPath("Android/task_index.json"))
        assertEquals("map_states/other/Android/task_index.json",
            root.localTaskIndexPath("map_states/other/Android/task_index.json"))
        assertEquals("Android/task_index.json",
            root.copy(children = listOf(legacy)).localTaskIndexPath("Android/task_index.json"))
    }

    @Test
    fun projectRootIndexIsNormalizedAndTakesPrecedenceOverLegacyFolder() {
        val root = ProjectFileTreeNode(id = "root", children = listOf(
            ProjectFileTreeNode(id = "legacy", name = "Android"),
            ProjectFileTreeNode(id = "index", name = "task_index.json", type = 5),
        ))

        assertEquals("root", root.children.orEmpty().taskIndexFolderId("root"))
        assertEquals("Android/task_index.json", root.localTaskIndexPath("task_index.json"))
        assertEquals(null, root.localTaskIndexPath("Android/task_index.json"))
    }

    @Test
    fun restoreGridFromPlatform_preservesMapFolderAndResolvesImage() {
        val remote = "map_states/map_01/raw_grid/map_01_map.yaml"
        val local = "map_states/map_01/raw_grid/map.yaml"
        assertEquals(local, localMapAssetPath(remote))
        assertEquals(local, localMapAssetPath(local))
        val other = "map_states/map_02/raw_grid/map_01_map.yaml"
        assertEquals(other, localMapAssetPath(other))
        val root = Files.createTempDirectory("restored-grid").toFile()
        try {
            val yaml = root.resolve("map.yaml")
            yaml.writeText("image: map_01_map.pgm\nresolution: 0.05\n")
            restoreMapImageReference(local, yaml)
            assertEquals("image: map.pgm\nresolution: 0.05\n", yaml.readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun projectDownload_excludesEmbeddedMapFilesIgnoringCase() {
        assertFalse(shouldDownloadProjectFile("map_states/map_1/map_1.pcd"))
        assertFalse(shouldDownloadProjectFile("map_states/map_1/MAP_1.PCD"))
        assertFalse(shouldDownloadProjectFile("map_states/map_1/map_1.stcm"))
        assertFalse(shouldDownloadProjectFile("map_states/map_1/MAP_1.STCM"))
        assertTrue(shouldDownloadProjectFile("map_states/map_1/raw_grid/map.pgm"))
        assertTrue(shouldDownloadProjectFile("project_index.json"))
    }

    @Test
    fun removeEmbeddedMapFiles_removesPcdAndLegacyStcmOnly() {
        val root = Files.createTempDirectory("embedded_map_cleanup").toFile()
        try {
            val mapDirectory = root.resolve("map_states/map_1").apply { mkdirs() }
            val pcd = mapDirectory.resolve("map_1.PCD").apply { writeText("pcd") }
            val stcm = mapDirectory.resolve("map_1.stcm").apply { writeText("stcm") }
            val pgm = mapDirectory.resolve("map.pgm").apply { writeText("pgm") }

            root.removeEmbeddedMapFiles()

            assertFalse(pcd.exists())
            assertFalse(stcm.exists())
            assertTrue(pgm.isFile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun createMapRefresh_onlyTargetsProjectIndexAndExactMapDirectory() {
        assertTrue(shouldRefreshCreateMapFile("project_index.json", "map_1"))
        assertTrue(shouldRefreshCreateMapFile("map_states/map_1/raw_grid/map.pgm", "map_1"))
        assertFalse(shouldRefreshCreateMapFile("map_states/map_10/raw_grid/map.pgm", "map_1"))
        assertFalse(shouldRefreshCreateMapFile("Android/task_index.json", "map_1"))
    }

    @Test
    fun incrementalDownload_onlyTargetsMissingMapDirectories() {
        val missing = setOf("map_1")

        assertTrue(shouldDownloadIncrementalProjectFile("map_states/map_1/raw_grid/map.pgm", missing))
        assertFalse(shouldDownloadIncrementalProjectFile("map_states/map_10/raw_grid/map.pgm", missing))
        assertFalse(shouldDownloadIncrementalProjectFile("project_index.json", missing))
    }

    @Test
    fun incrementalMerge_addsMissingMapsWithoutChangingExistingMaps() {
        val local = """{"projectId":"p1","updatedAt":1,"maps":[{"mapId":"existing","mapName":"本机名称"}],"points":[],"regions":[],"roadNetworks":[]}"""
        val remote = """{"projectId":"p1","updatedAt":2,"maps":[{"mapId":"existing","mapName":"云端修改"},{"mapId":"new","mapName":"新增"}],"points":[{"pointId":"p-new","mapId":"new"}],"regions":[],"roadNetworks":[]}"""

        val result = mergeMissingProjectMaps(local, remote)
        val merged = Json.parseToJsonElement(result.mergedProjectIndex).jsonObject
        val maps = merged["maps"]!!.jsonArray

        assertEquals(setOf("new"), result.missingMapIds)
        assertEquals(listOf("existing", "new"), maps.map { it.jsonObject["mapId"]!!.jsonPrimitive.content })
        assertEquals("本机名称", maps.first().jsonObject["mapName"]!!.jsonPrimitive.content)
        assertEquals(1, merged["points"]!!.jsonArray.size)
    }

    @Test
    fun incrementalSync_withoutLocalBundleFallsBackToFull() {
        assertEquals(
            ProjectFileSyncMode.FULL,
            resolveEffectiveSyncMode(ProjectFileSyncMode.INCREMENTAL, hasLocalBundle = false),
        )
        assertEquals(
            ProjectFileSyncMode.INCREMENTAL,
            resolveEffectiveSyncMode(ProjectFileSyncMode.INCREMENTAL, hasLocalBundle = true),
        )
    }
}
