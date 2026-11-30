package com.terminal4android.terminal

class AnsiParser(
    private val buffer: TerminalBuffer,
    private val onTitleChanged: (String) -> Unit = {},
    private val onBell: () -> Unit = {},
    private val onWriteBack: (ByteArray) -> Unit = {}
) {
    private enum class State {
        GROUND,
        ESCAPE,
        ESCAPE_INTERMEDIATE,
        CSI_ENTRY,
        CSI_PARAM,
        OSC_STRING,
        OSC_ESCAPE
    }

    private var state = State.GROUND
    private val csiParams = StringBuilder()
    private var csiPrivatePrefix: Char = '\u0000'
    private val oscBytes = java.io.ByteArrayOutputStream(256)

    // UTF-8 incremental decoder state
    private var utf8CodePoint = 0
    private var utf8Remaining = 0

    fun process(bytes: ByteArray, length: Int = bytes.size) {
        for (i in 0 until length) {
            val b = bytes[i].toInt() and 0xFF
            processByte(b)
        }
    }

    private fun processByte(b: Int) {
        // Handle multi-byte UTF-8 sequences in GROUND state
        if (state == State.GROUND) {
            if (utf8Remaining > 0) {
                if ((b and 0xC0) == 0x80) {
                    utf8CodePoint = (utf8CodePoint shl 6) or (b and 0x3F)
                    utf8Remaining--
                    if (utf8Remaining == 0) {
                        buffer.writeCodePoint(utf8CodePoint)
                    }
                    return
                } else {
                    // Malformed UTF-8, emit replacement char and fall through to process b
                    buffer.writeCodePoint(0xFFFD)
                    utf8Remaining = 0
                }
            }
            if (b >= 0x80) {
                when {
                    (b and 0xE0) == 0xC0 -> {
                        utf8CodePoint = b and 0x1F
                        utf8Remaining = 1
                        return
                    }
                    (b and 0xF0) == 0xE0 -> {
                        utf8CodePoint = b and 0x0F
                        utf8Remaining = 2
                        return
                    }
                    (b and 0xF8) == 0xF0 -> {
                        utf8CodePoint = b and 0x07
                        utf8Remaining = 3
                        return
                    }
                    else -> {
                        buffer.writeCodePoint(0xFFFD)
                        return
                    }
                }
            }
        } else {
            utf8Remaining = 0
        }

        // Handle C0 control characters anywhere except inside OSC string
        if (state != State.OSC_STRING && b < 0x20) {
            when (b) {
                0x07 -> onBell()
                0x08 -> buffer.backspace()
                0x09 -> buffer.tab()
                0x0A, 0x0B, 0x0C -> buffer.lineFeed()
                0x0D -> buffer.carriageReturn()
                0x1B -> state = State.ESCAPE
                0x18, 0x1A -> state = State.GROUND // CAN / SUB abort escape
            }
            return
        }

        when (state) {
            State.GROUND -> {
                if (b in 0x20..0x7E) {
                    buffer.writeCodePoint(b)
                }
            }
            State.ESCAPE -> handleEscape(b)
            State.ESCAPE_INTERMEDIATE -> {
                if (b in 0x30..0x7E) {
                    state = State.GROUND
                }
            }
            State.CSI_ENTRY -> handleCsiEntry(b)
            State.CSI_PARAM -> handleCsiParam(b)
            State.OSC_STRING -> handleOsc(b)
            State.OSC_ESCAPE -> {
                if (b == '\\'.code) {
                    finishOsc()
                    state = State.GROUND
                } else {
                    state = State.OSC_STRING
                }
            }
        }
    }

    private fun handleEscape(b: Int) {
        when (b.toChar()) {
            '[' -> {
                csiParams.clear()
                csiPrivatePrefix = '\u0000'
                state = State.CSI_ENTRY
            }
            ']' -> {
                oscBytes.reset()
                state = State.OSC_STRING
            }
            '7' -> {
                buffer.saveCursor()
                state = State.GROUND
            }
            '8' -> {
                buffer.restoreCursor()
                state = State.GROUND
            }
            'M' -> {
                buffer.reverseIndex()
                state = State.GROUND
            }
            'c' -> {
                buffer.resetFull()
                state = State.GROUND
            }
            '=', '>' -> state = State.GROUND
            '(', ')', '*', '+' -> state = State.ESCAPE_INTERMEDIATE
            else -> state = State.GROUND
        }
    }

    private fun handleCsiEntry(b: Int) {
        val ch = b.toChar()
        when {
            ch == '?' || ch == '>' || ch == '!' -> {
                csiPrivatePrefix = ch
                state = State.CSI_PARAM
            }
            ch in '0'..'9' || ch == ';' || ch == ':' -> {
                csiParams.append(ch)
                state = State.CSI_PARAM
            }
            b in 0x40..0x7E -> {
                dispatchCsi(ch)
                state = State.GROUND
            }
            else -> state = State.CSI_PARAM
        }
    }

    private fun handleCsiParam(b: Int) {
        val ch = b.toChar()
        when {
            ch in '0'..'9' || ch == ';' || ch == ':' -> csiParams.append(ch)
            b in 0x20..0x2F -> { /* intermediate bytes ignored */ }
            b in 0x40..0x7E -> {
                dispatchCsi(ch)
                state = State.GROUND
            }
            else -> state = State.GROUND
        }
    }

    private fun handleOsc(b: Int) {
        when (b) {
            0x07 -> {
                finishOsc()
                state = State.GROUND
            }
            0x1B -> state = State.OSC_ESCAPE
            else -> {
                if (oscBytes.size() < 1024 && (b >= 0x20 || b == 0x09)) {
                    oscBytes.write(b)
                }
            }
        }
    }

    private fun finishOsc() {
        val text = try {
            oscBytes.toString("UTF-8")
        } catch (_: Exception) {
            oscBytes.toString()
        }
        val semi = text.indexOf(';')
        if (semi > 0) {
            val code = text.substring(0, semi)
            if (code == "0" || code == "2") {
                onTitleChanged(text.substring(semi + 1))
            }
        }
    }

    private fun parseParams(defaultVal: Int = 1): List<Int> {
        if (csiParams.isEmpty()) return listOf(defaultVal)
        return csiParams.toString().split(';').map {
            if (it.isEmpty()) defaultVal else it.toIntOrNull() ?: defaultVal
        }
    }

    private fun dispatchCsi(finalChar: Char) {
        if (csiPrivatePrefix == '?') {
            val params = parseParams(0)
            val enable = finalChar == 'h'
            if (finalChar == 'h' || finalChar == 'l') {
                for (p in params) {
                    when (p) {
                        1 -> buffer.applicationCursorKeys = enable
                        25 -> buffer.cursorVisible = enable
                        47, 1047, 1049 -> buffer.setUseAltScreen(enable)
                        1000, 1002, 1003 -> buffer.mouseTracking = enable
                        1006, 1015 -> buffer.mouseTrackingSgr = enable
                        2004 -> buffer.bracketedPasteMode = enable
                    }
                }
            }
            return
        }

        if (csiPrivatePrefix != '\u0000') return

        when (finalChar) {
            'A' -> buffer.moveCursor(-parseParams(1)[0].coerceAtLeast(1), 0)
            'B', 'e' -> buffer.moveCursor(parseParams(1)[0].coerceAtLeast(1), 0)
            'C', 'a' -> buffer.moveCursor(0, parseParams(1)[0].coerceAtLeast(1))
            'D' -> buffer.moveCursor(0, -parseParams(1)[0].coerceAtLeast(1))
            'E' -> {
                buffer.moveCursor(parseParams(1)[0].coerceAtLeast(1), 0)
                buffer.carriageReturn()
            }
            'F' -> {
                buffer.moveCursor(-parseParams(1)[0].coerceAtLeast(1), 0)
                buffer.carriageReturn()
            }
            'G', '`' -> buffer.setCursorCol(parseParams(1)[0])
            'd' -> buffer.setCursorRow(parseParams(1)[0])
            'H', 'f' -> {
                val p = parseParams(1)
                val row = p.getOrElse(0) { 1 }
                val col = p.getOrElse(1) { 1 }
                buffer.setCursorPosition(row, col)
            }
            'J' -> buffer.eraseInDisplay(parseParams(0)[0])
            'K' -> buffer.eraseInLine(parseParams(0)[0])
            'L' -> buffer.insertLines(parseParams(1)[0].coerceAtLeast(1))
            'M' -> buffer.deleteLines(parseParams(1)[0].coerceAtLeast(1))
            'P' -> buffer.deleteChars(parseParams(1)[0].coerceAtLeast(1))
            '@' -> buffer.insertChars(parseParams(1)[0].coerceAtLeast(1))
            'X' -> buffer.eraseChars(parseParams(1)[0].coerceAtLeast(1))
            'S' -> buffer.scrollUp(count = parseParams(1)[0].coerceAtLeast(1))
            'T' -> buffer.scrollDown(count = parseParams(1)[0].coerceAtLeast(1))
            'r' -> {
                val raw = csiParams.toString()
                if (raw.isEmpty()) {
                    buffer.setScrollRegion(1, buffer.rows)
                } else {
                    val parts = raw.split(';')
                    val top = parts.getOrNull(0)?.toIntOrNull() ?: 1
                    val bottom = parts.getOrNull(1)?.toIntOrNull() ?: buffer.rows
                    buffer.setScrollRegion(top, bottom)
                }
            }
            's' -> buffer.saveCursor()
            'u' -> buffer.restoreCursor()
            'm' -> handleSgr()
            'n' -> {
                val mode = parseParams(0)[0]
                if (mode == 6) {
                    val report = "\u001b[${buffer.cursorRow + 1};${buffer.cursorCol + 1}R"
                    onWriteBack(report.toByteArray(Charsets.US_ASCII))
                } else if (mode == 5) {
                    onWriteBack("\u001b[0n".toByteArray(Charsets.US_ASCII))
                }
            }
            'c' -> {
                if (parseParams(0)[0] == 0) {
                    onWriteBack("\u001b[?1;2c".toByteArray(Charsets.US_ASCII))
                }
            }
        }
    }

    private fun handleSgr() {
        val raw = csiParams.toString()
        if (raw.isEmpty()) {
            buffer.resetAttributes()
            return
        }
        val params = raw.split(';').map { if (it.isEmpty()) 0 else it.toIntOrNull() ?: 0 }
        var i = 0
        while (i < params.size) {
            when (val code = params[i]) {
                0 -> buffer.resetAttributes()
                1 -> buffer.currentStyle = buffer.currentStyle or CellStyle.BOLD
                2 -> buffer.currentStyle = buffer.currentStyle or CellStyle.DIM
                3 -> buffer.currentStyle = buffer.currentStyle or CellStyle.ITALIC
                4 -> buffer.currentStyle = buffer.currentStyle or CellStyle.UNDERLINE
                7 -> buffer.currentStyle = buffer.currentStyle or CellStyle.INVERSE
                9 -> buffer.currentStyle = buffer.currentStyle or CellStyle.STRIKETHROUGH
                21, 22 -> buffer.currentStyle = buffer.currentStyle and (CellStyle.BOLD or CellStyle.DIM).inv()
                23 -> buffer.currentStyle = buffer.currentStyle and CellStyle.ITALIC.inv()
                24 -> buffer.currentStyle = buffer.currentStyle and CellStyle.UNDERLINE.inv()
                27 -> buffer.currentStyle = buffer.currentStyle and CellStyle.INVERSE.inv()
                29 -> buffer.currentStyle = buffer.currentStyle and CellStyle.STRIKETHROUGH.inv()
                in 30..37 -> buffer.currentFg = code - 30
                38 -> {
                    val parsed = parseExtendedColor(params, i)
                    if (parsed != null) {
                        buffer.currentFg = parsed.first
                        i += parsed.second
                    }
                }
                39 -> buffer.currentFg = TerminalThemes.COLOR_DEFAULT
                in 40..47 -> buffer.currentBg = code - 40
                48 -> {
                    val parsed = parseExtendedColor(params, i)
                    if (parsed != null) {
                        buffer.currentBg = parsed.first
                        i += parsed.second
                    }
                }
                49 -> buffer.currentBg = TerminalThemes.COLOR_DEFAULT
                in 90..97 -> buffer.currentFg = 8 + (code - 90)
                in 100..107 -> buffer.currentBg = 8 + (code - 100)
            }
            i++
        }
    }

    private fun parseExtendedColor(params: List<Int>, idx: Int): Pair<Int, Int>? {
        val kind = params.getOrNull(idx + 1) ?: return null
        return when (kind) {
            5 -> {
                val colorIdx = params.getOrNull(idx + 2)?.coerceIn(0, 255) ?: return null
                colorIdx to 2
            }
            2 -> {
                val r = params.getOrNull(idx + 2)?.coerceIn(0, 255) ?: return null
                val g = params.getOrNull(idx + 3)?.coerceIn(0, 255) ?: return null
                val b = params.getOrNull(idx + 4)?.coerceIn(0, 255) ?: return null
                val packed = TerminalThemes.COLOR_RGB_FLAG or (r shl 16) or (g shl 8) or b
                packed to 4
            }
            else -> null
        }
    }
}
