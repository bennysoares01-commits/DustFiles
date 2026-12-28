package com.benny.dustfiles

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ContentValues
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.ColorDrawable
import android.media.RingtoneManager
import android.media.audiofx.AudioEffect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowManager
import android.webkit.MimeTypeMap
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import kotlin.math.abs

/**
 * Tela cheia "tocando agora" do DustMusic, estilo iPhone:
 * fundo com a capa desfocada/escurecida, capa grande arredondada,
 * controles grandes, fileira discreta (aleatório, equalizador,
 * Letra, repetir, fila) e linha de letra embaixo.
 *
 * Arrastar para baixo a partir da capa minimiza. O menu de três
 * pontos abre uma folha inferior com playlist, compartilhar,
 * visualizador, velocidade, toque, timer, esconder e excluir.
 * Voltar minimiza sem parar a música.
 */
class NowPlayingActivity : Activity() {

    private lateinit var content: View
    private lateinit var ivBackground: ImageView
    private lateinit var ivArt: ImageView
    private lateinit var tvTitle: TextView
    private lateinit var tvArtist: TextView
    private lateinit var tvStatus: TextView
    private lateinit var seek: SeekBar
    private lateinit var tvPos: TextView
    private lateinit var tvDur: TextView
    private lateinit var btnPlay: ImageButton
    private lateinit var btnFav: ImageButton
    private lateinit var btnShuffle: ImageButton
    private lateinit var btnRepeat: ImageButton
    private lateinit var tvLyricPreview: TextView
    private lateinit var undoBar: View
    private lateinit var visualizerOverlay: View
    private lateinit var visualizerView: VisualizerView
    private lateinit var tvVisualizerHint: TextView

    private var seeking = false
    private var resumed = false
    private var shownItemId: String? = null
    private var lyricPreviewForId: String? = null
    private var visualizerOpen = false
    private var visualizerWanted = false
    private var pendingDeleteItem: PlayItem? = null
    private var suppressFinishForUndo = false
    private var undoItem: PlayItem? = null
    private val openSheets = mutableListOf<Dialog>()

    private val handler = Handler(Looper.getMainLooper())
    private val pollRunnable = object : Runnable {
        override fun run() {
            updateProgress()
            if (resumed) handler.postDelayed(this, 500)
        }
    }
    private val hideUndoRunnable = Runnable {
        undoBar.visibility = View.GONE
        undoItem = null
    }

    private val playerListener: () -> Unit = {
        runOnUiThread { refresh() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_now_playing)

        content = findViewById(R.id.npContent)
        ivBackground = findViewById(R.id.ivNpBackground)
        ivArt = findViewById(R.id.ivNpArt)
        tvTitle = findViewById(R.id.tvNpTitle)
        tvArtist = findViewById(R.id.tvNpArtist)
        tvStatus = findViewById(R.id.tvNpStatus)
        seek = findViewById(R.id.seekNp)
        tvPos = findViewById(R.id.tvNpPos)
        tvDur = findViewById(R.id.tvNpDur)
        btnPlay = findViewById(R.id.btnNpPlay)
        btnFav = findViewById(R.id.btnNpFav)
        btnShuffle = findViewById(R.id.btnNpShuffle)
        btnRepeat = findViewById(R.id.btnNpRepeat)
        tvLyricPreview = findViewById(R.id.tvNpLyricPreview)
        undoBar = findViewById(R.id.npUndoBar)
        visualizerOverlay = findViewById(R.id.npVisualizerOverlay)
        visualizerView = findViewById(R.id.npVisualizer)
        tvVisualizerHint = findViewById(R.id.tvNpVisualizerHint)

        val radius = 28f * resources.displayMetrics.density
        ivArt.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        ivArt.clipToOutline = true

        findViewById<ImageButton>(R.id.btnNpClose)
            .setOnClickListener { minimize() }
        findViewById<ImageButton>(R.id.btnNpPrev)
            .setOnClickListener { PlayerService.prev(this) }
        btnPlay.setOnClickListener { PlayerService.toggle(this) }
        findViewById<ImageButton>(R.id.btnNpNext)
            .setOnClickListener { PlayerService.next(this) }
        btnShuffle.setOnClickListener {
            PlayerService.toggleShuffle(this)
            refresh()
        }
        btnRepeat.setOnClickListener {
            PlayerService.cycleRepeat(this)
            refresh()
        }
        btnFav.setOnClickListener { toggleFavorite() }
        findViewById<ImageButton>(R.id.btnNpMenu)
            .setOnClickListener { showMenu() }
        findViewById<ImageButton>(R.id.btnNpEq)
            .setOnClickListener { openEqualizer() }
        findViewById<View>(R.id.btnNpLyrics)
            .setOnClickListener { openLyrics() }
        findViewById<View>(R.id.btnNpLyricsLine)
            .setOnClickListener { openLyrics() }
        findViewById<ImageButton>(R.id.btnNpQueue)
            .setOnClickListener { showQueue() }
        findViewById<ImageButton>(R.id.btnNpVisualizerClose)
            .setOnClickListener { closeVisualizer() }
        findViewById<Button>(R.id.btnNpUndo).setOnClickListener {
            val item = undoItem
            handler.removeCallbacks(hideUndoRunnable)
            undoBar.visibility = View.GONE
            undoItem = null
            if (item != null) {
                MusicStore.setHidden(this, item.id, false)
                Toast.makeText(
                    this,
                    "Música restaurada na biblioteca.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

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
                    PlayerService.seekTo(this@NowPlayingActivity, dur * bar.progress / 1000)
                }
            }
        })

        PlayerService.addListener(playerListener)
        refresh()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        refresh()
        if (visualizerOpen && visualizerWanted) startVisualizer()
        handler.removeCallbacks(pollRunnable)
        handler.postDelayed(pollRunnable, 500)
    }

    override fun onPause() {
        resumed = false
        handler.removeCallbacks(pollRunnable)
        if (visualizerOpen) visualizerView.stop()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(pollRunnable)
        handler.removeCallbacks(hideUndoRunnable)
        for (sheet in openSheets.toList()) {
            try {
                sheet.dismiss()
            } catch (e: Exception) {
            }
        }
        openSheets.clear()
        visualizerView.stop()
        PlayerService.removeListener(playerListener)
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (visualizerOpen) closeVisualizer() else minimize()
    }

    private fun minimize() {
        finish()
        overridePendingTransition(R.anim.stay, R.anim.slide_down_out)
    }

    // ---------- arrastar para baixo minimiza ----------

    private var dragDownX = 0f
    private var dragDownY = 0f
    private var dragArtBottom = 0
    private var draggingDown = false

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (visualizerOpen) return super.dispatchTouchEvent(event)
        val density = resources.displayMetrics.density
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragDownX = event.rawX
                dragDownY = event.rawY
                draggingDown = false
                val location = IntArray(2)
                ivArt.getLocationOnScreen(location)
                dragArtBottom = location[1] + ivArt.height
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - dragDownX
                val dy = event.rawY - dragDownY
                if (!draggingDown) {
                    val slop = ViewConfiguration.get(this).scaledTouchSlop
                    // Só a partir da capa/cabeçalho: seek e botões de
                    // baixo nunca são roubados pelo gesto.
                    if (dragDownY <= dragArtBottom &&
                        dy > slop * 1.4f && dy > abs(dx) * 1.3f
                    ) {
                        draggingDown = true
                        val cancel = MotionEvent.obtain(event)
                        cancel.action = MotionEvent.ACTION_CANCEL
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                        return true
                    }
                } else {
                    val offset = dy.coerceIn(0f, 340f * density)
                    content.translationY = offset
                    content.alpha =
                        (1f - offset / (700f * density)).coerceIn(0.55f, 1f)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (draggingDown) {
                    draggingDown = false
                    val dy = event.rawY - dragDownY
                    if (event.actionMasked == MotionEvent.ACTION_UP &&
                        dy > 110f * density
                    ) {
                        minimize()
                    } else {
                        content.animate()
                            .translationY(0f)
                            .alpha(1f)
                            .setDuration(200)
                            .start()
                    }
                    return true
                }
            }
        }
        return super.dispatchTouchEvent(event)
    }

    // ---------- estado ----------

    private fun refresh() {
        val item = PlayerService.currentItem
        if (item == null || item.isRadio) {
            if (!suppressFinishForUndo) finish()
            return
        }
        tvTitle.text = item.title
        tvArtist.text = item.subtitle
        btnPlay.setImageResource(
            if (PlayerService.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        )
        btnShuffle.alpha = if (PlayerService.shuffle) 1f else 0.45f
        btnRepeat.alpha = if (PlayerService.repeatMode == 0) 0.45f else 1f
        btnFav.setImageResource(
            if (isFavorite(item.id)) R.drawable.ic_heart_filled
            else R.drawable.ic_heart
        )
        val statusParts = mutableListOf<String>()
        if (abs(PlayerService.playbackSpeed - 1f) > 0.01f) {
            statusParts.add("Velocidade " + formatSpeed(PlayerService.playbackSpeed))
        }
        PlayerService.sleepTimerLabel?.let { statusParts.add(it) }
        tvStatus.text = statusParts.joinToString("  •  ")
        tvStatus.visibility = if (statusParts.isEmpty()) View.GONE else View.VISIBLE
        if (shownItemId != item.id) {
            shownItemId = item.id
            loadArt(item)
            loadLyricPreview(item)
        }
        if (visualizerOpen) {
            visualizerView.setPlaying(PlayerService.isPlaying)
        }
        updateProgress()
    }

    private fun updateProgress() {
        val dur = PlayerService.durationMs()
        val pos = PlayerService.positionMs()
        tvDur.text = formatTime(dur.toLong())
        if (!seeking) {
            tvPos.text = formatTime(pos.toLong())
            seek.progress = if (dur > 0) {
                (pos.toLong() * 1000 / dur).toInt().coerceIn(0, 1000)
            } else 0
        }
    }

    private fun formatTime(ms: Long): String {
        if (ms <= 0) return "0:00"
        val totalSec = ms / 1000
        return String.format(Locale.ROOT, "%d:%02d", totalSec / 60, totalSec % 60)
    }

    private fun formatSpeed(speed: Float): String {
        val text = String.format(Locale.ROOT, "%.2f", speed)
            .trimEnd('0').trimEnd('.')
            .replace('.', ',')
        return text + "x"
    }

    // ---------- capa + fundo desfocado ----------

    private fun loadArt(item: PlayItem) {
        val cached = ArtLoader.cached(item, 900)
        if (cached != null) {
            ivArt.setImageBitmap(cached)
            Thread {
                val blurred = blurBitmap(cached)
                runOnUiThread {
                    if (isFinishing || isDestroyed || shownItemId != item.id) {
                        return@runOnUiThread
                    }
                    if (blurred != null) ivBackground.setImageBitmap(blurred)
                }
            }.start()
            return
        }
        ivArt.setImageResource(R.drawable.ic_album)
        ivBackground.setImageDrawable(null)
        Thread {
            val bitmap = ArtLoader.decode(this, item, 900)
            if (bitmap != null) {
                val blurred = blurBitmap(bitmap)
                runOnUiThread {
                    if (isFinishing || isDestroyed || shownItemId != item.id) {
                        return@runOnUiThread
                    }
                    ivArt.setImageBitmap(bitmap)
                    if (blurred != null) ivBackground.setImageBitmap(blurred)
                }
            }
        }.start()
    }

    /** Desfoque simples: reduz bem a imagem e aplica blur de caixa 2x. */
    private fun blurBitmap(source: Bitmap): Bitmap? {
        return try {
            val small = Bitmap.createScaledBitmap(source, 48, 48, true)
            var pixels = IntArray(48 * 48)
            small.getPixels(pixels, 0, 48, 0, 0, 48, 48)
            repeat(2) {
                val out = IntArray(48 * 48)
                for (y in 0 until 48) {
                    for (x in 0 until 48) {
                        var r = 0
                        var g = 0
                        var b = 0
                        var n = 0
                        for (dy in -2..2) {
                            for (dx in -2..2) {
                                val nx = x + dx
                                val ny = y + dy
                                if (nx in 0 until 48 && ny in 0 until 48) {
                                    val c = pixels[ny * 48 + nx]
                                    r += (c shr 16) and 0xFF
                                    g += (c shr 8) and 0xFF
                                    b += c and 0xFF
                                    n++
                                }
                            }
                        }
                        out[y * 48 + x] = (0xFF shl 24) or
                            ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
                    }
                }
                pixels = out
            }
            Bitmap.createBitmap(pixels, 48, 48, Bitmap.Config.ARGB_8888)
        } catch (e: Exception) {
            null
        }
    }

    // ---------- favorito / letra / fila / equalizador ----------

    private fun isFavorite(id: String): Boolean = try {
        MusicStore.favIds(this).contains(id)
    } catch (e: Exception) {
        false
    }

    private fun toggleFavorite() {
        val item = PlayerService.currentItem ?: return
        val nowFav = MusicStore.toggleFav(this, item.id)
        Toast.makeText(
            this,
            if (nowFav) "Adicionada aos favoritos"
            else "Removida dos favoritos",
            Toast.LENGTH_SHORT
        ).show()
        refresh()
    }

    private fun loadLyricPreview(item: PlayItem) {
        if (lyricPreviewForId == item.id) return
        lyricPreviewForId = item.id
        tvLyricPreview.text = "Letra"
        Thread {
            val lyrics = LyricsLoader.load(this, item, 0L, false)
            runOnUiThread {
                if (isFinishing || isDestroyed || shownItemId != item.id) {
                    return@runOnUiThread
                }
                tvLyricPreview.text = lyrics?.firstLine()
                    ?: "Sem letra nesta música. Toque para adicionar."
            }
        }.start()
    }

    private fun openLyrics() {
        startActivity(Intent(this, LyricsActivity::class.java))
        overridePendingTransition(R.anim.slide_up_in, R.anim.stay)
    }

    private fun openEqualizer() {
        val sessionId = PlayerService.audioSessionId
        if (sessionId == 0) {
            Toast.makeText(
                this, "Comece a tocar uma música primeiro.", Toast.LENGTH_SHORT
            ).show()
            return
        }
        try {
            val intent = Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL)
                .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
                .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
                .putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Este aparelho não tem equalizador do sistema disponível.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun showQueue() {
        val queue = PlayerService.queueItems
        if (queue.isEmpty()) {
            Toast.makeText(this, "Fila vazia.", Toast.LENGTH_SHORT).show()
            return
        }
        val current = PlayerService.currentIndex
        val names = queue.mapIndexed { index, item ->
            (if (index == current) "Tocando: " else "") +
                item.title + " - " + item.subtitle
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Fila")
            .setItems(names) { _, which ->
                PlayerService.playQueue(this, queue, which)
            }
            .setNegativeButton("Fechar", null)
            .show()
    }

    // ---------- folha inferior ----------

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    /**
     * Folha inferior: Dialog ancorado embaixo, fundo arredondado
     * azul/preto, alça no topo e rolagem se a lista for grande.
     */
    private fun showSheet(build: (LinearLayout, Dialog) -> Unit): Dialog {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundResource(R.drawable.bg_sheet)
        root.setPadding(0, dp(10), 0, dp(18))

        val handle = View(this)
        handle.setBackgroundResource(R.drawable.bg_grab_handle)
        val handleParams = LinearLayout.LayoutParams(dp(42), dp(5))
        handleParams.gravity = Gravity.CENTER_HORIZONTAL
        handleParams.bottomMargin = dp(8)
        root.addView(handle, handleParams)

        val items = LinearLayout(this)
        items.orientation = LinearLayout.VERTICAL
        val scroll = ScrollView(this)
        scroll.isVerticalScrollBarEnabled = false
        scroll.addView(
            items,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        root.addView(
            scroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(root)
        dialog.setOnDismissListener { openSheets.remove(dialog) }
        build(items, dialog)
        openSheets.add(dialog)
        dialog.show()
        dialog.window?.let { window ->
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window.setGravity(Gravity.BOTTOM)
            window.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT
            )
            window.setDimAmount(0.55f)
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        root.post {
            if (root.height > 0) {
                root.translationY = root.height.toFloat()
                root.animate().translationY(0f).setDuration(240).start()
            }
        }
        return dialog
    }

    private fun sheetTitle(container: LinearLayout, text: String) {
        val title = TextView(this)
        title.text = text
        title.textSize = 17f
        title.setTextColor(Color.parseColor("#E6EDF7"))
        title.setTypeface(title.typeface, android.graphics.Typeface.BOLD)
        title.setPadding(dp(22), dp(8), dp(22), dp(10))
        container.addView(title)
    }

    private fun sheetRow(
        container: LinearLayout,
        iconRes: Int,
        label: String,
        value: String? = null,
        checked: Boolean = false,
        onClick: () -> Unit
    ) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.minimumHeight = dp(56)
        row.setPadding(dp(22), dp(6), dp(22), dp(6))
        row.isClickable = true
        row.isFocusable = true
        val selectable = obtainStyledAttributes(
            intArrayOf(android.R.attr.selectableItemBackground)
        )
        row.background = selectable.getDrawable(0)
        selectable.recycle()

        val icon = ImageView(this)
        icon.setImageResource(iconRes)
        icon.contentDescription = null
        val iconParams = LinearLayout.LayoutParams(dp(26), dp(26))
        iconParams.marginEnd = dp(18)
        row.addView(icon, iconParams)

        val text = TextView(this)
        text.text = label
        text.textSize = 16f
        text.setTextColor(Color.parseColor("#E6EDF7"))
        row.addView(
            text,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )

        if (value != null) {
            val valueView = TextView(this)
            valueView.text = value
            valueView.textSize = 14f
            valueView.setTextColor(Color.parseColor("#94A3B8"))
            row.addView(valueView)
        }
        if (checked) {
            val check = ImageView(this)
            check.setImageResource(R.drawable.ic_check)
            check.contentDescription = "Selecionado"
            val checkParams = LinearLayout.LayoutParams(dp(24), dp(24))
            checkParams.marginStart = dp(12)
            row.addView(check, checkParams)
        }
        row.setOnClickListener { onClick() }
        container.addView(row)
    }

    // ---------- menu principal ----------

    private fun showMenu() {
        val item = PlayerService.currentItem ?: return
        showSheet { container, dialog ->
            // Cabeçalho: capa + título + artista + lápis de editar.
            val header = LinearLayout(this)
            header.orientation = LinearLayout.HORIZONTAL
            header.gravity = Gravity.CENTER_VERTICAL
            header.setPadding(dp(20), dp(6), dp(12), dp(14))

            val art = ImageView(this)
            art.setBackgroundResource(R.drawable.bg_mini_art)
            art.clipToOutline = true
            val artRadius = 10f * resources.displayMetrics.density
            art.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, artRadius)
                }
            }
            art.scaleType = ImageView.ScaleType.CENTER_CROP
            art.setImageResource(R.drawable.ic_album)
            val artParams = LinearLayout.LayoutParams(dp(54), dp(54))
            artParams.marginEnd = dp(14)
            header.addView(art, artParams)
            val cachedArt = ArtLoader.cached(item, 256)
            if (cachedArt != null) {
                art.setImageBitmap(cachedArt)
            } else {
                Thread {
                    val bitmap = ArtLoader.decode(this, item, 256)
                    if (bitmap != null) {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                art.setImageBitmap(bitmap)
                            }
                        }
                    }
                }.start()
            }

            val texts = LinearLayout(this)
            texts.orientation = LinearLayout.VERTICAL
            val titleView = TextView(this)
            titleView.text = item.title
            titleView.textSize = 17f
            titleView.maxLines = 1
            titleView.ellipsize = android.text.TextUtils.TruncateAt.END
            titleView.setTextColor(Color.WHITE)
            titleView.setTypeface(titleView.typeface, android.graphics.Typeface.BOLD)
            texts.addView(titleView)
            val artistView = TextView(this)
            artistView.text = item.subtitle
            artistView.textSize = 14f
            artistView.maxLines = 1
            artistView.ellipsize = android.text.TextUtils.TruncateAt.END
            artistView.setTextColor(Color.parseColor("#94A3B8"))
            texts.addView(artistView)
            header.addView(
                texts,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )

            val edit = ImageButton(this)
            edit.setImageResource(R.drawable.ic_edit)
            edit.contentDescription = "Editar título, artista e álbum"
            edit.setPadding(dp(11), dp(11), dp(11), dp(11))
            edit.scaleType = ImageView.ScaleType.FIT_CENTER
            val selectable = obtainStyledAttributes(
                intArrayOf(android.R.attr.selectableItemBackgroundBorderless)
            )
            edit.background = selectable.getDrawable(0)
            selectable.recycle()
            edit.setOnClickListener {
                dialog.dismiss()
                editMeta(item)
            }
            header.addView(edit, LinearLayout.LayoutParams(dp(46), dp(46)))
            container.addView(header)

            sheetRow(container, R.drawable.ic_playlist, "Adicionar à Playlist") {
                dialog.dismiss()
                showPlaylistSheet(item)
            }
            sheetRow(container, R.drawable.ic_share, "Compartilhar") {
                dialog.dismiss()
                shareSong(item)
            }
            sheetRow(
                container, R.drawable.ic_visualizer, "Visualizador de música"
            ) {
                dialog.dismiss()
                openVisualizer()
            }
            sheetRow(
                container, R.drawable.ic_speed, "Velocidade",
                value = formatSpeed(PlayerService.playbackSpeed)
            ) {
                dialog.dismiss()
                showSpeedSheet()
            }
            sheetRow(container, R.drawable.ic_bell, "Definir como toque") {
                dialog.dismiss()
                setAsRingtone(item)
            }
            sheetRow(
                container, R.drawable.ic_timer, "Timer",
                value = PlayerService.sleepTimerLabel?.removePrefix("Timer: ")
                    ?: "Desligado"
            ) {
                dialog.dismiss()
                showTimerSheet()
            }
            sheetRow(container, R.drawable.ic_eye_off, "Esconder") {
                dialog.dismiss()
                confirmHide(item)
            }
            sheetRow(container, R.drawable.ic_trash, "Excluir") {
                dialog.dismiss()
                confirmDelete(item)
            }
        }
    }

    // ---------- playlist ----------

    private fun showPlaylistSheet(item: PlayItem) {
        val playlists = MusicStore.loadPlaylists(this)
        val queue = PlayerService.queueItems
        showSheet { container, dialog ->
            sheetTitle(container, "Adicionar à playlist")
            sheetRow(container, R.drawable.ic_plus, "Nova playlist") {
                dialog.dismiss()
                promptNewPlaylist(item)
            }
            for (playlist in playlists) {
                val contains = playlist.songIds.contains(item.id)
                val countText = when {
                    contains -> "Já contém esta música"
                    playlist.songIds.size == 1 -> "1 música"
                    else -> playlist.songIds.size.toString() + " músicas"
                }
                // Capa da primeira música se ela estiver na fila
                // (sem acesso à biblioteca aqui); senão ícone.
                val firstInQueue = playlist.songIds.firstOrNull()
                    ?.let { firstId -> queue.firstOrNull { it.id == firstId } }
                playlistRow(
                    container, playlist.name, countText, firstInQueue
                ) {
                    dialog.dismiss()
                    if (contains) {
                        Toast.makeText(
                            this, "Já está nessa playlist.", Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        val added = MusicStore.addToPlaylist(
                            this, playlist.name, item.id
                        )
                        Toast.makeText(
                            this,
                            if (added) "Adicionada a " + playlist.name + "."
                            else "Não consegui adicionar à playlist.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            if (playlists.isEmpty()) {
                val hint = TextView(this)
                hint.text = "Nenhuma playlist ainda. Crie a primeira acima."
                hint.textSize = 14f
                hint.setTextColor(Color.parseColor("#94A3B8"))
                hint.setPadding(dp(22), dp(10), dp(22), dp(6))
                container.addView(hint)
            }
        }
    }

    private fun playlistRow(
        container: LinearLayout,
        name: String,
        subtitle: String,
        coverItem: PlayItem?,
        onClick: () -> Unit
    ) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.minimumHeight = dp(62)
        row.setPadding(dp(20), dp(6), dp(22), dp(6))
        row.isClickable = true
        row.isFocusable = true
        val selectable = obtainStyledAttributes(
            intArrayOf(android.R.attr.selectableItemBackground)
        )
        row.background = selectable.getDrawable(0)
        selectable.recycle()

        val art = ImageView(this)
        art.setBackgroundResource(R.drawable.bg_icon_box)
        art.clipToOutline = true
        val radius = 12f * resources.displayMetrics.density
        art.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        art.setImageResource(R.drawable.ic_playlist)
        art.scaleType = ImageView.ScaleType.FIT_CENTER
        art.setPadding(dp(11), dp(11), dp(11), dp(11))
        val artParams = LinearLayout.LayoutParams(dp(46), dp(46))
        artParams.marginEnd = dp(16)
        row.addView(art, artParams)
        if (coverItem != null) {
            val cached = ArtLoader.cached(coverItem, 128)
            if (cached != null) {
                art.setImageBitmap(cached)
                art.scaleType = ImageView.ScaleType.CENTER_CROP
                art.setPadding(0, 0, 0, 0)
            } else {
                Thread {
                    val bitmap = ArtLoader.decode(this, coverItem, 128)
                    if (bitmap != null) {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                art.setImageBitmap(bitmap)
                                art.scaleType = ImageView.ScaleType.CENTER_CROP
                                art.setPadding(0, 0, 0, 0)
                            }
                        }
                    }
                }.start()
            }
        }

        val texts = LinearLayout(this)
        texts.orientation = LinearLayout.VERTICAL
        val nameView = TextView(this)
        nameView.text = name
        nameView.textSize = 16f
        nameView.maxLines = 1
        nameView.ellipsize = android.text.TextUtils.TruncateAt.END
        nameView.setTextColor(Color.parseColor("#E6EDF7"))
        texts.addView(nameView)
        val subView = TextView(this)
        subView.text = subtitle
        subView.textSize = 13f
        subView.setTextColor(Color.parseColor("#94A3B8"))
        texts.addView(subView)
        row.addView(
            texts,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        row.setOnClickListener { onClick() }
        container.addView(row)
    }

    private fun promptNewPlaylist(item: PlayItem) {
        val input = EditText(this)
        input.hint = "Nome da playlist"
        input.setSingleLine(true)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Nova playlist")
            .setView(input)
            .setPositiveButton("Criar", null)
            .setNegativeButton("Cancelar", null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = input.text.toString().trim()
            if (name.isEmpty()) {
                Toast.makeText(
                    this, "Dê um nome para a playlist.", Toast.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }
            MusicStore.createPlaylist(this, name, item.id)
            dialog.dismiss()
            Toast.makeText(
                this, "Adicionada a " + name + ".", Toast.LENGTH_SHORT
            ).show()
        }
    }

    // ---------- compartilhar ----------

    private fun shareSong(item: PlayItem) {
        try {
            val uri = shareableUri(item)
            val type = try {
                contentResolver.getType(uri)
            } catch (e: Exception) {
                null
            } ?: "audio/*"
            val intent = Intent(Intent.ACTION_SEND)
                .setType(type)
                .putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_TITLE, item.title)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(intent, "Compartilhar música"))
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Não consegui compartilhar esta música.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun shareableUri(item: PlayItem): Uri {
        if (item.uri.startsWith("content://")) return Uri.parse(item.uri)
        val path = when {
            item.path.isNotBlank() -> item.path
            item.uri.startsWith("file://") -> Uri.parse(item.uri).path ?: ""
            item.uri.startsWith("/") -> item.uri
            else -> ""
        }
        val file = File(path)
        if (file.isFile) {
            return FileProvider.getUriForFile(
                this, packageName + ".fileprovider", file
            )
        }
        return Uri.parse(item.uri)
    }

    // ---------- visualizador ----------

    private fun openVisualizer() {
        visualizerOpen = true
        visualizerOverlay.visibility = View.VISIBLE
        visualizerOverlay.alpha = 0f
        visualizerOverlay.animate().alpha(1f).setDuration(220).start()
        val granted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            startVisualizer()
        } else {
            AlertDialog.Builder(this)
                .setTitle("Visualizador de música")
                .setMessage(
                    "Para as barras reagirem ao som de verdade, o Android " +
                        "exige a permissão de microfone (é só para ler o " +
                        "áudio que está tocando, nada é gravado). Sem ela, " +
                        "uso uma animação aproximada sincronizada com " +
                        "tocar e pausar."
                )
                .setPositiveButton("Permitir") { _, _ ->
                    requestPermissions(
                        arrayOf(Manifest.permission.RECORD_AUDIO),
                        REQ_RECORD_AUDIO
                    )
                }
                .setNeutralButton("Animação aproximada") { _, _ ->
                    startVisualizer()
                }
                .setNegativeButton("Cancelar") { _, _ -> closeVisualizer() }
                .setOnCancelListener { closeVisualizer() }
                .show()
        }
    }

    private fun startVisualizer() {
        visualizerWanted = true
        val granted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val real = if (granted) {
            visualizerView.start(PlayerService.audioSessionId)
        } else {
            visualizerView.start(0)
        }
        visualizerView.setPlaying(PlayerService.isPlaying)
        tvVisualizerHint.text = if (real) {
            "Reagindo ao áudio da música."
        } else {
            "Animação aproximada, sincronizada com tocar e pausar " +
                "(sem acesso ao áudio)."
        }
    }

    private fun closeVisualizer() {
        visualizerOpen = false
        visualizerWanted = false
        visualizerView.stop()
        visualizerOverlay.visibility = View.GONE
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_RECORD_AUDIO) return
        if (!visualizerOpen) return
        val granted = grantResults.isNotEmpty() &&
            grantResults[0] == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            Toast.makeText(
                this,
                "Sem a permissão, o visualizador usa animação aproximada.",
                Toast.LENGTH_LONG
            ).show()
        }
        startVisualizer()
    }

    // ---------- velocidade / timer ----------

    private fun showSpeedSheet() {
        val options = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
        showSheet { container, dialog ->
            sheetTitle(container, "Velocidade")
            for (option in options) {
                sheetRow(
                    container,
                    R.drawable.ic_speed,
                    formatSpeed(option),
                    checked = abs(PlayerService.playbackSpeed - option) < 0.01f
                ) {
                    dialog.dismiss()
                    PlayerService.setSpeed(this, option)
                    Toast.makeText(
                        this,
                        "Velocidade: " + formatSpeed(option) + ".",
                        Toast.LENGTH_SHORT
                    ).show()
                    refresh()
                }
            }
        }
    }

    private fun showTimerSheet() {
        val current = PlayerService.sleepTimerMinutes
        showSheet { container, dialog ->
            sheetTitle(container, "Timer para parar")
            for (minutes in listOf(5, 10, 15, 30, 60)) {
                sheetRow(
                    container,
                    R.drawable.ic_timer,
                    minutes.toString() + " minutos",
                    checked = current == minutes
                ) {
                    dialog.dismiss()
                    PlayerService.setSleepTimer(this, minutes, false)
                    Toast.makeText(
                        this,
                        "A reprodução para em " + minutes + " minutos.",
                        Toast.LENGTH_SHORT
                    ).show()
                    refresh()
                }
            }
            sheetRow(
                container, R.drawable.ic_timer, "Fim da música",
                checked = current < 0
            ) {
                dialog.dismiss()
                PlayerService.setSleepTimer(this, 0, true)
                Toast.makeText(
                    this,
                    "A reprodução para no fim desta música.",
                    Toast.LENGTH_SHORT
                ).show()
                refresh()
            }
            sheetRow(
                container, R.drawable.ic_close, "Desligar timer",
                checked = current == 0
            ) {
                dialog.dismiss()
                PlayerService.setSleepTimer(this, 0, false)
                Toast.makeText(this, "Timer desligado.", Toast.LENGTH_SHORT)
                    .show()
                refresh()
            }
        }
    }

    // ---------- definir como toque ----------

    private fun setAsRingtone(item: PlayItem) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            !Settings.System.canWrite(this)
        ) {
            AlertDialog.Builder(this)
                .setTitle("Definir como toque")
                .setMessage(
                    "Para trocar o toque do aparelho, o Android pede uma " +
                        "permissão especial de alterar configurações do " +
                        "sistema. Libere para o DustFiles na tela seguinte, " +
                        "volte e toque em Definir como toque de novo."
                )
                .setPositiveButton("Abrir configurações") { _, _ ->
                    try {
                        startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_WRITE_SETTINGS,
                                Uri.parse("package:" + packageName)
                            )
                        )
                    } catch (e: Exception) {
                        try {
                            startActivity(
                                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS)
                            )
                        } catch (e2: Exception) {
                            Toast.makeText(
                                this,
                                "Não consegui abrir as configurações.",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
                .setNegativeButton("Cancelar", null)
                .show()
            return
        }
        Toast.makeText(this, "Definindo como toque...", Toast.LENGTH_SHORT)
            .show()
        Thread {
            val message = doSetRingtone(item)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    /** Roda em background. Retorna a mensagem honesta do resultado. */
    private fun doSetRingtone(item: PlayItem): String {
        val uri = try {
            Uri.parse(item.uri)
        } catch (e: Exception) {
            null
        }
        if (uri != null && item.uri.startsWith("content://")) {
            // 1) Direto no URI da música.
            if (trySetRingtoneUri(uri)) {
                return "Toque definido: " + item.title + "."
            }
            // 2) Marca como toque no MediaStore e tenta de novo.
            try {
                val values = ContentValues()
                values.put(MediaStore.Audio.Media.IS_RINGTONE, 1)
                contentResolver.update(uri, values, null, null)
            } catch (e: Exception) {
            }
            if (trySetRingtoneUri(uri)) {
                return "Toque definido: " + item.title + "."
            }
        }
        // 3) Insere uma cópia como toque (pasta Ringtones) e define.
        val inserted = insertRingtoneCopy(item)
        if (inserted != null && trySetRingtoneUri(inserted)) {
            return "Toque definido: " + item.title + "."
        }
        if (inserted != null) {
            try {
                contentResolver.delete(inserted, null, null)
            } catch (e: Exception) {
            }
        }
        return "Não consegui definir como toque neste aparelho. " +
            "A música continua tocando normalmente."
    }

    private fun trySetRingtoneUri(uri: Uri): Boolean {
        return try {
            RingtoneManager.setActualDefaultRingtoneUri(
                this, RingtoneManager.TYPE_RINGTONE, uri
            )
            val actual = RingtoneManager.getActualDefaultRingtoneUri(
                this, RingtoneManager.TYPE_RINGTONE
            )
            actual != null && actual.toString() == uri.toString()
        } catch (e: Exception) {
            false
        }
    }

    private fun insertRingtoneCopy(item: PlayItem): Uri? {
        val mime = guessMime(item)
        val values = ContentValues()
        values.put(MediaStore.Audio.Media.TITLE, item.title)
        values.put(MediaStore.Audio.Media.ARTIST, item.subtitle)
        if (item.album.isNotBlank()) {
            values.put(MediaStore.Audio.Media.ALBUM, item.album)
        }
        values.put(MediaStore.Audio.Media.MIME_TYPE, mime)
        values.put(MediaStore.Audio.Media.IS_RINGTONE, 1)
        values.put(MediaStore.Audio.Media.IS_NOTIFICATION, 0)
        values.put(MediaStore.Audio.Media.IS_ALARM, 0)
        values.put(MediaStore.Audio.Media.IS_MUSIC, 0)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            // Android antigo: registra o próprio arquivo como toque.
            val path = item.path.ifBlank {
                if (item.uri.startsWith("/")) item.uri else ""
            }
            if (path.isBlank() || !File(path).isFile) return null
            @Suppress("DEPRECATION")
            values.put(MediaStore.Audio.Media.DATA, path)
            return try {
                contentResolver.insert(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values
                )
            } catch (e: Exception) {
                null
            }
        }

        values.put(
            MediaStore.Audio.Media.RELATIVE_PATH,
            Environment.DIRECTORY_RINGTONES
        )
        values.put(MediaStore.Audio.Media.IS_PENDING, 1)
        val inserted = try {
            contentResolver.insert(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values
            )
        } catch (e: Exception) {
            null
        } ?: return null
        try {
            val source = when {
                item.uri.startsWith("content://") ->
                    contentResolver.openInputStream(Uri.parse(item.uri))
                item.path.isNotBlank() && File(item.path).isFile ->
                    FileInputStream(File(item.path))
                item.uri.startsWith("/") && File(item.uri).isFile ->
                    FileInputStream(File(item.uri))
                else -> null
            } ?: throw IllegalStateException("sem fonte")
            source.use { input ->
                val output = contentResolver.openOutputStream(inserted)
                    ?: throw IllegalStateException("sem destino")
                output.use { input.copyTo(it) }
            }
            val done = ContentValues()
            done.put(MediaStore.Audio.Media.IS_PENDING, 0)
            contentResolver.update(inserted, done, null, null)
            return inserted
        } catch (e: Exception) {
            try {
                contentResolver.delete(inserted, null, null)
            } catch (e2: Exception) {
            }
            return null
        }
    }

    private fun guessMime(item: PlayItem): String {
        if (item.uri.startsWith("content://")) {
            try {
                contentResolver.getType(Uri.parse(item.uri))?.let { return it }
            } catch (e: Exception) {
            }
        }
        val name = item.path.ifBlank { item.uri }
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            ?: "audio/mpeg"
    }

    // ---------- esconder ----------

    private fun confirmHide(item: PlayItem) {
        AlertDialog.Builder(this)
            .setTitle("Esconder esta música?")
            .setMessage(
                "Ela some da biblioteca do DustMusic, sem apagar o " +
                    "arquivo do aparelho, e sai da fila atual."
            )
            .setPositiveButton("Esconder") { _, _ -> doHide(item) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun doHide(item: PlayItem) {
        MusicStore.setHidden(this, item.id, true)
        val queue = PlayerService.queueItems
        val willEmpty = queue.isNotEmpty() && queue.all { it.id == item.id }
        if (willEmpty) suppressFinishForUndo = true
        PlayerService.removeFromQueue(this, item.id)
        if (willEmpty) {
            // A fila esvaziou e o player parou: oferece desfazer
            // antes de fechar a tela.
            AlertDialog.Builder(this)
                .setTitle("Música escondida")
                .setMessage("Ela sumiu da biblioteca. Quer desfazer?")
                .setPositiveButton("Desfazer") { _, _ ->
                    MusicStore.setHidden(this, item.id, false)
                    Toast.makeText(
                        this, "Música restaurada na biblioteca.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                .setNegativeButton("OK", null)
                .setOnDismissListener {
                    suppressFinishForUndo = false
                    if (PlayerService.currentItem == null) finish()
                }
                .show()
        } else {
            undoItem = item
            undoBar.visibility = View.VISIBLE
            undoBar.alpha = 0f
            undoBar.animate().alpha(1f).setDuration(200).start()
            handler.removeCallbacks(hideUndoRunnable)
            handler.postDelayed(hideUndoRunnable, 6000)
            refresh()
        }
    }

    // ---------- excluir ----------

    private fun confirmDelete(item: PlayItem) {
        AlertDialog.Builder(this)
            .setTitle("Excluir música?")
            .setMessage(
                "\"" + item.title + "\" será apagada do aparelho. " +
                    "Isso não tem desfazer."
            )
            .setPositiveButton("Excluir") { _, _ -> deleteSong(item) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun deleteSong(item: PlayItem) {
        val uri = try {
            Uri.parse(item.uri)
        } catch (e: Exception) {
            null
        }
        // Android 11+: o sistema pede a confirmação de exclusão.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            uri != null && item.uri.startsWith("content://media")
        ) {
            try {
                val request = MediaStore.createDeleteRequest(
                    contentResolver, listOf(uri)
                )
                pendingDeleteItem = item
                startIntentSenderForResult(
                    request.intentSender, REQ_DELETE, null, 0, 0, 0
                )
                return
            } catch (e: Exception) {
                pendingDeleteItem = null
                // Cai para a tentativa direta abaixo.
            }
        }
        Thread {
            var deleted = false
            var recoverableSender: IntentSender? = null
            if (uri != null && item.uri.startsWith("content://")) {
                try {
                    deleted = contentResolver.delete(uri, null, null) > 0
                } catch (e: Exception) {
                    // Android 10: RecoverableSecurityException traz um
                    // pedido de permissão para excluir. Por reflexão
                    // para não referenciar a classe (API 29) em
                    // aparelhos mais antigos.
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                        e.javaClass.name ==
                        "android.app.RecoverableSecurityException"
                    ) {
                        recoverableSender = try {
                            val userAction = e.javaClass
                                .getMethod("getUserAction").invoke(e)
                            val actionIntent = userAction.javaClass
                                .getMethod("getActionIntent")
                                .invoke(userAction) as android.app.PendingIntent
                            actionIntent.intentSender
                        } catch (e2: Exception) {
                            null
                        }
                    }
                }
            }
            if (!deleted && recoverableSender == null) {
                val path = item.path.ifBlank {
                    if (item.uri.startsWith("/")) item.uri else ""
                }
                if (path.isNotBlank()) {
                    try {
                        deleted = File(path).delete()
                    } catch (e: Exception) {
                    }
                }
            }
            val finalDeleted = deleted
            val finalRecoverable = recoverableSender
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when {
                    finalDeleted -> afterDeleteSuccess(item)
                    finalRecoverable != null -> {
                        try {
                            pendingDeleteItem = item
                            startIntentSenderForResult(
                                finalRecoverable,
                                REQ_DELETE, null, 0, 0, 0
                            )
                        } catch (e: Exception) {
                            pendingDeleteItem = null
                            Toast.makeText(
                                this,
                                "Não consegui excluir esta música.",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                    else -> Toast.makeText(
                        this,
                        "Não consegui excluir esta música. " +
                            "Ela continua na biblioteca.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }.start()
    }

    private fun afterDeleteSuccess(item: PlayItem) {
        MusicStore.removeSongEverywhere(this, item.id)
        PlayerService.removeFromQueue(this, item.id)
        Toast.makeText(this, "Música excluída.", Toast.LENGTH_SHORT).show()
        refresh()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_DELETE) return
        val item = pendingDeleteItem
        pendingDeleteItem = null
        if (item == null) return
        if (resultCode == RESULT_OK) {
            afterDeleteSuccess(item)
        } else {
            Toast.makeText(
                this,
                "Exclusão cancelada. A música continua na biblioteca.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    // ---------- editar metadados ----------

    private fun editMeta(item: PlayItem) {
        val override = MusicStore.overrideFor(this, item.id)
        val density = resources.displayMetrics.density
        val wrapper = LinearLayout(this)
        wrapper.orientation = LinearLayout.VERTICAL
        val pad = (20 * density).toInt()
        wrapper.setPadding(pad, (8 * density).toInt(), pad, 0)

        fun field(hint: String, value: String): EditText {
            val input = EditText(this)
            input.hint = hint
            input.setSingleLine(true)
            input.setText(value)
            wrapper.addView(input)
            return input
        }

        val titleInput = field(
            "Título",
            override?.title?.ifBlank { item.title } ?: item.title
        )
        val artistInput = field(
            "Artista",
            override?.artist?.ifBlank { item.subtitle } ?: item.subtitle
        )
        val albumInput = field(
            "Álbum",
            override?.album?.ifBlank { item.album } ?: item.album
        )

        val dialog = AlertDialog.Builder(this)
            .setTitle("Editar música")
            .setView(wrapper)
            .setPositiveButton("Salvar", null)
            .setNegativeButton("Cancelar", null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val title = titleInput.text.toString().trim()
            if (title.isEmpty()) {
                Toast.makeText(
                    this, "O título não pode ficar vazio.", Toast.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }
            val artist = artistInput.text.toString().trim()
                .ifBlank { "Artista desconhecido" }
            val album = albumInput.text.toString().trim()
            MusicStore.saveOverride(
                this, item.id,
                MusicStore.MetaOverride(title, artist, album)
            )
            if (PlayerService.currentItem?.id == item.id) {
                PlayerService.updateCurrentMeta(this, title, artist, album)
            }
            dialog.dismiss()
            Toast.makeText(this, "Música atualizada.", Toast.LENGTH_SHORT)
                .show()
            refresh()
        }
    }

    companion object {
        private const val REQ_RECORD_AUDIO = 4101
        private const val REQ_DELETE = 4102
    }
}
