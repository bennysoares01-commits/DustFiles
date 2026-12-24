package com.benny.dustfiles

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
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

    // Cache de offsets de início de cada linha lógica (depois de cada '\n').
    // Reconstruído preguiçosamente no próximo draw depois de uma edição:
    // O(n) uma vez por edição, nunca por frame. Sem isso, desenhar o número
    // da linha no fim de arquivo gigante contava '\n' desde o início pra
    // cada linha visível, a cada frame — era o travamento no final.
    private var lineStarts: IntArray? = null
    private var lineStartsDirty = true
    var wrapLines = false
        private set

    init {
        typeface = Typeface.MONOSPACE
        setHorizontallyScrolling(true)
        isHorizontalScrollBarEnabled = true
        isVerticalScrollBarEnabled = true
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                lineStartsDirty = true
            }
        })
    }

    /** Linha lógica (1-based) do offset, por busca binária no cache. */
    fun logicalLineForOffset(offset: Int): Int {
        ensureLineStarts()
        val starts = lineStarts ?: return 1
        var lo = 0
        var hi = starts.size - 1
        var ans = 0
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            if (starts[mid] <= offset) {
                ans = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return ans + 1
    }

    private fun ensureLineStarts() {
        if (!lineStartsDirty && lineStarts != null) return
        val t = text
        if (t == null) {
            lineStarts = intArrayOf(0)
            lineStartsDirty = false
            return
        }
        var count = 1
        for (i in 0 until t.length) if (t[i] == '\n') count++
        val arr = IntArray(count)
        arr[0] = 0
        var idx = 1
        for (i in 0 until t.length) {
            if (t[i] == '\n' && idx < count) arr[idx++] = i + 1
        }
        lineStarts = arr
        lineStartsDirty = false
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
                // com wrap, só mostra o número na primeira linha visual do parágrafo;
                // linha lógica vem do cache (busca binária), sem contar desde o início
                val logical = logicalLineForOffset(layout.getLineStart(i))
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
