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
import android.util.TypedValue
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.EditText

/**
 * EditText de código: números de linha e guias de indentação verticais
 * discretas. Modos de exibição (controlados pela EditorActivity):
 * - "Caber na tela" (padrão v3.5): sem quebra visual e sem rolagem
 *   horizontal; a fonte diminui pra linha mais longa caber inteira.
 * - Quebra de linha (wrap): linha longa quebra na largura da tela.
 * - Livre/zoom manual: linha inteira, rolando pro lado se passar.
 * Pinça ajusta a fonte; toque duplo volta a caber na tela.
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

    // Modo "caber na tela": trava a rolagem horizontal em 0 enquanto a
    // linha mais longa couber; se passar (piso de fonte), libera o lado.
    var fitMode = true
    var fitOverflows = false

    /** Pinça: fator multiplicativo pra fonte. Toque duplo: voltar a caber. */
    var onPinchZoom: ((Float) -> Unit)? = null
    var onDoubleTapFit: (() -> Unit)? = null
    var onSizeChangedFit: (() -> Unit)? = null

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val f = detector.scaleFactor
                if (f > 0f && f != 1f) onPinchZoom?.invoke(f)
                return true
            }
        }
    )
    private val tapDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                onDoubleTapFit?.invoke()
                return true
            }
        }
    )

    init {
        typeface = Typeface.MONOSPACE
        // Padrão v3.5: caber na tela — sem quebra, linha inteira numa
        // linha só; a Activity reduz a fonte pra caber sem ir pro lado.
        setHorizontallyScrolling(true)
        isHorizontalScrollBarEnabled = false
        breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE
        hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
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

    /** Quantidade de linhas lógicas (parágrafos), não linhas visuais do wrap. */
    fun logicalLineCount(): Int {
        ensureLineStarts()
        return lineStarts?.size ?: 1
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
        isHorizontalScrollBarEnabled = !wrap && !fitMode
        if (wrap || (fitMode && !fitOverflows)) scrollTo(0, scrollY)
        requestLayout()
        invalidate()
    }

    /** Fonte em sp (zoom pinça/menu/caber na tela). */
    fun setFontSizeSp(sp: Float) {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
    }

    fun fontSizeSp(): Float =
        textSize / resources.displayMetrics.scaledDensity

    /** Largura atual da calha de números (px), pra conta do caber. */
    fun gutterWidthPx(): Int {
        linePaint.textSize = textSize * 0.85f
        val digits = logicalLineCount().toString().length.coerceAtLeast(2)
        return (linePaint.measureText("0".repeat(digits)) + 24).toInt()
    }

    /**
     * Linha mais longa do texto (tabs expandidos pra 4 espaços), numa
     * passada só sobre os caracteres — sem medir cada linha com Paint.
     * Retorna a linha (pra medir uma vez) e o comprimento expandido.
     * Linha absurda (>4000) volta truncada: já cai no piso de fonte.
     */
    fun longestLine(): Pair<String, Int> {
        // Pode rodar fora da thread principal em arquivo gigante:
        // qualquer corrida com edição devolve vazio e recalcula depois.
        return try {
            longestLineInner()
        } catch (e: Exception) {
            "" to 0
        }
    }

    private fun longestLineInner(): Pair<String, Int> {
        val t = text ?: return "" to 0
        var bestStart = 0
        var bestLen = 0
        var lineStart = 0
        var expanded = 0
        for (i in 0..t.length) {
            if (i == t.length || t[i] == '\n') {
                if (expanded > bestLen) {
                    bestLen = expanded
                    bestStart = lineStart
                }
                lineStart = i + 1
                expanded = 0
            } else if (t[i] == '\t') {
                expanded += 4 - (expanded % 4)
            } else {
                expanded++
            }
        }
        if (bestLen == 0) return "" to 0
        val end = minOf(t.length, bestStart + bestLen)
        val raw = t.subSequence(bestStart, end).toString()
            .substringBefore('\n')
        val expandedText = if (raw.contains('\t')) {
            val sb = StringBuilder()
            for (c in raw) {
                if (c == '\t') {
                    val n = 4 - (sb.length % 4)
                    repeat(n) { sb.append(' ') }
                } else sb.append(c)
            }
            sb.toString()
        } else raw
        return expandedText.take(4000) to bestLen
    }

    override fun scrollTo(x: Int, y: Int) {
        val clampedX = if (wrapLines || (fitMode && !fitOverflows)) 0 else x
        super.scrollTo(clampedX, y)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw && w > 0) onSizeChangedFit?.invoke()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        tapDetector.onTouchEvent(event)
        if (event.pointerCount >= 2) {
            // Pinça: consome o gesto pra não mover cursor/seleção junto.
            scaleDetector.onTouchEvent(event)
            return true
        }
        scaleDetector.onTouchEvent(event)
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val layout = layout
        val totalLines = lineCount.coerceAtLeast(1)
        linePaint.textSize = textSize * 0.85f
        val digits = logicalLineCount().toString().length.coerceAtLeast(2)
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
                // Continuação de linha quebrada não é indentação nova:
                // guia só na primeira linha visual do parágrafo.
                if (start > 0 && start <= text.length && text[start - 1] != '\n') continue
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
            for (i in firstLine..minOf(lastLine, totalLines - 1)) {
                // Com wrap, número só na primeira linha visual do parágrafo;
                // continuações ficam sem número. Linha lógica vem do cache
                // (busca binária), sem contar desde o início a cada frame.
                val start = layout.getLineStart(i)
                val t = text
                if (t != null && start > 0 && start <= t.length && t[start - 1] != '\n') continue
                val logical = logicalLineForOffset(start)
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
