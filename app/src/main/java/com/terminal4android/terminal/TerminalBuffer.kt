package com.terminal4android.terminal

import kotlin.math.max
import kotlin.math.min

object CellStyle {
    const val BOLD = 1 shl 0
    const val DIM = 1 shl 1
    const val ITALIC = 1 shl 2
    const val UNDERLINE = 1 shl 3
    const val INVERSE = 1 shl 4
    const val STRIKETHROUGH = 1 shl 5
}

class TerminalRow(cols: Int) {
    var chars: IntArray = IntArray(cols) { ' '.code }
    var fgColors: IntArray = IntArray(cols) { TerminalThemes.COLOR_DEFAULT }
    var bgColors: IntArray = IntArray(cols) { TerminalThemes.COLOR_DEFAULT }
    var styles: IntArray = IntArray(cols) { 0 }
    var softWrapped: Boolean = false

    fun clear(fg: Int = TerminalThemes.COLOR_DEFAULT, bg: Int = TerminalThemes.COLOR_DEFAULT, style: Int = 0) {
        chars.fill(' '.code)
        fgColors.fill(fg)
        bgColors.fill(bg)
        styles.fill(style)
        softWrapped = false
    }

    fun clearRange(startCol: Int, endColExclusive: Int, fg: Int, bg: Int, style: Int) {
        val from = max(0, startCol)
        val to = min(chars.size, endColExclusive)
        for (c in from until to) {
            chars[c] = ' '.code
            fgColors[c] = fg
            bgColors[c] = bg
            styles[c] = style
        }
    }

    fun resize(newCols: Int) {
        if (newCols == chars.size) return
        val oldSize = chars.size
        chars = chars.copyOf(newCols)
        fgColors = fgColors.copyOf(newCols)
        bgColors = bgColors.copyOf(newCols)
        styles = styles.copyOf(newCols)
        if (newCols > oldSize) {
            for (c in oldSize until newCols) {
                chars[c] = ' '.code
                fgColors[c] = TerminalThemes.COLOR_DEFAULT
                bgColors[c] = TerminalThemes.COLOR_DEFAULT
                styles[c] = 0
            }
        }
    }

    fun copyFrom(other: TerminalRow) {
        val len = min(chars.size, other.chars.size)
        System.arraycopy(other.chars, 0, chars, 0, len)
        System.arraycopy(other.fgColors, 0, fgColors, 0, len)
        System.arraycopy(other.bgColors, 0, bgColors, 0, len)
        System.arraycopy(other.styles, 0, styles, 0, len)
        softWrapped = other.softWrapped
    }

    fun toPlainText(): String {
        var end = chars.size
        while (end > 0 && chars[end - 1] == ' '.code) {
            end--
        }
        val sb = StringBuilder(end)
        for (i in 0 until end) {
            val cp = chars[i]
            if (cp > 0) sb.appendCodePoint(cp)
        }
        return sb.toString()
    }
}

class TerminalBuffer(
    initialRows: Int = 24,
    initialCols: Int = 80,
    private val maxScrollback: Int = 5000
) {
    var rows: Int = max(1, initialRows)
        private set
    var cols: Int = max(1, initialCols)
        private set

    private var primaryScreen = Array(rows) { TerminalRow(cols) }
    private var altScreen = Array(rows) { TerminalRow(cols) }
    private val scrollback = ArrayDeque<TerminalRow>()

    var usingAltScreen: Boolean = false
        private set

    private val activeScreen: Array<TerminalRow>
        get() = if (usingAltScreen) altScreen else primaryScreen

    var cursorRow: Int = 0
        private set
    var cursorCol: Int = 0
        private set
    var cursorVisible: Boolean = true
    var applicationCursorKeys: Boolean = false
    var bracketedPasteMode: Boolean = false
    private var pendingWrap: Boolean = false

    private var scrollTop: Int = 0
    private var scrollBottom: Int = rows - 1

    var currentFg: Int = TerminalThemes.COLOR_DEFAULT
    var currentBg: Int = TerminalThemes.COLOR_DEFAULT
    var currentStyle: Int = 0

    private var savedRow: Int = 0
    private var savedCol: Int = 0
    private var savedFg: Int = TerminalThemes.COLOR_DEFAULT
    private var savedBg: Int = TerminalThemes.COLOR_DEFAULT
    private var savedStyle: Int = 0

    private var altSavedRow: Int = 0
    private var altSavedCol: Int = 0

    val scrollbackSize: Int
        @Synchronized get() = if (usingAltScreen) 0 else scrollback.size

    @Synchronized
    fun resize(newRows: Int, newCols: Int) {
        val r = max(2, newRows)
        val c = max(4, newCols)
        if (r == rows && c == cols) return

        for (row in scrollback) row.resize(c)
        primaryScreen = resizeGrid(primaryScreen, rows, r, c, pushToScrollback = !usingAltScreen)
        altScreen = resizeGrid(altScreen, rows, r, c, pushToScrollback = false)

        rows = r
        cols = c
        scrollTop = 0
        scrollBottom = rows - 1
        cursorRow = cursorRow.coerceIn(0, rows - 1)
        cursorCol = cursorCol.coerceIn(0, cols - 1)
        pendingWrap = false
    }

    private fun resizeGrid(
        grid: Array<TerminalRow>,
        oldRows: Int,
        newRows: Int,
        newCols: Int,
        pushToScrollback: Boolean
    ): Array<TerminalRow> {
        for (row in grid) row.resize(newCols)
        if (newRows == oldRows) return grid

        val next = Array(newRows) { TerminalRow(newCols) }
        if (newRows > oldRows) {
            for (i in 0 until oldRows) next[i] = grid[i]
        } else {
            val overflow = oldRows - newRows
            var keepStart = 0
            if (pushToScrollback && cursorRow >= newRows) {
                keepStart = min(overflow, cursorRow - newRows + 1)
                for (i in 0 until keepStart) {
                    pushScrollbackRow(grid[i])
                }
                cursorRow -= keepStart
            }
            for (i in 0 until newRows) {
                next[i] = grid[i + keepStart]
            }
        }
        return next
    }

    private fun pushScrollbackRow(row: TerminalRow) {
        val copy = TerminalRow(cols)
        copy.copyFrom(row)
        if (scrollback.size >= maxScrollback) {
            scrollback.removeFirst()
        }
        scrollback.addLast(copy)
    }

    @Synchronized
    fun writeCodePoint(cp: Int) {
        if (pendingWrap) {
            activeScreen[cursorRow].softWrapped = true
            cursorCol = 0
            if (cursorRow == scrollBottom) {
                scrollUp(scrollTop, scrollBottom, 1)
            } else if (cursorRow < rows - 1) {
                cursorRow++
            }
            pendingWrap = false
        }

        val row = activeScreen[cursorRow]
        row.chars[cursorCol] = cp
        row.fgColors[cursorCol] = currentFg
        row.bgColors[cursorCol] = currentBg
        row.styles[cursorCol] = currentStyle

        if (cursorCol >= cols - 1) {
            pendingWrap = true
        } else {
            cursorCol++
        }
    }

    @Synchronized
    fun lineFeed() {
        pendingWrap = false
        if (cursorRow == scrollBottom) {
            scrollUp(scrollTop, scrollBottom, 1)
        } else if (cursorRow < rows - 1) {
            cursorRow++
        }
    }

    @Synchronized
    fun reverseIndex() {
        pendingWrap = false
        if (cursorRow == scrollTop) {
            scrollDown(scrollTop, scrollBottom, 1)
        } else if (cursorRow > 0) {
            cursorRow--
        }
    }

    @Synchronized
    fun carriageReturn() {
        pendingWrap = false
        cursorCol = 0
    }

    @Synchronized
    fun backspace() {
        pendingWrap = false
        if (cursorCol > 0) cursorCol--
    }

    @Synchronized
    fun tab() {
        pendingWrap = false
        val nextTab = ((cursorCol / 8) + 1) * 8
        cursorCol = min(cols - 1, nextTab)
    }

    @Synchronized
    fun setCursorPosition(rowOneBased: Int, colOneBased: Int) {
        pendingWrap = false
        cursorRow = (rowOneBased - 1).coerceIn(0, rows - 1)
        cursorCol = (colOneBased - 1).coerceIn(0, cols - 1)
    }

    @Synchronized
    fun moveCursor(dRow: Int, dCol: Int) {
        pendingWrap = false
        cursorRow = (cursorRow + dRow).coerceIn(0, rows - 1)
        cursorCol = (cursorCol + dCol).coerceIn(0, cols - 1)
    }

    @Synchronized
    fun setCursorCol(colOneBased: Int) {
        pendingWrap = false
        cursorCol = (colOneBased - 1).coerceIn(0, cols - 1)
    }

    @Synchronized
    fun setCursorRow(rowOneBased: Int) {
        pendingWrap = false
        cursorRow = (rowOneBased - 1).coerceIn(0, rows - 1)
    }

    @Synchronized
    fun setScrollRegion(topOneBased: Int, bottomOneBased: Int) {
        val top = (topOneBased - 1).coerceIn(0, rows - 1)
        val bottom = (bottomOneBased - 1).coerceIn(0, rows - 1)
        if (top < bottom) {
            scrollTop = top
            scrollBottom = bottom
        } else {
            scrollTop = 0
            scrollBottom = rows - 1
        }
        cursorRow = 0
        cursorCol = 0
        pendingWrap = false
    }

    @Synchronized
    fun scrollUp(top: Int = scrollTop, bottom: Int = scrollBottom, count: Int = 1) {
        val t = top.coerceIn(0, rows - 1)
        val b = bottom.coerceIn(t, rows - 1)
        val n = min(count, b - t + 1)
        val screen = activeScreen
        for (i in 0 until n) {
            if (!usingAltScreen && t == 0) {
                pushScrollbackRow(screen[0])
            }
            val recycled = screen[t]
            for (r in t until b) {
                screen[r] = screen[r + 1]
            }
            recycled.clear(TerminalThemes.COLOR_DEFAULT, currentBg, 0)
            screen[b] = recycled
        }
    }

    @Synchronized
    fun scrollDown(top: Int = scrollTop, bottom: Int = scrollBottom, count: Int = 1) {
        val t = top.coerceIn(0, rows - 1)
        val b = bottom.coerceIn(t, rows - 1)
        val n = min(count, b - t + 1)
        val screen = activeScreen
        for (i in 0 until n) {
            val recycled = screen[b]
            for (r in b downTo t + 1) {
                screen[r] = screen[r - 1]
            }
            recycled.clear(TerminalThemes.COLOR_DEFAULT, currentBg, 0)
            screen[t] = recycled
        }
    }

    @Synchronized
    fun eraseInDisplay(mode: Int) {
        val screen = activeScreen
        when (mode) {
            0 -> {
                screen[cursorRow].clearRange(cursorCol, cols, TerminalThemes.COLOR_DEFAULT, currentBg, 0)
                for (r in cursorRow + 1 until rows) {
                    screen[r].clear(TerminalThemes.COLOR_DEFAULT, currentBg, 0)
                }
            }
            1 -> {
                for (r in 0 until cursorRow) {
                    screen[r].clear(TerminalThemes.COLOR_DEFAULT, currentBg, 0)
                }
                screen[cursorRow].clearRange(0, cursorCol + 1, TerminalThemes.COLOR_DEFAULT, currentBg, 0)
            }
            2, 3 -> {
                if (mode == 3 && !usingAltScreen) scrollback.clear()
                for (r in 0 until rows) {
                    screen[r].clear(TerminalThemes.COLOR_DEFAULT, currentBg, 0)
                }
            }
        }
    }

    @Synchronized
    fun eraseInLine(mode: Int) {
        val row = activeScreen[cursorRow]
        when (mode) {
            0 -> row.clearRange(cursorCol, cols, TerminalThemes.COLOR_DEFAULT, currentBg, 0)
            1 -> row.clearRange(0, cursorCol + 1, TerminalThemes.COLOR_DEFAULT, currentBg, 0)
            2 -> row.clear(TerminalThemes.COLOR_DEFAULT, currentBg, 0)
        }
    }

    @Synchronized
    fun eraseChars(count: Int) {
        activeScreen[cursorRow].clearRange(cursorCol, cursorCol + count, TerminalThemes.COLOR_DEFAULT, currentBg, 0)
    }

    @Synchronized
    fun insertChars(count: Int) {
        val row = activeScreen[cursorRow]
        val n = min(count, cols - cursorCol)
        for (c in cols - 1 downTo cursorCol + n) {
            row.chars[c] = row.chars[c - n]
            row.fgColors[c] = row.fgColors[c - n]
            row.bgColors[c] = row.bgColors[c - n]
            row.styles[c] = row.styles[c - n]
        }
        row.clearRange(cursorCol, cursorCol + n, TerminalThemes.COLOR_DEFAULT, currentBg, 0)
    }

    @Synchronized
    fun deleteChars(count: Int) {
        val row = activeScreen[cursorRow]
        val n = min(count, cols - cursorCol)
        for (c in cursorCol until cols - n) {
            row.chars[c] = row.chars[c + n]
            row.fgColors[c] = row.fgColors[c + n]
            row.bgColors[c] = row.bgColors[c + n]
            row.styles[c] = row.styles[c + n]
        }
        row.clearRange(cols - n, cols, TerminalThemes.COLOR_DEFAULT, currentBg, 0)
    }

    @Synchronized
    fun insertLines(count: Int) {
        if (cursorRow in scrollTop..scrollBottom) {
            scrollDown(cursorRow, scrollBottom, count)
        }
    }

    @Synchronized
    fun deleteLines(count: Int) {
        if (cursorRow in scrollTop..scrollBottom) {
            scrollUp(cursorRow, scrollBottom, count)
        }
    }

    @Synchronized
    fun saveCursor() {
        savedRow = cursorRow
        savedCol = cursorCol
        savedFg = currentFg
        savedBg = currentBg
        savedStyle = currentStyle
    }

    @Synchronized
    fun restoreCursor() {
        cursorRow = savedRow.coerceIn(0, rows - 1)
        cursorCol = savedCol.coerceIn(0, cols - 1)
        currentFg = savedFg
        currentBg = savedBg
        currentStyle = savedStyle
        pendingWrap = false
    }

    @Synchronized
    fun setUseAltScreen(enable: Boolean) {
        if (enable == usingAltScreen) return
        if (enable) {
            altSavedRow = cursorRow
            altSavedCol = cursorCol
            for (r in 0 until rows) altScreen[r].clear()
            usingAltScreen = true
            cursorRow = 0
            cursorCol = 0
        } else {
            usingAltScreen = false
            cursorRow = altSavedRow.coerceIn(0, rows - 1)
            cursorCol = altSavedCol.coerceIn(0, cols - 1)
        }
        scrollTop = 0
        scrollBottom = rows - 1
        pendingWrap = false
    }

    @Synchronized
    fun resetAttributes() {
        currentFg = TerminalThemes.COLOR_DEFAULT
        currentBg = TerminalThemes.COLOR_DEFAULT
        currentStyle = 0
    }

    @Synchronized
    fun resetFull() {
        usingAltScreen = false
        for (r in 0 until rows) {
            primaryScreen[r].clear()
            altScreen[r].clear()
        }
        cursorRow = 0
        cursorCol = 0
        scrollTop = 0
        scrollBottom = rows - 1
        cursorVisible = true
        applicationCursorKeys = false
        bracketedPasteMode = false
        pendingWrap = false
        resetAttributes()
    }

    /**
     * Copies visible rows (accounting for scrollback offset >= 0) into a snapshot list.
     * scrollOffset = 0 means bottom (live screen).
     */
    @Synchronized
    fun snapshot(scrollOffset: Int): Snapshot {
        val sbSize = if (usingAltScreen) 0 else scrollback.size
        val clampedOffset = scrollOffset.coerceIn(0, sbSize)
        val outRows = Array(rows) { TerminalRow(cols) }
        for (i in 0 until rows) {
            val virtualIndex = sbSize - clampedOffset + i
            val src = if (virtualIndex < sbSize) {
                scrollback[virtualIndex]
            } else {
                activeScreen[virtualIndex - sbSize]
            }
            outRows[i].copyFrom(src)
        }
        return Snapshot(
            rows = rows,
            cols = cols,
            lines = outRows,
            cursorRow = cursorRow + clampedOffset,
            cursorCol = cursorCol,
            cursorVisible = cursorVisible,
            scrollbackSize = sbSize,
            scrollOffset = clampedOffset
        )
    }

    @Synchronized
    fun getAllText(): String {
        val sb = StringBuilder()
        if (!usingAltScreen) {
            for (row in scrollback) {
                sb.append(row.toPlainText()).append('\n')
            }
        }
        for (r in 0 until rows) {
            sb.append(activeScreen[r].toPlainText())
            if (r < rows - 1) sb.append('\n')
        }
        return sb.toString().trimEnd()
    }

    @Synchronized
    fun readPromptState(): PromptState? {
        if (usingAltScreen || cursorRow !in 0 until rows || cols < 3) return null
        val row = activeScreen[cursorRow]
        val isUserPrompt = row.chars[0] == 0x276F && row.chars[1] == ' '.code
        val isRootPrompt = row.chars[0] == '#'.code && row.chars[1] == ' '.code &&
            cursorRow > 0 && activeScreen[cursorRow - 1].toPlainText().startsWith("root@android")
        if (!isUserPrompt && !isRootPrompt) return null

        var lastNonSpace = 2
        for (c in 2 until cols) {
            if (row.chars[c] > ' '.code) {
                lastNonSpace = c + 1
            }
        }
        val endCol = max(lastNonSpace, cursorCol.coerceIn(2, cols))
        val sb = StringBuilder()
        for (c in 2 until endCol) {
            val cp = row.chars[c]
            if (cp > 0) sb.appendCodePoint(cp)
        }
        return PromptState(
            input = sb.toString(),
            cursorAtEnd = cursorCol >= lastNonSpace,
            cursorRow = cursorRow,
            cursorCol = cursorCol
        )
    }

    data class PromptState(
        val input: String,
        val cursorAtEnd: Boolean,
        val cursorRow: Int,
        val cursorCol: Int
    )

    class Snapshot(
        val rows: Int,
        val cols: Int,
        val lines: Array<TerminalRow>,
        val cursorRow: Int,
        val cursorCol: Int,
        val cursorVisible: Boolean,
        val scrollbackSize: Int,
        val scrollOffset: Int
    )
}
