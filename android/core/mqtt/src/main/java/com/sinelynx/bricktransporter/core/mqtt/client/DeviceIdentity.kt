package com.sinelynx.bricktransporter.core.mqtt.client

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import androidx.annotation.RequiresPermission
import com.sinelynx.bricktransporter.core.util.DeviceUtils
import java.util.UUID

object DeviceIdentity {
    @RequiresPermission("android.permission.READ_PRIVILEGED_PHONE_STATE")
    fun resolveSn(context: Context): String {
        return listOf(
            { DeviceUtils.getEquipmentSN() },
            { runCatching { DeviceUtils.getEquipmentSN() }.getOrDefault("") },
            { androidId(context) },
        ).asSequence()
            .map { supplier -> supplier().trim() }
            .firstOrNull { it.isNotBlank() && it.lowercase() != "unknown" }
            ?: "PAD-${UUID.randomUUID()}"
    }

    fun clientId(sn: String): String = "mc_${sn.trim().ifBlank { "UNKNOWN" }}"

    @SuppressLint("HardwareIds")
    private fun androidId(context: Context): String =
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID).orEmpty()
}
