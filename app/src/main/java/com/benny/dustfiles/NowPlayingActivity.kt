package com.benny.dustfiles

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Outline
import android.media.audiofx.AudioEffect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Size
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Tela cheia "tocando agora" do DustMusic, estilo Apple Music:
 * fundo com a capa desfocada/escurecida, capa grande arredondada com
 * sombra, controles grandes e fileira discreta embaixo
 * (aleatório, equalizador, Letra, repetir, fila).
 * Voltar minimiza sem parar a música.
 */
class NowPlayingActivity : Activity() {

    private lateinit var ivBackground: ImageView
    private lateinit var ivArt: ImageView
    private lateinit var tvTitle: TextView
    private lateinit var tvArtist: TextView
    private lateinit var seek: SeekBar
    private lateinit var tvPos: TextView
    private lateinit var tvDur: TextView
    private lateinit var btnPlay: ImageButton
    private lateinit var btnFav: ImageButton
    private lateinit var btnShuffle: ImageButton
    private lateinit var btnRepeat: ImageButton

    private var seeking = false
    private var resumed = false
    private var shownItemId: String? = null

    private val handler = Handler(Looper.getMainLooper())
    private val pollRunnable = object : Runnable {
        override fun run() {
            updateProgress()
            if (resumed) handler.postDelayed(this, 500)
        }
    }

    private val playerListener: () -> Unit = {
        runOnUiThread { refresh() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_now_playing)

        ivBackground = findViewById(R.id.ivNpBackground)
        ivArt = findViewById(R.id.ivNpArt)
        tvTitle = findViewById(R.id.tvNpTitle)
        tvArtist = findViewById(R.id.tvNpArtist)
        seek = findViewById(R.id.seekNp)
        tvPos = findViewById(R.id.tvNpPos)
        tvDur = findViewById(R.id.tvNpDur)
        btnPlay = findViewById(R.id.btnNpPlay)
        btnFav = findViewById(R.id.btnNpFav)
        btnShuffle = findViewById(R.id.btnNpShuffle)
        btnRepeat = findViewById(R.id.btnNpRepeat)

        // Cantos bem arredondados na capa (clip + sombra do elevation).
        val radius = 28f * resources.displayMetrics.density
        ivArt.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        ivArt.clipToOutline = true

        findViewById<ImageButton>(R.id.btnNpClose).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.btnNpPrev).setOnClickListener { PlayerService.prev(this) }
        btnPlay.setOnClickListener { PlayerService.toggle(this) }
        findViewById<ImageButton>(R.id.btnNpNext).setOnClickListener { PlayerService.next(this) }
        btnShuffle.setOnClickListener { PlayerService.toggleShuffle(this); refresh() }
        btnRepeat.setOnClickListener { PlayerService.cycleRepeat(this); refresh() }
        btnFav.setOnClickListener { toggleFavorite() }
        findViewById<ImageButton>(R.id.btnNpMenu).setOnClickListener { showMenu() }
        findViewById<ImageButton>(R.id.btnNpEq).setOnClickListener { openEqualizer() }
        findViewById<View>(R.id.btnNpLyrics).setOnClickListener { showLyrics() }
        findViewById<ImageButton>(R.id.btnNpQueue).setOnClickListener { showQueue() }

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val dur = PlayerService.durationMs()
                    if (dur > 0) tvPos.text = formatTime(dur.toLong() * progress / 1000)
                }
            }
            override fun onStartTrackingTouch(bar: SeekBar?) { seeking = true }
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
        handler.removeCallbacks(pollRunnable)
        handler.postDelayed(pollRunnable, 500)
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
        btnShuffle.alpha = if (PlayerService.shuffle) 1f else 0.45f
        btnRepeat.alpha = if (PlayerService.repeatMode == 0) 0.45f else 1f
        btnFav.setImageResource(
            if (isFavorite(item.id)) R.drawable.ic_heart_filled else R.drawable.ic_heart
        )
        if (shownItemId != item.id) {
            shownItemId = item.id
            loadArt(item)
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

    // ---------- capa + fundo desfocado ----------

    private fun loadArt(item: PlayItem) {
        ivArt.setImageResource(R.drawable.ic_album)
        ivBackground.setImageDrawable(null)
        val artUri = item.artUri ?: return
        if (!artUri.startsWith("content://") && !artUri.startsWith("file://")) return
        Thread {
            val bitmap = decodeArt(Uri.parse(artUri), 900)
            if (bitmap != null) {
                val blurred = blurBitmap(bitmap)
                runOnUiThread {
                    if (isFinishing || isDestroyed || shownItemId != item.id) return@runOnUiThread
                    ivArt.setImageBitmap(bitmap)
                    if (blurred != null) ivBackground.setImageBitmap(blurred)
                }
            }
        }.start()
    }

    private fun decodeArt(uri: Uri, sizePx: Int): Bitmap? {
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                contentResolver.loadThumbnail(uri, Size(sizePx, sizePx), null)
            } else {
                contentResolver.openInputStream(uri)?.use { input ->
                    val bytes = input.readBytes()
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    var sample = 1
                    while (bounds.outWidth / (sample * 2) >= sizePx &&
                        bounds.outHeight / (sample * 2) >= sizePx
                    ) sample *= 2
                    BitmapFactory.decodeByteArray(
                        bytes, 0, bytes.size,
                        BitmapFactory.Options().apply { inSampleSize = sample }
                    )
                }
            }
        } catch (e: Exception) {
            null
        }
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
                        var r = 0; var g = 0; var b = 0; var n = 0
                        for (dy in -2..2) {
                            for (dx in -2..2) {
                                val nx = x + dx; val ny = y + dy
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

    // ---------- favorito / menu / playlist ----------

    private fun prefs() = getSharedPreferences("dust_music", Context.MODE_PRIVATE)

    private fun favIds(): MutableSet<String> {
        val raw = prefs().getString("fav_song_ids", null) ?: return mutableSetOf()
        val set = mutableSetOf<String>()
        try {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) set.add(array.optString(i))
        } catch (e: Exception) {
        }
        return set
    }

    private fun isFavorite(id: String): Boolean = favIds().contains(id)

    private fun toggleFavorite() {
        val item = PlayerService.currentItem ?: return
        val set = favIds()
        if (set.contains(item.id)) {
            set.remove(item.id)
            Toast.makeText(this, "Removida dos favoritos", Toast.LENGTH_SHORT).show()
        } else {
            set.add(item.id)
            Toast.makeText(this, "Adicionada aos favoritos", Toast.LENGTH_SHORT).show()
        }
        val array = JSONArray()
        set.forEach { array.put(it) }
        prefs().edit().putString("fav_song_ids", array.toString()).apply()
        refresh()
    }

    private fun showMenu() {
        val item = PlayerService.currentItem ?: return
        val options = arrayOf("Adicionar à playlist", "Ver letra", "Equalizador")
        AlertDialog.Builder(this)
            .setTitle(item.title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> choosePlaylist(item)
                    1 -> showLyrics()
                    2 -> openEqualizer()
                }
            }
            .show()
    }

    private fun playlists(): MutableList<JSONObject> {
        val raw = prefs().getString("playlists", null) ?: return mutableListOf()
        val list = mutableListOf<JSONObject>()
        try {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                array.optJSONObject(i)?.let { list.add(it) }
            }
        } catch (e: Exception) {
        }
        return list
    }

    private fun savePlaylists(list: List<JSONObject>) {
        val array = JSONArray()
        list.forEach { array.put(it) }
        prefs().edit().putString("playlists", array.toString()).apply()
    }

    private fun choosePlaylist(item: PlayItem) {
        val list = playlists()
        val names = list.map { it.optString("name", "Playlist") }.toMutableList()
        names.add("Nova playlist...")
        AlertDialog.Builder(this)
            .setTitle("Adicionar à playlist")
            .setItems(names.toTypedArray()) { _, which ->
                if (which == names.lastIndex) {
                    promptNewPlaylist { name ->
                        val created = JSONObject()
                            .put("name", name)
                            .put("songIds", JSONArray().put(item.id))
                        list.add(created)
                        savePlaylists(list)
                        Toast.makeText(this, "Adicionada a " + name, Toast.LENGTH_SHORT).show()
                    }
                } else {
                    val playlist = list[which]
                    val ids = playlist.optJSONArray("songIds") ?: JSONArray()
                    var exists = false
                    for (i in 0 until ids.length()) {
                        if (ids.optString(i) == item.id) exists = true
                    }
                    if (exists) {
                        Toast.makeText(this, "Já está nessa playlist", Toast.LENGTH_SHORT).show()
                    } else {
                        ids.put(item.id)
                        playlist.put("songIds", ids)
                        savePlaylists(list)
                        Toast.makeText(
                            this,
                            "Adicionada a " + playlist.optString("name"),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            .show()
    }

    private fun promptNewPlaylist(onName: (String) -> Unit) {
        val input = EditText(this)
        input.hint = "Nome da playlist"
        AlertDialog.Builder(this)
            .setTitle("Nova playlist")
            .setView(input)
            .setPositiveButton("Criar") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) onName(name)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ---------- equalizador / letra / fila ----------

    private fun openEqualizer() {
        val sessionId = PlayerService.audioSessionId
        if (sessionId == 0) {
            Toast.makeText(this, "Comece a tocar uma música primeiro.", Toast.LENGTH_SHORT).show()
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

    private fun showLyrics() {
        val item = PlayerService.currentItem ?: return
        Toast.makeText(this, "Procurando a letra...", Toast.LENGTH_SHORT).show()
        Thread {
            val lyrics = findLyrics(item)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (lyrics.isNullOrBlank()) {
                    AlertDialog.Builder(this)
                        .setTitle("Letra")
                        .setMessage("Sem letra nesta música. Se houver um arquivo .lrc com o mesmo nome ao lado dela, ou letra embutida no MP3, ela aparece aqui.")
                        .setPositiveButton("OK", null)
                        .show()
                } else {
                    AlertDialog.Builder(this)
                        .setTitle(item.title)
                        .setMessage(lyrics)
                        .setPositiveButton("Fechar", null)
                        .show()
                }
            }
        }.start()
    }

    private fun findLyrics(item: PlayItem): String? {
        val path = item.path
        if (path.isNotBlank()) {
            // Arquivo .lrc ao lado da música.
            try {
                val songFile = File(path)
                val lrc = File(songFile.parentFile, songFile.nameWithoutExtension + ".lrc")
                if (lrc.isFile) {
                    val text = lrc.readText(Charsets.UTF_8)
                        .replace(Regex("\\[[0-9:.]+\\]"), "")
                        .trim()
                    if (text.isNotBlank()) return text
                }
            } catch (e: Exception) {
            }
            // Letra embutida no ID3 (USLT) do MP3.
            try {
                return readId3Lyrics(File(path))
            } catch (e: Exception) {
                return null
            }
        }
        return null
    }

    /** Lê o frame USLT de um MP3 com ID3v2.2/2.3/2.4. */
    private fun readId3Lyrics(file: File): String? {
        if (!file.isFile) return null
        val bytes = file.inputStream().use { input ->
            val header = ByteArray(10)
            if (input.read(header) < 10) return null
            if (header[0] != 'I'.code.toByte() ||
                header[1] != 'D'.code.toByte() ||
                header[2] != '3'.code.toByte()
            ) return null
            val major = header[3].toInt()
            val tagSize = ((header[6].toInt() and 0x7F) shl 21) or
                ((header[7].toInt() and 0x7F) shl 14) or
                ((header[8].toInt() and 0x7F) shl 7) or
                (header[9].toInt() and 0x7F)
            val toRead = tagSize.coerceAtMost(2 * 1024 * 1024)
            val body = ByteArray(toRead)
            var read = 0
            while (read < toRead) {
                val n = input.read(body, read, toRead - read)
                if (n < 0) break
                read += n
            }
            if (read <= 0) return null
            Pair(major, body.copyOf(read))
        }
        val major = bytes.first
        val body = bytes.second
        var pos = 0
        while (pos + 10 <= body.size) {
            val frameId = String(body, pos, 4, Charsets.ISO_8859_1)
            if (frameId[0] == '\u0000') break
            val frameSize = if (major >= 4) {
                ((body[pos + 4].toInt() and 0x7F) shl 21) or
                    ((body[pos + 5].toInt() and 0x7F) shl 14) or
                    ((body[pos + 6].toInt() and 0x7F) shl 7) or
                    (body[pos + 7].toInt() and 0x7F)
            } else {
                ((body[pos + 4].toInt() and 0xFF) shl 24) or
                    ((body[pos + 5].toInt() and 0xFF) shl 16) or
                    ((body[pos + 6].toInt() and 0xFF) shl 8) or
                    (body[pos + 7].toInt() and 0xFF)
            }
            if (frameSize <= 0 || pos + 10 + frameSize > body.size) break
            if (frameId == "USLT") {
                return decodeUslt(body.copyOfRange(pos + 10, pos + 10 + frameSize))
            }
            pos += 10 + frameSize
        }
        return null
    }

    private fun decodeUslt(frame: ByteArray): String? {
        if (frame.size < 5) return null
        val encoding = frame[0].toInt()
        // 1 byte encoding + 3 bytes idioma + descrição terminada em zero.
        var start = 4
        if (encoding == 1 || encoding == 2) {
            while (start + 1 < frame.size &&
                !(frame[start].toInt() == 0 && frame[start + 1].toInt() == 0)
            ) start += 2
            start += 2
        } else {
            while (start < frame.size && frame[start].toInt() != 0) start++
            start++
        }
        if (start >= frame.size) return null
        val charset = when (encoding) {
            1 -> Charsets.UTF_16
            2 -> Charsets.UTF_16BE
            3 -> Charsets.UTF_8
            else -> Charsets.ISO_8859_1
        }
        val text = String(frame, start, frame.size - start, charset)
            .replace("\u0000", "")
            .trim()
        return text.ifBlank { null }
    }

    private fun showQueue() {
        val queue = PlayerService.queueItems
        if (queue.isEmpty()) {
            Toast.makeText(this, "Fila vazia.", Toast.LENGTH_SHORT).show()
            return
        }
        val current = PlayerService.currentIndex
        val names = queue.mapIndexed { index, item ->
            (if (index == current) "Tocando: " else "") + item.title + " - " + item.subtitle
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Fila")
            .setItems(names) { _, which ->
                PlayerService.playQueue(this, queue, which)
            }
            .setNegativeButton("Fechar", null)
            .show()
    }
}
