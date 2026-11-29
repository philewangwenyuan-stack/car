package com.sinelynx.bricktransporter.core.data.filedata

import com.sinelynx.bricktransporter.core.model.local.AndroidTaskIndexDefinition
import com.sinelynx.bricktransporter.core.model.local.AndroidTaskItemDefinition
import com.sinelynx.bricktransporter.core.model.local.ProjectTaskDefinition
import com.sinelynx.bricktransporter.core.model.local.TaskLoadingPointDefinition
import com.sinelynx.bricktransporter.core.model.local.TaskParkingPointDefinition
import com.sinelynx.bricktransporter.core.model.local.TaskUnloadingPointDefinition
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectTaskIndexEditorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val editor = ProjectTaskIndexEditor()
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun deleteTasks_preservesOtherRecordsAndUnknownFields_andIsIdempotent() = runBlocking {
        val root = tempFolder.newFolder("delete")
        val original = """{"projectId":"p","updatedAt":"1","unknown":{"v":5},"maps":[{"mapId":"m"}],"points":[{"id":"x"}],"tasks":[{"taskId":"a","x":1},{"taskId":"ab","future":[3]},{"taskId":"b"}]}"""
        File(root, "project_index.json").writeText(original)
        File(root, "Android").mkdirs()
        File(root, "Android/task_index.json").writeText(original)
        val result = editor.deleteTasksAndWrite(root, "p", setOf("a", "b", "absent")).getOrThrow()
        listOf(result.projectIndex, result.androidTaskIndex).forEach { file ->
            val saved = json.parseToJsonElement(file.readText()).jsonObject
            val before = json.parseToJsonElement(original).jsonObject
            listOf("unknown", "maps", "points", "projectId").forEach { assertEquals(before[it], saved[it]) }
            assertEquals(listOf(before["tasks"]!!.jsonArray[1]), saved["tasks"]!!.jsonArray.toList())
        }
        editor.deleteTasksAndWrite(root, "p", setOf("a", "b")).getOrThrow()
        assertEquals(setOf("ab"), editor.existingTaskIds(root, "p"))
    }

    @Test
    fun deleteTasks_validatesBothFilesBeforeChangingEither() = runBlocking {
        val root = tempFolder.newFolder("invalid-delete")
        val original = """{"projectId":"p","tasks":[{"taskId":"a"}]}"""
        val project = File(root, "project_index.json").apply { writeText(original) }
        File(root, "Android").mkdirs()
        val android = File(root, "Android/task_index.json")
        listOf("{broken", """{"projectId":"other","tasks":[]}""", """{"projectId":"p","tasks":{}}""",
            """{"projectId":"p","tasks":[null]}""").forEach { invalid ->
            android.writeText(invalid)
            assertTrue(editor.deleteTasksAndWrite(root, "p", setOf("a")).isFailure)
            assertEquals(original, project.readText())
            assertEquals(invalid, android.readText())
        }
    }

    @Test
    fun deleteTasks_handlesMissingAndroidIndex_andEmptyResult() = runBlocking {
        val root = tempFolder.newFolder("missing-android")
        File(root, "project_index.json").writeText("""{"projectId":"p","tasks":[{"taskId":"a"}]}""")
        assertTrue(editor.existingTaskIds(root, "p").isEmpty())
        val result = editor.deleteTasksAndWrite(root, "p", setOf("a")).getOrThrow()
        assertEquals("[]", json.parseToJsonElement(result.projectIndex.readText()).jsonObject["tasks"].toString())
        assertEquals("[]", json.parseToJsonElement(result.androidTaskIndex.readText()).jsonObject["tasks"].toString())
    }

    @Test
    fun logUpdateEligibility_excludesPartiallyDeletedTasks() = runBlocking {
        val root = tempFolder.newFolder("partial-delete")
        File(root, "project_index.json").writeText("""{"projectId":"p","tasks":[{"taskId":"a"},{"taskId":"b"}]}""")
        File(root, "Android").mkdirs()
        File(root, "Android/task_index.json").writeText("""{"projectId":"p","tasks":[{"taskId":"b"}]}""")
        assertEquals(setOf("b"), editor.existingTaskIds(root, "p"))
    }

    @Test
    fun testMergeTaskAndWrite_createsAndAppendsTask() = runBlocking {
        val root = tempFolder.newFolder("workspace")
        val indexFile = File(root, "project_index.json")
        val initialJson = """
            {
              "projectId": "test_proj_123",
              "updatedAt": 1000,
              "maps": [{"mapId": "map_1", "mapName": "Map 1"}],
              "points": []
            }
        """.trimIndent()
        indexFile.writeText(initialJson, Charsets.UTF_8)

        val taskDef = ProjectTaskDefinition(
            projectId = "test_proj_123",
            taskId = "task_999",
            loadingPoints = listOf(TaskLoadingPointDefinition(pointId = "p_load_1", mapId = "map_1")),
            unloadingPoints = listOf(TaskUnloadingPointDefinition(pointId = "p_unload_1", mapId = "map_1", repeat = 2)),
            parkingPoints = listOf(
                TaskParkingPointDefinition(
                    mapId = "map_1",
                    pointId = "p_park_1",
                    elevatorPointId = "p_elevator_1",
                    elevatorDeviceCode = "elevator_1",
                ),
            ),
            runSpeed = 0.1,
        )

        val resultFile = editor.mergeTaskAndWrite(root, taskDef).getOrThrow()
        assertTrue(resultFile.isFile)

        val updatedRoot = json.parseToJsonElement(resultFile.readText(Charsets.UTF_8)).jsonObject
        assertEquals("test_proj_123", updatedRoot["projectId"]?.jsonPrimitive?.content)

        val tasksArray = updatedRoot["tasks"]?.jsonArray
        assertNotNull(tasksArray)
        assertEquals(1, tasksArray!!.size)

        val savedTask = tasksArray[0].jsonObject
        assertEquals("task_999", savedTask["taskId"]?.jsonPrimitive?.content)
        assertEquals(0.1, savedTask["runSpeed"]?.jsonPrimitive?.content?.toDouble() ?: 0.0, 0.001)

        val loadingArray = savedTask["loadingPoints"]?.jsonArray
        assertNotNull(loadingArray)
        assertEquals("p_load_1", loadingArray!![0].jsonObject["pointId"]?.jsonPrimitive?.content)
        val parkingArray = savedTask["parkingPoints"]?.jsonArray
        assertNotNull(parkingArray)
        val savedParkingPoint = checkNotNull(parkingArray).single().jsonObject
        assertEquals(
            "p_elevator_1",
            savedParkingPoint["elevatorPointId"]?.jsonPrimitive?.content,
        )
        assertEquals(
            "elevator_1",
            savedParkingPoint["elevatorDeviceCode"]?.jsonPrimitive?.content,
        )
    }

    @Test
    fun mergeAndroidTaskAndWrite_usesExplicitProjectId() = runBlocking {
        val root = tempFolder.newFolder("android-workspace")
        val item = AndroidTaskItemDefinition(
            taskId = "task_20260729103000",
            devices = listOf("device-1"),
            startTime = 100L,
            status = "执行中",
        )

        val resultFile = editor.mergeAndroidTaskAndWrite(
            workspaceRoot = root,
            projectId = "project-001",
            androidTaskItem = item,
        ).getOrThrow()

        val saved = json.decodeFromString(
            AndroidTaskIndexDefinition.serializer(),
            resultFile.readText(Charsets.UTF_8),
        )
        assertEquals("project-001", saved.projectId)
        assertEquals(listOf(item), saved.tasks)
    }

    @Test
    fun mergeAndroidTaskAndWrite_rejectsDifferentProject() = runBlocking {
        val root = tempFolder.newFolder("mismatched-workspace")
        val androidDirectory = File(root, "Android").apply { mkdirs() }
        File(androidDirectory, "task_index.json").writeText(
            json.encodeToString(
                AndroidTaskIndexDefinition.serializer(),
                AndroidTaskIndexDefinition(
                    projectId = "project-old",
                    updatedAt = 1L,
                    tasks = emptyList(),
                ),
            ),
            Charsets.UTF_8,
        )

        val result = editor.mergeAndroidTaskAndWrite(
            workspaceRoot = root,
            projectId = "project-new",
            androidTaskItem = AndroidTaskItemDefinition(taskId = "task_1"),
        )

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("其他项目"))
    }
}
