package com.benny.dustfiles

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.util.AttributeSet
import android.widget.EditText

/** EditText com números de linha na esquerda, fonte monoespaçada. */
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
        color = Color.parseColor("#121E33")
    }
    private val rect = Rect()
    private var gutterWidth = 0

    init {
        typeface = Typeface.MONOSPACE
        setHorizontallyScrolling(true)
        isHorizontalScrollBarEnabled = true
        isVerticalScrollBarEnabled = true
    }

    override fun onDraw(canvas: Canvas) {
        val lineCount = lineCount.coerceAtLeast(1)
        linePaint.textSize = textSize * 0.85f
        val digits = lineCount.toString().length.coerceAtLeast(2)
        gutterWidth = (linePaint.measureText("0".repeat(digits)) + 24).toInt()
        if (paddingLeft != gutterWidth + 12) {
            setPadding(gutterWidth + 12, paddingTop, paddingRight, paddingBottom)
        }

        val scrollX = scrollX
        canvas.drawRect(
            scrollX.toFloat(), scrollY.toFloat(),
            (scrollX + gutterWidth).toFloat(), (scrollY + height).toFloat(),
            gutterPaint
        )

        val firstLine = layout?.let { it.getLineForVertical(scrollY) } ?: 0
        val lastLine = layout?.let { it.getLineForVertical(scrollY + height) } ?: lineCount - 1
        for (i in firstLine..minOf(lastLine, lineCount - 1)) {
            val baseline = getLineBounds(i, rect)
            canvas.drawText(
                (i + 1).toString(),
                (scrollX + gutterWidth - 8).toFloat(),
                baseline.toFloat(),
                linePaint
            )
        }
        super.onDraw(canvas)
    }
}
