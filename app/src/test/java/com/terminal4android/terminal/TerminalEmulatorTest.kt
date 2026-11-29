package com.terminal4android.terminal

import android.view.KeyEvent
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class TerminalEmulatorTest {

    @Test
    fun parsesPlainTextAndNewlines() {
        val buf = TerminalBuffer(10, 40)
        val parser = AnsiParser(buf)
        parser.process("hello\r\nworld".toByteArray())

        val snap = buf.snapshot(0)
        assertEquals("hello", snap.lines[0].toPlainText())
        assertEquals("world", snap.lines[1].toPlainText())
        assertEquals(1, snap.cursorRow)
        assertEquals(5, snap.cursorCol)
    }

    @Test
    fun parsesSgrColorsAndReset() {
        val buf = TerminalBuffer(10, 40)
        val parser = AnsiParser(buf)
        parser.process("\u001B[1;32mOK\u001B[0m!".toByteArray())

        val row = buf.snapshot(0).lines[0]
        assertEquals('O'.code, row.chars[0])
        assertEquals(2, row.fgColors[0]) // green
        assertTrue((row.styles[0] and CellStyle.BOLD) != 0)
        assertEquals(TerminalThemes.COLOR_DEFAULT, row.fgColors[2])
        assertEquals(0, row.styles[2])
    }

    @Test
    fun parsesTrueColorAnd256Color() {
        val buf = TerminalBuffer(10, 40)
        val parser = AnsiParser(buf)
        parser.process("\u001B[38;2;255;128;0mA\u001B[48;5;200mB".toByteArray())

        val row = buf.snapshot(0).lines[0]
        val expectedRgb = TerminalThemes.COLOR_RGB_FLAG or (255 shl 16) or (128 shl 8) or 0
        assertEquals(expectedRgb, row.fgColors[0])
        assertEquals(200, row.bgColors[1])
    }

    @Test
    fun switchesToAltScreenAndRestoresPrimary() {
        val buf = TerminalBuffer(5, 20)
        val parser = AnsiParser(buf)
        parser.process("primary".toByteArray())
        parser.process("\u001B[?1049hvim".toByteArray())

        assertTrue(buf.usingAltScreen)
        assertEquals("vim", buf.snapshot(0).lines[0].toPlainText())

        parser.process("\u001B[?1049l".toByteArray())
        assertFalse(buf.usingAltScreen)
        assertEquals("primary", buf.snapshot(0).lines[0].toPlainText())
    }

    @Test
    fun handlesUtf8SplitAcrossBuffers() {
        val buf = TerminalBuffer(5, 20)
        val parser = AnsiParser(buf)
        val bytes = "€".toByteArray(Charsets.UTF_8) // 3 bytes
        parser.process(bytes.sliceArray(0..0))
        parser.process(bytes.sliceArray(1..2))

        assertEquals("€", buf.snapshot(0).lines[0].toPlainText())
    }

    @Test
    fun encodesCtrlAndArrowKeys() {
        assertArrayEquals(byteArrayOf(0x03), KeyEncoder.encodeChar('c', ctrl = true, alt = false))
        assertArrayEquals(byteArrayOf(0x1B, 'x'.code.toByte()), KeyEncoder.encodeChar('x', ctrl = false, alt = true))
        assertArrayEquals(
            "\u001B[A".toByteArray(),
            KeyEncoder.encodeAndroidKey(KeyEvent.KEYCODE_DPAD_UP, 0, ctrl = false, alt = false, appCursorKeys = false)
        )
        assertArrayEquals(
            "\u001BOA".toByteArray(),
            KeyEncoder.encodeAndroidKey(KeyEvent.KEYCODE_DPAD_UP, 0, ctrl = false, alt = false, appCursorKeys = true)
        )
    }

    @Test
    fun readsPromptStateAndMatchesHistoryGhostSuggestion() {
        val buf = TerminalBuffer(10, 40)
        val parser = AnsiParser(buf)
        parser.process("user@android ~\r\n\u276F sys".toByteArray(Charsets.UTF_8))

        val prompt = buf.readPromptState()
        assertNotNull(prompt)
        assertEquals("sys", prompt!!.input)
        assertEquals(2, prompt.promptStartCol)
        assertTrue(prompt.cursorAtEnd)

        val tempDir = Files.createTempDirectory("t4a_hist_test").toFile()
        try {
            val store = CommandHistoryStore(tempDir)
            store.recordCommand("echo hello")
            store.recordCommand("sysinfo")
            assertEquals("info", store.findGhostSuffix("sys"))
            assertNull(store.findGhostSuffix("sysinfo"))

            val suggestions = store.getSuggestions("ec", null, 4)
            assertEquals("echo hello", suggestions.first().display)
            assertEquals("ho hello", suggestions.first().insertText)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun textSelectionAndWordBoundaries() {
        val buf = TerminalBuffer(5, 40)
        val parser = AnsiParser(buf)
        parser.process("echo https://alpinelinux.org/ test\r\nline2 world".toByteArray(Charsets.UTF_8))

        // Total virtual rows = 5
        assertEquals(5, buf.totalVirtualRows())

        // Row 0 has "echo https://alpinelinux.org/ test"
        // Col 0..3: "echo"
        val (wStart1, wEnd1) = buf.getWordBoundaries(0, 1)
        assertEquals(0, wStart1)
        assertEquals(3, wEnd1)
        assertEquals("echo", buf.getSelectedText(0, wStart1, 0, wEnd1))

        // Col 5..28: "https://alpinelinux.org/"
        val (urlStart, urlEnd) = buf.getWordBoundaries(0, 10)
        assertEquals(5, urlStart)
        assertEquals(28, urlEnd)
        assertEquals("https://alpinelinux.org/", buf.getSelectedText(0, urlStart, 0, urlEnd))

        // Multi-line selection: from "test" on line 0 to "line2" on line 1
        val multiLineText = buf.getSelectedText(0, 30, 1, 4)
        assertEquals("test\nline2", multiLineText)

        // Line boundaries
        val (lStart, lEnd) = buf.getLineBoundaries(1)
        assertEquals(0, lStart)
        assertEquals(10, lEnd) // "line2 world" ends at index 10
        assertEquals("line2 world", buf.getSelectedText(1, lStart, 1, lEnd))
    }
}
