package com.terminal4android.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderShared
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.terminal4android.distro.DistroType
import com.terminal4android.env.RootfsManager
import com.terminal4android.storage.StorageMount
import com.terminal4android.storage.StorageMountManager

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorageDialog(
    rootfsManager: RootfsManager,
    initialDistro: DistroType = rootfsManager.activeDistro,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val installedDistros = remember { rootfsManager.getInstalledDistros() }
    var selectedDistro by remember { mutableStateOf(initialDistro) }
    val rootfsDir = rootfsManager.getRootfsDir(selectedDistro)

    var mounts by remember(selectedDistro) { mutableStateOf(StorageMountManager.loadMounts(rootfsDir)) }
    var hasPermission by remember { mutableStateOf(StorageMountManager.hasStoragePermission(context)) }

    var customName by remember { mutableStateOf("") }
    var customHostPath by remember { mutableStateOf("/storage/emulated/0/") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    Icons.Default.FolderShared,
                    contentDescription = null,
                    tint = Color(0xFF7AA2F7),
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "Scoped Storage Manager",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = Color(0xFFF0F0F3)
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    "Control which phone folders are mounted inside ${selectedDistro.displayName} (at ~/storage/...). Untoggled folders cannot be accessed by scripts or apps.",
                    fontSize = 11.5.sp,
                    color = Color(0xFFA0A0AB),
                    lineHeight = 16.sp
                )

                if (installedDistros.size > 1) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        installedDistros.forEach { d ->
                            FilterChip(
                                selected = selectedDistro == d,
                                onClick = { selectedDistro = d },
                                label = { Text(d.displayName, fontSize = 11.sp) }
                            )
                        }
                    }
                }

                // Permission Banner Card
                val permBg = if (hasPermission) Color(0xFF1B2B1E) else Color(0xFF332514)
                val permBorder = if (hasPermission) Color(0xFF2E5D34) else Color(0xFF6B4E1E)
                val permTint = if (hasPermission) Color(0xFF9ECE6A) else Color(0xFFE0AF68)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(permBg)
                        .border(1.dp, permBorder, RoundedCornerShape(8.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            if (hasPermission) Icons.Default.CheckCircle else Icons.Default.Warning,
                            contentDescription = null,
                            tint = permTint,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (hasPermission) "All Files Access Granted" else "Storage Access Needed",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp,
                            color = permTint
                        )
                    }

                    if (!hasPermission) {
                        Text(
                            "Android requires 'All Files Access' to mount selected phone directories into Linux PRoot.",
                            fontSize = 11.sp,
                            color = Color(0xFFA0A0AB)
                        )
                        Button(
                            onClick = {
                                StorageMountManager.requestStoragePermission(context)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE0AF68)),
                            modifier = Modifier.fillMaxWidth().height(32.dp)
                        ) {
                            Text("Grant Storage Permission", fontSize = 11.sp, color = Color(0xFF1A1B1E), fontWeight = FontWeight.Bold)
                        }
                    } else {
                        Text(
                            "Granular bindings are active. Only toggled directories below will be mapped into ~/storage/.",
                            fontSize = 10.5.sp,
                            color = Color(0xFFA0A0AB)
                        )
                    }
                }

                HorizontalDivider(color = Color(0xFF3F3F46))

                // Section 1: Standard Preset Folders
                Text(
                    "Standard Folders (~/storage/...)",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    color = Color(0xFFF0F0F3)
                )

                val presets = mounts.filter { it.isPreset }
                for (preset in presets) {
                    val isShared = preset.id == "shared"
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF232427))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    preset.name,
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 12.sp,
                                    color = Color(0xFFF0F0F3)
                                )
                                if (isShared) {
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        "(Full /sdcard)",
                                        fontSize = 10.sp,
                                        color = Color(0xFFF7768E)
                                    )
                                }
                            }
                            Text(
                                "~/${preset.guestSubpath}  ➔  ${preset.hostPath}",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.5.sp,
                                color = Color(0xFFA0A0AB)
                            )
                        }

                        Switch(
                            checked = preset.enabled,
                            onCheckedChange = { enabled ->
                                mounts = StorageMountManager.toggleMount(rootfsDir, preset.id, enabled)
                                Toast.makeText(
                                    context,
                                    "${preset.name} ${if (enabled) "enabled" else "disabled"}. Open new tab to apply.",
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color(0xFF7AA2F7),
                                checkedTrackColor = Color(0xFF3F3F46)
                            ),
                            modifier = Modifier.height(28.dp)
                        )
                    }
                }

                HorizontalDivider(color = Color(0xFF3F3F46))

                // Section 2: Custom Mapped Folders
                val customMounts = mounts.filterNot { it.isPreset }
                if (customMounts.isNotEmpty()) {
                    Text(
                        "Custom Mapped Folders",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        color = Color(0xFFF0F0F3)
                    )

                    for (custom in customMounts) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xFF232427))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(custom.name, fontWeight = FontWeight.Medium, fontSize = 12.sp, color = Color(0xFFF0F0F3))
                                Text(
                                    "~/${custom.guestSubpath} ➔ ${custom.hostPath}",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 9.5.sp,
                                    color = Color(0xFFA0A0AB)
                                )
                            }

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Switch(
                                    checked = custom.enabled,
                                    onCheckedChange = { enabled ->
                                        mounts = StorageMountManager.toggleMount(rootfsDir, custom.id, enabled)
                                    },
                                    modifier = Modifier.height(28.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                IconButton(
                                    onClick = {
                                        mounts = StorageMountManager.removeCustomMount(rootfsDir, custom.id)
                                    },
                                    modifier = Modifier.size(24.dp)
                                ) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete", tint = Color(0xFFF7768E), modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = Color(0xFF3F3F46))
                }

                // Section 3: Add Custom Folder Form
                Text(
                    "Add Custom Phone Folder",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    color = Color(0xFFF0F0F3)
                )

                OutlinedTextField(
                    value = customName,
                    onValueChange = { customName = it },
                    label = { Text("Folder Name (e.g. MyProjects)", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color(0xFFF0F0F3),
                        unfocusedTextColor = Color(0xFFF0F0F3)
                    )
                )

                OutlinedTextField(
                    value = customHostPath,
                    onValueChange = { customHostPath = it },
                    label = { Text("Phone Host Path", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color(0xFFF0F0F3),
                        unfocusedTextColor = Color(0xFFF0F0F3)
                    )
                )

                Button(
                    onClick = {
                        if (customName.isNotBlank() && customHostPath.isNotBlank()) {
                            mounts = StorageMountManager.addCustomMount(
                                rootfsDir,
                                customName,
                                customHostPath,
                                "storage/${customName.lowercase().replace(" ", "_")}"
                            )
                            customName = ""
                            customHostPath = "/storage/emulated/0/"
                            Toast.makeText(context, "Custom mount added! Open new tab to apply.", Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3F3F46)),
                    modifier = Modifier.fillMaxWidth().height(32.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add Scoped Mount", fontSize = 11.sp, color = Color(0xFFF0F0F3))
                }

                Text(
                    "CLI Tip: You can also manage mounts in terminal using: 't4a-storage list|enable|disable|add'",
                    fontSize = 10.sp,
                    color = Color(0xFF9ECE6A),
                    fontFamily = FontFamily.Monospace
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = Color(0xFF7AA2F7), fontWeight = FontWeight.Bold)
            }
        },
        containerColor = Color(0xFF2C2D30)
    )
}
