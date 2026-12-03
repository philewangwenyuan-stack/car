package com.sinelynx.bricktransporter.feature.map.create

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MapBitmapPreviewBenchmarkTest {
    @get:Rule val compose = createComposeRule()

    @Test fun measureLargeMapFirstDrawAndPeakHeap() {
        val bytes = createLargeMap()
        val active = mutableStateOf<Trial?>(null)
        compose.setContent {
            active.value?.let { trial ->
                key(trial) {
                    val viewport = remember { mutableStateOf(IntSize.Zero) }
                    val bitmap = if (trial.sampled) {
                        val size = viewport.value
                        val sample = mapBitmapSampleSize(WIDTH, HEIGHT, size.width, size.height)
                        rememberMapBitmap(bytes, sample)
                    } else {
                        remember { requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)).asImageBitmap() }
                    }
                    val allocation = bitmap?.asAndroidBitmap()?.allocationByteCount ?: 0
                    Canvas(Modifier.size(400.dp, 300.dp).onSizeChanged { viewport.value = it }) {
                        if (bitmap != null) {
                            drawImage(bitmap, dstSize = IntSize(size.width.toInt(), size.height.toInt()))
                            trial.bitmapBytes.set(allocation)
                            trial.firstDraw.compareAndSet(0, SystemClock.elapsedRealtimeNanos())
                        }
                    }
                }
            }
        }
        val first = measure(active, "sampled-cold", sampled = true)
        val cached = measure(active, "sampled-cache-hit", sampled = true)
        val full = measure(active, "full-resolution", sampled = false)
        assertTrue(first in 1 until full)
        assertTrue(cached == first)
    }

    private fun measure(
        active: androidx.compose.runtime.MutableState<Trial?>,
        label: String,
        sampled: Boolean,
    ): Int {
        val trial = Trial(sampled)
        val runtime = Runtime.getRuntime()
        val javaBefore = runtime.totalMemory() - runtime.freeMemory()
        val nativeBefore = Debug.getNativeHeapAllocatedSize()
        val javaPeak = AtomicLong(javaBefore)
        val nativePeak = AtomicLong(nativeBefore)
        val sampler = Executors.newSingleThreadScheduledExecutor()
        val poll = Runnable {
            javaPeak.accumulateAndGet(runtime.totalMemory() - runtime.freeMemory(), ::maxOf)
            nativePeak.accumulateAndGet(Debug.getNativeHeapAllocatedSize(), ::maxOf)
        }
        sampler.scheduleAtFixedRate(poll, 0, 4, TimeUnit.MILLISECONDS)
        try {
            compose.runOnIdle {
                trial.start.set(SystemClock.elapsedRealtimeNanos())
                active.value = trial
            }
            compose.waitUntil(timeoutMillis = 15_000) { trial.firstDraw.get() != 0L }
            poll.run()
            val firstDrawMs = (trial.firstDraw.get() - trial.start.get()) / 1_000_000.0
            Log.i(TAG, "$label firstDrawMs=$firstDrawMs bitmapBytes=${trial.bitmapBytes.get()} " +
                "javaPeakDeltaBytes=${javaPeak.get() - javaBefore} nativePeakDeltaBytes=${nativePeak.get() - nativeBefore}")
            return trial.bitmapBytes.get()
        } finally {
            sampler.shutdownNow()
            compose.runOnIdle { active.value = null }
            compose.waitForIdle()
        }
    }

    private fun createLargeMap(): ByteArray {
        val source = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.RGB_565)
        try {
            source.eraseColor(android.graphics.Color.LTGRAY)
            return ByteArrayOutputStream().use {
                check(source.compress(Bitmap.CompressFormat.JPEG, 85, it))
                it.toByteArray()
            }
        } finally {
            source.recycle()
        }
    }

    private class Trial(val sampled: Boolean) {
        val start = AtomicLong()
        val firstDraw = AtomicLong()
        val bitmapBytes = AtomicInteger()
    }

    private companion object {
        const val TAG = "MapBitmapPreview"
        const val WIDTH = 4096
        const val HEIGHT = 3072
    }
}
