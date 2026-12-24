package com.benny.dustfiles

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.util.AttributeSet
import android.widget.EditText

/**
 * EditText de código: números de linha, guias de indentação verticais
 * discretas e quebra de linha opcional (wrap).
 */
class CodeEditText @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : EditText(context, attrs) {

    private val linePaint = Paint().apply {
        color = Color.parseColor("#5B7BA5")
        textAlign = Paint.Align.RIGHT
        typeface = Typeface.MONOSPACE
    }
    private val gutterPaint = Paint().apply {
        color = Color.parseColor("#0E1930")
    }
    private val guidePaint = Paint().apply {
        color = Color.parseColor("#22365C")
        strokeWidth = 1f
    }
    private val rect = Rect()
    private var gutterWidth = 0
    var wrapLines = false
        private set

    init {
        typeface = Typeface.MONOSPACE
        setHorizontallyScrolling(true)
        isHorizontalScrollBarEnabled = true
        isVerticalScrollBarEnabled = true
    }

    fun setWrap(wrap: Boolean) {
        wrapLines = wrap
        setHorizontallyScrolling(!wrap)
        isHorizontalScrollBarEnabled = !wrap
        requestLayout()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val layout = layout
        val totalLines = lineCount.coerceAtLeast(1)
        linePaint.textSize = textSize * 0.85f
        val digits = totalLines.toString().length.coerceAtLeast(2)
        gutterWidth = (linePaint.measureText("0".repeat(digits)) + 24).toInt()
        if (paddingLeft != gutterWidth + 12) {
            setPadding(gutterWidth + 12, paddingTop, paddingRight, paddingBottom)
        }

        // guias de indentação (atrás do texto)
        if (layout != null && text != null) {
            val charWidth = paint.measureText(" ")
            val first = layout.getLineForVertical(scrollY)
            val last = layout.getLineForVertical(scrollY + height)
            for (i in first..minOf(last, totalLines - 1)) {
                val start = layout.getLineStart(i)
                val end = layout.getLineEnd(i)
                var spaces = 0
                var j = start
                while (j < end && j < text.length && text[j] == ' ') {
                    spaces++
                    j++
                }
                if (spaces >= 2) {
                    val top = layout.getLineTop(i) + paddingTop
                    val bottom = layout.getLineBottom(i) + paddingTop
                    var level = 2
                    while (level <= spaces) {
                        val x = paddingLeft + (level - 2) * charWidth
                        canvas.drawLine(x, top.toFloat(), x, bottom.toFloat(), guidePaint)
                        level += 2
                    }
                }
            }
        }

        // calha dos números de linha
        canvas.drawRect(
            scrollX.toFloat(), scrollY.toFloat(),
            (scrollX + gutterWidth).toFloat(), (scrollY + height).toFloat(),
            gutterPaint
        )
        if (layout != null) {
            val firstLine = layout.getLineForVertical(scrollY)
            val lastLine = layout.getLineForVertical(scrollY + height)
            var lastNumberShown = -1
            for (i in firstLine..minOf(lastLine, totalLines - 1)) {
                // com wrap, só mostra o número na primeira linha visual do parágrafo
                val logical = if ((text?.length ?: 0) > 200_000) i + 1 else text?.let { t ->
                    val start = layout.getLineStart(i)
                    t.subSequence(0, start.coerceAtMost(t.length)).count { it == '\n' } + 1
                } ?: (i + 1)
                if (logical == lastNumberShown) continue
                lastNumberShown = logical
                val baseline = getLineBounds(i, rect)
                canvas.drawText(
                    logical.toString(),
                    (scrollX + gutterWidth - 8).toFloat(),
                    baseline.toFloat(),
                    linePaint
                )
            }
        }
        super.onDraw(canvas)
    }
}
