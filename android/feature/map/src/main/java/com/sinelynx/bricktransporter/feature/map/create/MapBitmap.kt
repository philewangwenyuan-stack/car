package com.sinelynx.bricktransporter.feature.map.create

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.WeakHashMap

@Composable
internal fun rememberMapBitmap(bytes: ByteArray?, sampleSize: Int? = null): ImageBitmap? = key(bytes) {
    if (bytes == null || bytes.isEmpty() || sampleSize == 0) {
        null
    } else {
        produceState<ImageBitmap?>(initialValue = null, key1 = sampleSize) {
            value = withContext(Dispatchers.Default) {
                val bitmap = if (sampleSize == null) {
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                } else {
                    decodeMapBitmap(bytes, sampleSize)
                }
                bitmap?.asImageBitmap()
            }
        }.value
    }
}

private data class MapBitmapKey(val contentDigest: String, val sampleSize: Int)

private val bitmapCache = object : LruCache<MapBitmapKey, Bitmap>(24 * 1024 * 1024) {
    override fun sizeOf(key: MapBitmapKey, value: Bitmap): Int = value.allocationByteCount
}
private val contentDigests = WeakHashMap<ByteArray, String>()

internal fun decodeMapBitmap(bytes: ByteArray, sampleSize: Int): Bitmap? {
    // Byte arrays are immutable after raster creation. Weak keys allow their
    // encoded data to be collected when a map is no longer displayed.
    val digest = synchronized(contentDigests) {
        contentDigests.getOrPut(bytes) {
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        }
    }
    val key = MapBitmapKey(digest, sampleSize)
    return synchronized(bitmapCache) {
        bitmapCache.get(key) ?: BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size, BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            },
        )?.also {
            if (it.allocationByteCount <= bitmapCache.maxSize()) bitmapCache.put(key, it)
        }
    }
}
