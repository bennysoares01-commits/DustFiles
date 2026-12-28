package com.benny.dustfiles

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import kotlin.math.abs

/**
 * Tela de letra do DustMusic.
 *
 * Topo com mini capa, título, artista, progresso fino e tocar/pausar.
 * Letra com tempos (.lrc ao lado ou sincronizada buscada online na
 * LRCLIB e guardada em cache): linha atual destacada em azul e maior,
 * com rolagem automática suave (pausa por alguns segundos se a pessoa
 * rolar na mão; tocar numa linha pula para aquele trecho).
 * Letra sem tempos (USLT/texto): destaque e rolagem proporcionais à
 * posição da música. Editar salva .lrc ao lado se der, senão cópia
 * local; apagar remove o que foi editado/.lrc (USLT embutido não).
 */
class LyricsActivity : Activity() {

    private lateinit var ivArt: ImageView
    private lateinit var tvTitle: TextView
    private lateinit var tvArtist: TextView
    private lateinit var btnPlay: ImageButton
    private lateinit var seek: SeekBar
    private lateinit var tvPos: TextView
    private lateinit var tvDur: TextView
    private lateinit var scroll: ScrollView
    private lateinit var container: LinearLayout
    private lateinit var emptyView: View
    private lateinit var tvEmptyTitle: TextView
    private lateinit var tvEmptyBody: TextView
    private lateinit var btnAdd: Button

    private var resumed = false
    private var seeking = false
    private var shownItemId: String? = null
    private var lyrics: Lyrics? = null
    private var lineViews: List<TextView> = emptyList()
    private var currentLine = -1
    private var lastUserScrollAtMs = 0L
    private var loadingForId: String? = null

    private val handler = Handler(Looper.getMainLooper())
    private val pollRunnable = object : Runnable {
        override fun run() {
            updateProgressAndHighlight()
            if (resumed) handler.postDelayed(this, 250)
        }
    }

    private val playerListener: () -> Unit = {
        runOnUiThread { refresh() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_lyrics)

        ivArt = findViewById(R.id.ivLyricsArt)
        tvTitle = findViewById(R.id.tvLyricsTitle)
        tvArtist = findViewById(R.id.tvLyricsArtist)
        btnPlay = findViewById(R.id.btnLyricsPlay)
        seek = findViewById(R.id.seekLyrics)
        tvPos = findViewById(R.id.tvLyricsPos)
        tvDur = findViewById(R.id.tvLyricsDur)
        scroll = findViewById(R.id.lyricsScroll)
        container = findViewById(R.id.lyricsContainer)
        emptyView = findViewById(R.id.lyricsEmpty)
        tvEmptyTitle = findViewById(R.id.tvLyricsEmptyTitle)
        tvEmptyBody = findViewById(R.id.tvLyricsEmptyBody)
        btnAdd = findViewById(R.id.btnLyricsAdd)

        val radius = 12f * resources.displayMetrics.density
        ivArt.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        ivArt.clipToOutline = true

        findViewById<ImageButton>(R.id.btnLyricsClose)
            .setOnClickListener { minimize() }
        btnPlay.setOnClickListener { PlayerService.toggle(this) }
        findViewById<ImageButton>(R.id.btnLyricsEdit)
            .setOnClickListener { editLyrics() }
        findViewById<ImageButton>(R.id.btnLyricsDelete)
            .setOnClickListener { deleteLyrics() }
        btnAdd.setOnClickListener { editLyrics() }

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val dur = PlayerService.durationMs()
                    if (dur > 0) tvPos.text = formatTime(dur.toLong() * progress / 1000)
                }
            }

            override fun onStartTrackingTouch(bar: SeekBar?) {
                seeking = true
            }

            override fun onStopTrackingTouch(bar: SeekBar?) {
                seeking = false
                val dur = PlayerService.durationMs()
                if (dur > 0 && bar != null) {
                    PlayerService.seekTo(this@LyricsActivity, dur * bar.progress / 1000)
                }
            }
        })

        // Rolagem na mão pausa a automática por 4 segundos.
        scroll.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_MOVE ||
                event.actionMasked == MotionEvent.ACTION_UP
            ) {
                lastUserScrollAtMs = System.currentTimeMillis()
            }
            false
        }

        PlayerService.addListener(playerListener)
        refresh()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        refresh()
        handler.removeCallbacks(pollRunnable)
        handler.postDelayed(pollRunnable, 250)
    }

    override fun onPause() {
        resumed = false
        handler.removeCallbacks(pollRunnable)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(pollRunnable)
        PlayerService.removeListener(playerListener)
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        minimize()
    }

    private fun minimize() {
        finish()
        overridePendingTransition(R.anim.stay, R.anim.slide_down_out)
    }

    private fun refresh() {
        val item = PlayerService.currentItem
        if (item == null || item.isRadio) {
            finish()
            return
        }
        tvTitle.text = item.title
        tvArtist.text = item.subtitle
        btnPlay.setImageResource(
            if (PlayerService.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        )
        if (shownItemId != item.id) {
            shownItemId = item.id
            loadArt(item)
            loadLyrics(item)
        }
        updateProgressAndHighlight()
    }

    private fun loadArt(item: PlayItem) {
        val cached = ArtLoader.cached(item, 256)
        if (cached != null) {
            ivArt.setImageBitmap(cached)
            ivArt.scaleType = ImageView.ScaleType.CENTER_CROP
            ivArt.setPadding(0, 0, 0, 0)
            return
        }
        ivArt.setImageResource(R.drawable.ic_album)
        Thread {
            val bitmap = ArtLoader.decode(this, item, 256)
            if (bitmap != null) {
                runOnUiThread {
                    if (isFinishing || isDestroyed || shownItemId != item.id) {
                        return@runOnUiThread
                    }
                    ivArt.setImageBitmap(bitmap)
                    ivArt.scaleType = ImageView.ScaleType.CENTER_CROP
                    ivArt.setPadding(0, 0, 0, 0)
                }
            }
        }.start()
    }

    private fun loadLyrics(item: PlayItem) {
        loadingForId = item.id
        // Aviso imediato: a busca online pode demorar alguns segundos.
        lyrics = null
        container.removeAllViews()
        lineViews = emptyList()
        scroll.visibility = View.GONE
        emptyView.visibility = View.VISIBLE
        tvEmptyTitle.text = "Buscando a letra..."
        tvEmptyBody.text =
            "Procurando a letra sincronizada desta música. " +
                "Precisa de internet na primeira vez; depois fica guardada no aparelho."
        btnAdd.visibility = View.GONE
        val durationMs = PlayerService.durationMs().toLong()
        Thread {
            val loaded = LyricsLoader.load(this, item, durationMs, true)
            runOnUiThread {
                if (isFinishing || isDestroyed || shownItemId != item.id) {
                    return@runOnUiThread
                }
                lyrics = loaded
                renderLyrics()
            }
        }.start()
    }

    private fun renderLyrics() {
        container.removeAllViews()
        currentLine = -1
        val current = lyrics
        if (current == null || current.lines.isEmpty()) {
            lineViews = emptyList()
            scroll.visibility = View.GONE
            emptyView.visibility = View.VISIBLE
            tvEmptyTitle.text = "Sem letra nesta música"
            tvEmptyBody.text =
                "Não achei a letra sincronizada desta música. Confira a " +
                    "internet e se o título e o artista estão certos, ou " +
                    "adicione a letra você mesmo."
            btnAdd.visibility = View.VISIBLE
            return
        }
        btnAdd.visibility = View.VISIBLE
        scroll.visibility = View.VISIBLE
        emptyView.visibility = View.GONE
        val density = resources.displayMetrics.density
        val views = mutableListOf<TextView>()
        for ((index, line) in current.lines.withIndex()) {
            val view = TextView(this)
            view.text = if (line.text.isBlank()) " " else line.text
            view.textSize = 18f
            view.setTextColor(Color.parseColor("#8FA3BC"))
            view.setLineSpacing(0f, 1.25f)
            view.setPadding(0, (7 * density).toInt(), 0, (7 * density).toInt())
            if (current.synced && line.timeMs != null) {
                view.setOnClickListener {
                    PlayerService.seekTo(this, line.timeMs.toInt())
                    lastUserScrollAtMs = 0L
                }
            }
            container.addView(view)
            views.add(view)
            if (index == 0) view.tag = "first"
        }
        lineViews = views
        scroll.post { scroll.scrollTo(0, 0) }
        updateProgressAndHighlight()
    }

    private fun updateProgressAndHighlight() {
        val dur = PlayerService.durationMs()
        val pos = PlayerService.positionMs()
        tvDur.text = formatTime(dur.toLong())
        if (!seeking) {
            tvPos.text = formatTime(pos.toLong())
            seek.progress = if (dur > 0) {
                (pos.toLong() * 1000 / dur).toInt().coerceIn(0, 1000)
            } else 0
        }
        val current = lyrics ?: return
        if (lineViews.isEmpty()) return
        val index = if (current.synced) {
            var found = -1
            for (i in current.lines.indices) {
                val time = current.lines[i].timeMs ?: continue
                if (time <= pos.toLong()) found = i else break
            }
            found
        } else {
            if (dur <= 0) -1
            else {
                val fraction = pos.toFloat() / dur.toFloat()
                (fraction * current.lines.size).toInt()
                    .coerceIn(0, current.lines.lastIndex)
            }
        }
        if (index != currentLine) {
            setLineStyle(currentLine, false)
            currentLine = index
            setLineStyle(currentLine, true)
            scrollToLine(currentLine)
        } else if (!current.synced && PlayerService.isPlaying) {
            // Sem tempos: rolagem proporcional contínua.
            scrollProportional(pos, dur)
        }
    }

    private fun setLineStyle(index: Int, active: Boolean) {
        val view = lineViews.getOrNull(index) ?: return
        if (active) {
            view.setTextColor(Color.parseColor("#38BDF8"))
            view.textSize = 22f
            view.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            view.alpha = 1f
        } else {
            val distance = if (currentLine >= 0) abs(index - currentLine) else 3
            view.setTextColor(Color.parseColor("#8FA3BC"))
            view.textSize = 18f
            view.setTypeface(Typeface.DEFAULT, Typeface.NORMAL)
            view.alpha = when {
                distance <= 1 -> 0.95f
                distance == 2 -> 0.75f
                else -> 0.55f
            }
        }
    }

    private fun userIsScrolling(): Boolean =
        System.currentTimeMillis() - lastUserScrollAtMs < 4000L

    private fun scrollToLine(index: Int) {
        if (index < 0 || userIsScrolling()) return
        val view = lineViews.getOrNull(index) ?: return
        scroll.post {
            val target = view.top + container.paddingTop -
                scroll.height / 3
            scroll.smoothScrollTo(0, target.coerceAtLeast(0))
        }
    }

    private fun scrollProportional(pos: Int, dur: Int) {
        if (dur <= 0 || userIsScrolling()) return
        val contentHeight = container.height
        val viewport = scroll.height
        if (contentHeight <= viewport) return
        val fraction = (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
        val target = ((contentHeight - viewport) * fraction).toInt()
        if (abs(scroll.scrollY - target) > 24) {
            scroll.smoothScrollTo(0, target)
        }
    }

    // ---------- editar / apagar ----------

    private fun editLyrics() {
        val item = PlayerService.currentItem ?: return
        val density = resources.displayMetrics.density
        val input = EditText(this)
        input.hint = "Escreva a letra aqui. Para sincronizar, use tempos como [00:12.50] no começo da linha."
        input.gravity = Gravity.TOP or Gravity.START
        input.minLines = 10
        input.maxLines = 16
        input.isVerticalScrollBarEnabled = true
        input.setText(lyrics?.rawText ?: "")
        input.setSelection(input.text.length)
        val wrapper = LinearLayout(this)
        wrapper.orientation = LinearLayout.VERTICAL
        val pad = (20 * density).toInt()
        wrapper.setPadding(pad, (8 * density).toInt(), pad, 0)
        wrapper.addView(input)
        AlertDialog.Builder(this)
            .setTitle("Editar letra")
            .setView(wrapper)
            .setPositiveButton("Salvar") { _, _ ->
                val text = input.text.toString().trim()
                if (text.isEmpty()) {
                    Toast.makeText(
                        this, "A letra está vazia, nada foi salvo.",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setPositiveButton
                }
                Thread {
                    val message = LyricsLoader.save(this, item, text)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                        shownItemId = item.id
                        loadLyrics(item)
                    }
                }.start()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun deleteLyrics() {
        val item = PlayerService.currentItem ?: return
        if (lyrics == null) {
            Toast.makeText(
                this, "Esta música já está sem letra.", Toast.LENGTH_SHORT
            ).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Apagar a letra?")
            .setMessage(
                "Apaga a letra editada no app, o arquivo .lrc ao lado da " +
                    "música e a cópia sincronizada guardada, se houver. " +
                    "Letra embutida no MP3 continua no arquivo."
            )
            .setPositiveButton("Apagar") { _, _ ->
                Thread {
                    LyricsLoader.delete(this, item)
                    val remaining = LyricsLoader.load(this, item, 0L, false)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        lyrics = remaining
                        renderLyrics()
                        Toast.makeText(
                            this,
                            if (remaining != null && remaining.source == "uslt") {
                                "Letra embutida no MP3 não pode ser apagada aqui."
                            } else if (remaining != null) {
                                "Não consegui apagar a letra."
                            } else {
                                "Letra apagada."
                            },
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }.start()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun formatTime(ms: Long): String {
        if (ms <= 0) return "0:00"
        val totalSec = ms / 1000
        return String.format(Locale.ROOT, "%d:%02d", totalSec / 60, totalSec % 60)
    }
}
