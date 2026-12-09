package com.terminal4android.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.terminal4android.distro.DistroType
import com.terminal4android.env.RootfsManager
import com.terminal4android.security.SudoAuthManager
import com.terminal4android.service.TerminalService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun DistroDialog(
    service: TerminalService,
    onDismiss: () -> Unit,
    onOpenDistroTab: (DistroType) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val rootfsManager = service.rootfsManager
    val authManager = service.authManager

    var activeDistro by remember { mutableStateOf(rootfsManager.activeDistro) }
    var installingDistro by remember { mutableStateOf<DistroType?>(null) }
    var installProgress by remember { mutableFloatStateOf(0f) }
    var installStatus by remember { mutableStateOf("") }
    var showSetupFor by remember { mutableStateOf<DistroType?>(null) }

    var targetUser by remember { mutableStateOf(authManager.getUsername()) }
    var targetPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var formError by remember { mutableStateOf<String?>(null) }

    val bg = Color(0xFF1E1F22)
    val cardBg = Color(0xFF2B2D31)
    val borderCol = Color(0xFF383A40)
    val textPrimary = Color(0xFFF2F3F5)
    val textMuted = Color(0xFF949BA4)
    val alpineAccent = Color(0xFF4ADE80)
    val debianAccent = Color(0xFFF43F5E)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .clip(RoundedCornerShape(20.dp))
                .border(1.dp, borderCol, RoundedCornerShape(20.dp)),
            color = bg
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF383A40)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.Layers,
                                contentDescription = null,
                                tint = Color(0xFF7AA2F7),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(
                                "Linux Distro Manager",
                                color = textPrimary,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                "Dual-Distro: Alpine (musl) & Debian (gcc)",
                                color = textMuted,
                                fontSize = 11.sp
                            )
                        }
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = textMuted)
                    }
                }

                Spacer(Modifier.height(18.dp))

                if (installingDistro != null) {
                    // Installing progress banner
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(cardBg)
                            .border(1.dp, Color(0xFF7AA2F7).copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                            .padding(16.dp)
                    ) {
                        Text(
                            "Installing ${installingDistro?.displayName}...",
                            color = textPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { installProgress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = if (installingDistro == DistroType.DEBIAN) debianAccent else alpineAccent,
                            trackColor = borderCol
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            installStatus,
                            color = textMuted,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                }

                // Inline Setup Form (if user tapped Install)
                if (showSetupFor != null) {
                    val targetDistro = showSetupFor!!
                    val accent = if (targetDistro == DistroType.DEBIAN) debianAccent else alpineAccent

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(cardBg)
                            .border(1.dp, accent.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Setup ${targetDistro.displayName}",
                                color = accent,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp
                            )
                            IconButton(onClick = { showSetupFor = null }, modifier = Modifier.size(24.dp)) {
                                Icon(Icons.Default.Close, contentDescription = null, tint = textMuted)
                            }
                        }

                        Text(
                            "Configure dedicated user & sudo password for ${targetDistro.displayName}:",
                            color = textMuted,
                            fontSize = 12.sp
                        )

                        val fieldColors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = accent,
                            unfocusedBorderColor = borderCol,
                            focusedTextColor = textPrimary,
                            unfocusedTextColor = textPrimary,
                            cursorColor = accent
                        )

                        OutlinedTextField(
                            value = targetUser,
                            onValueChange = { targetUser = it; formError = null },
                            label = { Text("Username") },
                            leadingIcon = { Icon(Icons.Default.Person, contentDescription = null, tint = textMuted) },
                            singleLine = true,
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedTextField(
                            value = targetPassword,
                            onValueChange = { targetPassword = it; formError = null },
                            label = { Text("sudo Root Password (min 4 chars)") },
                            leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null, tint = textMuted) },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            singleLine = true,
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedTextField(
                            value = confirmPassword,
                            onValueChange = { confirmPassword = it; formError = null },
                            label = { Text("Confirm Password") },
                            leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null, tint = textMuted) },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            singleLine = true,
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (formError != null) {
                            Text(formError!!, color = Color(0xFFF87171), fontSize = 12.sp)
                        }

                        Button(
                            onClick = {
                                when {
                                    targetPassword.length < 4 -> formError = "Password must be at least 4 characters"
                                    targetPassword != confirmPassword -> formError = "Passwords do not match"
                                    else -> {
                                        val u = targetUser
                                        val p = targetPassword
                                        val dist = targetDistro
                                        showSetupFor = null
                                        installingDistro = dist
                                        scope.launch {
                                            try {
                                                withContext(Dispatchers.IO) {
                                                    service.installAdditionalDistro(dist, u, p) { prog, msg ->
                                                        installProgress = prog
                                                        installStatus = msg
                                                    }
                                                }
                                                installingDistro = null
                                                activeDistro = rootfsManager.activeDistro
                                                Toast.makeText(context, "${dist.displayName} installed!", Toast.LENGTH_SHORT).show()
                                            } catch (e: Exception) {
                                                installingDistro = null
                                                Toast.makeText(context, "Install failed: ${e.message}", Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color(0xFF0F0F12))
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Download & Initialize ${targetDistro.displayName}", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }

                // Distro Cards: Alpine and Debian
                DistroCard(
                    distro = DistroType.ALPINE,
                    isInstalled = rootfsManager.isInstalled(DistroType.ALPINE),
                    isActive = activeDistro == DistroType.ALPINE,
                    accentColor = alpineAccent,
                    username = authManager.getUsername(DistroType.ALPINE),
                    sshPort = DistroType.ALPINE.defaultPort,
                    cardBg = cardBg,
                    borderCol = borderCol,
                    textPrimary = textPrimary,
                    textMuted = textMuted,
                    onOpenTab = {
                        onDismiss()
                        onOpenDistroTab(DistroType.ALPINE)
                    },
                    onSetDefault = {
                        rootfsManager.activeDistro = DistroType.ALPINE
                        authManager.setActiveDistro(DistroType.ALPINE)
                        activeDistro = DistroType.ALPINE
                        Toast.makeText(context, "Alpine set as default distro", Toast.LENGTH_SHORT).show()
                    },
                    onInstall = {
                        targetUser = authManager.getUsername(DistroType.ALPINE)
                        targetPassword = ""
                        confirmPassword = ""
                        formError = null
                        showSetupFor = DistroType.ALPINE
                    }
                )

                Spacer(Modifier.height(14.dp))

                DistroCard(
                    distro = DistroType.DEBIAN,
                    isInstalled = rootfsManager.isInstalled(DistroType.DEBIAN),
                    isActive = activeDistro == DistroType.DEBIAN,
                    accentColor = debianAccent,
                    username = authManager.getUsername(DistroType.DEBIAN),
                    sshPort = DistroType.DEBIAN.defaultPort,
                    cardBg = cardBg,
                    borderCol = borderCol,
                    textPrimary = textPrimary,
                    textMuted = textMuted,
                    onOpenTab = {
                        onDismiss()
                        onOpenDistroTab(DistroType.DEBIAN)
                    },
                    onSetDefault = {
                        rootfsManager.activeDistro = DistroType.DEBIAN
                        authManager.setActiveDistro(DistroType.DEBIAN)
                        activeDistro = DistroType.DEBIAN
                        Toast.makeText(context, "Debian set as default distro", Toast.LENGTH_SHORT).show()
                    },
                    onInstall = {
                        targetUser = authManager.getUsername(DistroType.DEBIAN)
                        targetPassword = ""
                        confirmPassword = ""
                        formError = null
                        showSetupFor = DistroType.DEBIAN
                    }
                )

                Spacer(Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    OutlinedButton(onClick = onDismiss) {
                        Text("Close", color = textPrimary)
                    }
                }
            }
        }
    }
}

@Composable
private fun DistroCard(
    distro: DistroType,
    isInstalled: Boolean,
    isActive: Boolean,
    accentColor: Color,
    username: String,
    sshPort: Int,
    cardBg: Color,
    borderCol: Color,
    textPrimary: Color,
    textMuted: Color,
    onOpenTab: () -> Unit,
    onSetDefault: () -> Unit,
    onInstall: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(cardBg)
            .border(
                width = if (isActive) 1.5.dp else 1.dp,
                color = if (isActive) accentColor else borderCol,
                shape = RoundedCornerShape(14.dp)
            )
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(if (isInstalled) accentColor else Color(0xFF5C6370))
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    distro.displayName,
                    color = textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    fontFamily = FontFamily.Monospace
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(accentColor.copy(alpha = 0.15f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        distro.releaseInfo,
                        color = accentColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            if (isActive) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(accentColor.copy(alpha = 0.2f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text("ACTIVE / DEFAULT", color = accentColor, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        Text(
            distro.description,
            color = textMuted,
            fontSize = 11.5.sp,
            lineHeight = 16.sp
        )

        Spacer(Modifier.height(10.dp))

        if (isInstalled) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "User: $username · SSH Port: $sshPort",
                    color = textMuted,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!isActive) {
                        OutlinedButton(
                            onClick = onSetDefault,
                            modifier = Modifier.height(30.dp),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp)
                        ) {
                            Text("Set Default", fontSize = 11.sp, color = textPrimary)
                        }
                    }
                    Button(
                        onClick = onOpenTab,
                        modifier = Modifier.height(30.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = accentColor, contentColor = Color(0xFF0F0F12)),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp)
                    ) {
                        Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(13.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Open Tab", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Status: Not installed",
                    color = Color(0xFFE06C75),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
                Button(
                    onClick = onInstall,
                    modifier = Modifier.height(32.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = accentColor, contentColor = Color(0xFF0F0F12)),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp)
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Install ${distro.displayName}", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
