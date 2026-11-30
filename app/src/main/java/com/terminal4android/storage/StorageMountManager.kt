package com.terminal4android.storage

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class StorageMount(
    val id: String,
    val name: String,
    val hostPath: String,
    val guestSubpath: String,
    val enabled: Boolean,
    val isPreset: Boolean = true
)

object StorageMountManager {

    private val PRESETS = listOf(
        StorageMount(
            id = "downloads",
            name = "Downloads",
            hostPath = "/storage/emulated/0/Download",
            guestSubpath = "storage/downloads",
            enabled = true,
            isPreset = true
        ),
        StorageMount(
            id = "documents",
            name = "Documents",
            hostPath = "/storage/emulated/0/Documents",
            guestSubpath = "storage/documents",
            enabled = false,
            isPreset = true
        ),
        StorageMount(
            id = "pictures",
            name = "Pictures",
            hostPath = "/storage/emulated/0/Pictures",
            guestSubpath = "storage/pictures",
            enabled = false,
            isPreset = true
        ),
        StorageMount(
            id = "dcim",
            name = "DCIM (Camera)",
            hostPath = "/storage/emulated/0/DCIM",
            guestSubpath = "storage/dcim",
            enabled = false,
            isPreset = true
        ),
        StorageMount(
            id = "music",
            name = "Music",
            hostPath = "/storage/emulated/0/Music",
            guestSubpath = "storage/music",
            enabled = false,
            isPreset = true
        ),
        StorageMount(
            id = "movies",
            name = "Movies",
            hostPath = "/storage/emulated/0/Movies",
            guestSubpath = "storage/movies",
            enabled = false,
            isPreset = true
        ),
        StorageMount(
            id = "shared",
            name = "Full Storage (/sdcard)",
            hostPath = "/storage/emulated/0",
            guestSubpath = "storage/shared",
            enabled = false,
            isPreset = true
        )
    )

    fun hasStoragePermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun requestStoragePermission(context: Context) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:" + context.packageName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } else {
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:" + context.packageName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
        } catch (_: Exception) {
            try {
                val intent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (_: Exception) {}
        }
    }

    fun getConfigFile(rootfsDir: File): File {
        val t4aDir = File(rootfsDir, "etc/t4a")
        t4aDir.mkdirs()
        return File(t4aDir, "storage_mounts.json")
    }

    @Synchronized
    fun loadMounts(rootfsDir: File): List<StorageMount> {
        val file = getConfigFile(rootfsDir)
        if (!file.exists()) {
            saveMounts(rootfsDir, PRESETS)
            return PRESETS
        }
        return try {
            val jsonStr = file.readText()
            val array = JSONArray(jsonStr)
            val list = mutableListOf<StorageMount>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                list.add(
                    StorageMount(
                        id = obj.getString("id"),
                        name = obj.getString("name"),
                        hostPath = obj.getString("hostPath"),
                        guestSubpath = obj.getString("guestSubpath"),
                        enabled = obj.optBoolean("enabled", false),
                        isPreset = obj.optBoolean("isPreset", true)
                    )
                )
            }

            // Ensure any new preset added in newer app versions is merged in
            val existingIds = list.map { it.id }.toSet()
            for (preset in PRESETS) {
                if (!existingIds.contains(preset.id)) {
                    list.add(preset)
                }
            }
            list
        } catch (_: Exception) {
            PRESETS
        }
    }

    @Synchronized
    fun saveMounts(rootfsDir: File, mounts: List<StorageMount>) {
        val file = getConfigFile(rootfsDir)
        val array = JSONArray()
        for (m in mounts) {
            val obj = JSONObject().apply {
                put("id", m.id)
                put("name", m.name)
                put("hostPath", m.hostPath)
                put("guestSubpath", m.guestSubpath)
                put("enabled", m.enabled)
                put("isPreset", m.isPreset)
            }
            array.put(obj)
        }
        try {
            file.writeText(array.toString(2))
        } catch (_: Exception) {}
    }

    @Synchronized
    fun toggleMount(rootfsDir: File, mountId: String, enabled: Boolean): List<StorageMount> {
        val current = loadMounts(rootfsDir).map {
            if (it.id == mountId) it.copy(enabled = enabled) else it
        }
        saveMounts(rootfsDir, current)
        return current
    }

    @Synchronized
    fun addCustomMount(
        rootfsDir: File,
        name: String,
        hostPath: String,
        guestSubpath: String
    ): List<StorageMount> {
        val current = loadMounts(rootfsDir).toMutableList()
        val cleanName = name.trim().ifBlank { "Custom" }
        val cleanHost = hostPath.trim()
        val cleanGuest = guestSubpath.trim().trim('/')
        val id = "custom_" + System.currentTimeMillis()
        val newMount = StorageMount(
            id = id,
            name = cleanName,
            hostPath = cleanHost,
            guestSubpath = if (cleanGuest.startsWith("storage/")) cleanGuest else "storage/$cleanGuest",
            enabled = true,
            isPreset = false
        )
        current.add(newMount)
        saveMounts(rootfsDir, current)
        return current
    }

    @Synchronized
    fun removeCustomMount(rootfsDir: File, mountId: String): List<StorageMount> {
        val current = loadMounts(rootfsDir).filterNot { it.id == mountId && !it.isPreset }
        saveMounts(rootfsDir, current)
        return current
    }

    /**
     * Builds proot '-b' bind mount arguments for all enabled storage mounts.
     * Ensures target guest directories exist inside rootfs before binding.
     */
    fun getProotBindings(
        context: Context,
        rootfsDir: File,
        username: String,
        asRoot: Boolean = false
    ): List<String> {
        if (!hasStoragePermission(context)) {
            return emptyList()
        }

        val mounts = loadMounts(rootfsDir).filter { it.enabled }
        val bindings = mutableListOf<String>()

        val userHome = if (asRoot) File(rootfsDir, "root") else File(rootfsDir, "home/$username")
        val homeInside = if (asRoot) "/root" else "/home/$username"

        for (m in mounts) {
            val hostDir = File(m.hostPath)
            // If host directory doesn't exist, try creating it or skip if not existing
            if (!hostDir.exists()) {
                hostDir.mkdirs()
            }
            if (hostDir.exists() && hostDir.isDirectory) {
                val guestTarget = File(userHome, m.guestSubpath)
                guestTarget.mkdirs()
                val targetInside = "$homeInside/${m.guestSubpath}"
                bindings.add("-b")
                bindings.add("${m.hostPath}:$targetInside")
            }
        }

        return bindings
    }
}
