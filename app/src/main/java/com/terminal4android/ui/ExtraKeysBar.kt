package com.terminal4android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.terminal4android.terminal.TerminalTheme

data class ExtraKeyItem(
    val label: String,
    val bytes: ByteArray? = null,
    val isModifier: Boolean = false
)

@Composable
fun ExtraKeysBar(
    theme: TerminalTheme,
    ctrlActive: Boolean,
    altActive: Boolean,
    appCursorKeys: Boolean,
    onToggleCtrl: () -> Unit,
    onToggleAlt: () -> Unit,
    onSendBytes: (ByteArray) -> Unit,
    modifier: Modifier = Modifier
) {
    val keys = listOf(
        ExtraKeyItem("ESC", byteArrayOf(0x1B)),
        ExtraKeyItem("TAB", byteArrayOf(0x09)),
        ExtraKeyItem("CTRL", isModifier = true),
        ExtraKeyItem("ALT", isModifier = true),
        ExtraKeyItem("^C", byteArrayOf(0x03)),
        ExtraKeyItem("←", (if (appCursorKeys) "\u001BOD" else "\u001B[D").toByteArray()),
        ExtraKeyItem("↓", (if (appCursorKeys) "\u001BOB" else "\u001B[B").toByteArray()),
        ExtraKeyItem("↑", (if (appCursorKeys) "\u001BOA" else "\u001B[A").toByteArray()),
        ExtraKeyItem("→", (if (appCursorKeys) "\u001BOC" else "\u001B[C").toByteArray()),
        ExtraKeyItem("~", "~".toByteArray()),
        ExtraKeyItem("/", "/".toByteArray()),
        ExtraKeyItem("-", "-".toByteArray()),
        ExtraKeyItem("|", "|".toByteArray()),
        ExtraKeyItem("HOME", (if (appCursorKeys) "\u001BOH" else "\u001B[H").toByteArray()),
        ExtraKeyItem("END", (if (appCursorKeys) "\u001BOF" else "\u001B[F").toByteArray()),
        ExtraKeyItem("PGUP", "\u001B[5~".toByteArray()),
        ExtraKeyItem("PGDN", "\u001B[6~".toByteArray())
    )

    Column(modifier = modifier.fillMaxWidth().background(Color(theme.chromeBackground))) {
        HorizontalDivider(thickness = 1.dp, color = Color(theme.chromeBorder))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            keys.forEach { key ->
                val isHighlighted = (key.label == "CTRL" && ctrlActive) || (key.label == "ALT" && altActive)
                val bg = if (isHighlighted) Color(theme.accent) else Color(theme.background)
                val fg = if (isHighlighted) Color(theme.chromeBackground) else Color(theme.foreground)

                Box(
                    modifier = Modifier
                        .height(34.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(bg)
                        .clickable {
                            when (key.label) {
                                "CTRL" -> onToggleCtrl()
                                "ALT" -> onToggleAlt()
                                else -> key.bytes?.let(onSendBytes)
                            }
                        }
                        .padding(horizontal = 11.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = key.label,
                        color = fg,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}
