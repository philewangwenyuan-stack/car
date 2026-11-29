package com.sinelynx.bricktransporter.feature.task.viewmodel

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TaskIndexPublicationConcurrencyTest {
    @Test
    fun startsBothPublicationsBeforeEitherCompletes() = runBlocking {
        val androidStarted = CompletableDeferred<Unit>()
        val projectStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        val publication = async {
            publishTaskIndexesConcurrently(
                publishAndroidTaskIndex = {
                    androidStarted.complete(Unit)
                    release.await()
                },
                publishProjectIndex = {
                    projectStarted.complete(Unit)
                    release.await()
                },
            )
        }

        withTimeout(TEST_TIMEOUT_MS) {
            androidStarted.await()
            projectStarted.await()
        }
        release.complete(Unit)
        publication.await()
    }

    @Test
    fun waitsForOtherPublicationBeforeReturningFailure() = runBlocking {
        val androidFailure = IllegalStateException("android upload failed")
        val releaseProject = CompletableDeferred<Unit>()
        val projectCompleted = AtomicBoolean(false)

        val publication = async {
            runCatching {
                publishTaskIndexesConcurrently(
                    publishAndroidTaskIndex = { throw androidFailure },
                    publishProjectIndex = {
                        releaseProject.await()
                        projectCompleted.set(true)
                    },
                )
            }
        }

        assertTrue("failure must wait for project publication", !publication.isCompleted)
        releaseProject.complete(Unit)
        val result = publication.await()

        assertTrue(projectCompleted.get())
        assertEquals(androidFailure::class, result.exceptionOrNull()?.let { it::class })
        assertEquals(androidFailure.message, result.exceptionOrNull()?.message)
    }

    @Test
    fun reportsProjectFailureWhenBothPublicationsFail() = runBlocking {
        val androidFailure = IllegalStateException("android upload failed")
        val projectFailure = IllegalStateException("project upload failed")

        val error = try {
            publishTaskIndexesConcurrently(
                publishAndroidTaskIndex = { throw androidFailure },
                publishProjectIndex = { throw projectFailure },
            )
            fail("publication should fail")
            error("unreachable")
        } catch (throwable: Throwable) {
            throwable
        }

        assertEquals(projectFailure::class, error::class)
        assertEquals(projectFailure.message, error.message)
    }

    @Test
    fun externalCancellationCancelsBothPublications() = runBlocking {
        val androidStarted = CompletableDeferred<Unit>()
        val projectStarted = CompletableDeferred<Unit>()
        val androidCancelled = CompletableDeferred<Unit>()
        val projectCancelled = CompletableDeferred<Unit>()

        val publication = launch {
            publishTaskIndexesConcurrently(
                publishAndroidTaskIndex = {
                    androidStarted.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        androidCancelled.complete(Unit)
                    }
                },
                publishProjectIndex = {
                    projectStarted.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        projectCancelled.complete(Unit)
                    }
                },
            )
        }

        withTimeout(TEST_TIMEOUT_MS) {
            androidStarted.await()
            projectStarted.await()
        }
        publication.cancelAndJoin()

        withTimeout(TEST_TIMEOUT_MS) {
            androidCancelled.await()
            projectCancelled.await()
        }
        assertTrue(publication.isCancelled)
        assertEquals(true, androidCancelled.isCompleted)
        assertEquals(true, projectCancelled.isCompleted)
    }

    private companion object {
        const val TEST_TIMEOUT_MS = 1_000L
    }
}
