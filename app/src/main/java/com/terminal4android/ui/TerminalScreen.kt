package com.terminal4android.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.terminal4android.distro.DistroType
import com.terminal4android.env.RootfsManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.terminal4android.service.TerminalService
import com.terminal4android.terminal.SuggestionItem
import com.terminal4android.terminal.TerminalSession
import com.terminal4android.terminal.TerminalTheme
import com.terminal4android.terminal.TerminalThemes
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

@Composable
fun TerminalScreen(service: TerminalService) {
    val context = LocalContext.current
    val sessions by service.sessions.collectAsState()
    val activeId by service.activeSessionId.collectAsState()
    val activeSession = sessions.find { it.id == activeId } ?: sessions.firstOrNull()

    val prefs = remember { context.getSharedPreferences("t4a_prefs", Context.MODE_PRIVATE) }
    var themeIndex by remember { mutableIntStateOf(prefs.getInt("theme_index", 0)) }
    val currentTheme = TerminalThemes.All[themeIndex % TerminalThemes.All.size]

    LaunchedEffect(currentTheme) {
        val window = (context as? Activity)?.window
        @Suppress("DEPRECATION")
        window?.statusBarColor = currentTheme.chromeBackground
        @Suppress("DEPRECATION")
        window?.navigationBarColor = currentTheme.chromeBackground
    }

    var fontSizeSp by remember { mutableFloatStateOf(13.5f) }
    var ctrlActive by remember { mutableStateOf(false) }
    var altActive by remember { mutableStateOf(false) }
    var scrollOffsetRows by remember { mutableIntStateOf(0) }
    var showHistoryDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showDebugDialog by remember { mutableStateOf(false) }
    var showStorageDialog by remember { mutableStateOf(false) }
    var showDistroDialog by remember { mutableStateOf(false) }
    var measuredRows by remember { mutableIntStateOf(24) }
    var measuredCols by remember { mutableIntStateOf(44) }

    val frameVersion by (activeSession?.frameVersion ?: remember { MutableStateFlow(0L) })
        .collectAsState()

    var surfaceViewRef by remember { mutableStateOf<TerminalSurfaceView?>(null) }

    LaunchedEffect(frameVersion, activeSession?.id) {
        surfaceViewRef?.attachSession(activeSession)
        surfaceViewRef?.notifyFrameUpdate()
    }

    LaunchedEffect(ctrlActive, altActive) {
        surfaceViewRef?.updateStickyModifiers(ctrlActive, altActive) {
            ctrlActive = false
            altActive = false
        }
    }

    // Recompute live suggestions whenever terminal frame updates
    val currentDistro = activeSession?.distro ?: service.rootfsManager.activeDistro
    val historyStore = remember(activeSession?.id, currentDistro) {
        activeSession?.historyStore ?: service.getHistoryStore(currentDistro)
    }
    val promptState = remember(frameVersion, activeSession?.id) {
        activeSession?.currentPromptState()
    }
    val ghostSuffix = remember(frameVersion, activeSession?.id) {
        if (promptState != null && promptState.cursorAtEnd && promptState.input.isNotEmpty()) {
            historyStore.findGhostSuffix(promptState.input)
        } else {
            null
        }
    }
    val suggestions = remember(frameVersion, activeSession?.id) {
        if (activeSession == null || activeSession.buffer.usingAltScreen) {
            emptyList()
        } else {
            val prefix = promptState?.input ?: ""
            historyStore.getSuggestions(prefix, File(activeSession.hostCwd), limit = 6)
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .imePadding(),
        containerColor = Color(currentTheme.background),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            SessionTabBar(
                theme = currentTheme,
                sessions = sessions,
                activeId = activeSession?.id,
                rootfsManager = service.rootfsManager,
                onSelect = { service.selectSession(it) },
                onClose = { service.closeSession(it) },
                onAdd = { distro -> service.createSession(measuredRows, measuredCols, distro) },
                onClear = {
                    activeSession?.write(byteArrayOf(0x0C))
                    surfaceViewRef?.scrollToBottom()
                },
                onToggleTheme = {
                    themeIndex = (themeIndex + 1) % TerminalThemes.All.size
                    prefs.edit().putInt("theme_index", themeIndex).apply()
                    val next = TerminalThemes.All[themeIndex]
                    surfaceViewRef?.setTheme(next)
                    Toast.makeText(context, "Theme: ${next.name}", Toast.LENGTH_SHORT).show()
                },
                onCopyAll = {
                    activeSession?.let { copySessionText(context, it) }
                },
                onPaste = {
                    activeSession?.let { pasteClipboard(context, it) }
                },
                onOpenDistro = { showDistroDialog = true },
                onOpenDebug = { showDebugDialog = true },
                onOpenSettings = { showSettingsDialog = true }
            )
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
            ) {
                if (activeSession != null && !activeSession.buffer.usingAltScreen) {
                    SuggestionBar(
                        theme = currentTheme,
                        ghostSuffix = ghostSuffix,
                        suggestions = suggestions,
                        onOpenHistory = { showHistoryDialog = true },
                        onAcceptGhost = { surfaceViewRef?.acceptGhostSuggestion() },
                        onSelectSuggestion = { item ->
                            activeSession.writeText(item.insertText)
                            surfaceViewRef?.scrollToBottom()
                        }
                    )
                }
                ExtraKeysBar(
                    theme = currentTheme,
                    ctrlActive = ctrlActive,
                    altActive = altActive,
                    appCursorKeys = activeSession?.buffer?.applicationCursorKeys ?: false,
                    onToggleCtrl = { ctrlActive = !ctrlActive },
                    onToggleAlt = { altActive = !altActive },
                    onSendBytes = { bytes ->
                        val isRightArrow = bytes.contentEquals("\u001B[C".toByteArray()) ||
                            bytes.contentEquals("\u001BOC".toByteArray())
                        if (isRightArrow && surfaceViewRef?.acceptGhostSuggestion() == true) {
                            return@ExtraKeysBar
                        }
                        activeSession?.write(bytes)
                        surfaceViewRef?.scrollToBottom()
                    }
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(Color(currentTheme.background))
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            AndroidView(
                factory = { ctx ->
                    TerminalSurfaceView(ctx).apply {
                        setTheme(currentTheme)
                        setFontSize(fontSizeSp)
                        setCallbacks(
                            onFontChanged = { fontSizeSp = it },
                            onMeasuredGrid = { r, c ->
                                measuredRows = r
                                measuredCols = c
                                service.ensureInitialSession(r, c)
                            },
                            onNextTab = {
                                service.selectNextSession()
                                Toast.makeText(context, "Tab switched", Toast.LENGTH_SHORT).show()
                            },
                            onPrevTab = {
                                service.selectPreviousSession()
                                Toast.makeText(context, "Tab switched", Toast.LENGTH_SHORT).show()
                            },
                            onScrollOffsetChanged = { scrollOffsetRows = it }
                        )
                        attachSession(activeSession)
                        surfaceViewRef = this
                        post { requestFocus() }
                    }
                },
                update = { view ->
                    view.setTheme(currentTheme)
                    view.attachSession(activeSession)
                },
                modifier = Modifier.fillMaxSize()
            )

            // Floating Jump-to-Bottom button when scrolled up
            if (scrollOffsetRows > 5) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = 16.dp)
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(Color(currentTheme.accent).copy(alpha = 0.9f))
                        .clickable { surfaceViewRef?.scrollToBottom() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = "Jump to Bottom",
                        tint = Color(currentTheme.background),
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }
    }

    if (showHistoryDialog && activeSession != null) {
        CommandHistoryDialog(
            history = historyStore.getAllHistory(),
            onDismiss = { showHistoryDialog = false },
            onSelectCommand = { cmd, runImmediately ->
                val prefix = if (runImmediately) "\u0015$cmd\r" else "\u0015$cmd"
                if (runImmediately) historyStore.recordCommand(cmd)
                activeSession.writeText(prefix)
                surfaceViewRef?.scrollToBottom()
                showHistoryDialog = false
            },
            onClearHistory = {
                historyStore.clearHistory()
                showHistoryDialog = false
                Toast.makeText(context, "History cleared", Toast.LENGTH_SHORT).show()
            }
        )
    }

    if (showDistroDialog) {
        DistroDialog(
            service = service,
            onDismiss = { showDistroDialog = false },
            onOpenDistroTab = { distro ->
                service.createSession(measuredRows, measuredCols, distro)
                showDistroDialog = false
            }
        )
    }

    if (showSettingsDialog) {
        SettingsDialog(
            service = service,
            distro = currentDistro,
            onOpenDistro = {
                showSettingsDialog = false
                showDistroDialog = true
            },
            onOpenStorage = { showStorageDialog = true },
            onDismiss = { showSettingsDialog = false }
        )
    }

    if (showDebugDialog) {
        DebugDialog(
            rootfsManager = service.rootfsManager,
            username = service.authManager.getUsername(currentDistro),
            onOpenDistro = {
                showDebugDialog = false
                showDistroDialog = true
            },
            onOpenStorage = { showStorageDialog = true },
            onDismiss = { showDebugDialog = false }
        )
    }

    if (showStorageDialog) {
        StorageDialog(
            rootfsManager = service.rootfsManager,
            initialDistro = currentDistro,
            onDismiss = { showStorageDialog = false }
        )
    }
}

@Composable
private fun SuggestionBar(
    theme: TerminalTheme,
    ghostSuffix: String?,
    suggestions: List<SuggestionItem>,
    onOpenHistory: () -> Unit,
    onAcceptGhost: () -> Unit,
    onSelectSuggestion: (SuggestionItem) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(theme.chromeBackground))
    ) {
        HorizontalDivider(thickness = 1.dp, color = Color(theme.chromeBorder))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .height(24.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(theme.background))
                    .clickable(onClick = onOpenHistory)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.History,
                    contentDescription = "Command History",
                    tint = Color(theme.accent),
                    modifier = Modifier.size(14.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "History",
                    color = Color(theme.accent),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = FontFamily.Monospace
                )
            }

            if (!ghostSuffix.isNullOrEmpty()) {
                Row(
                    modifier = Modifier
                        .height(24.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(theme.accent).copy(alpha = 0.18f))
                        .border(1.dp, Color(theme.accent).copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                        .clickable(onClick = onAcceptGhost)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "→ $ghostSuffix",
                        color = Color(theme.accent),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1
                    )
                }
            }

            suggestions.forEach { item ->
                val chipColor = if (item.isHistory) Color(theme.foreground) else Color(0xFF9ECE6A)
                Box(
                    modifier = Modifier
                        .height(24.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(theme.background))
                        .clickable { onSelectSuggestion(item) }
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = item.display,
                        color = chipColor.copy(alpha = 0.9f),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun CommandHistoryDialog(
    history: List<String>,
    onDismiss: () -> Unit,
    onSelectCommand: (cmd: String, runImmediately: Boolean) -> Unit,
    onClearHistory: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(query, history) {
        if (query.isBlank()) history
        else history.filter { it.contains(query, ignoreCase = true) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Command History") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Filter commands...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                if (filtered.isEmpty()) {
                    Text("No matching commands", fontSize = 13.sp)
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 280.dp)) {
                        items(filtered) { cmd ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { onSelectCommand(cmd, false) }
                                    .padding(vertical = 8.dp, horizontal = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = cmd,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 13.sp,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                TextButton(onClick = { onSelectCommand(cmd, true) }) {
                                    Text("Run", fontSize = 12.sp)
                                }
                            }
                            HorizontalDivider(thickness = 0.5.dp)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
        dismissButton = {
            TextButton(onClick = onClearHistory) { Text("Clear") }
        }
    )
}

@Composable
private fun SessionTabBar(
    theme: TerminalTheme,
    sessions: List<TerminalSession>,
    activeId: String?,
    rootfsManager: RootfsManager,
    onSelect: (String) -> Unit,
    onClose: (String) -> Unit,
    onAdd: (DistroType) -> Unit,
    onClear: () -> Unit,
    onToggleTheme: () -> Unit,
    onCopyAll: () -> Unit,
    onPaste: () -> Unit,
    onOpenDistro: () -> Unit,
    onOpenDebug: () -> Unit,
    onOpenSettings: () -> Unit
) {
    var showAddMenu by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(theme.chromeBackground))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                sessions.forEachIndexed { idx, s ->
                    val title by s.title.collectAsState()
                    val running by s.isRunning.collectAsState()
                    val selected = s.id == activeId
                    val bg = if (selected) Color(theme.background) else Color(theme.chromeBackground)
                    val fg = if (selected) Color(theme.accent) else Color(theme.foreground).copy(alpha = 0.65f)
                    val dotColor = if (running) Color(0xFF9ECE6A) else Color(0xFFF7768E)
                    val distroBadge = if (s.distro == DistroType.DEBIAN) "deb" else "alp"
                    val distroColor = if (s.distro == DistroType.DEBIAN) Color(0xFFF7768E) else Color(0xFF7AA2F7)

                    Row(
                        modifier = Modifier
                            .height(30.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(bg)
                            .clickable { onSelect(s.id) }
                            .padding(start = 6.dp, end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                        Spacer(Modifier.width(5.dp))
                        Surface(
                            shape = RoundedCornerShape(3.dp),
                            color = distroColor.copy(alpha = 0.2f)
                        ) {
                            Text(
                                text = distroBadge,
                                color = distroColor,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.padding(horizontal = 3.dp, vertical = 1.dp)
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "${idx + 1}:$title",
                            color = fg,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close Tab",
                            tint = fg,
                            modifier = Modifier
                                .size(14.dp)
                                .clickable { onClose(s.id) }
                        )
                    }
                }
            }

            Box {
                IconButton(
                    onClick = {
                        val currentInstalled = rootfsManager.getInstalledDistros()
                        if (currentInstalled.size > 1) {
                            showAddMenu = true
                        } else {
                            onAdd(currentInstalled.firstOrNull() ?: rootfsManager.activeDistro)
                        }
                    },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = "New Tab", tint = Color(theme.foreground), modifier = Modifier.size(18.dp))
                }

                if (showAddMenu) {
                    DropdownMenu(
                        expanded = showAddMenu,
                        onDismissRequest = { showAddMenu = false }
                    ) {
                        rootfsManager.getInstalledDistros().forEach { distro ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "New ${distro.displayName} Tab",
                                        fontSize = 13.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                },
                                onClick = {
                                    showAddMenu = false
                                    onAdd(distro)
                                }
                            )
                        }
                    }
                }
            }

            IconButton(onClick = onCopyAll, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.ContentCopy, contentDescription = "Copy", tint = Color(theme.foreground), modifier = Modifier.size(16.dp))
            }
            IconButton(onClick = onPaste, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.ContentPaste, contentDescription = "Paste", tint = Color(theme.foreground), modifier = Modifier.size(16.dp))
            }
            IconButton(onClick = onClear, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.CleaningServices, contentDescription = "Clear", tint = Color(theme.foreground), modifier = Modifier.size(16.dp))
            }
            IconButton(onClick = onToggleTheme, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.Palette, contentDescription = "Theme", tint = Color(theme.foreground), modifier = Modifier.size(16.dp))
            }
            IconButton(onClick = onOpenDistro, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.Layers, contentDescription = "Linux Distro Manager", tint = Color(theme.foreground), modifier = Modifier.size(17.dp))
            }
            IconButton(onClick = onOpenDebug, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.BugReport, contentDescription = "Debug & Network Hub", tint = Color(theme.foreground), modifier = Modifier.size(17.dp))
            }
            IconButton(onClick = onOpenSettings, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.Settings, contentDescription = "Settings", tint = Color(theme.foreground), modifier = Modifier.size(16.dp))
            }
        }
        HorizontalDivider(thickness = 1.dp, color = Color(theme.chromeBorder))
    }
}

private fun copySessionText(context: Context, session: TerminalSession) {
    val text = session.buffer.getAllText()
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("Terminal Output", text))
    Toast.makeText(context, "Copied terminal buffer", Toast.LENGTH_SHORT).show()
}

private fun pasteClipboard(context: Context, session: TerminalSession) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val text = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
    if (!text.isNullOrEmpty()) {
        if (session.buffer.bracketedPasteMode) {
            session.writeText("\u001B[200~$text\u001B[201~")
        } else {
            session.writeText(text)
        }
    }
}
