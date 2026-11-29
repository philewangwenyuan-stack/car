package com.sinelynx.bricktransporter.core.data.filedata

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ProjectLocalCachePathTest {
    @Test
    fun resolveLocalProjectCacheDirectories_targetsOnlyCurrentUserAndProject() {
        val root = Files.createTempDirectory("project-local-cache").toFile()
        val filesDir = root.resolve("files")
        val cacheDir = root.resolve("cache")

        val targets = resolveLocalProjectCacheDirectories(
            filesDir = filesDir,
            cacheDir = cacheDir,
            userId = "user-1",
            projectId = "project-1",
        )

        assertEquals(
            listOf(
                filesDir.resolve("project-bundles/user-1/project-1").canonicalFile,
                cacheDir.resolve("create-map-workspaces/user-1/project-1").canonicalFile,
            ),
            targets,
        )
    }

    @Test
    fun resolveLocalProjectCacheDirectories_rejectsPathTraversal() {
        val root = Files.createTempDirectory("project-local-cache").toFile()

        assertThrows(IllegalArgumentException::class.java) {
            resolveLocalProjectCacheDirectories(
                filesDir = root.resolve("files"),
                cacheDir = root.resolve("cache"),
                userId = "user-1",
                projectId = "../other-project",
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            resolveLocalProjectCacheDirectories(
                filesDir = root.resolve("files"),
                cacheDir = root.resolve("cache"),
                userId = "user-1",
                projectId = ".",
            )
        }
    }
}
