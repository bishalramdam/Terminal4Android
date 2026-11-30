package com.terminal4android.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.text.InputType
import android.util.TypedValue
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.OverScroller
import android.widget.Toast
import com.terminal4android.terminal.CellStyle
import com.terminal4android.terminal.KeyEncoder
import com.terminal4android.terminal.TerminalSession
import com.terminal4android.terminal.TerminalTheme
import com.terminal4android.terminal.TerminalThemes
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class GridPos(val vRow: Int, val col: Int) : Comparable<GridPos> {
    override fun compareTo(other: GridPos): Int {
        if (vRow != other.vRow) return vRow.compareTo(other.vRow)
        return col.compareTo(other.col)
    }
}

enum class DragMode {
    NONE, START_HANDLE, END_HANDLE, FAST_SCROLL
}

class TerminalSurfaceView(context: Context) : View(context) {

    private var session: TerminalSession? = null
    private var theme: TerminalTheme = TerminalThemes.CarbonBlack
    private var fontSizeSp: Float = 14f
        set(value) {
            val clamped = value.coerceIn(9f, 28f)
            if (field != clamped) {
                field = clamped
                updateFontMetrics()
                recalculateGridSize()
                invalidate()
            }
        }

    private var stickyCtrl: Boolean = false
    private var stickyAlt: Boolean = false
    private var onModifiersConsumed: (() -> Unit)? = null
    private var onFontSizeChanged: ((Float) -> Unit)? = null
    private var onGridReady: ((rows: Int, cols: Int) -> Unit)? = null
    private var onNextTabCallback: (() -> Unit)? = null
    private var onPrevTabCallback: (() -> Unit)? = null
    private var onScrollOffsetChangedCallback: ((Int) -> Unit)? = null

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
    }
    private val bgPaint = Paint()
    private val cursorPaint = Paint()
    private val linePaint = Paint()

    // Selection & UI elements
    private val selectionPaint = Paint().apply {
        style = Paint.Style.FILL
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val handlePinPath = Path()

    // Touchscreen Floating Action Bar (Copy / Paste / Select All / Share / Open Link)
    private enum class ActionItem(val title: String) {
        COPY("Copy"),
        PASTE("Paste"),
        SELECT_ALL("Select All"),
        SHARE("Share"),
        OPEN_LINK("Open Link")
    }

    private data class ActionItemTarget(val item: ActionItem, val rect: RectF)

    private val actionItemTargets = mutableListOf<ActionItemTarget>()
    private val barBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val barBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val barTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
    }
    private val barDividerPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val floatingBarRect = RectF()

    // Floating Cursor Paste Pill & Handle
    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
    }
    private val cursorPillRect = RectF()
    private var cursorPillVisible = false
    private var isClickingFloatingBar = false
    private var isClickingCursorPill = false
    private val pillHideRunnable = Runnable {
        if (cursorPillVisible) {
            cursorPillVisible = false
            invalidate()
        }
    }

    // Scrollbar
    private val scrollbarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private var scrollbarAlpha = 0
    private val scrollbarFadeRunnable = Runnable {
        scrollbarAlpha = 0
        invalidate()
    }

    private var charWidth: Float = 18f
    private var lineHeight: Float = 36f
    private var baselineOffset: Float = 28f

    private var scrollOffsetRows: Int = 0
        set(value) {
            if (field != value) {
                field = value
                onScrollOffsetChangedCallback?.invoke(value)
            }
        }
    private var scrollAccumulatorPx: Float = 0f
    private val scroller = OverScroller(context)
    private val singleCharBuf = CharArray(2)

    private var lastGridRows: Int = 24
    private var lastGridCols: Int = 80

    // Text selection state
    private var selectionStart: GridPos? = null
    private var selectionEnd: GridPos? = null
    private var isSelecting: Boolean = false
    private var dragMode: DragMode = DragMode.NONE

    // Multi-touch gestures
    private var twoFingerDownTime: Long = 0L
    private var twoFingerStartX: Float = 0f
    private var twoFingerStartY: Float = 0f
    private var isTwoFingerTapCandidate: Boolean = false

    private var threeFingerStartX: Float = 0f
    private var threeFingerSwiped: Boolean = false

    // Tap counting for triple tap
    private var tapCount: Int = 0
    private var lastTapTime: Long = 0L
    private var lastTapX: Float = 0f
    private var lastTapY: Float = 0f

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            if (!scroller.isFinished) scroller.forceFinished(true)
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (isSelecting) {
                clearSelection()
                return true
            }

            requestFocus()
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(this@TerminalSurfaceView, InputMethodManager.SHOW_IMPLICIT)

            val active = session ?: return true
            if (!active.buffer.usingAltScreen && scrollOffsetRows == 0) {
                val grid = screenPosToGrid(e.x, e.y)
                val prompt = active.currentPromptState()
                if (prompt != null) {
                    val promptVRow = screenToVirtualRow(prompt.cursorRow)
                    if (grid.vRow == promptVRow) {
                        tryMovePromptCursor(grid.col)
                    }
                }
                showCursorPill()
            }
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            val grid = screenPosToGrid(e.x, e.y)
            val active = session ?: return false
            val (wStart, wEnd) = active.buffer.getWordBoundaries(grid.vRow, grid.col)
            startSelection(grid.vRow, wStart, grid.vRow, wEnd)
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            val grid = screenPosToGrid(e.x, e.y)
            val active = session ?: return
            val (wStart, wEnd) = active.buffer.getWordBoundaries(grid.vRow, grid.col)
            startSelection(grid.vRow, wStart, grid.vRow, wEnd)
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }

        override fun onScroll(
            e1: MotionEvent?,
            e2: MotionEvent,
            distanceX: Float,
            distanceY: Float
        ): Boolean {
            if (isSelecting) return false
            val active = session ?: return false

            hideCursorPill()
            triggerScrollbar()

            scrollAccumulatorPx += distanceY
            val rowDelta = (scrollAccumulatorPx / lineHeight).toInt()
            if (rowDelta == 0) return true
            scrollAccumulatorPx -= rowDelta * lineHeight

            if (active.buffer.usingAltScreen) {
                val grid = screenPosToGrid(e2.x, e2.y)
                val col1Based = (grid.col + 1).coerceIn(1, active.buffer.cols)
                val row1Based = (grid.vRow + 1).coerceIn(1, active.buffer.rows)
                val count = kotlin.math.abs(rowDelta)
                val isScrollUp = rowDelta < 0 // dragging downward = scroll up

                if (active.buffer.mouseTracking) {
                    val code = if (isScrollUp) 64 else 65
                    val seq = if (active.buffer.mouseTrackingSgr) {
                        "\u001B[<$code;$col1Based;${row1Based}M"
                    } else {
                        "\u001B[M" + (32 + code).toChar() + (32 + col1Based).toChar() + (32 + row1Based).toChar()
                    }
                    val bytes = seq.toByteArray(Charsets.US_ASCII)
                    repeat(count) {
                        active.write(bytes)
                    }
                } else {
                    // Alternate scroll mode (like iTerm2 / Alacritty):
                    // Translate scroll into Up / Down arrow keys
                    val keySeq = if (isScrollUp) {
                        if (active.buffer.applicationCursorKeys) "\u001BOA" else "\u001B[A"
                    } else {
                        if (active.buffer.applicationCursorKeys) "\u001BOB" else "\u001B[B"
                    }
                    val bytes = keySeq.toByteArray(Charsets.US_ASCII)
                    repeat(count) {
                        active.write(bytes)
                    }
                }
                return true
            }

            scrollOffsetRows = (scrollOffsetRows - rowDelta).coerceIn(0, active.buffer.scrollbackSize)
            invalidate()
            return true
        }

        override fun onFling(
            e1: MotionEvent?,
            e2: MotionEvent,
            velocityX: Float,
            velocityY: Float
        ): Boolean {
            if (isSelecting) return false
            val active = session ?: return false
            if (active.buffer.usingAltScreen) {
                val isScrollUp = velocityY > 0
                val steps = (kotlin.math.abs(velocityY) / 350f).toInt().coerceIn(1, 6)
                val grid = screenPosToGrid(e2.x, e2.y)
                val col1Based = (grid.col + 1).coerceIn(1, active.buffer.cols)
                val row1Based = (grid.vRow + 1).coerceIn(1, active.buffer.rows)

                if (active.buffer.mouseTracking) {
                    val code = if (isScrollUp) 64 else 65
                    val seq = if (active.buffer.mouseTrackingSgr) {
                        "\u001B[<$code;$col1Based;${row1Based}M"
                    } else {
                        "\u001B[M" + (32 + code).toChar() + (32 + col1Based).toChar() + (32 + row1Based).toChar()
                    }
                    val bytes = seq.toByteArray(Charsets.US_ASCII)
                    repeat(steps) {
                        active.write(bytes)
                    }
                } else {
                    val keySeq = if (isScrollUp) {
                        if (active.buffer.applicationCursorKeys) "\u001BOA" else "\u001B[A"
                    } else {
                        if (active.buffer.applicationCursorKeys) "\u001BOB" else "\u001B[B"
                    }
                    val bytes = keySeq.toByteArray(Charsets.US_ASCII)
                    repeat(steps) {
                        active.write(bytes)
                    }
                }
                return true
            }

            hideCursorPill()
            triggerScrollbar()

            val maxY = (active.buffer.scrollbackSize * lineHeight).toInt()
            val curY = ((active.buffer.scrollbackSize - scrollOffsetRows) * lineHeight).toInt()
            scroller.fling(0, curY, 0, (-velocityY).toInt(), 0, 0, 0, maxY)
            postInvalidateOnAnimation()
            return true
        }
    })

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            hideCursorPill()
            val next = (fontSizeSp * detector.scaleFactor).coerceIn(9f, 28f)
            if (abs(next - fontSizeSp) > 0.1f) {
                fontSizeSp = next
                onFontSizeChanged?.invoke(next)
            }
            return true
        }
    })

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            defaultFocusHighlightEnabled = false
        }
        updateFontMetrics()
    }

    fun attachSession(newSession: TerminalSession?) {
        if (session?.id != newSession?.id) {
            clearSelection()
            hideCursorPill()
            session = newSession
            scrollOffsetRows = 0
            recalculateGridSize()
            invalidate()
        }
    }

    fun setTheme(newTheme: TerminalTheme) {
        if (theme != newTheme) {
            theme = newTheme
            invalidate()
        }
    }

    fun setFontSize(sp: Float) {
        fontSizeSp = sp
    }

    fun updateStickyModifiers(ctrl: Boolean, alt: Boolean, onConsumed: () -> Unit) {
        stickyCtrl = ctrl
        stickyAlt = alt
        onModifiersConsumed = onConsumed
    }

    fun setCallbacks(
        onFontChanged: (Float) -> Unit,
        onMeasuredGrid: (rows: Int, cols: Int) -> Unit,
        onNextTab: (() -> Unit)? = null,
        onPrevTab: (() -> Unit)? = null,
        onScrollOffsetChanged: ((Int) -> Unit)? = null
    ) {
        onFontSizeChanged = onFontChanged
        onGridReady = onMeasuredGrid
        onNextTabCallback = onNextTab
        onPrevTabCallback = onPrevTab
        onScrollOffsetChangedCallback = onScrollOffsetChanged
    }

    fun notifyFrameUpdate() {
        if (scrollOffsetRows > 0) {
            val maxSb = session?.buffer?.scrollbackSize ?: 0
            scrollOffsetRows = scrollOffsetRows.coerceIn(0, maxSb)
        }
        postInvalidateOnAnimation()
    }

    fun scrollToBottom() {
        if (scrollOffsetRows != 0) {
            scrollOffsetRows = 0
            invalidate()
        }
    }

    fun currentGhostSuffix(): String? {
        val active = session ?: return null
        if (scrollOffsetRows != 0 || active.buffer.usingAltScreen) return null
        val prompt = active.currentPromptState() ?: return null
        if (!prompt.cursorAtEnd || prompt.input.isEmpty()) return null
        return active.historyStore?.findGhostSuffix(prompt.input)
    }

    fun acceptGhostSuggestion(): Boolean {
        val suffix = currentGhostSuffix() ?: return false
        session?.writeText(suffix)
        scrollToBottom()
        return true
    }

    // --- Floating Cursor Paste Pill & Touch Positioning ---

    private fun hasClipboardText(): Boolean {
        return try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.hasPrimaryClip()
        } catch (e: Exception) {
            false
        }
    }

    private fun showCursorPill() {
        cursorPillVisible = true
        removeCallbacks(pillHideRunnable)
        postDelayed(pillHideRunnable, 5000)
        invalidate()
    }

    private fun hideCursorPill() {
        if (cursorPillVisible) {
            cursorPillVisible = false
            removeCallbacks(pillHideRunnable)
            invalidate()
        }
    }

    private fun tryMovePromptCursor(touchCol: Int): Boolean {
        val active = session ?: return false
        if (active.buffer.usingAltScreen || scrollOffsetRows != 0) return false
        val prompt = active.currentPromptState() ?: return false

        val promptStart = prompt.promptStartCol
        val inputLen = prompt.input.length
        val targetOffset = (touchCol - promptStart).coerceIn(0, inputLen)
        val currentOffset = (prompt.cursorCol - promptStart).coerceIn(0, inputLen)
        val delta = targetOffset - currentOffset

        if (delta < 0) {
            val leftKeys = "\u001B[D".repeat(-delta)
            active.writeText(leftKeys)
            return true
        } else if (delta > 0) {
            val rightKeys = "\u001B[C".repeat(delta)
            active.writeText(rightKeys)
            return true
        }
        return false
    }

    fun pasteFromClipboard() {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip
        val text = clip?.getItemAt(0)?.coerceToText(context)?.toString()
        if (!text.isNullOrEmpty()) {
            val active = session ?: return
            if (active.buffer.bracketedPasteMode) {
                active.writeText("\u001B[200~$text\u001B[201~")
            } else {
                active.writeText(text)
            }
            scrollToBottom()
        } else {
            Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
        }
    }

    fun copySelectedText() {
        val text = getSelectedText()
        if (text.isNotEmpty()) {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Terminal", text))
            Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
        }
    }

    fun getSelectedText(): String {
        val start = selectionStart ?: return ""
        val end = selectionEnd ?: return ""
        val minPos = minOf(start, end)
        val maxPos = maxOf(start, end)
        return session?.buffer?.getSelectedText(minPos.vRow, minPos.col, maxPos.vRow, maxPos.col) ?: ""
    }

    fun selectAllBuffer() {
        val active = session ?: return
        val total = active.buffer.totalVirtualRows()
        if (total > 0) {
            selectionStart = GridPos(0, 0)
            selectionEnd = GridPos(total - 1, active.buffer.cols - 1)
            isSelecting = true
            invalidate()
        }
    }

    fun clearSelection() {
        selectionStart = null
        selectionEnd = null
        isSelecting = false
        dragMode = DragMode.NONE
        actionItemTargets.clear()
        invalidate()
    }

    private fun startSelection(startVRow: Int, startCol: Int, endVRow: Int, endCol: Int) {
        hideCursorPill()
        val total = session?.buffer?.totalVirtualRows() ?: return
        val cols = session?.buffer?.cols ?: return
        selectionStart = GridPos(startVRow.coerceIn(0, total - 1), startCol.coerceIn(0, cols - 1))
        selectionEnd = GridPos(endVRow.coerceIn(0, total - 1), endCol.coerceIn(0, cols - 1))
        isSelecting = true
        dragMode = DragMode.NONE
        invalidate()
    }

    private fun extractUrl(text: String): String? {
        val regex = Regex("https?://[^\\s\"'<>]+")
        return regex.find(text)?.value
    }

    private fun shareSelectedText() {
        val text = getSelectedText()
        if (text.isNotEmpty()) {
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            context.startActivity(
                Intent.createChooser(share, "Share Text").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    private fun openSelectedUrl() {
        val url = extractUrl(getSelectedText())
        if (url != null) {
            try {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            } catch (e: Exception) {
                Toast.makeText(context, "Could not open link", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun screenToVirtualRow(screenRow: Int): Int {
        val sbSize = session?.buffer?.scrollbackSize ?: 0
        return (sbSize - scrollOffsetRows) + screenRow
    }

    private fun virtualToScreenRow(vRow: Int): Int {
        val sbSize = session?.buffer?.scrollbackSize ?: 0
        return vRow - (sbSize - scrollOffsetRows)
    }

    private fun screenPosToGrid(x: Float, y: Float): GridPos {
        val c = ((x - paddingLeft) / charWidth).toInt().coerceIn(0, lastGridCols - 1)
        val r = ((y - paddingTop) / lineHeight).toInt().coerceIn(0, lastGridRows - 1)
        return GridPos(screenToVirtualRow(r), c)
    }

    private fun triggerScrollbar() {
        scrollbarAlpha = 190
        removeCallbacks(scrollbarFadeRunnable)
        postDelayed(scrollbarFadeRunnable, 1500)
    }

    private fun updateFontMetrics() {
        val px = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            fontSizeSp,
            resources.displayMetrics
        )
        textPaint.textSize = px
        val fm = textPaint.fontMetrics
        charWidth = max(6f, textPaint.measureText("M"))
        lineHeight = max(14f, floor(fm.descent - fm.ascent + fm.leading + 5f))
        baselineOffset = -fm.ascent + 1.5f
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recalculateGridSize()
    }

    private fun recalculateGridSize() {
        val padH = paddingLeft + paddingRight
        val padV = paddingTop + paddingBottom
        val usableW = max(1f, (width - padH).toFloat())
        val usableH = max(1f, (height - padV).toFloat())
        if (width <= 0 || height <= 0) return

        val cols = max(10, (usableW / charWidth).toInt())
        val rows = max(4, (usableH / lineHeight).toInt())
        lastGridRows = rows
        lastGridCols = cols
        onGridReady?.invoke(rows, cols)
        val buf = session?.buffer
        if (buf != null && (buf.rows != rows || buf.cols != cols)) {
            session?.resize(rows, cols)
        }
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            val active = session ?: return
            val sbSize = active.buffer.scrollbackSize
            val rowFromTop = (scroller.currY / lineHeight).roundToInt()
            scrollOffsetRows = (sbSize - rowFromTop).coerceIn(0, sbSize)
            postInvalidateOnAnimation()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(theme.background)
        val active = session ?: return

        val snapshot = active.buffer.snapshot(scrollOffsetRows)
        val leftPad = paddingLeft.toFloat()
        val topPad = paddingTop.toFloat()
        val rightPad = paddingRight.toFloat()
        val sbSize = snapshot.scrollbackSize

        // Precalculate selection bounds in virtual row indices
        val selMin = if (isSelecting && selectionStart != null && selectionEnd != null) minOf(selectionStart!!, selectionEnd!!) else null
        val selMax = if (isSelecting && selectionStart != null && selectionEnd != null) maxOf(selectionStart!!, selectionEnd!!) else null

        // Neutral dark grey selection color from theme (normal Android app style)
        selectionPaint.color = if (theme.selection != 0) theme.selection else Color.argb(85, 63, 63, 70)

        for (r in 0 until snapshot.rows) {
            val row = snapshot.lines[r]
            val yTop = topPad + r * lineHeight
            val yBaseline = yTop + baselineOffset
            val vRow = (sbSize - scrollOffsetRows) + r
            val rowLastCol = row.lastNonSpaceCol()

            for (c in 0 until snapshot.cols) {
                val style = row.styles[c]
                val inverse = (style and CellStyle.INVERSE) != 0
                var fg = TerminalThemes.resolveColor(row.fgColors[c], isForeground = true, theme = theme)
                var bg = TerminalThemes.resolveColor(row.bgColors[c], isForeground = false, theme = theme)
                if (inverse) {
                    val tmp = fg
                    fg = bg
                    bg = tmp
                }

                val isCursorCell = snapshot.cursorVisible && r == snapshot.cursorRow && c == snapshot.cursorCol
                val xLeft = leftPad + c * charWidth

                if (bg != theme.background) {
                    bgPaint.color = bg
                    canvas.drawRect(xLeft, yTop, xLeft + charWidth + 0.5f, yTop + lineHeight, bgPaint)
                }

                // Draw text selection highlight - only over actual text content
                if (selMin != null && selMax != null) {
                    val inRange = when {
                        vRow in (selMin.vRow + 1) until selMax.vRow -> c <= rowLastCol
                        vRow == selMin.vRow && vRow == selMax.vRow -> c in selMin.col..selMax.col
                        vRow == selMin.vRow -> c in selMin.col..max(selMin.col, rowLastCol)
                        vRow == selMax.vRow -> c <= selMax.col
                        else -> false
                    }
                    if (inRange) {
                        canvas.drawRect(xLeft, yTop, xLeft + charWidth + 0.5f, yTop + lineHeight, selectionPaint)
                    }
                }

                if (isCursorCell) {
                    cursorPaint.color = theme.cursor
                    if (active.buffer.usingAltScreen) {
                        canvas.drawRect(xLeft, yTop, xLeft + charWidth, yTop + lineHeight, cursorPaint)
                        fg = theme.background
                    } else {
                        val barWidth = max(3f, charWidth * 0.18f)
                        canvas.drawRoundRect(
                            xLeft,
                            yTop + 2f,
                            xLeft + barWidth,
                            yTop + lineHeight - 2f,
                            2f,
                            2f,
                            cursorPaint
                        )
                    }
                }

                val cp = row.chars[c]
                if (cp > ' '.code) {
                    textPaint.color = fg
                    textPaint.isFakeBoldText = (style and CellStyle.BOLD) != 0
                    textPaint.textSkewX = if ((style and CellStyle.ITALIC) != 0) -0.22f else 0f
                    if ((style and CellStyle.DIM) != 0) {
                        textPaint.alpha = 160
                    } else {
                        textPaint.alpha = 255
                    }

                    val count = Character.toChars(cp, singleCharBuf, 0)
                    canvas.drawText(singleCharBuf, 0, count, xLeft, yBaseline, textPaint)
                }

                if ((style and CellStyle.UNDERLINE) != 0) {
                    linePaint.color = fg
                    linePaint.strokeWidth = max(1f, lineHeight * 0.06f)
                    val uy = yBaseline + lineHeight * 0.08f
                    canvas.drawLine(xLeft, uy, xLeft + charWidth, uy, linePaint)
                }

                if ((style and CellStyle.STRIKETHROUGH) != 0) {
                    linePaint.color = fg
                    linePaint.strokeWidth = max(1f, lineHeight * 0.06f)
                    val sy = yTop + lineHeight * 0.5f
                    canvas.drawLine(xLeft, sy, xLeft + charWidth, sy, linePaint)
                }
            }
        }

        // Draw selection teardrop handles and floating action bar
        if (isSelecting && selMin != null && selMax != null) {
            handlePaint.color = Color.rgb(195, 198, 205) // Clean grey Android handle style
            val handleRadius = max(9f, charWidth * 0.65f)

            // Start handle
            val sScreen = virtualToScreenRow(selMin.vRow)
            if (sScreen in 0 until snapshot.rows) {
                val hx = leftPad + selMin.col * charWidth
                val hy = topPad + (sScreen + 1) * lineHeight
                canvas.drawCircle(hx - handleRadius * 0.6f, hy + handleRadius * 0.7f, handleRadius, handlePaint)
                handlePinPath.reset()
                handlePinPath.moveTo(hx, hy)
                handlePinPath.lineTo(hx - handleRadius * 1.2f, hy + handleRadius * 0.8f)
                handlePinPath.lineTo(hx, hy + handleRadius * 1.4f)
                handlePinPath.close()
                canvas.drawPath(handlePinPath, handlePaint)
            }

            // End handle
            val eScreen = virtualToScreenRow(selMax.vRow)
            if (eScreen in 0 until snapshot.rows) {
                val hx = leftPad + (selMax.col + 1) * charWidth
                val hy = topPad + (eScreen + 1) * lineHeight
                canvas.drawCircle(hx + handleRadius * 0.6f, hy + handleRadius * 0.7f, handleRadius, handlePaint)
                handlePinPath.reset()
                handlePinPath.moveTo(hx, hy)
                handlePinPath.lineTo(hx + handleRadius * 1.2f, hy + handleRadius * 0.8f)
                handlePinPath.lineTo(hx, hy + handleRadius * 1.4f)
                handlePinPath.close()
                canvas.drawPath(handlePinPath, handlePaint)
            }

            // Draw clean floating action bar directly inside terminal view
            drawFloatingActionBar(canvas, snapshot, selMin, selMax, leftPad, topPad)
        }

        // Draw ghost autosuggestion text
        val ghost = currentGhostSuffix()
        if (!ghost.isNullOrEmpty() && snapshot.cursorRow in 0 until snapshot.rows) {
            val yBaseline = topPad + snapshot.cursorRow * lineHeight + baselineOffset
            textPaint.color = theme.foreground
            textPaint.alpha = 105
            textPaint.isFakeBoldText = false
            textPaint.textSkewX = -0.20f
            var col = snapshot.cursorCol
            for (ch in ghost) {
                if (col >= snapshot.cols) break
                val xLeft = leftPad + col * charWidth
                singleCharBuf[0] = ch
                canvas.drawText(singleCharBuf, 0, 1, xLeft, yBaseline, textPaint)
                col++
            }
            textPaint.alpha = 255
            textPaint.textSkewX = 0f
        }

        // Draw floating cursor teardrop handle and normal grey Android "Paste" pill
        if (!isSelecting && cursorPillVisible && snapshot.cursorVisible && snapshot.cursorRow in 0 until snapshot.rows) {
            val density = resources.displayMetrics.density
            val cx = leftPad + snapshot.cursorCol * charWidth
            val cy = topPad + snapshot.cursorRow * lineHeight

            // Teardrop pin below cursor - clean grey Android handle style
            val pinRadius = max(6f, charWidth * 0.45f)
            val pinX = cx + charWidth * 0.18f
            val pinY = cy + lineHeight
            handlePaint.color = Color.rgb(195, 198, 205)
            canvas.drawCircle(pinX, pinY + pinRadius, pinRadius, handlePaint)

            // Pill dimensions - normal grey Android capsule
            val pillH = 36f * density
            pillTextPaint.textSize = 13.5f * density
            val textToDraw = "Paste"
            val textWidth = pillTextPaint.measureText(textToDraw)
            val pillW = textWidth + 28f * density

            val pillLeft = (pinX - pillW / 2f).coerceIn(leftPad + 4f, width - rightPad - pillW - 4f)
            // Prefer placing directly below teardrop pin in open terminal space; flip above if near bottom
            var pillTop = pinY + pinRadius * 2f + 6f * density
            if (pillTop + pillH > height - paddingBottom - 8f) {
                pillTop = (cy - pillH - 6f * density).coerceAtLeast(topPad + 4f)
            }
            cursorPillRect.set(pillLeft, pillTop, pillLeft + pillW, pillTop + pillH)

            // Draw normal grey Android pill background & border (#2C2D30 & #414348)
            pillBgPaint.color = Color.rgb(44, 45, 48)
            canvas.drawRoundRect(cursorPillRect, pillH / 2f, pillH / 2f, pillBgPaint)

            pillBorderPaint.color = Color.rgb(65, 67, 72)
            pillBorderPaint.strokeWidth = 1.2f * density
            canvas.drawRoundRect(cursorPillRect, pillH / 2f, pillH / 2f, pillBorderPaint)

            // Crisp white text #F0F0F3
            pillTextPaint.color = Color.rgb(240, 240, 243)
            val textX = cursorPillRect.centerX() - textWidth / 2f
            val textY = cursorPillRect.centerY() - (pillTextPaint.descent() + pillTextPaint.ascent()) / 2f
            canvas.drawText(textToDraw, textX, textY, pillTextPaint)
        }

        // Draw fast scrollbar on right edge
        if (sbSize > 0 && scrollbarAlpha > 0) {
            scrollbarPaint.color = theme.accent
            scrollbarPaint.alpha = scrollbarAlpha
            val trackH = height - topPad - paddingBottom
            val totalRows = sbSize + snapshot.rows
            val thumbH = max(32f, trackH * (snapshot.rows.toFloat() / totalRows))
            val progress = (sbSize - scrollOffsetRows).toFloat() / sbSize
            val thumbTop = topPad + progress * (trackH - thumbH)
            val barW = 4f
            val barRight = width - 3f
            canvas.drawRoundRect(barRight - barW, thumbTop, barRight, thumbTop + thumbH, 2f, 2f, scrollbarPaint)
        }
    }

    private fun drawFloatingActionBar(
        canvas: Canvas,
        snapshot: com.terminal4android.terminal.TerminalBuffer.Snapshot,
        selMin: GridPos,
        selMax: GridPos,
        leftPad: Float,
        topPad: Float
    ) {
        actionItemTargets.clear()

        val selectedText = getSelectedText()
        val hasUrl = extractUrl(selectedText) != null
        val items = mutableListOf(ActionItem.COPY, ActionItem.PASTE, ActionItem.SELECT_ALL, ActionItem.SHARE)
        if (hasUrl) {
            items.add(ActionItem.OPEN_LINK)
        }

        val sScreen = virtualToScreenRow(selMin.vRow)
        val eScreen = virtualToScreenRow(selMax.vRow)

        val density = resources.displayMetrics.density
        val barH = 38f * density
        val cornerRadius = barH / 2f
        val itemPadH = 14f * density
        barTextPaint.textSize = 13.5f * density
        barTextPaint.color = Color.rgb(240, 240, 243) // Crisp white/light-grey text
        barTextPaint.typeface = Typeface.DEFAULT_BOLD

        var totalW = 0f
        val itemWidths = items.map { item ->
            val w = barTextPaint.measureText(item.title) + itemPadH * 2f
            totalW += w
            w
        }

        // Anchor bar: if selection starts at row 0, place BELOW the selection; otherwise place ABOVE
        val topAnchorRow = sScreen.coerceIn(0, snapshot.rows - 1)
        val anchorX = leftPad + selMin.col * charWidth
        val barLeft = (anchorX - totalW * 0.3f).coerceIn(leftPad + 8f, width - paddingRight - totalW - 8f)
        var barTop = topPad + topAnchorRow * lineHeight - barH - 14f * density

        if (topAnchorRow <= 0 || barTop < topPad + 6f) {
            // Place below end handle
            val bottomAnchorRow = eScreen.coerceIn(0, snapshot.rows - 1)
            barTop = topPad + (bottomAnchorRow + 1) * lineHeight + 20f * density
        }
        if (barTop + barH > height - paddingBottom - 6f) {
            barTop = (topPad + topAnchorRow * lineHeight - barH - 12f * density).coerceAtLeast(topPad + 6f)
        }

        floatingBarRect.set(barLeft, barTop, barLeft + totalW, barTop + barH)

        // Draw bar background & rounded capsule border - normal grey Android app style (#2C2D30 & #414348)
        barBgPaint.color = Color.rgb(44, 45, 48)
        canvas.drawRoundRect(floatingBarRect, cornerRadius, cornerRadius, barBgPaint)

        barBorderPaint.color = Color.rgb(65, 67, 72)
        barBorderPaint.strokeWidth = 1.2f * density
        canvas.drawRoundRect(floatingBarRect, cornerRadius, cornerRadius, barBorderPaint)

        // Draw items
        var curX = barLeft
        barDividerPaint.color = Color.argb(45, 255, 255, 255)

        for (i in items.indices) {
            val item = items[i]
            val w = itemWidths[i]
            val itemRect = RectF(curX, barTop, curX + w, barTop + barH)
            actionItemTargets.add(ActionItemTarget(item, itemRect))

            val tWidth = barTextPaint.measureText(item.title)
            val tX = curX + (w - tWidth) / 2f
            val tY = barTop + barH / 2f - (barTextPaint.descent() + barTextPaint.ascent()) / 2f

            canvas.drawText(item.title, tX, tY, barTextPaint)

            if (i < items.size - 1) {
                val divX = curX + w
                canvas.drawLine(divX, barTop + 8f * density, divX, barTop + barH - 8f * density, barDividerPaint)
            }
            curX += w
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Handle 3-Finger horizontal swipe for tab switching
        if (event.pointerCount == 3) {
            val avgX = (event.getX(0) + event.getX(1) + event.getX(2)) / 3f
            when (event.actionMasked) {
                MotionEvent.ACTION_POINTER_DOWN -> {
                    threeFingerStartX = avgX
                    threeFingerSwiped = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!threeFingerSwiped) {
                        val dx = avgX - threeFingerStartX
                        val threshold = 70f
                        if (dx > threshold) {
                            threeFingerSwiped = true
                            onPrevTabCallback?.invoke()
                            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        } else if (dx < -threshold) {
                            threeFingerSwiped = true
                            onNextTabCallback?.invoke()
                            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        }
                    }
                }
            }
            return true
        }

        // Handle 2-Finger tap for quick paste
        if (event.pointerCount == 2) {
            when (event.actionMasked) {
                MotionEvent.ACTION_POINTER_DOWN -> {
                    twoFingerDownTime = System.currentTimeMillis()
                    twoFingerStartX = (event.getX(0) + event.getX(1)) / 2f
                    twoFingerStartY = (event.getY(0) + event.getY(1)) / 2f
                    isTwoFingerTapCandidate = true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (isTwoFingerTapCandidate && (System.currentTimeMillis() - twoFingerDownTime < 350)) {
                        val curMidX = (event.getX(0) + event.getX(1)) / 2f
                        val curMidY = (event.getY(0) + event.getY(1)) / 2f
                        if (hypot(curMidX - twoFingerStartX, curMidY - twoFingerStartY) < 40f) {
                            pasteFromClipboard()
                            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            Toast.makeText(context, "Pasted", Toast.LENGTH_SHORT).show()
                            isTwoFingerTapCandidate = false
                        }
                    }
                }
            }
        }

        // Consume any touch events belonging to an in-progress floating bar or cursor pill click
        if (isClickingCursorPill) {
            when (event.actionMasked) {
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isClickingCursorPill = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
                MotionEvent.ACTION_MOVE -> return true
            }
        }

        if (isClickingFloatingBar) {
            when (event.actionMasked) {
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isClickingFloatingBar = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
                MotionEvent.ACTION_MOVE -> return true
            }
        }

        // Check if tapping on the floating action bar
        if (isSelecting && event.actionMasked == MotionEvent.ACTION_DOWN) {
            val density = resources.displayMetrics.density
            val barHitRect = RectF(floatingBarRect).apply { inset(-8f * density, -8f * density) }
            if (barHitRect.contains(event.x, event.y)) {
                isClickingFloatingBar = true
                parent?.requestDisallowInterceptTouchEvent(true)
                for (target in actionItemTargets) {
                    val targetHitRect = RectF(target.rect).apply { inset(-4f * density, -4f * density) }
                    if (targetHitRect.contains(event.x, event.y)) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        when (target.item) {
                            ActionItem.COPY -> {
                                copySelectedText()
                                clearSelection()
                            }
                            ActionItem.PASTE -> {
                                pasteFromClipboard()
                                clearSelection()
                            }
                            ActionItem.SELECT_ALL -> {
                                selectAllBuffer()
                            }
                            ActionItem.SHARE -> {
                                shareSelectedText()
                                clearSelection()
                            }
                            ActionItem.OPEN_LINK -> {
                                openSelectedUrl()
                                clearSelection()
                            }
                        }
                        break
                    }
                }
                return true
            }
        }

        // Check if tapping directly on the floating "Paste" pill
        if (cursorPillVisible && event.actionMasked == MotionEvent.ACTION_DOWN) {
            val density = resources.displayMetrics.density
            val pillHitRect = RectF(cursorPillRect).apply { inset(-10f * density, -10f * density) }
            if (pillHitRect.contains(event.x, event.y)) {
                isClickingCursorPill = true
                parent?.requestDisallowInterceptTouchEvent(true)
                pasteFromClipboard()
                hideCursorPill()
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                return true
            }
        }

        // Selection handle dragging & fast scroll
        val selMin = if (isSelecting && selectionStart != null && selectionEnd != null) minOf(selectionStart!!, selectionEnd!!) else null
        val selMax = if (isSelecting && selectionStart != null && selectionEnd != null) maxOf(selectionStart!!, selectionEnd!!) else null

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Triple-tap detection
                val now = System.currentTimeMillis()
                if (now - lastTapTime < 400 && hypot(event.x - lastTapX, event.y - lastTapY) < 40f) {
                    tapCount++
                } else {
                    tapCount = 1
                }
                lastTapTime = now
                lastTapX = event.x
                lastTapY = event.y

                if (tapCount == 3) {
                    tapCount = 0
                    val grid = screenPosToGrid(event.x, event.y)
                    val active = session
                    if (active != null) {
                        val (lStart, lEnd) = active.buffer.getLineBoundaries(grid.vRow)
                        startSelection(grid.vRow, lStart, grid.vRow, lEnd)
                        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        return true
                    }
                }

                // Check handle grab ONLY when selection already exists
                if (isSelecting && selMin != null && selMax != null) {
                    val handleRadius = max(32f, charWidth * 2f)
                    val sScreen = virtualToScreenRow(selMin.vRow)
                    val eScreen = virtualToScreenRow(selMax.vRow)
                    val startHx = paddingLeft + selMin.col * charWidth
                    val startHy = paddingTop + (sScreen + 1) * lineHeight
                    val endHx = paddingLeft + (selMax.col + 1) * charWidth
                    val endHy = paddingTop + (eScreen + 1) * lineHeight

                    if (hypot(event.x - startHx, event.y - startHy) <= handleRadius) {
                        dragMode = DragMode.START_HANDLE
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                    if (hypot(event.x - endHx, event.y - endHy) <= handleRadius) {
                        dragMode = DragMode.END_HANDLE
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                }

                // Check fast scrollbar grab on extreme right edge (scaled for touch targets)
                val sbSize = session?.buffer?.scrollbackSize ?: 0
                val scrollbarHitWidth = 24f * resources.displayMetrics.density
                if (sbSize > 0 && event.x >= width - scrollbarHitWidth) {
                    dragMode = DragMode.FAST_SCROLL
                    triggerScrollbar()
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (dragMode == DragMode.START_HANDLE) {
                    val grid = screenPosToGrid(event.x, event.y)
                    if (grid != selectionStart) {
                        selectionStart = grid
                        invalidate()
                    }
                    return true
                }
                if (dragMode == DragMode.END_HANDLE) {
                    val grid = screenPosToGrid(event.x, event.y)
                    if (grid != selectionEnd) {
                        selectionEnd = grid
                        invalidate()
                    }
                    return true
                }
                if (dragMode == DragMode.FAST_SCROLL) {
                    val sbSize = session?.buffer?.scrollbackSize ?: 0
                    if (sbSize > 0) {
                        val progress = ((event.y - paddingTop) / (height - paddingTop - paddingBottom)).coerceIn(0f, 1f)
                        scrollOffsetRows = ((1f - progress) * sbSize).roundToInt().coerceIn(0, sbSize)
                        triggerScrollbar()
                        invalidate()
                    }
                    return true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragMode != DragMode.NONE) {
                    dragMode = DragMode.NONE
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
            }
        }

        var handled = scaleDetector.onTouchEvent(event)
        if (!scaleDetector.isInProgress) {
            handled = gestureDetector.onTouchEvent(event) || handled
        }
        return handled || super.onTouchEvent(event)
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_NULL
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_NONE
        return TerminalInputConnection(this)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        hideCursorPill()
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            return super.onKeyDown(keyCode, event)
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            val active = session ?: return super.onKeyDown(keyCode, event)
            val ctrl = event.isCtrlPressed || stickyCtrl
            val alt = event.isAltPressed || stickyAlt
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && !ctrl && !alt && acceptGhostSuggestion()) {
                return true
            }
            val encoded = KeyEncoder.encodeAndroidKey(
                keyCode = keyCode,
                unicodeChar = event.unicodeChar,
                ctrl = ctrl,
                alt = alt,
                appCursorKeys = active.buffer.applicationCursorKeys
            )
            if (encoded != null) {
                active.write(encoded)
                scrollToBottom()
                if (stickyCtrl || stickyAlt) onModifiersConsumed?.invoke()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    fun sendImeText(text: CharSequence) {
        hideCursorPill()
        val active = session ?: return
        if (text.isEmpty()) return
        scrollToBottom()
        if (stickyCtrl || stickyAlt) {
            for (ch in text) {
                active.write(KeyEncoder.encodeChar(ch, stickyCtrl, stickyAlt))
            }
            onModifiersConsumed?.invoke()
        } else {
            active.writeText(text.toString())
        }
    }

    private inner class TerminalInputConnection(targetView: View) : BaseInputConnection(targetView, false) {
        private var lastComposing: String = ""

        private fun applyComposingReplace(newText: String, clearAfter: Boolean) {
            var common = 0
            val minLen = minOf(lastComposing.length, newText.length)
            while (common < minLen && lastComposing[common] == newText[common]) {
                common++
            }
            val deleteCount = lastComposing.length - common
            if (deleteCount > 0) {
                val active = session
                repeat(deleteCount) { active?.write(byteArrayOf(0x7F)) }
            }
            if (common < newText.length) {
                sendImeText(newText.substring(common))
            }
            lastComposing = if (clearAfter) "" else newText
        }

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            val value = text?.toString().orEmpty()
            if (lastComposing.isNotEmpty()) {
                applyComposingReplace(value, clearAfter = true)
            } else if (value.isNotEmpty()) {
                sendImeText(value)
            }
            return true
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            applyComposingReplace(text?.toString().orEmpty(), clearAfter = false)
            return true
        }

        override fun finishComposingText(): Boolean {
            lastComposing = ""
            return true
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            lastComposing = ""
            val active = session ?: return true
            repeat(beforeLength.coerceAtLeast(1)) {
                active.write(byteArrayOf(0x7F))
            }
            scrollToBottom()
            return true
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            if (event.action == KeyEvent.ACTION_DOWN) {
                lastComposing = ""
                return onKeyDown(event.keyCode, event)
            }
            return super.sendKeyEvent(event)
        }

        override fun performEditorAction(actionCode: Int): Boolean {
            lastComposing = ""
            session?.write(byteArrayOf('\r'.code.toByte()))
            scrollToBottom()
            return true
        }
    }
}
