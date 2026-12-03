package com.sinelynx.bricktransporter.feature.map.create

import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun rememberMapBitmap(bytes: ByteArray?): ImageBitmap? = key(bytes) {
    if (bytes == null || bytes.isEmpty()) {
        null
    } else {
        produceState<ImageBitmap?>(initialValue = null) {
            value = withContext(Dispatchers.Default) {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }
        }.value
    }
}
