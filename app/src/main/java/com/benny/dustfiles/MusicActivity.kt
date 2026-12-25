package com.benny.dustfiles

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.util.LruCache
import android.util.Size
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.SectionIndexer
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * DustMusic v3.3: abas pílulas roláveis nesta ordem — Vídeos, Músicas,
 * Playlists, Pastas, Artistas, Álbuns — começando em Músicas, com
 * deslize horizontal do dedo trocando de aba.
 *
 * Playlists, favoritos, escondidas, recentes e metadados editados vivem
 * só no [MusicStore]: esta tela relê tudo fresco em onResume, antes de
 * abrir uma playlist e depois de cada mutação. Nunca salva cópia velha
 * por cima (era o bug da playlist que voltava vazia da tela cheia).
 */
class MusicActivity : Activity() {

    data class Song(
        val id: Long,
        val title: String,
        val artist: String,
        val album: String,
        val albumId: Long,
        val durationMs: Long,
        val path: String
    ) {
        fun uri(): Uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
        fun artUri(): String = "content://media/external/audio/albumart/" + albumId
        fun folder(): String = File(path).parentFile?.name ?: "Pasta desconhecida"
        fun toPlayItem(): PlayItem = PlayItem(
            uri = uri().toString(),
            title = title,
            subtitle = artist,
            artUri = artUri(),
            isRadio = false,
            id = id.toString(),
            album = album,
            path = path
        )
    }

    data class VideoItem(
        val id: Long,
        val title: String,
        val durationMs: Long,
        val path: String
    ) {
        fun uri(): Uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
        fun folder(): String = File(path).parentFile?.name ?: "Pasta desconhecida"
    }

    data class Group(val name: String, val songs: List<Song>)

    /** Linha da aba Playlists: do usuário ou especial automática. */
    data class PlaylistRow(val name: String, val songIds: List<String>, val special: Int)

    private lateinit var listMusic: ListView
    private lateinit var boxEmpty: LinearLayout
    private lateinit var tvEmpty: TextView
    private lateinit var btnGrant: Button
    private lateinit var tvSubtitle: TextView
    private lateinit var etSearch: EditText
    private lateinit var tabsScroll: HorizontalScrollView
    private lateinit var tabButtons: List<Button>
    private lateinit var btnToggleHidden: Button

    private lateinit var panelNow: LinearLayout
    private lateinit var ivNowArt: ImageView
    private lateinit var tvNowTitle: TextView
    private lateinit var tvNowArtist: TextView
    private lateinit var seekNow: SeekBar
    private lateinit var tvPosNow: TextView
    private lateinit var tvDurNow: TextView
    private lateinit var btnNowPlay: ImageButton
    private lateinit var btnShuffle: ImageButton
    private lateinit var btnRepeat: ImageButton
    private lateinit var tvRepeatState: TextView
    private lateinit var btnFavSong: ImageButton
    private lateinit var btnPlaylistAction: Button

    private var tab = TAB_SONGS
    private var rawSongs: List<Song> = emptyList()
    private var allSongs: List<Song> = emptyList()
    private var allVideos: List<VideoItem> = emptyList()
    private var visibleSongs: List<Song> = emptyList()
    private var visibleVideos: List<VideoItem> = emptyList()
    private var visibleGroups: List<Group> = emptyList()
    private var visiblePlaylistRows: List<PlaylistRow> = emptyList()
    private var showingGroups = false
    private var groupTitle: String? = null
    private var groupSongs: List<Song>? = null
    private var groupKey: String? = null
    private var groupKind = TAB_SONGS
    private var currentPlaylistName: String? = null
    private var specialKind = SPECIAL_NONE
    private var query = ""
    private var songsLoaded = false
    private var songsLoading = false
    private var videosLoaded = false
    private var videosLoading = false
    private var askedNotif = false
    private var askedVideoThisSession = false
    private var seeking = false
    private var resumed = false
    private var showHidden = false
    private var lastRecentId: String? = null
    private var suppressClickUntil = 0L

    // Espelhos de leitura do MusicStore, sempre relidos (reloadStore).
    private var favIds: MutableSet<String> = mutableSetOf()
    private var hiddenIds: MutableSet<String> = mutableSetOf()
    private var recentIds: MutableList<String> = mutableListOf()
    private var playlists: MutableList<MusicStore.Playlist> = mutableListOf()

    private val lyricsCache = ConcurrentHashMap<String, Boolean>()
    private val lyricsPending: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val videoThumbCache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private val handler = Handler(Looper.getMainLooper())
    private val pollRunnable = object : Runnable {
        override fun run() {
            updateProgress()
            if (panelNow.visibility == View.VISIBLE) handler.postDelayed(this, 500)
        }
    }

    private val playerListener: () -> Unit = {
        runOnUiThread {
            val current = PlayerService.currentItem
            if (current != null && !current.isRadio && PlayerService.isPlaying) {
                registerRecent(current.id)
            }
            updateNowPanel()
            (listMusic.adapter as? MusicAdapter)?.notifyDataSetChanged()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_music)

        listMusic = findViewById(R.id.listMusic)
        boxEmpty = findViewById(R.id.boxMusicEmpty)
        tvEmpty = findViewById(R.id.tvMusicEmpty)
        btnGrant = findViewById(R.id.btnGrantMusic)
        tvSubtitle = findViewById(R.id.tvMusicSubtitle)
        etSearch = findViewById(R.id.etMusicSearch)
        tabsScroll = findViewById(R.id.tabsScroll)
        btnToggleHidden = findViewById(R.id.btnToggleHidden)
        tabButtons = listOf(
            findViewById(R.id.btnTabVideos),
            findViewById(R.id.btnTabSongs),
            findViewById(R.id.btnTabPlaylists),
            findViewById(R.id.btnTabFolders),
            findViewById(R.id.btnTabArtists),
            findViewById(R.id.btnTabAlbums)
        )
        panelNow = findViewById(R.id.panelNow)
        ivNowArt = findViewById(R.id.ivNowArt)
        tvNowTitle = findViewById(R.id.tvNowTitle)
        tvNowArtist = findViewById(R.id.tvNowArtist)
        seekNow = findViewById(R.id.seekNow)
        tvPosNow = findViewById(R.id.tvPosNow)
        tvDurNow = findViewById(R.id.tvDurNow)
        btnNowPlay = findViewById(R.id.btnNowPlay)
        btnShuffle = findViewById(R.id.btnShuffle)
        btnRepeat = findViewById(R.id.btnRepeat)
        tvRepeatState = findViewById(R.id.tvRepeatState)
        btnFavSong = findViewById(R.id.btnFavSong)
        btnPlaylistAction = findViewById(R.id.btnPlaylistAction)
        roundCorners(ivNowArt)

        listMusic.adapter = MusicAdapter()

        findViewById<ImageButton>(R.id.btnMusicBack).setOnClickListener { onBackPressed() }
        tabButtons.forEachIndexed { index, button ->
            button.setOnClickListener { selectTab(index, directionOf(index)) }
        }
        btnToggleHidden.setOnClickListener {
            showHidden = !showHidden
            reloadStore()
            Toast.makeText(
                this,
                if (showHidden) "Mostrando também as músicas escondidas"
                else "Músicas escondidas ocultas de novo",
                Toast.LENGTH_SHORT
            ).show()
        }
        btnGrant.setOnClickListener {
            if (tab == TAB_VIDEOS) requestVideoPermission(withExplanation = true)
            else requestMusicPermission(withExplanation = true)
        }
        btnPlaylistAction.setOnClickListener {
            val open = groupSongs
            if (open != null) {
                val songs = visibleSongs.ifEmpty { open }
                if (songs.isNotEmpty()) playSongs(songs, 0)
                else Toast.makeText(
                    this,
                    "Nada para tocar aqui. Segure numa música para adicionar.",
                    Toast.LENGTH_LONG
                ).show()
            } else {
                promptPlaylistName("Nova playlist", "") { name ->
                    val existed = MusicStore.loadPlaylists(this).any { it.name == name }
                    MusicStore.createPlaylist(this, name)
                    reloadStore()
                    Toast.makeText(
                        this,
                        if (existed) "Já existe uma playlist chamada " + name
                        else "Playlist criada: " + name,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString()?.trim()?.lowercase(Locale.ROOT) ?: ""
                refreshList()
            }
        })

        listMusic.setOnItemClickListener { _, _, position, _ ->
            handleMusicItemClick(position)
        }
        listMusic.setOnItemLongClickListener { _, _, position, _ ->
            handleMusicItemLongClick(position)
            true
        }
        installSwipe(listMusic)
        installSwipe(boxEmpty)

        findViewById<ImageButton>(R.id.btnNowPrev).setOnClickListener { PlayerService.prev(this) }
        btnNowPlay.setOnClickListener { PlayerService.toggle(this) }
        findViewById<ImageButton>(R.id.btnNowNext).setOnClickListener { PlayerService.next(this) }
        btnShuffle.setOnClickListener { PlayerService.toggleShuffle(this); updateNowPanel() }
        btnRepeat.setOnClickListener { PlayerService.cycleRepeat(this); updateNowPanel() }
        btnFavSong.setOnClickListener { toggleFavCurrentSong() }

        seekNow.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val dur = PlayerService.durationMs()
                    if (dur > 0) tvPosNow.text = formatTime(dur.toLong() * progress / 1000)
                }
            }
            override fun onStartTrackingTouch(bar: SeekBar?) { seeking = true }
            override fun onStopTrackingTouch(bar: SeekBar?) {
                seeking = false
                val dur = PlayerService.durationMs()
                if (dur > 0 && bar != null) PlayerService.seekTo(this@MusicActivity, dur * bar.progress / 1000)
            }
        })

        MiniPlayer.bind(this)
        PlayerService.addListener(playerListener)
        reloadStore()
        selectTab(TAB_SONGS, 0)
        updateNowPanel()

        if (hasMusicPermission()) loadSongs() else requestMusicPermission(withExplanation = true)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        // Volta da tela cheia (ou de qualquer lugar): relê playlists,
        // favoritos, escondidas, overrides e recentes do MusicStore.
        reloadStore()
        updateNowPanel()
        if (!songsLoaded && hasMusicPermission()) loadSongs()
        if (tab == TAB_VIDEOS && !videosLoaded && hasVideoPermission()) loadVideos()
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
        if (groupSongs != null || currentPlaylistName != null ||
            specialKind != SPECIAL_NONE || groupKey != null
        ) {
            clearGroup()
            showingGroups = tab == TAB_FOLDERS || tab == TAB_ARTISTS || tab == TAB_ALBUMS
            reloadStore()
        } else {
            super.onBackPressed()
        }
    }

    // ---------- permissões ----------

    private fun prefs() = getSharedPreferences("dust_music", Context.MODE_PRIVATE)

    private fun musicPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun videoPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun hasMusicPermission(): Boolean =
        checkSelfPermission(musicPermission()) == PackageManager.PERMISSION_GRANTED

    private fun hasVideoPermission(): Boolean =
        checkSelfPermission(videoPermission()) == PackageManager.PERMISSION_GRANTED

    private fun requestMusicPermission(withExplanation: Boolean) {
        val permission = musicPermission()
        val explain = withExplanation &&
            (shouldShowRequestPermissionRationale(permission) ||
                !prefs().getBoolean(KEY_ASKED_AUDIO, false))
        if (explain) {
            AlertDialog.Builder(this)
                .setTitle("Acesso às suas músicas")
                .setMessage("O DustMusic precisa de permissão para ler os arquivos de áudio do aparelho e montar sua biblioteca. Nada sai do seu celular.")
                .setPositiveButton("Continuar") { _, _ -> doRequestMusicPermission() }
                .setNegativeButton("Agora não") { _, _ -> refreshList() }
                .setOnCancelListener { refreshList() }
                .show()
        } else {
            doRequestMusicPermission()
        }
    }

    private fun doRequestMusicPermission() {
        prefs().edit().putBoolean(KEY_ASKED_AUDIO, true).apply()
        requestPermissions(arrayOf(musicPermission()), REQ_AUDIO)
    }

    private fun requestVideoPermission(withExplanation: Boolean) {
        askedVideoThisSession = true
        val permission = videoPermission()
        val explain = withExplanation &&
            (shouldShowRequestPermissionRationale(permission) ||
                !prefs().getBoolean(KEY_ASKED_VIDEO, false))
        if (explain) {
            AlertDialog.Builder(this)
                .setTitle("Acesso aos seus vídeos")
                .setMessage("Para mostrar a aba Vídeos, o DustMusic precisa de permissão para ler os vídeos do aparelho. Nada sai do seu celular.")
                .setPositiveButton("Continuar") { _, _ -> doRequestVideoPermission() }
                .setNegativeButton("Agora não") { _, _ -> refreshList() }
                .setOnCancelListener { refreshList() }
                .show()
        } else {
            doRequestVideoPermission()
        }
    }

    private fun doRequestVideoPermission() {
        prefs().edit().putBoolean(KEY_ASKED_VIDEO, true).apply()
        requestPermissions(arrayOf(videoPermission()), REQ_VIDEO)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.isNotEmpty() &&
            grantResults[0] == PackageManager.PERMISSION_GRANTED
        when (requestCode) {
            REQ_AUDIO -> if (granted) loadSongs() else refreshList()
            REQ_VIDEO -> if (granted) loadVideos() else refreshList()
        }
        // No Android antigo áudio e vídeo são a mesma permissão.
        if (granted && Build.VERSION.SDK_INT < 33) {
            if (!songsLoaded) loadSongs()
            if (tab == TAB_VIDEOS && !videosLoaded) loadVideos()
        }
    }

    // ---------- carregamento (MediaStore) ----------

    private fun loadSongs() {
        if (songsLoaded || songsLoading || !hasMusicPermission()) return
        songsLoading = true
        refreshList()
        Thread {
            val songs = mutableListOf<Song>()
            try {
                val projection = arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.ALBUM,
                    MediaStore.Audio.Media.ALBUM_ID,
                    MediaStore.Audio.Media.DURATION,
                    MediaStore.Audio.Media.DATA
                )
                contentResolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    MediaStore.Audio.Media.IS_MUSIC + " != 0",
                    null,
                    MediaStore.Audio.Media.TITLE + " COLLATE NOCASE ASC"
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                    val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                    val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                    val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                    val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                    val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                    val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                    while (cursor.moveToNext()) {
                        songs.add(
                            Song(
                                id = cursor.getLong(idCol),
                                title = cursor.getString(titleCol) ?: "Sem título",
                                artist = cleanMeta(cursor.getString(artistCol), "Artista desconhecido"),
                                album = cleanMeta(cursor.getString(albumCol), "Álbum desconhecido"),
                                albumId = cursor.getLong(albumIdCol),
                                durationMs = cursor.getLong(durCol),
                                path = cursor.getString(dataCol) ?: ""
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                // Cai na lista vazia com mensagem na tela.
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                songsLoading = false
                songsLoaded = true
                rawSongs = songs
                reloadStore()
            }
        }.start()
    }

    private fun loadVideos() {
        if (videosLoaded || videosLoading || !hasVideoPermission()) return
        videosLoading = true
        refreshList()
        Thread {
            val videos = mutableListOf<VideoItem>()
            try {
                val projection = arrayOf(
                    MediaStore.Video.Media._ID,
                    MediaStore.Video.Media.TITLE,
                    MediaStore.Video.Media.DURATION,
                    MediaStore.Video.Media.DATA
                )
                contentResolver.query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    null,
                    null,
                    MediaStore.Video.Media.TITLE + " COLLATE NOCASE ASC"
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                    val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.TITLE)
                    val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                    val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATA)
                    while (cursor.moveToNext()) {
                        videos.add(
                            VideoItem(
                                id = cursor.getLong(idCol),
                                title = cursor.getString(titleCol) ?: "Sem título",
                                durationMs = cursor.getLong(durCol),
                                path = cursor.getString(dataCol) ?: ""
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                // Cai na lista vazia com mensagem na tela.
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                videosLoading = false
                videosLoaded = true
                allVideos = videos
                refreshList()
            }
        }.start()
    }

    private fun cleanMeta(value: String?, fallback: String): String {
        val v = value?.trim().orEmpty()
        return if (v.isEmpty() || v == "<unknown>") fallback else v
    }

    // ---------- MusicStore: reler sempre, nunca cópia velha ----------

    /**
     * Relê playlists/favoritos/escondidas/recentes/overrides do
     * MusicStore, reaplica overrides e filtro de escondidas e remonta
     * a lista (inclusive o grupo/playlist aberto, se houver).
     */
    private fun reloadStore() {
        favIds = MusicStore.favIds(this)
        hiddenIds = MusicStore.hiddenIds(this)
        recentIds = MusicStore.recentIds(this)
        playlists = MusicStore.loadPlaylists(this)
        allSongs = rawSongs.map { song ->
            val override = MusicStore.overrideFor(this, song.id.toString())
            if (override == null) song else song.copy(
                title = override.title.ifBlank { song.title },
                artist = override.artist.ifBlank { song.artist },
                album = override.album.ifBlank { song.album }
            )
        }.sortedBy { it.title.lowercase(Locale.ROOT) }

        when {
            currentPlaylistName != null -> {
                val playlist = playlists.firstOrNull { it.name == currentPlaylistName }
                if (playlist == null) {
                    // Apagada em outra tela: volta para a lista de playlists.
                    clearGroup()
                    showingGroups = false
                } else {
                    groupTitle = playlist.name
                    groupSongs = songsByIds(playlist.songIds)
                }
            }
            specialKind != SPECIAL_NONE -> {
                groupTitle = if (specialKind == SPECIAL_FAV) "Músicas curtidas"
                else "Recentemente tocado"
                groupSongs = specialSongs()
            }
            groupKey != null -> {
                groupSongs = displaySongs().filter { keyOf(it, groupKind) == groupKey }
            }
        }
        refreshList()
    }

    /** Músicas visíveis: escondidas fora, salvo se "Mostrar escondidas". */
    private fun displaySongs(): List<Song> =
        if (showHidden) allSongs
        else allSongs.filter { !hiddenIds.contains(it.id.toString()) }

    private fun songsByIds(ids: List<String>): List<Song> {
        val byId = allSongs.associateBy { it.id.toString() }
        return ids.mapNotNull { byId[it] }
            .filter { showHidden || !hiddenIds.contains(it.id.toString()) }
    }

    private fun specialSongs(): List<Song> = when (specialKind) {
        SPECIAL_FAV -> songsByIds(favIds.toList())
            .sortedBy { it.title.lowercase(Locale.ROOT) }
        SPECIAL_RECENT -> songsByIds(recentIds)
        else -> emptyList()
    }

    private fun playlistRowsAll(): List<PlaylistRow> {
        val rows = mutableListOf(
            PlaylistRow("Músicas curtidas", favIds.toList(), SPECIAL_FAV),
            PlaylistRow("Recentemente tocado", recentIds.toList(), SPECIAL_RECENT)
        )
        playlists.forEach { rows.add(PlaylistRow(it.name, it.songIds.toList(), SPECIAL_NONE)) }
        return rows
    }

    private fun rowSongs(row: PlaylistRow): List<Song> = when (row.special) {
        SPECIAL_FAV -> songsByIds(row.songIds)
            .sortedBy { it.title.lowercase(Locale.ROOT) }
        else -> songsByIds(row.songIds)
    }

    private fun keyOf(song: Song, kind: Int): String = when (kind) {
        TAB_ALBUMS -> song.album
        TAB_ARTISTS -> song.artist
        else -> song.folder()
    }

    private fun clearGroup() {
        groupSongs = null
        groupTitle = null
        groupKey = null
        currentPlaylistName = null
        specialKind = SPECIAL_NONE
    }

    // ---------- abas e deslize ----------

    private fun directionOf(newTab: Int): Int = when {
        newTab > tab -> 1
        newTab < tab -> -1
        else -> 0
    }

    private fun selectTab(newTab: Int, direction: Int) {
        if (newTab !in tabButtons.indices) return
        tab = newTab
        clearGroup()
        showingGroups = tab == TAB_FOLDERS || tab == TAB_ARTISTS || tab == TAB_ALBUMS
        tabButtons.forEachIndexed { index, button -> styleTab(button, index == tab) }
        tabsScroll.post {
            val button = tabButtons[tab]
            tabsScroll.smoothScrollTo((button.left - dp(10)).coerceAtLeast(0), 0)
        }
        if (tab == TAB_VIDEOS) {
            if (hasVideoPermission()) loadVideos()
            else if (!askedVideoThisSession) requestVideoPermission(withExplanation = true)
        }
        refreshList()
        if (direction != 0 && listMusic.visibility == View.VISIBLE) {
            listMusic.animate().cancel()
            listMusic.translationX = direction * dp(72).toFloat()
            listMusic.alpha = 0.25f
            listMusic.animate()
                .translationX(0f)
                .alpha(1f)
                .setDuration(220)
                .start()
        } else {
            listMusic.translationX = 0f
            listMusic.alpha = 1f
        }
    }

    private fun styleTab(button: Button, active: Boolean) {
        button.setBackgroundResource(
            if (active) R.drawable.bg_tab_pill_active else R.drawable.bg_tab_pill_inactive
        )
        button.setTextColor(
            if (active) 0xFFFFFFFF.toInt() else getColor(R.color.muted)
        )
        button.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    /**
     * Deslize horizontal dominante troca de aba. O listener devolve
     * false sempre: rolagem vertical e clique continuam com a lista.
     * Só no soltar, com distância e horizontal bem maior que a
     * vertical, é que a aba troca — e o clique que a lista dispararia
     * logo em seguida é suprimido por alguns ms.
     */
    private fun installSwipe(view: View) {
        var downX = 0f
        var downY = 0f
        var downTime = 0L
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    downTime = event.eventTime
                }
                MotionEvent.ACTION_UP -> {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    val dt = event.eventTime - downTime
                    if (dt in 1..700 &&
                        abs(dx) > dp(72) &&
                        abs(dx) > abs(dy) * 2
                    ) {
                        val target = if (dx < 0) tab + 1 else tab - 1
                        if (target in tabButtons.indices) {
                            suppressClickUntil = System.currentTimeMillis() + 400
                            selectTab(target, if (dx < 0) 1 else -1)
                        }
                    }
                }
            }
            false
        }
    }

    // ---------- lista / estados ----------

    private fun refreshList() {
        if (!::listMusic.isInitialized) return

        btnToggleHidden.visibility = if (tab == TAB_VIDEOS) View.GONE else View.VISIBLE
        btnToggleHidden.text = when {
            showHidden -> "Ocultar escondidas"
            hiddenIds.isNotEmpty() -> "Mostrar escondidas (" + hiddenIds.size + ")"
            else -> "Mostrar escondidas"
        }
        btnToggleHidden.setBackgroundResource(
            if (showHidden) R.drawable.bg_tab_pill_active else R.drawable.bg_tab_pill_inactive
        )
        btnToggleHidden.setTextColor(
            if (showHidden) 0xFFFFFFFF.toInt() else getColor(R.color.muted)
        )

        btnPlaylistAction.visibility =
            if (tab == TAB_PLAYLISTS || groupSongs != null) View.VISIBLE else View.GONE
        btnPlaylistAction.text =
            if (groupSongs != null) "Tocar tudo" else "+ Nova playlist"

        etSearch.hint = when (tab) {
            TAB_VIDEOS -> "Buscar vídeo"
            TAB_PLAYLISTS -> "Buscar playlist"
            TAB_FOLDERS -> "Buscar pasta"
            TAB_ARTISTS -> "Buscar artista"
            TAB_ALBUMS -> "Buscar álbum"
            else -> "Buscar música, artista ou álbum"
        }
        tvSubtitle.text = when {
            groupTitle != null -> groupTitle
            tab == TAB_VIDEOS -> "Vídeos do aparelho"
            tab == TAB_PLAYLISTS -> "Suas playlists"
            tab == TAB_FOLDERS -> "Pastas com músicas"
            tab == TAB_ARTISTS -> "Artistas do aparelho"
            tab == TAB_ALBUMS -> "Álbuns do aparelho"
            else -> "Suas músicas do aparelho"
        }

        visibleVideos = if (tab == TAB_VIDEOS) {
            if (query.isEmpty()) allVideos
            else allVideos.filter {
                it.title.lowercase(Locale.ROOT).contains(query) ||
                    it.folder().lowercase(Locale.ROOT).contains(query)
            }
        } else emptyList()

        val groupMatchesQuery = query.isNotEmpty() &&
            (groupTitle?.lowercase(Locale.ROOT)?.contains(query) == true)
        val base = groupSongs ?: displaySongs()
        visibleSongs = if (query.isEmpty() || groupMatchesQuery) base else base.filter { song ->
            song.title.lowercase(Locale.ROOT).contains(query) ||
                song.artist.lowercase(Locale.ROOT).contains(query) ||
                song.album.lowercase(Locale.ROOT).contains(query)
        }
        visibleGroups = if (showingGroups) buildGroups() else emptyList()
        visiblePlaylistRows = if (tab == TAB_PLAYLISTS && groupSongs == null) {
            val rows = playlistRowsAll()
            if (query.isEmpty()) rows
            else rows.filter { it.name.lowercase(Locale.ROOT).contains(query) }
        } else emptyList()

        val count = currentCount()
        var grantVisible = false
        val emptyMessage: String? = when {
            tab == TAB_VIDEOS && !hasVideoPermission() -> {
                grantVisible = true
                "Sem permissão para ler os vídeos do aparelho.\n" +
                    "Toque em Permitir acesso para ver a aba Vídeos."
            }
            tab == TAB_VIDEOS && (videosLoading || !videosLoaded) ->
                "Carregando seus vídeos..."
            tab != TAB_VIDEOS && !hasMusicPermission() -> {
                grantVisible = true
                "Sem permissão para ler as músicas do aparelho.\n" +
                    "Toque em Permitir acesso para liberar."
            }
            tab != TAB_VIDEOS && (songsLoading || !songsLoaded) ->
                "Carregando suas músicas..."
            count > 0 -> null
            query.isNotEmpty() -> "Nada encontrado para essa busca."
            tab == TAB_VIDEOS -> "Nenhum vídeo encontrado no aparelho."
            specialKind == SPECIAL_FAV ->
                "Nenhuma música curtida ainda.\nSegure numa música e escolha Favoritar."
            specialKind == SPECIAL_RECENT ->
                "Nada tocado recentemente ainda.\nToque numa música e ela aparece aqui."
            currentPlaylistName != null ->
                "Playlist vazia.\nSegure numa música, em Músicas, e escolha Adicionar à playlist."
            tab == TAB_PLAYLISTS -> "Nenhuma playlist ainda.\nToque em + Nova playlist para criar a primeira."
            allSongs.isEmpty() -> "Nenhuma música encontrada no aparelho."
            !showHidden && hiddenIds.isNotEmpty() && displaySongs().isEmpty() ->
                "Todas as músicas estão escondidas.\nToque em Mostrar escondidas para ver de novo."
            else -> "Nada por aqui."
        }

        if (emptyMessage != null) {
            boxEmpty.visibility = View.VISIBLE
            tvEmpty.text = emptyMessage
            btnGrant.visibility = if (grantVisible) View.VISIBLE else View.GONE
            listMusic.visibility = View.GONE
        } else {
            boxEmpty.visibility = View.GONE
            btnGrant.visibility = View.GONE
            listMusic.visibility = View.VISIBLE
        }
        (listMusic.adapter as? MusicAdapter)?.notifyDataSetChanged()
    }

    private fun currentCount(): Int = when {
        tab == TAB_VIDEOS -> visibleVideos.size
        tab == TAB_PLAYLISTS && groupSongs == null -> visiblePlaylistRows.size
        showingGroups -> visibleGroups.size
        else -> visibleSongs.size
    }

    private fun buildGroups(): List<Group> {
        return displaySongs().groupBy { keyOf(it, tab) }
            .map { (name, songs) -> Group(name, songs) }
            .filter { query.isEmpty() || it.name.lowercase(Locale.ROOT).contains(query) }
            .sortedBy { it.name.lowercase(Locale.ROOT) }
    }

    // ---------- reprodução ----------

    private fun playSongs(songs: List<Song>, index: Int) {
        if (songs.isEmpty() || index !in songs.indices) return
        askNotificationPermission()
        registerRecent(songs[index].id.toString())
        val queue = songs.map { it.toPlayItem() }
        PlayerService.playQueue(this, queue, index)
        updateNowPanel()
        startActivity(Intent(this, NowPlayingActivity::class.java))
    }

    /** Registra nos recentes uma vez por troca de música. */
    private fun registerRecent(id: String) {
        if (id.isBlank() || id == lastRecentId) return
        lastRecentId = id
        MusicStore.addRecent(this, id)
        recentIds = MusicStore.recentIds(this)
    }

    private fun askNotificationPermission() {
        if (askedNotif) return
        askedNotif = true
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
        }
    }

    // ---------- cliques ----------

    /** Clique numa linha (ListView e clique direto na linha do adapter). */
    private fun handleMusicItemClick(position: Int) {
        if (System.currentTimeMillis() < suppressClickUntil) return
        when {
            tab == TAB_VIDEOS -> {
                val video = visibleVideos.getOrNull(position) ?: return
                startActivity(
                    Intent(this, VideoActivity::class.java)
                        .putExtra(VideoActivity.EXTRA_URI, video.uri().toString())
                        .putExtra(VideoActivity.EXTRA_TITLE, video.title)
                )
            }
            tab == TAB_PLAYLISTS && groupSongs == null -> {
                val row = visiblePlaylistRows.getOrNull(position) ?: return
                openPlaylistRow(row)
            }
            showingGroups -> {
                val group = visibleGroups.getOrNull(position) ?: return
                openGroup(group)
            }
            else -> {
                if (position in visibleSongs.indices) playSongs(visibleSongs, position)
            }
        }
    }

    private fun handleMusicItemLongClick(position: Int) {
        when {
            tab == TAB_VIDEOS || showingGroups -> Unit
            tab == TAB_PLAYLISTS && groupSongs == null ->
                visiblePlaylistRows.getOrNull(position)?.let { showPlaylistMenu(it) }
            else -> visibleSongs.getOrNull(position)?.let { showSongMenu(it) }
        }
    }

    /** Abre playlist relendo o MusicStore antes (nunca a cópia da lista). */
    private fun openPlaylistRow(row: PlaylistRow) {
        clearGroup()
        reloadStore()
        val fresh = playlistRowsAll().firstOrNull {
            it.special == row.special && it.name == row.name
        } ?: return
        specialKind = fresh.special
        currentPlaylistName = if (fresh.special == SPECIAL_NONE) fresh.name else null
        groupTitle = fresh.name
        groupSongs = rowSongs(fresh)
        showingGroups = false
        refreshList()
    }

    private fun openGroup(group: Group) {
        val kind = tab
        val key = group.name
        clearGroup()
        groupKind = kind
        groupKey = key
        groupTitle = key
        reloadStore()
        showingGroups = false
        refreshList()
    }

    // ---------- playlists: criar, renomear, apagar, adicionar ----------

    private fun promptPlaylistName(title: String, initial: String, onName: (String) -> Unit) {
        val input = EditText(this)
        input.hint = "Nome da playlist"
        input.setText(initial)
        input.setSelection(initial.length)
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(input)
            .setPositiveButton("Salvar") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) onName(name)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showPlaylistMenu(row: PlaylistRow) {
        // Relê antes de agir: a linha pode estar velha.
        reloadStore()
        val fresh = playlistRowsAll().firstOrNull {
            it.special == row.special && it.name == row.name
        } ?: return
        val options = if (fresh.special == SPECIAL_NONE) {
            arrayOf("Tocar tudo", "Renomear", "Apagar playlist")
        } else {
            arrayOf("Tocar tudo")
        }
        AlertDialog.Builder(this)
            .setTitle(fresh.name)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        val songs = rowSongs(fresh)
                        if (songs.isEmpty()) {
                            Toast.makeText(this, "Playlist vazia.", Toast.LENGTH_SHORT).show()
                        } else playSongs(songs, 0)
                    }
                    1 -> promptPlaylistName("Renomear playlist", fresh.name) { name ->
                        if (name != fresh.name &&
                            MusicStore.loadPlaylists(this).any { it.name == name }
                        ) {
                            Toast.makeText(
                                this,
                                "Já existe uma playlist chamada " + name,
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            MusicStore.renamePlaylist(this, fresh.name, name)
                            if (currentPlaylistName == fresh.name) {
                                currentPlaylistName = name
                                groupTitle = name
                            }
                            reloadStore()
                            Toast.makeText(this, "Playlist renomeada", Toast.LENGTH_SHORT).show()
                        }
                    }
                    2 -> AlertDialog.Builder(this)
                        .setTitle("Apagar playlist")
                        .setMessage(
                            "Apagar a playlist " + fresh.name +
                                "? As músicas continuam no aparelho."
                        )
                        .setPositiveButton("Apagar") { _, _ ->
                            MusicStore.deletePlaylist(this, fresh.name)
                            if (currentPlaylistName == fresh.name) clearGroup()
                            reloadStore()
                            Toast.makeText(this, "Playlist apagada", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("Cancelar", null)
                        .show()
                }
            }
            .show()
    }

    private fun showSongMenu(song: Song) {
        favIds = MusicStore.favIds(this)
        hiddenIds = MusicStore.hiddenIds(this)
        val id = song.id.toString()
        val isFav = favIds.contains(id)
        val isHidden = hiddenIds.contains(id)
        val labels = mutableListOf<String>()
        val actions = mutableListOf<Int>()
        labels.add(
            if (currentPlaylistName != null) "Adicionar a outra playlist"
            else "Adicionar à playlist"
        )
        actions.add(ACTION_ADD_TO_PLAYLIST)
        if (currentPlaylistName != null) {
            labels.add("Remover desta playlist")
            actions.add(ACTION_REMOVE_FROM_PLAYLIST)
        }
        labels.add(if (isFav) "Desfavoritar" else "Favoritar")
        actions.add(ACTION_TOGGLE_FAV)
        labels.add(if (isHidden) "Mostrar música" else "Esconder música")
        actions.add(ACTION_TOGGLE_HIDDEN)

        AlertDialog.Builder(this)
            .setTitle(song.title)
            .setItems(labels.toTypedArray()) { _, which ->
                when (actions[which]) {
                    ACTION_ADD_TO_PLAYLIST -> choosePlaylistFor(song)
                    ACTION_REMOVE_FROM_PLAYLIST -> {
                        val name = currentPlaylistName ?: return@setItems
                        MusicStore.removeFromPlaylist(this, name, id)
                        reloadStore()
                        Toast.makeText(this, "Removida da playlist", Toast.LENGTH_SHORT).show()
                    }
                    ACTION_TOGGLE_FAV -> {
                        val nowFav = MusicStore.toggleFav(this, id)
                        reloadStore()
                        updateNowPanel()
                        Toast.makeText(
                            this,
                            if (nowFav) "Adicionada aos favoritos"
                            else "Removida dos favoritos",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    ACTION_TOGGLE_HIDDEN -> {
                        MusicStore.setHidden(this, id, !isHidden)
                        reloadStore()
                        Toast.makeText(
                            this,
                            if (isHidden) "Música visível de novo"
                            else "Música escondida. Use Mostrar escondidas para desfazer.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
            .show()
    }

    /** Folha de escolha: Nova playlist + existentes com contagem. */
    private fun choosePlaylistFor(song: Song) {
        reloadStore()
        val existing = playlists.toList()
        val labels = mutableListOf("Nova playlist...")
        existing.forEach { playlist ->
            val count = songsByIds(playlist.songIds).size
            labels.add(
                playlist.name + " (" + count +
                    if (count == 1) " música)" else " músicas)"
            )
        }
        AlertDialog.Builder(this)
            .setTitle("Adicionar à playlist")
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == 0) {
                    promptPlaylistName("Nova playlist", "") { name ->
                        val existed = MusicStore.loadPlaylists(this).any { it.name == name }
                        MusicStore.createPlaylist(this, name, song.id.toString())
                        reloadStore()
                        Toast.makeText(
                            this,
                            if (existed) "Adicionada a " + name
                            else "Playlist criada e música adicionada: " + name,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                } else {
                    val playlist = existing[which - 1]
                    val added = MusicStore.addToPlaylist(
                        this, playlist.name, song.id.toString()
                    )
                    reloadStore()
                    Toast.makeText(
                        this,
                        if (added) "Adicionada a " + playlist.name
                        else "Já está nessa playlist",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .show()
    }

    // ---------- painel tocando agora ----------

    private fun updateNowPanel() {
        if (!::panelNow.isInitialized) return
        val current = PlayerService.currentItem
        if (current == null || current.isRadio) {
            panelNow.visibility = View.GONE
            handler.removeCallbacks(pollRunnable)
            return
        }
        panelNow.visibility = View.VISIBLE
        tvNowTitle.text = current.title
        tvNowArtist.text = current.subtitle
        btnNowPlay.setImageResource(
            if (PlayerService.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        )
        btnShuffle.alpha = if (PlayerService.shuffle) 1f else 0.45f
        btnRepeat.alpha = if (PlayerService.repeatMode == 0) 0.45f else 1f
        tvRepeatState.text = when (PlayerService.repeatMode) {
            1 -> "todas"
            2 -> "uma"
            else -> "off"
        }
        tvRepeatState.setTextColor(
            getColor(if (PlayerService.repeatMode == 0) R.color.muted else R.color.accent)
        )
        favIds = MusicStore.favIds(this)
        btnFavSong.setImageResource(
            if (favIds.contains(current.id)) R.drawable.ic_star_filled else R.drawable.ic_star
        )
        loadArtInto(ivNowArt, current, 256)
        updateProgress()
        handler.removeCallbacks(pollRunnable)
        if (resumed) handler.postDelayed(pollRunnable, 500)
    }

    private fun updateProgress() {
        if (panelNow.visibility != View.VISIBLE) return
        val dur = PlayerService.durationMs()
        val pos = PlayerService.positionMs()
        tvDurNow.text = formatTime(dur.toLong())
        if (!seeking) {
            tvPosNow.text = formatTime(pos.toLong())
            seekNow.progress = if (dur > 0) {
                (pos.toLong() * 1000 / dur).toInt().coerceIn(0, 1000)
            } else 0
        }
    }

    private fun formatTime(ms: Long): String {
        if (ms <= 0) return "0:00"
        val totalSec = ms / 1000
        val hours = totalSec / 3600
        val min = (totalSec % 3600) / 60
        val sec = totalSec % 60
        return if (hours > 0) {
            String.format(Locale.ROOT, "%d:%02d:%02d", hours, min, sec)
        } else {
            String.format(Locale.ROOT, "%d:%02d", min, sec)
        }
    }

    private fun toggleFavCurrentSong() {
        val current = PlayerService.currentItem ?: return
        MusicStore.toggleFav(this, current.id)
        reloadStore()
        updateNowPanel()
    }

    // ---------- capas, miniaturas e selo LETRA ----------

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    /** Cantos arredondados de verdade (recorte), não só o fundo. */
    private fun roundCorners(view: ImageView) {
        val radius = dp(10).toFloat()
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, radius)
            }
        }
        view.clipToOutline = true
    }

    private fun setPlaceholder(imageView: ImageView, resId: Int, padDp: Int) {
        imageView.tag = null
        imageView.scaleType = ImageView.ScaleType.FIT_CENTER
        val pad = dp(padDp)
        imageView.setPadding(pad, pad, pad, pad)
        imageView.setImageResource(resId)
    }

    private fun loadArtInto(imageView: ImageView, item: PlayItem, sizePx: Int) {
        val cacheKey = item.id + "|" + item.uri + "@" + sizePx
        imageView.tag = cacheKey
        imageView.scaleType = ImageView.ScaleType.CENTER_CROP
        imageView.setPadding(0, 0, 0, 0)
        ArtLoader.cached(item, sizePx)?.let {
            imageView.setImageBitmap(it)
            return
        }
        imageView.scaleType = ImageView.ScaleType.FIT_CENTER
        val pad = dp(10)
        imageView.setPadding(pad, pad, pad, pad)
        imageView.setImageResource(R.drawable.ic_album)
        Thread {
            // Mesmo caminho da tela cheia: albumart via openInputStream,
            // capa embutida e loadThumbnail da música como fallbacks.
            val bitmap = ArtLoader.decode(this, item, sizePx)
            if (bitmap != null) {
                runOnUiThread {
                    if (imageView.tag == cacheKey) {
                        imageView.scaleType = ImageView.ScaleType.CENTER_CROP
                        imageView.setPadding(0, 0, 0, 0)
                        imageView.setImageBitmap(bitmap)
                    }
                }
            }
        }.start()
    }

    private fun loadVideoThumbInto(imageView: ImageView, video: VideoItem) {
        val cacheKey = "video|" + video.id
        imageView.tag = cacheKey
        imageView.scaleType = ImageView.ScaleType.CENTER_CROP
        imageView.setPadding(0, 0, 0, 0)
        videoThumbCache.get(cacheKey)?.let {
            imageView.setImageBitmap(it)
            return
        }
        imageView.scaleType = ImageView.ScaleType.FIT_CENTER
        val pad = dp(6)
        imageView.setPadding(pad, pad, pad, pad)
        imageView.setImageResource(R.drawable.ic_file_video)
        Thread {
            val bitmap = decodeVideoThumb(video)
            if (bitmap != null) {
                videoThumbCache.put(cacheKey, bitmap)
                runOnUiThread {
                    if (imageView.tag == cacheKey) {
                        imageView.scaleType = ImageView.ScaleType.CENTER_CROP
                        imageView.setPadding(0, 0, 0, 0)
                        imageView.setImageBitmap(bitmap)
                    }
                }
            }
        }.start()
    }

    private fun decodeVideoThumb(video: VideoItem): Bitmap? {
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                contentResolver.loadThumbnail(video.uri(), Size(192, 144), null)
            } else {
                @Suppress("DEPRECATION")
                MediaStore.Video.Thumbnails.getThumbnail(
                    contentResolver,
                    video.id,
                    MediaStore.Video.Thumbnails.MINI_KIND,
                    null
                )
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Selo LETRA sem travar a lista: resultado em cache por música,
     * checagem leve em background (.lrc ao lado ou frame USLT do MP3,
     * só os cabeçalhos dos frames, sem ler a letra inteira).
     */
    private fun bindLyricsBadge(badge: TextView, song: Song) {
        val id = song.id.toString()
        val cached = lyricsCache[id]
        if (cached != null) {
            badge.visibility = if (cached) View.VISIBLE else View.GONE
            return
        }
        badge.visibility = View.GONE
        if (song.path.isBlank()) {
            lyricsCache[id] = false
            return
        }
        if (!lyricsPending.add(id)) return
        Thread {
            val has = try {
                hasLyrics(song)
            } catch (e: Exception) {
                false
            }
            lyricsCache[id] = has
            lyricsPending.remove(id)
            if (has) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        (listMusic.adapter as? MusicAdapter)?.notifyDataSetChanged()
                    }
                }
            }
        }.start()
    }

    private fun hasLyrics(song: Song): Boolean {
        val file = File(song.path)
        val parent = file.parentFile
        if (parent != null) {
            val lrc = File(parent, file.nameWithoutExtension + ".lrc")
            if (lrc.isFile && lrc.length() > 0) return true
        }
        if (!file.name.lowercase(Locale.ROOT).endsWith(".mp3")) return false
        return hasUsltFrame(file)
    }

    /** Procura o frame USLT/ULT no ID3v2 pulando os frames por seek. */
    private fun hasUsltFrame(file: File): Boolean {
        if (!file.isFile) return false
        RandomAccessFile(file, "r").use { raf ->
            if (raf.length() < 10) return false
            val header = ByteArray(10)
            raf.readFully(header)
            if (header[0] != 'I'.code.toByte() ||
                header[1] != 'D'.code.toByte() ||
                header[2] != '3'.code.toByte()
            ) return false
            val major = header[3].toInt()
            val tagSize = ((header[6].toInt() and 0x7F) shl 21) or
                ((header[7].toInt() and 0x7F) shl 14) or
                ((header[8].toInt() and 0x7F) shl 7) or
                (header[9].toInt() and 0x7F)
            val end = minOf(raf.length(), 10L + tagSize, 10L + 2L * 1024 * 1024)
            var pos = 10L
            var frames = 0
            while (frames < 500) {
                frames++
                if (major == 2) {
                    // ID3v2.2: id de 3 letras + tamanho de 3 bytes.
                    if (pos + 6 > end) return false
                    raf.seek(pos)
                    val frameHeader = ByteArray(6)
                    raf.readFully(frameHeader)
                    if (frameHeader[0].toInt() == 0) return false
                    val frameId = String(frameHeader, 0, 3, Charsets.ISO_8859_1)
                    val frameSize = ((frameHeader[3].toInt() and 0xFF) shl 16) or
                        ((frameHeader[4].toInt() and 0xFF) shl 8) or
                        (frameHeader[5].toInt() and 0xFF)
                    if (frameSize <= 0) return false
                    if (frameId == "ULT") return frameSize > 5
                    pos += 6L + frameSize
                } else {
                    if (pos + 10 > end) return false
                    raf.seek(pos)
                    val frameHeader = ByteArray(10)
                    raf.readFully(frameHeader)
                    if (frameHeader[0].toInt() == 0) return false
                    val frameId = String(frameHeader, 0, 4, Charsets.ISO_8859_1)
                    val frameSize = if (major >= 4) {
                        ((frameHeader[4].toInt() and 0x7F) shl 21) or
                            ((frameHeader[5].toInt() and 0x7F) shl 14) or
                            ((frameHeader[6].toInt() and 0x7F) shl 7) or
                            (frameHeader[7].toInt() and 0x7F)
                    } else {
                        ((frameHeader[4].toInt() and 0xFF) shl 24) or
                            ((frameHeader[5].toInt() and 0xFF) shl 16) or
                            ((frameHeader[6].toInt() and 0xFF) shl 8) or
                            (frameHeader[7].toInt() and 0xFF)
                    }
                    if (frameSize <= 0) return false
                    if (frameId == "USLT") return frameSize > 5
                    pos += 10L + frameSize
                }
            }
            return false
        }
    }

    // ---------- adapter ----------

    private inner class MusicAdapter : BaseAdapter(), SectionIndexer {
        override fun getCount(): Int = currentCount()

        override fun getItem(position: Int): Any = when {
            tab == TAB_VIDEOS -> visibleVideos[position]
            tab == TAB_PLAYLISTS && groupSongs == null -> visiblePlaylistRows[position]
            showingGroups -> visibleGroups[position]
            else -> visibleSongs[position]
        }

        override fun getItemId(position: Int): Long = position.toLong()

        // Fast scroll com letras (polegar azul no layout).
        private fun sectionTitles(): List<String> = when {
            tab == TAB_VIDEOS -> visibleVideos.map { it.title }
            tab == TAB_PLAYLISTS && groupSongs == null ->
                visiblePlaylistRows.map { it.name }
            showingGroups -> visibleGroups.map { it.name }
            else -> visibleSongs.map { it.title }
        }

        private fun sectionChar(title: String): String {
            val first = title.trim().firstOrNull()?.uppercaseChar()
            return if (first != null && first.isLetter()) first.toString() else "#"
        }

        override fun getSections(): Array<Any> =
            sectionTitles().map { sectionChar(it) }.distinct()
                .map { it as Any }.toTypedArray()

        override fun getPositionForSection(sectionIndex: Int): Int {
            val sections = getSections()
            if (sectionIndex !in sections.indices) return 0
            val target = sections[sectionIndex] as String
            val index = sectionTitles().indexOfFirst { sectionChar(it) == target }
            return if (index >= 0) index else 0
        }

        override fun getSectionForPosition(position: Int): Int {
            val titles = sectionTitles()
            if (position !in titles.indices) return 0
            val index = getSections().indexOf(sectionChar(titles[position]))
            return if (index >= 0) index else 0
        }

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(this@MusicActivity)
                .inflate(R.layout.item_song, parent, false)
            val ivArt = view.findViewById<ImageView>(R.id.ivSongArt)
            val tvTitle = view.findViewById<TextView>(R.id.tvSongTitle)
            val tvBadge = view.findViewById<TextView>(R.id.tvSongBadge)
            val tvInfo = view.findViewById<TextView>(R.id.tvSongInfo)
            val tvDur = view.findViewById<TextView>(R.id.tvSongDur)

            roundCorners(ivArt)
            tvBadge.visibility = View.GONE
            tvInfo.maxLines = 1
            tvTitle.alpha = 1f
            tvTitle.typeface = Typeface.DEFAULT
            tvTitle.setTextColor(getColor(R.color.text))
            view.setBackgroundColor(0)
            val artParams = ivArt.layoutParams
            if (tab == TAB_VIDEOS) {
                artParams.width = dp(76)
                artParams.height = dp(48)
            } else {
                artParams.width = dp(52)
                artParams.height = dp(52)
            }
            ivArt.layoutParams = artParams

            when {
                tab == TAB_VIDEOS -> {
                    val video = visibleVideos[position]
                    loadVideoThumbInto(ivArt, video)
                    tvTitle.text = video.title
                    tvInfo.text = video.folder()
                    tvDur.text = formatTime(video.durationMs)
                }
                tab == TAB_PLAYLISTS && groupSongs == null -> {
                    val row = visiblePlaylistRows[position]
                    val songs = rowSongs(row)
                    if (songs.isNotEmpty()) {
                        loadArtInto(ivArt, songs.first().toPlayItem(), 128)
                    } else {
                        setPlaceholder(
                            ivArt,
                            when (row.special) {
                                SPECIAL_FAV -> R.drawable.ic_heart_filled
                                SPECIAL_RECENT -> R.drawable.ic_queue
                                else -> R.drawable.ic_playlist
                            },
                            12
                        )
                    }
                    tvTitle.text = row.name
                    tvTitle.typeface = Typeface.DEFAULT_BOLD
                    val countText = if (songs.size == 1) "1 música"
                    else songs.size.toString() + " músicas"
                    val preview = songs.take(2).joinToString(", ") { it.title }
                    tvInfo.maxLines = 2
                    tvInfo.text = if (preview.isEmpty()) countText
                    else countText + " • " + preview
                    tvDur.text = ""
                }
                showingGroups -> {
                    val group = visibleGroups[position]
                    if (tab == TAB_ALBUMS && group.songs.isNotEmpty()) {
                        loadArtInto(ivArt, group.songs.first().toPlayItem(), 128)
                    } else {
                        setPlaceholder(
                            ivArt,
                            when (tab) {
                                TAB_FOLDERS -> R.drawable.ic_folder
                                TAB_ALBUMS -> R.drawable.ic_album
                                else -> R.drawable.ic_music
                            },
                            12
                        )
                    }
                    tvTitle.text = group.name
                    tvInfo.text = if (group.songs.size == 1) "1 música"
                    else group.songs.size.toString() + " músicas"
                    tvDur.text = ""
                }
                else -> {
                    val song = visibleSongs[position]
                    val current = PlayerService.currentItem
                    val isCurrent = current != null && !current.isRadio &&
                        current.id == song.id.toString()
                    val isHidden = hiddenIds.contains(song.id.toString())
                    loadArtInto(ivArt, song.toPlayItem(), 128)
                    tvTitle.text = song.title
                    tvTitle.setTextColor(
                        getColor(if (isCurrent) R.color.accent else R.color.text)
                    )
                    tvTitle.typeface =
                        if (isCurrent) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    if (isHidden) tvTitle.alpha = 0.55f
                    tvInfo.text = song.artist + " • " + song.album +
                        if (isHidden) " • escondida" else ""
                    tvDur.text = formatTime(song.durationMs)
                    if (isCurrent) view.setBackgroundColor(getColor(R.color.surface))
                    bindLyricsBadge(tvBadge, song)
                }
            }
            // Clique direto na linha (redundante com o onItemClick do
            // ListView): garante o toque mesmo se algum filho clicável
            // ou foco dentro da linha engolir o clique da lista.
            // position é recapturado a cada getView (reciclagem segura).
            view.setOnClickListener { handleMusicItemClick(position) }
            view.setOnLongClickListener {
                handleMusicItemLongClick(position)
                true
            }
            return view
        }
    }

    companion object {
        // Ordem das abas: Vídeos | Músicas | Playlists | Pastas | Artistas | Álbuns
        private const val TAB_VIDEOS = 0
        private const val TAB_SONGS = 1
        private const val TAB_PLAYLISTS = 2
        private const val TAB_FOLDERS = 3
        private const val TAB_ARTISTS = 4
        private const val TAB_ALBUMS = 5

        private const val SPECIAL_NONE = 0
        private const val SPECIAL_FAV = 1
        private const val SPECIAL_RECENT = 2

        private const val ACTION_ADD_TO_PLAYLIST = 0
        private const val ACTION_REMOVE_FROM_PLAYLIST = 1
        private const val ACTION_TOGGLE_FAV = 2
        private const val ACTION_TOGGLE_HIDDEN = 3

        private const val REQ_AUDIO = 42
        private const val REQ_NOTIF = 43
        private const val REQ_VIDEO = 44
        private const val KEY_ASKED_AUDIO = "asked_audio_permission"
        private const val KEY_ASKED_VIDEO = "asked_video_permission"
    }
}
