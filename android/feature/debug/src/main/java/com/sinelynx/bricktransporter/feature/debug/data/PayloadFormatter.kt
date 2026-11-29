package com.sinelynx.bricktransporter.feature.debug.data

import java.nio.charset.StandardCharsets
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

object PayloadFormatter {
    private const val MAX_PREVIEW_BYTES = 16 * 1024
    private const val MASKED_VALUE = "******"

    private val sensitiveKeys = setOf(
        "token",
        "password",
        "wifipassword",
        "wifi_password",
        "authorization",
        "secret",
        "accesstoken",
        "access_token",
        "refreshtoken",
        "refresh_token",
    )

    private val sensitiveTextPattern = Regex(
        pattern = """(?i)("(?:token|password|wifiPassword|wifi_password|authorization|secret|accessToken|access_token|refreshToken|refresh_token)"\s*:\s*")[^"]*(")""",
    )

    private val parser = Json { ignoreUnknownKeys = true }
    private val prettyPrinter = Json { prettyPrint = true }

    fun format(payload: ByteArray): FormattedPayload {
        val truncated = payload.size > MAX_PREVIEW_BYTES
        val previewBytes = if (truncated) payload.copyOf(MAX_PREVIEW_BYTES) else payload
        val text = previewBytes.toString(StandardCharsets.UTF_8)
        val formatted = if (!truncated) {
            runCatching {
                prettyPrinter.encodeToString(
                    JsonElement.serializer(),
                    mask(parser.parseToJsonElement(text)),
                )
            }.getOrElse { maskSensitiveText(text) }
        } else {
            maskSensitiveText(text)
        }
        return FormattedPayload(
            preview = formatted,
            originalSize = payload.size,
            truncated = truncated,
        )
    }

    private fun mask(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(
            element.mapValues { (key, value) ->
                if (key.lowercase() in sensitiveKeys) JsonPrimitive(MASKED_VALUE) else mask(value)
            },
        )
        is JsonArray -> JsonArray(element.map(::mask))
        else -> element
    }

    private fun maskSensitiveText(text: String): String =
        sensitiveTextPattern.replace(text) { match ->
            "${match.groupValues[1]}$MASKED_VALUE${match.groupValues[2]}"
        }
}
