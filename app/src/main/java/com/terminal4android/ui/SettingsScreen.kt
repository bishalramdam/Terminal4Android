package com.terminal4android.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderShared
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material3.Icon
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.terminal4android.distro.DistroType
import com.terminal4android.service.TerminalService

@Composable
fun SettingsDialog(
    service: TerminalService,
    distro: DistroType = service.rootfsManager.activeDistro,
    onOpenDistro: () -> Unit = {},
    onOpenStorage: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val auth = service.authManager
    val currentDistro = distro
    val hostname = remember { com.terminal4android.env.DeviceNameProvider.getHostname(context) }
    var cacheMinutes by remember { mutableLongStateOf(auth.getCacheTimeoutMinutes()) }

    var showChangePassword by remember { mutableStateOf(false) }
    var currentPass by remember { mutableStateOf("") }
    var newPass by remember { mutableStateOf("") }
    var confirmPass by remember { mutableStateOf("") }
    var passError by remember { mutableStateOf<String?>(null) }

    var confirmReset by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                "Environment & Sudo Settings",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Host: $hostname\nUser: ${auth.getUsername(currentDistro)} (uid 1000)\nRuntime: ${currentDistro.displayName} (${currentDistro.releaseInfo})",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp
                )

                HorizontalDivider()

                OutlinedButton(
                    onClick = onOpenDistro,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        Icons.Default.Layers,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Linux Distro Manager (Alpine / Debian)", fontSize = 12.sp)
                }

                OutlinedButton(
                    onClick = onOpenStorage,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        Icons.Default.FolderShared,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Scoped Storage Access Manager", fontSize = 12.sp)
                }

                HorizontalDivider()

                Text(
                    text = "sudo Password Cache Timeout",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0L, 1L, 5L, 15L).forEach { mins ->
                        FilterChip(
                            selected = cacheMinutes == mins,
                            onClick = {
                                cacheMinutes = mins
                                auth.setCacheTimeoutMinutes(mins)
                            },
                            label = {
                                Text(if (mins == 0L) "Always" else "${mins}m", fontSize = 11.sp)
                            }
                        )
                    }
                }

                OutlinedButton(
                    onClick = {
                        auth.invalidateCache()
                        Toast.makeText(context, "sudo cache cleared (sudo -k)", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Lock sudo Cache Now (sudo -k)", fontSize = 12.sp)
                }

                HorizontalDivider()

                if (!showChangePassword) {
                    OutlinedButton(
                        onClick = { showChangePassword = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Change sudo Password", fontSize = 12.sp)
                    }
                } else {
                    OutlinedTextField(
                        value = currentPass,
                        onValueChange = { currentPass = it; passError = null },
                        label = { Text("Current Password") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = newPass,
                        onValueChange = { newPass = it; passError = null },
                        label = { Text("New Password (min 4)") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = confirmPass,
                        onValueChange = { confirmPass = it; passError = null },
                        label = { Text("Confirm New Password") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (passError != null) {
                        Text(passError!!, color = Color(0xFFF87171), fontSize = 12.sp)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { showChangePassword = false }) { Text("Cancel") }
                        TextButton(onClick = {
                            when {
                                newPass.length < 4 -> passError = "Min 4 characters"
                                newPass != confirmPass -> passError = "Passwords do not match"
                                !auth.changePassword(currentPass, newPass, currentDistro) -> passError = "Current password incorrect"
                                else -> {
                                    service.rootfsManager.configureRootfs(
                                        auth.getUsername(currentDistro),
                                        currentDistro,
                                        newPass
                                    )
                                    showChangePassword = false
                                    currentPass = ""
                                    newPass = ""
                                    confirmPass = ""
                                    Toast.makeText(context, "${currentDistro.displayName} password updated", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }) { Text("Save Password") }
                    }
                }

                HorizontalDivider()

                OutlinedButton(
                    onClick = {
                        onDismiss()
                        service.exitApp()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Exit Terminal4Android", fontSize = 12.sp)
                }

                HorizontalDivider()

                if (!confirmReset) {
                    TextButton(
                        onClick = { confirmReset = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Reset Linux Environment (Fresh Start)", color = Color(0xFFF87171), fontSize = 12.sp)
                    }
                } else {
                    Text(
                        "This erases all packages and files inside the Linux rootfs and restarts setup.",
                        color = Color(0xFFF87171),
                        fontSize = 12.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { confirmReset = false }) { Text("Cancel") }
                        TextButton(onClick = {
                            onDismiss()
                            service.resetEnvironment()
                        }) { Text("Confirm Reset", color = Color(0xFFF87171)) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        }
    )
}
