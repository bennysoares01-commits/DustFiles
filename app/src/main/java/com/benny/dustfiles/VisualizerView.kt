package com.benny.dustfiles

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.audiofx.Visualizer
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Barras do visualizador de música (azul sobre preto).
 *
 * Modo real: usa android.media.audiofx.Visualizer na sessão de áudio
 * do player, o que exige a permissão RECORD_AUDIO concedida. Sem a
 * permissão, sem sessão ou se o aparelho recusar, cai para uma
 * animação aproximada sincronizada com tocar/pausar — nunca quebra.
 * Quem mostra a tela declara qual modo está ativo.
 */
class VisualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val barCount = 32
    private val levels = FloatArray(barCount) { 0.06f }
    private val targets = FloatArray(barCount) { 0.06f }
    private val phases = FloatArray(barCount) { index ->
        (index * 0.618f) % 1f * (PI.toFloat() * 2f)
    }
    private val speeds = FloatArray(barCount) { index ->
        1.6f + ((index * 37) % 10) * 0.28f
    }

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1E3355")
        strokeWidth = 2f
    }
    private val rect = RectF()

    private var visualizer: Visualizer? = null
    private var running = false
    private var playing = false
    private var startedAtMs = 0L

    /** true quando está reagindo ao áudio de verdade. */
    var isRealMode: Boolean = false
        private set

    /**
     * Começa a animar. Tenta o Visualizer do sistema na [sessionId];
     * retorna true se conseguiu (modo real), false no modo aproximado.
     */
    fun start(sessionId: Int): Boolean {
        stopVisualizerOnly()
        running = true
        startedAtMs = System.currentTimeMillis()
        isRealMode = tryStartReal(sessionId)
        postInvalidateOnAnimation()
        return isRealMode
    }

    fun stop() {
        running = false
        isRealMode = false
        stopVisualizerOnly()
        for (i in levels.indices) {
            levels[i] = 0.06f
            targets[i] = 0.06f
        }
        invalidate()
    }

    /** A animação aproximada (e o decaimento) segue tocar/pausar. */
    fun setPlaying(value: Boolean) {
        playing = value
        if (running) postInvalidateOnAnimation()
    }

    private fun tryStartReal(sessionId: Int): Boolean {
        if (sessionId == 0) return false
        return try {
            val viz = Visualizer(sessionId)
            val range = Visualizer.getCaptureSizeRange()
            viz.captureSize = range[0].coerceAtLeast(128)
            viz.setDataCaptureListener(
                object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(
                        visualizer: Visualizer?,
                        waveform: ByteArray?,
                        samplingRate: Int
                    ) {
                        if (waveform == null || waveform.isEmpty()) return
                        // Energia por trecho da onda vira altura da barra.
                        val chunk = max(1, waveform.size / barCount)
                        for (bar in 0 until barCount) {
                            var peak = 0f
                            val from = bar * chunk
                            val to = min(waveform.size, from + chunk)
                            for (i in from until to) {
                                val sample = abs(
                                    (waveform[i].toInt() and 0xFF) - 128
                                ) / 128f
                                if (sample > peak) peak = sample
                            }
                            targets[bar] = (0.08f + peak * 0.92f)
                                .coerceIn(0.06f, 1f)
                        }
                    }

                    override fun onFftDataCapture(
                        visualizer: Visualizer?,
                        fft: ByteArray?,
                        samplingRate: Int
                    ) {
                        // Só a onda é usada.
                    }
                },
                Visualizer.getMaxCaptureRate() / 2,
                true,
                false
            )
            viz.enabled = true
            visualizer = viz
            true
        } catch (e: Exception) {
            // Sem permissão/sessão/aparelho recusou: modo aproximado.
            stopVisualizerOnly()
            false
        }
    }

    private fun stopVisualizerOnly() {
        try {
            visualizer?.enabled = false
        } catch (e: Exception) {
        }
        try {
            visualizer?.release()
        } catch (e: Exception) {
        }
        visualizer = null
    }

    override fun onDetachedFromWindow() {
        // Não vaza o Visualizer do sistema se a tela sair.
        stopVisualizerOnly()
        isRealMode = false
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        updateLevels()

        val centerY = h / 2f
        val maxHalf = h * 0.34f
        val gap = w * 0.012f
        val barWidth = (w - gap * (barCount + 1)) / barCount
        val radius = barWidth / 2f

        canvas.drawLine(0f, centerY, w, centerY, linePaint)
        for (i in 0 until barCount) {
            val level = levels[i].coerceIn(0.04f, 1f)
            val half = max(barWidth * 0.55f, maxHalf * level)
            val left = gap + i * (barWidth + gap)
            barPaint.color = barColor(level)
            rect.set(left, centerY - half, left + barWidth, centerY + half)
            canvas.drawRoundRect(rect, radius, radius, barPaint)
        }

        if (running && isShown) {
            postInvalidateDelayed(33L)
        }
    }

    private fun updateLevels() {
        if (isRealMode) {
            for (i in levels.indices) {
                // Sobe rápido, desce suave; alvo decai sem dado novo.
                val target = if (playing) targets[i] else 0.06f
                levels[i] += (target - levels[i]) *
                    if (target > levels[i]) 0.55f else 0.18f
                targets[i] *= 0.94f
                if (targets[i] < 0.06f) targets[i] = 0.06f
            }
            return
        }
        // Aproximação: ondas combinadas, vivas tocando e murchando
        // até quase parar quando pausa.
        val elapsed = (System.currentTimeMillis() - startedAtMs) / 1000f
        for (i in levels.indices) {
            val wave = if (playing) {
                val a = sin(elapsed * speeds[i] + phases[i])
                val b = sin(elapsed * speeds[i] * 0.53f + phases[i] * 1.7f)
                val beat = sin(elapsed * 2.4f)
                (0.30f + 0.34f * abs(a) + 0.24f * abs(b) +
                    0.12f * max(0f, beat)).coerceIn(0.08f, 1f)
            } else {
                0.06f
            }
            levels[i] += (wave - levels[i]) * 0.22f
        }
    }

    /** Azul escuro embaixo, azul claro/ciano nas barras altas. */
    private fun barColor(level: Float): Int {
        val low = intArrayOf(0x1D, 0x4E, 0xD8)
        val high = intArrayOf(0x38, 0xBD, 0xF8)
        val t = level.coerceIn(0f, 1f)
        val r = (low[0] + (high[0] - low[0]) * t).toInt()
        val g = (low[1] + (high[1] - low[1]) * t).toInt()
        val b = (low[2] + (high[2] - low[2]) * t).toInt()
        return Color.rgb(r, g, b)
    }
}
