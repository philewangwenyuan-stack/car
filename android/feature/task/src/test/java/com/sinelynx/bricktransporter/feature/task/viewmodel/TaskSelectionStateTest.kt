package com.sinelynx.bricktransporter.feature.task.viewmodel

import com.sinelynx.bricktransporter.core.model.entity.TaskItem
import org.junit.Assert.*
import org.junit.Test

class TaskSelectionStateTest {
    private fun task(id: String) = TaskItem(id, listOf("device"), "2026-08-27", "-", "执行中")
    private val initial = TaskUiState(tasks = listOf(task("long-id-123"), task("b")))

    @Test fun selection_supportsMultipleTasksAndToggleAll() {
        val one = initial.toggleTask("long-id-123")
        assertFalse(one.allSelected)
        val all = one.toggleTask("b")
        assertTrue(all.allSelected)
        assertEquals(setOf("long-id-123", "b"), all.selectedTaskIds)
        assertTrue(all.toggleAll().selectedTaskIds.isEmpty())
        assertEquals(all.selectedTaskIds, one.toggleAll().selectedTaskIds)
        assertEquals(initial, initial.toggleTask("unknown"))
    }

    @Test fun refreshPrunesSelectionButRetainsRetrySnapshot() {
        val refreshed = initial.toggleAll().copy(deletionTaskIds = setOf("long-id-123", "b"),
            expandedDeviceTaskId = "long-id-123").withTasks(listOf(task("b")))
        assertEquals(setOf("b"), refreshed.selectedTaskIds)
        assertEquals(setOf("long-id-123", "b"), refreshed.deletionTaskIds)
        assertNull(refreshed.expandedDeviceTaskId)
    }

    @Test fun filteringAndProjectChangesClearTransientState() {
        val state = initial.toggleAll().copy(expandedDeviceTaskId = "b", deletionTaskIds = setOf("b"),
            isDeleteConfirmationVisible = true, deletionError = "network")
        val reset = state.clearSelection()
        assertTrue(reset.selectedTaskIds.isEmpty())
        assertTrue(reset.deletionTaskIds.isEmpty())
        assertNull(reset.expandedDeviceTaskId)
        assertNull(reset.deletionError)
        assertFalse(reset.isDeleteConfirmationVisible)
    }

    @Test fun deletingLocksSelectionAndEmptyListCannotBeFullySelected() {
        val busy = initial.toggleAll().copy(isDeleting = true)
        assertEquals(busy, busy.toggleTask("b"))
        assertEquals(busy, busy.toggleAll())
        assertFalse(TaskUiState().toggleAll().allSelected)
    }

    @Test fun deletionCannotBeSubmittedTwiceOrAcrossProjects() {
        val key = "user" to "project"
        val selected = initial.toggleAll().copy(projectKey = key,
            deletionTaskIds = initial.tasks.map { it.id }.toSet(), isDeleteConfirmationVisible = true)
        assertNull(selected.beginDeletion("user" to "other"))
        assertNull(selected.beginDeletion("other-user" to "project"))
        val submitting = selected.beginDeletion(key)!!
        assertTrue(submitting.isDeleting)
        assertNull(submitting.beginDeletion(key))
        assertEquals(selected.deletionTaskIds, submitting.deletionTaskIds)
    }

    @Test fun deviceCountUsesUniqueNonBlankCodesAndHandlesMalformedMetadata() {
        assertEquals(listOf("device-a", "device-b"), taskListDevices("""[" device-a ","","device-a","device-b"," "]"""))
        assertTrue(taskListDevices("not-json").isEmpty())
        assertTrue(taskListDevices("[]").isEmpty())
    }

    @Test fun reissueRequiresEveryDeviceToHaveAnAssignableState() {
        val states = mapOf("device-a" to "idle", "device-b" to "running")
        assertEquals(listOf("device-b" to "running"), unavailableTaskDevices(listOf("device-a", "device-b"), states))
        assertEquals(listOf("device-c" to null), unavailableTaskDevices(listOf("device-c"), states))
        assertTrue(unavailableTaskDevices(listOf("device-a"), states).isEmpty())
    }
}
