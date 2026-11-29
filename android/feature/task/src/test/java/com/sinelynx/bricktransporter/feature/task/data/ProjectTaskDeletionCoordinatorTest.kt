package com.sinelynx.bricktransporter.feature.task.data

import com.sinelynx.bricktransporter.core.data.filedata.ProjectTaskIndexEditor
import com.sinelynx.bricktransporter.core.data.filedata.TaskIndexFiles
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectTaskDeletionCoordinatorTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun failuresNeverCommitBeforeBothPublicationsAndAlwaysDiscard() = runBlocking {
        for (failAt in listOf("prepare", "edit", "android", "project", "commit", "none")) {
            val events = mutableListOf<String>()
            val workspace = temp.newFolder()
            fun stage(name: String) { events += name; check(name != failAt) { "injected" } }
            val result = runCatching { executeTaskDeletion(
                prepare = { stage("prepare"); workspace },
                edit = { stage("edit"); TaskIndexFiles(File(it, "project"), File(it, "android")) },
                publishAndroid = { stage("android") }, publishProject = { stage("project") },
                commit = { stage("commit"); TaskDeletionResult(setOf("a")) },
                discard = { events += "discard" },
            ) }
            assertEquals(failAt == "none", result.isSuccess)
            assertEquals("discard", events.last())
            if (failAt in listOf("prepare", "edit", "android", "project")) assertFalse(events.contains("commit"))
            if (failAt == "none") assertEquals(listOf("prepare", "edit", "android", "project", "commit", "discard"), events)
        }
    }

    @Test fun retryReadsLatestRemoteAndPreservesTasksCreatedAfterPartialFailure() = runBlocking {
        val editor = ProjectTaskIndexEditor()
        var remoteProject = """{"projectId":"p","tasks":[{"taskId":"a"},{"taskId":"keep"}]}"""
        var remoteAndroid = remoteProject
        var localTasks = setOf("a", "keep")
        suspend fun attempt(fail: Boolean) = executeTaskDeletion(
            prepare = {
                temp.newFolder().also {
                    File(it, "project_index.json").writeText(remoteProject)
                    File(it, "Android").mkdirs()
                    File(it, "Android/task_index.json").writeText(remoteAndroid)
                }
            },
            edit = { editor.deleteTasksAndWrite(it, "p", setOf("a")).getOrThrow() },
            publishAndroid = { remoteAndroid = it.readText() },
            publishProject = { check(!fail) { "offline" }; remoteProject = it.readText() },
            commit = { localTasks = editor.existingTaskIds(it, "p"); TaskDeletionResult(setOf("a")) },
            discard = { },
        )
        assertTrue(runCatching { attempt(true) }.isFailure)
        assertEquals(setOf("a", "keep"), localTasks)
        assertFalse(remoteAndroid.contains("\"a\""))
        remoteProject = remoteProject.replace("\"keep\"}", "\"keep\"},{\"taskId\":\"new\"}")
        remoteAndroid = remoteAndroid.replace("\"taskId\": \"keep\"", "\"taskId\": \"keep\" }, { \"taskId\": \"new\"")
        attempt(false)
        assertEquals(setOf("keep", "new"), localTasks)
        assertFalse(remoteProject.contains("\"a\""))
    }

    @Test fun cancellationPropagatesAndDiscardsWorkspace() = runBlocking {
        var discarded = false
        val cancellation = CancellationException("cancel")
        try {
            executeTaskDeletion(prepare = { throw cancellation }, edit = { error("unexpected") },
                publishAndroid = { error("unexpected") }, publishProject = { error("unexpected") },
                commit = { error("unexpected") }, discard = { discarded = true })
            fail("Cancellation must propagate")
        } catch (actual: CancellationException) { assertSame(cancellation, actual) }
        assertTrue(discarded)
    }
}
