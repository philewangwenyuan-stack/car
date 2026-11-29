package com.sinelynx.bricktransporter.feature.debug.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PayloadFormatterTest {

    @Test
    fun format_masksSensitiveFieldsRecursively() {
        val payload = """
            {
              "token": "top-secret",
              "nested": {
                "wifiPassword": "12345678",
                "value": 12
              }
            }
        """.trimIndent().toByteArray()

        val formatted = PayloadFormatter.format(payload)

        assertFalse(formatted.preview.contains("top-secret"))
        assertFalse(formatted.preview.contains("12345678"))
        assertTrue(formatted.preview.contains("******"))
        assertTrue(formatted.preview.contains("\"value\": 12"))
    }

    @Test
    fun format_oversizedPayload_isTruncatedAndKeepsOriginalSize() {
        val payload = ByteArray(20 * 1024) { 'a'.code.toByte() }

        val formatted = PayloadFormatter.format(payload)

        assertTrue(formatted.truncated)
        assertEquals(payload.size, formatted.originalSize)
        assertTrue(formatted.preview.length <= 16 * 1024)
    }

    @Test
    fun format_plainText_keepsReadableContent() {
        val formatted = PayloadFormatter.format("plain mqtt payload".toByteArray())

        assertEquals("plain mqtt payload", formatted.preview)
        assertFalse(formatted.truncated)
    }
}
