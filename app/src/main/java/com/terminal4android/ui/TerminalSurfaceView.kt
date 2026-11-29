package com.terminal4android.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.InputType
import android.util.TypedValue
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.OverScroller
import com.terminal4android.terminal.CellStyle
import com.terminal4android.terminal.KeyEncoder
import com.terminal4android.terminal.TerminalSession
import com.terminal4android.terminal.TerminalTheme
import com.terminal4android.terminal.TerminalThemes
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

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
    private var onLongPressTerminal: (() -> Unit)? = null
    private var onGridReady: ((rows: Int, cols: Int) -> Unit)? = null

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
    }
    private val bgPaint = Paint()
    private val cursorPaint = Paint()
    private val linePaint = Paint()

    private var charWidth: Float = 18f
    private var lineHeight: Float = 36f
    private var baselineOffset: Float = 28f

    private var scrollOffsetRows: Int = 0
    private var scrollAccumulatorPx: Float = 0f
    private val scroller = OverScroller(context)
    private val singleCharBuf = CharArray(2)

    private var lastGridRows: Int = 24
    private var lastGridCols: Int = 80

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            if (!scroller.isFinished) scroller.forceFinished(true)
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            requestFocus()
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(this@TerminalSurfaceView, InputMethodManager.SHOW_IMPLICIT)
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            onLongPressTerminal?.invoke()
        }

        override fun onScroll(
            e1: MotionEvent?,
            e2: MotionEvent,
            distanceX: Float,
            distanceY: Float
        ): Boolean {
            val active = session ?: return false
            if (active.buffer.usingAltScreen) return false
            scrollAccumulatorPx += distanceY
            val rowDelta = (scrollAccumulatorPx / lineHeight).toInt()
            if (rowDelta != 0) {
                scrollAccumulatorPx -= rowDelta * lineHeight
                // Swiping finger down (distanceY < 0) moves up into older scrollback
                scrollOffsetRows = (scrollOffsetRows - rowDelta).coerceIn(0, active.buffer.scrollbackSize)
                invalidate()
            }
            return true
        }

        override fun onFling(
            e1: MotionEvent?,
            e2: MotionEvent,
            velocityX: Float,
            velocityY: Float
        ): Boolean {
            val active = session ?: return false
            if (active.buffer.usingAltScreen) return false
            val maxY = (active.buffer.scrollbackSize * lineHeight).toInt()
            val curY = ((active.buffer.scrollbackSize - scrollOffsetRows) * lineHeight).toInt()
            scroller.fling(0, curY, 0, (-velocityY).toInt(), 0, 0, 0, maxY)
            postInvalidateOnAnimation()
            return true
        }
    })

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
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
        onLongPress: () -> Unit,
        onMeasuredGrid: (rows: Int, cols: Int) -> Unit
    ) {
        onFontSizeChanged = onFontChanged
        onLongPressTerminal = onLongPress
        onGridReady = onMeasuredGrid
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

        for (r in 0 until snapshot.rows) {
            val row = snapshot.lines[r]
            val yTop = topPad + r * lineHeight
            val yBaseline = yTop + baselineOffset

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

        // Draw inline zsh-autosuggestions style ghost text after cursor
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
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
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
