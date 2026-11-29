package com.terminal4android.terminal

import android.view.KeyEvent

object KeyEncoder {

    fun encodeChar(ch: Char, ctrl: Boolean, alt: Boolean): ByteArray {
        val baseBytes: ByteArray = if (ctrl) {
            when (val upper = ch.uppercaseChar()) {
                in 'A'..'Z' -> byteArrayOf((upper.code - 'A'.code + 1).toByte())
                '[' -> byteArrayOf(0x1B)
                '\\' -> byteArrayOf(0x1C)
                ']' -> byteArrayOf(0x1D)
                '^', '6' -> byteArrayOf(0x1E)
                '_', '-' -> byteArrayOf(0x1F)
                ' ', '@' -> byteArrayOf(0x00)
                '?' -> byteArrayOf(0x7F)
                else -> ch.toString().toByteArray(Charsets.UTF_8)
            }
        } else {
            ch.toString().toByteArray(Charsets.UTF_8)
        }

        return if (alt) byteArrayOf(0x1B) + baseBytes else baseBytes
    }

    fun encodeAndroidKey(
        keyCode: Int,
        unicodeChar: Int,
        ctrl: Boolean,
        alt: Boolean,
        appCursorKeys: Boolean
    ): ByteArray? {
        val seq: String? = when (keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> "\r"
            KeyEvent.KEYCODE_DEL -> "\u007F"
            KeyEvent.KEYCODE_FORWARD_DEL -> "\u001B[3~"
            KeyEvent.KEYCODE_TAB -> "\t"
            KeyEvent.KEYCODE_ESCAPE -> "\u001B"
            KeyEvent.KEYCODE_DPAD_UP -> if (appCursorKeys) "\u001BOA" else "\u001B[A"
            KeyEvent.KEYCODE_DPAD_DOWN -> if (appCursorKeys) "\u001BOB" else "\u001B[B"
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (appCursorKeys) "\u001BOC" else "\u001B[C"
            KeyEvent.KEYCODE_DPAD_LEFT -> if (appCursorKeys) "\u001BOD" else "\u001B[D"
            KeyEvent.KEYCODE_MOVE_HOME -> if (appCursorKeys) "\u001BOH" else "\u001B[H"
            KeyEvent.KEYCODE_MOVE_END -> if (appCursorKeys) "\u001BOF" else "\u001B[F"
            KeyEvent.KEYCODE_PAGE_UP -> "\u001B[5~"
            KeyEvent.KEYCODE_PAGE_DOWN -> "\u001B[6~"
            KeyEvent.KEYCODE_INSERT -> "\u001B[2~"
            KeyEvent.KEYCODE_F1 -> "\u001BOP"
            KeyEvent.KEYCODE_F2 -> "\u001BOQ"
            KeyEvent.KEYCODE_F3 -> "\u001BOR"
            KeyEvent.KEYCODE_F4 -> "\u001BOS"
            KeyEvent.KEYCODE_F5 -> "\u001B[15~"
            KeyEvent.KEYCODE_F6 -> "\u001B[17~"
            KeyEvent.KEYCODE_F7 -> "\u001B[18~"
            KeyEvent.KEYCODE_F8 -> "\u001B[19~"
            KeyEvent.KEYCODE_F9 -> "\u001B[20~"
            KeyEvent.KEYCODE_F10 -> "\u001B[21~"
            KeyEvent.KEYCODE_F11 -> "\u001B[23~"
            KeyEvent.KEYCODE_F12 -> "\u001B[24~"
            else -> null
        }

        if (seq != null) {
            val bytes = seq.toByteArray(Charsets.US_ASCII)
            return if (alt && keyCode != KeyEvent.KEYCODE_ESCAPE) byteArrayOf(0x1B) + bytes else bytes
        }

        if (unicodeChar > 0) {
            return encodeChar(unicodeChar.toChar(), ctrl, alt)
        }
        return null
    }
}
