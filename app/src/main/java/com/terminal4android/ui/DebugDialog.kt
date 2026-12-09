package com.terminal4android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.terminal4android.debug.DebugHubManager
import com.terminal4android.distro.DistroType
import com.terminal4android.env.RootfsManager

@Composable
fun DebugDialog(
    rootfsManager: RootfsManager,
    username: String,
    onOpenDistro: () -> Unit = {},
    onOpenStorage: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val wifiIp by DebugHubManager.wifiIp.collectAsState()
    val wirelessAdbPort by DebugHubManager.wirelessAdbPort.collectAsState()
    val isAlpineSshRunning by DebugHubManager.isAlpineSshRunning.collectAsState()
    val isDebianSshRunning by DebugHubManager.isDebianSshRunning.collectAsState()
    val installedDistros = remember { rootfsManager.getInstalledDistros() }

    var manualPort by remember { mutableStateOf("") }
    var showLogs by remember { mutableStateOf(false) }
    var logText by remember { mutableStateOf("") }
    var isLoadingLogs by remember { mutableStateOf(false) }

    val effectivePort = wirelessAdbPort?.toString() ?: manualPort.ifBlank { "38733" }
    val adbConnectCmd = if (wifiIp != null) "adb connect $wifiIp:$effectivePort" else "adb connect <device-ip>:$effectivePort"

    LaunchedEffect(Unit) {
        DebugHubManager.refreshState(context)
    }

    DisposableEffect(Unit) {
        onDispose {
            DebugHubManager.stopMdnsScan()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Internal Debug & Network Hub",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = Color(0xFFF0F0F3)
                )
                IconButton(
                    onClick = { DebugHubManager.refreshState(context) },
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = Color(0xFF9ECE6A), modifier = Modifier.size(18.dp))
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Device & System Info Badge
                Text(
                    text = DebugHubManager.getDeviceInfo(),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = Color(0xFFA0A0AB)
                )

                OutlinedButton(
                    onClick = onOpenDistro,
                    modifier = Modifier.fillMaxWidth().height(32.dp)
                ) {
                    Icon(Icons.Default.Layers, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Manage Linux Distros (Alpine / Debian)", fontSize = 11.sp)
                }

                HorizontalDivider(color = Color(0xFF3F3F46))

                // SECTION 1: Wireless ADB & Network IP
                Text(
                    "Wireless ADB & Local IP",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    color = Color(0xFFF0F0F3)
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF232427))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Wi-Fi IP Address", fontSize = 11.sp, color = Color(0xFFA0A0AB))
                        Text(
                            wifiIp ?: "Checking connection...",
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            color = if (wifiIp != null) Color(0xFF7AA2F7) else Color(0xFFE0AF68)
                        )
                    }
                    if (wifiIp != null) {
                        OutlinedButton(
                            onClick = { copyToClipboard(context, wifiIp!!, "Wi-Fi IP copied") },
                            modifier = Modifier.height(30.dp)
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy IP", modifier = Modifier.size(12.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Copy IP", fontSize = 10.sp)
                        }
                    }
                }

                // Wireless ADB Connect Box
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF232427))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Wireless ADB Port: ${wirelessAdbPort?.toString() ?: "(Auto-detecting...)"}",
                            fontSize = 11.sp,
                            color = Color(0xFFA0A0AB)
                        )
                    }

                    if (wirelessAdbPort == null) {
                        OutlinedTextField(
                            value = manualPort,
                            onValueChange = { manualPort = it.filter { ch -> ch.isDigit() } },
                            label = { Text("Port from Developer Options", fontSize = 11.sp) },
                            placeholder = { Text("e.g. 38733", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    Text(
                        adbConnectCmd,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = Color(0xFF9ECE6A),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xFF1A1B1E))
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                    )

                    Button(
                        onClick = { copyToClipboard(context, adbConnectCmd, "ADB connect command copied!") },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3F3F46)),
                        modifier = Modifier.fillMaxWidth().height(32.dp)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy Command", modifier = Modifier.size(12.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Copy ADB Command", fontSize = 11.sp, color = Color(0xFFF0F0F3))
                    }
                }

                HorizontalDivider(color = Color(0xFF3F3F46))

                // SECTION 2: Fixed Physical USB
                Text(
                    "USB Connection (Physical & Fixed)",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    color = Color(0xFFF0F0F3)
                )
                Text(
                    "USB cable has a physical connection that never changes IP or port. Run 'adb devices' directly.",
                    fontSize = 11.sp,
                    color = Color(0xFFA0A0AB)
                )

                HorizontalDivider(color = Color(0xFF3F3F46))

                // SECTION 3: SSH Server Controls (Per-Distro Dedicated Ports)
                Text(
                    "SSH Server Controls",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    color = Color(0xFFF0F0F3)
                )

                installedDistros.forEach { distro ->
                    val isRunning = if (distro == DistroType.DEBIAN) isDebianSshRunning else isAlpineSshRunning
                    val distroUser = java.io.File(rootfsManager.getRootfsDir(distro), "home").listFiles()?.firstOrNull { it.isDirectory }?.name ?: username
                    val port = distro.defaultPort
                    val distroSshWifi = if (wifiIp != null) "ssh $distroUser@$wifiIp -p $port" else "ssh $distroUser@<device-ip> -p $port"
                    val distroSshUsb = "adb forward tcp:$port tcp:$port && ssh $distroUser@localhost -p $port"

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF232427))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(
                                    "${distro.displayName} SSH",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 12.sp,
                                    color = Color(0xFFF0F0F3)
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(if (isRunning) Color(0xFF9ECE6A) else Color(0xFF71717A))
                                    )
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        if (isRunning) "Active on Port $port" else "Stopped (Port $port)",
                                        fontSize = 11.sp,
                                        color = if (isRunning) Color(0xFF9ECE6A) else Color(0xFFA0A0AB)
                                    )
                                }
                            }

                            OutlinedButton(
                                onClick = {
                                    DebugHubManager.toggleSshServer(context, rootfsManager, distro) { running ->
                                        val msg = if (running) "${distro.displayName} SSH started on port $port" else "${distro.displayName} SSH stopped"
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier.height(30.dp)
                            ) {
                                Text(if (isRunning) "Stop SSH" else "Start SSH", fontSize = 11.sp)
                            }
                        }

                        if (isRunning) {
                            Text("Connect via Wi-Fi (Port $port):", fontSize = 10.sp, color = Color(0xFFA0A0AB))
                            Text(
                                distroSshWifi,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.5.sp,
                                color = Color(0xFF7AA2F7),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color(0xFF1A1B1E))
                                    .padding(horizontal = 8.dp, vertical = 5.dp)
                            )
                            Button(
                                onClick = { copyToClipboard(context, distroSshWifi, "Wi-Fi SSH command copied!") },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3F3F46)),
                                modifier = Modifier.fillMaxWidth().height(28.dp)
                            ) {
                                Text("Copy Wi-Fi SSH Command", fontSize = 10.sp, color = Color(0xFFF0F0F3))
                            }

                            Spacer(Modifier.height(2.dp))
                            Text("Connect via USB Forwarding:", fontSize = 10.sp, color = Color(0xFFA0A0AB))
                            Text(
                                distroSshUsb,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.5.sp,
                                color = Color(0xFFBB9AF7),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color(0xFF1A1B1E))
                                    .padding(horizontal = 8.dp, vertical = 5.dp)
                            )
                            Button(
                                onClick = { copyToClipboard(context, distroSshUsb, "USB SSH command copied!") },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3F3F46)),
                                modifier = Modifier.fillMaxWidth().height(28.dp)
                            ) {
                                Text("Copy USB SSH Command", fontSize = 10.sp, color = Color(0xFFF0F0F3))
                            }

                            Text(
                                "Auth: user '$distroUser' (password or sudo password)",
                                fontSize = 9.5.sp,
                                color = Color(0xFF9ECE6A)
                            )
                        }
                    }
                }

                HorizontalDivider(color = Color(0xFF3F3F46))

                // SECTION 4: In-App Live Logcat
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "In-App Live Logs (Logcat)",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        color = Color(0xFFF0F0F3)
                    )
                    OutlinedButton(
                        onClick = {
                            if (!showLogs) {
                                isLoadingLogs = true
                                logText = DebugHubManager.getRecentLogcat()
                                isLoadingLogs = false
                                showLogs = true
                            } else {
                                logText = DebugHubManager.getRecentLogcat()
                            }
                        },
                        modifier = Modifier.height(30.dp)
                    ) {
                        Text(if (showLogs) "Refresh Logs" else "View Logs", fontSize = 11.sp)
                    }
                }

                if (showLogs) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF1A1B1E))
                            .border(1.dp, Color(0xFF3F3F46), RoundedCornerShape(6.dp))
                            .padding(8.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            text = logText,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = Color(0xFFD4D4D8)
                        )
                    }
                }

                HorizontalDivider(color = Color(0xFF3F3F46))

                // SECTION 5: Scoped Storage Manager
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            "Scoped Storage Manager",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            color = Color(0xFFF0F0F3)
                        )
                        Text(
                            "Granularly mount phone folders (Downloads, Documents, custom) into ~/storage/",
                            fontSize = 10.5.sp,
                            color = Color(0xFFA0A0AB)
                        )
                    }
                    OutlinedButton(
                        onClick = onOpenStorage,
                        modifier = Modifier.height(30.dp)
                    ) {
                        Text("Configure", fontSize = 11.sp)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = Color(0xFF7AA2F7))
            }
        }
    )
}

private fun copyToClipboard(context: Context, text: String, toastMsg: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("Debug Info", text))
    Toast.makeText(context, toastMsg, Toast.LENGTH_SHORT).show()
}
