package com.terminal4android.env

import android.content.Context
import android.os.Build
import android.provider.Settings

object DeviceNameProvider {

    /**
     * Retrieves the human-readable device name configured on this Android device (e.g. "Denali"),
     * normalized into a valid Linux hostname (lowercase, alphanumeric + hyphens).
     */
    fun getHostname(context: Context): String {
        val rawName = queryRawDeviceName(context)
        return sanitizeHostname(rawName)
    }

    private fun queryRawDeviceName(context: Context): String {
        // 1. Check Global Settings device_name (e.g. "Denali")
        try {
            val globalName = Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
            if (!globalName.isNullOrBlank()) return globalName
        } catch (_: Exception) {
        }

        // 2. Check Secure Settings bluetooth_name
        try {
            val btName = Settings.Secure.getString(context.contentResolver, "bluetooth_name")
            if (!btName.isNullOrBlank()) return btName
        } catch (_: Exception) {
        }

        // 3. Fallback to Build.MODEL (e.g. "A059") or Build.DEVICE (e.g. "Asteroids")
        val model = Build.MODEL
        if (!model.isNullOrBlank() && model != "unknown") return model

        val device = Build.DEVICE
        if (!device.isNullOrBlank() && device != "unknown") return device

        return "denali"
    }

    fun sanitizeHostname(raw: String): String {
        val cleaned = raw.trim()
            .replace(Regex("[\\s_]+"), "-")
            .replace(Regex("[^a-zA-Z0-9\\-]"), "")
            .lowercase()
            .trim('-')

        return if (cleaned.isNotEmpty()) {
            cleaned.take(32)
        } else {
            "denali"
        }
    }
}
