package com.terminal4android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Layers
import com.terminal4android.distro.DistroType
import com.terminal4android.env.DeviceNameProvider
import com.terminal4android.security.SudoAuthManager
import com.terminal4android.service.TerminalService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SetupWizardScreen(service: TerminalService) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hostname = remember { DeviceNameProvider.getHostname(context) }

    var selectedDistro by remember { mutableStateOf(DistroType.ALPINE) }
    var username by remember { mutableStateOf("user") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    var isInstalling by remember { mutableStateOf(false) }
    var installProgress by remember { mutableFloatStateOf(0f) }
    var installStatus by remember { mutableStateOf("Ready") }

    val bg = Color(0xFF0A0A0C)
    val cardBg = Color(0xFF111114)
    val borderCol = Color(0xFF242429)
    val accent = if (selectedDistro == DistroType.DEBIAN) Color(0xFFF43F5E) else Color(0xFF4ADE80)
    val textPrimary = Color(0xFFE4E4E7)
    val textMuted = Color(0xFFA1A1AA)

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = accent,
        unfocusedBorderColor = borderCol,
        focusedTextColor = textPrimary,
        unfocusedTextColor = textPrimary,
        cursorColor = accent,
        focusedLabelColor = accent,
        unfocusedLabelColor = textMuted
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bg)
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(cardBg)
                    .border(1.dp, borderCol, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "❯_",
                    color = accent,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }
            Spacer(Modifier.width(14.dp))
            Column {
                Text(
                    text = "Terminal4Android",
                    color = textPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = "${selectedDistro.displayName} · $hostname",
                    color = textMuted,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        Spacer(Modifier.height(20.dp))

        // Step 1: Distro Selector
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(cardBg)
                .border(1.dp, borderCol, RoundedCornerShape(14.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "1. Choose Linux Distribution",
                color = textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace
            )
            Text(
                text = "Select your preferred environment (you can install both and switch anytime):",
                color = textMuted,
                fontSize = 12.sp
            )

            // Alpine Card
            val isAlpine = selectedDistro == DistroType.ALPINE
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isAlpine) Color(0xFF4ADE80).copy(alpha = 0.12f) else Color(0xFF18181C))
                    .border(
                        1.dp,
                        if (isAlpine) Color(0xFF4ADE80) else borderCol,
                        RoundedCornerShape(10.dp)
                    )
                    .clickable(enabled = !isInstalling) { selectedDistro = DistroType.ALPINE }
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (isAlpine) Icons.Default.CheckCircle else Icons.Default.Layers,
                    contentDescription = null,
                    tint = if (isAlpine) Color(0xFF4ADE80) else textMuted,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Alpine Linux (musl)",
                            color = textPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "~3.8 MB",
                            color = Color(0xFF4ADE80),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        "apk package manager · Ultra-lightweight & instant startup",
                        color = textMuted,
                        fontSize = 11.sp
                    )
                }
            }

            // Debian Card
            val isDebian = selectedDistro == DistroType.DEBIAN
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isDebian) Color(0xFFF43F5E).copy(alpha = 0.12f) else Color(0xFF18181C))
                    .border(
                        1.dp,
                        if (isDebian) Color(0xFFF43F5E) else borderCol,
                        RoundedCornerShape(10.dp)
                    )
                    .clickable(enabled = !isInstalling) { selectedDistro = DistroType.DEBIAN }
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (isDebian) Icons.Default.CheckCircle else Icons.Default.Layers,
                    contentDescription = null,
                    tint = if (isDebian) Color(0xFFF43F5E) else textMuted,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Debian Linux (gcc)",
                            color = textPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "Standard glibc",
                            color = Color(0xFFF43F5E),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        "apt package manager · Full glibc/gcc & 100% dev tools compatibility",
                        color = textMuted,
                        fontSize = 11.sp
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(cardBg)
                .border(1.dp, borderCol, RoundedCornerShape(14.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "2. Create Linux User & Root Password",
                color = textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace
            )
            Text(
                text = if (selectedDistro == DistroType.DEBIAN) {
                    "Everyday commands run freely in user scope. Administrative commands (like apt install) require sudo + this password."
                } else {
                    "Everyday commands run freely in user scope. Administrative commands (like apk install) require sudo + this password."
                },
                color = textMuted,
                fontSize = 12.sp,
                lineHeight = 17.sp
            )

            val previewUser = SudoAuthManager.sanitizeUsername(username)
            OutlinedTextField(
                value = username,
                onValueChange = { username = it; errorMsg = null },
                label = { Text("Username (prompt: $previewUser@$hostname)") },
                leadingIcon = { Icon(Icons.Default.Person, contentDescription = null, tint = textMuted) },
                singleLine = true,
                enabled = !isInstalling,
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = password,
                onValueChange = { password = it; errorMsg = null },
                label = { Text("sudo Root Password (min 4 chars)") },
                leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null, tint = textMuted) },
                trailingIcon = {
                    IconButton(onClick = { showPassword = !showPassword }) {
                        Icon(
                            if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = "Toggle password",
                            tint = textMuted
                        )
                    }
                },
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                singleLine = true,
                enabled = !isInstalling,
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = confirmPassword,
                onValueChange = { confirmPassword = it; errorMsg = null },
                label = { Text("Confirm sudo Password") },
                leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null, tint = textMuted) },
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                singleLine = true,
                enabled = !isInstalling,
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth()
            )

            if (errorMsg != null) {
                Text(
                    text = errorMsg!!,
                    color = Color(0xFFF87171),
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
            }

            if (isInstalling) {
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { installProgress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = accent,
                    trackColor = borderCol
                )
                Text(
                    text = installStatus,
                    color = textMuted,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
            } else {
                Button(
                    onClick = {
                        when {
                            password.length < 4 -> errorMsg = "Password must be at least 4 characters."
                            password != confirmPassword -> errorMsg = "Passwords do not match."
                            else -> {
                                isInstalling = true
                                errorMsg = null
                                val userInput = username
                                val passInput = password
                                val distInput = selectedDistro
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) {
                                            service.completeSetup(userInput, passInput, distInput) { p, msg ->
                                                installProgress = p
                                                installStatus = msg
                                            }
                                        }
                                    } catch (e: Exception) {
                                        isInstalling = false
                                        errorMsg = "Setup failed: ${e.message ?: "unknown error"}"
                                    }
                                }
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = accent,
                        contentColor = bg
                    )
                ) {
                    Text(
                        text = "Initialize ${selectedDistro.displayName}",
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}
