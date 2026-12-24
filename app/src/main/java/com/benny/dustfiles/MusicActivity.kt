package com.benny.dustfiles

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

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
        fun artUri(): String = "content://media/external/audio/albumart/$albumId"
        fun folder(): String = File(path).parentFile?.name ?: "Pasta desconhecida"
    }

    data class Group(val name: String, val songs: List<Song>)

    data class Playlist(val name: String, val songIds: MutableList<String>)

    private lateinit var listMusic: ListView
    private lateinit var boxEmpty: LinearLayout
    private lateinit var tvEmpty: TextView
    private lateinit var btnGrant: Button
    private lateinit var tvSubtitle: TextView
    private lateinit var etSearch: EditText
    private lateinit var tabButtons: List<Button>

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

    private var tab = 0 // 0 músicas, 1 álbuns, 2 artistas, 3 pastas
    private var allSongs: List<Song> = emptyList()
    private var visibleSongs: List<Song> = emptyList()
    private var visibleGroups: List<Group> = emptyList()
    private var showingGroups = false
    private var groupTitle: String? = null
    private var groupSongs: List<Song>? = null
    private var query = ""
    private var loaded = false
    private var askedNotif = false
    private var seeking = false
    private var resumed = false
    private var favSongIds: MutableSet<String> = mutableSetOf()
    private var playlists: MutableList<Playlist> = mutableListOf()
    private var visiblePlaylists: List<Playlist> = emptyList()
    private var currentPlaylist: Playlist? = null

    private val thumbCache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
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
        tabButtons = listOf(
            findViewById(R.id.btnTabSongs),
            findViewById(R.id.btnTabAlbums),
            findViewById(R.id.btnTabArtists),
            findViewById(R.id.btnTabFolders),
            findViewById(R.id.btnTabPlaylists)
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

        favSongIds = loadFavSongs()
        playlists = loadPlaylists()
        listMusic.adapter = MusicAdapter()

        findViewById<ImageButton>(R.id.btnMusicBack).setOnClickListener { onBackPressed() }
        tabButtons.forEachIndexed { index, button ->
            button.setOnClickListener { selectTab(index) }
        }
        btnGrant.setOnClickListener { requestMusicPermission(withExplanation = true) }
        btnPlaylistAction.setOnClickListener {
            val playlist = currentPlaylist
            if (playlist != null) {
                val songs = playlistSongs(playlist)
                if (songs.isNotEmpty()) playSongs(songs, 0)
                else Toast.makeText(this, "Playlist vazia. Segure numa música para adicionar.", Toast.LENGTH_LONG).show()
            } else {
                promptPlaylistName("Nova playlist", "") { name ->
                    playlists.add(Playlist(name, mutableListOf()))
                    savePlaylists()
                    refreshList()
                    Toast.makeText(this, "Playlist criada: " + name, Toast.LENGTH_SHORT).show()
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
            if (tab == 4 && groupSongs == null) {
                val playlist = visiblePlaylists.getOrNull(position) ?: return@setOnItemClickListener
                currentPlaylist = playlist
                groupTitle = playlist.name
                groupSongs = playlistSongs(playlist)
                showingGroups = false
                refreshList()
            } else if (showingGroups) {
                val group = visibleGroups.getOrNull(position) ?: return@setOnItemClickListener
                groupTitle = group.name
                groupSongs = group.songs
                showingGroups = false
                refreshList()
            } else {
                val song = visibleSongs.getOrNull(position) ?: return@setOnItemClickListener
                playSong(song, position)
            }
        }

        listMusic.setOnItemLongClickListener { _, _, position, _ ->
            if (tab == 4 && groupSongs == null) {
                visiblePlaylists.getOrNull(position)?.let { showPlaylistMenu(it) }
            } else if (!showingGroups) {
                visibleSongs.getOrNull(position)?.let { showSongMenu(it) }
            }
            true
        }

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
        selectTab(0)
        updateNowPanel()

        if (hasMusicPermission()) loadSongs() else requestMusicPermission(withExplanation = true)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        updateNowPanel()
        if (!loaded && hasMusicPermission()) loadSongs()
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
        if (groupSongs != null) {
            groupSongs = null
            groupTitle = null
            currentPlaylist = null
            showingGroups = tab in 1..3
            refreshList()
        } else {
            super.onBackPressed()
        }
    }

    // ---------- permissão ----------

    private fun musicPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun hasMusicPermission(): Boolean =
        checkSelfPermission(musicPermission()) == PackageManager.PERMISSION_GRANTED

    private fun requestMusicPermission(withExplanation: Boolean) {
        val permission = musicPermission()
        val explain = withExplanation &&
            (shouldShowRequestPermissionRationale(permission) || !prefs().getBoolean(KEY_ASKED, false))
        if (explain) {
            AlertDialog.Builder(this)
                .setTitle("Acesso às suas músicas")
                .setMessage("O DustMusic precisa de permissão para ler os arquivos de áudio do aparelho e montar sua biblioteca. Nada sai do seu celular.")
                .setPositiveButton("Continuar") { _, _ -> doRequestPermission() }
                .setNegativeButton("Agora não") { _, _ -> showNoPermission() }
                .setOnCancelListener { showNoPermission() }
                .show()
        } else {
            doRequestPermission()
        }
    }

    private fun doRequestPermission() {
        prefs().edit().putBoolean(KEY_ASKED, true).apply()
        requestPermissions(arrayOf(musicPermission()), 42)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 42) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) loadSongs()
            else showNoPermission()
        }
    }

    private fun showNoPermission() {
        boxEmpty.visibility = View.VISIBLE
        tvEmpty.text = "Sem permissão para ler as músicas do aparelho.\nToque em Permitir acesso para liberar."
        btnGrant.visibility = View.VISIBLE
        listMusic.visibility = View.GONE
    }

    // ---------- carregamento (MediaStore) ----------

    private fun loadSongs() {
        if (loaded) return
        boxEmpty.visibility = View.VISIBLE
        tvEmpty.text = "Carregando suas músicas..."
        btnGrant.visibility = View.GONE
        listMusic.visibility = View.GONE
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
                // cai na lista vazia com mensagem abaixo
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                loaded = true
                allSongs = songs
                refreshList()
            }
        }.start()
    }

    private fun cleanMeta(value: String?, fallback: String): String {
        val v = value?.trim().orEmpty()
        return if (v.isEmpty() || v == "<unknown>") fallback else v
    }

    // ---------- abas / lista ----------

    private fun selectTab(newTab: Int) {
        tab = newTab
        groupSongs = null
        groupTitle = null
        currentPlaylist = null
        showingGroups = tab in 1..3
        tabButtons.forEachIndexed { index, button -> styleTab(button, index == tab) }
        refreshList()
    }

    private fun styleTab(button: Button, active: Boolean) {
        button.setTextColor(getColor(if (active) R.color.accent else R.color.muted))
        button.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        button.setBackgroundColor(if (active) getColor(R.color.surface2) else 0)
    }

    private fun refreshList() {
        if (!hasMusicPermission()) {
            if (loaded.not() && boxEmpty.visibility == View.VISIBLE && btnGrant.visibility == View.VISIBLE) return
            if (!loaded) return
        }
        val base = groupSongs ?: allSongs
        visibleSongs = if (query.isEmpty()) base else base.filter { song ->
            song.title.lowercase(Locale.ROOT).contains(query) ||
                song.artist.lowercase(Locale.ROOT).contains(query) ||
                song.album.lowercase(Locale.ROOT).contains(query)
        }
        visibleGroups = if (showingGroups) buildGroups() else emptyList()
        visiblePlaylists = if (tab == 4 && groupSongs == null) {
            if (query.isEmpty()) playlists.toList()
            else playlists.filter { it.name.lowercase(Locale.ROOT).contains(query) }
        } else emptyList()
        btnPlaylistAction.visibility =
            if (tab == 4) View.VISIBLE else View.GONE
        btnPlaylistAction.text =
            if (currentPlaylist != null) "Tocar tudo" else "Nova playlist"

        tvSubtitle.text = when {
            groupTitle != null -> groupTitle
            tab == 1 -> "Álbuns do aparelho"
            tab == 2 -> "Artistas do aparelho"
            tab == 3 -> "Pastas com músicas"
            tab == 4 -> "Suas playlists"
            else -> "Suas músicas do aparelho"
        }

        val count = when {
            tab == 4 && groupSongs == null -> visiblePlaylists.size
            showingGroups -> visibleGroups.size
            else -> visibleSongs.size
        }
        if (loaded && count == 0) {
            boxEmpty.visibility = View.VISIBLE
            btnGrant.visibility = View.GONE
            tvEmpty.text = when {
                query.isNotEmpty() -> "Nada encontrado para essa busca."
                tab == 4 && currentPlaylist != null ->
                    "Playlist vazia.\nSegure numa música, em Músicas, e escolha Adicionar à playlist."
                tab == 4 -> "Nenhuma playlist ainda.\nToque em Nova playlist para criar a primeira."
                allSongs.isEmpty() -> "Nenhuma música encontrada no aparelho."
                else -> "Nada por aqui."
            }
            listMusic.visibility = View.GONE
        } else if (loaded) {
            boxEmpty.visibility = View.GONE
            listMusic.visibility = View.VISIBLE
        }
        (listMusic.adapter as? MusicAdapter)?.notifyDataSetChanged()
    }

    private fun buildGroups(): List<Group> {
        val keyOf: (Song) -> String = when (tab) {
            1 -> { s -> s.album }
            2 -> { s -> s.artist }
            else -> { s -> s.folder() }
        }
        return allSongs.groupBy(keyOf)
            .map { (name, songs) -> Group(name, songs) }
            .filter { query.isEmpty() || it.name.lowercase(Locale.ROOT).contains(query) }
            .sortedBy { it.name.lowercase(Locale.ROOT) }
    }

    // ---------- reprodução ----------

    private fun playSong(song: Song, index: Int) {
        playSongs(visibleSongs, index)
    }

    private fun playSongs(songs: List<Song>, index: Int) {
        if (songs.isEmpty()) return
        askNotificationPermission()
        val queue = songs.map { s ->
            PlayItem(
                uri = s.uri().toString(),
                title = s.title,
                subtitle = s.artist,
                artUri = s.artUri(),
                isRadio = false,
                id = s.id.toString(),
                album = s.album,
                path = s.path
            )
        }
        PlayerService.playQueue(this, queue, index)
        updateNowPanel()
        startActivity(Intent(this, NowPlayingActivity::class.java))
    }

    // ---------- playlists ----------

    private fun playlistSongs(playlist: Playlist): List<Song> {
        val byId = allSongs.associateBy { it.id.toString() }
        return playlist.songIds.mapNotNull { byId[it] }
    }

    private fun loadPlaylists(): MutableList<Playlist> {
        val raw = prefs().getString(KEY_PLAYLISTS, null) ?: return mutableListOf()
        val list = mutableListOf<Playlist>()
        try {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val ids = mutableListOf<String>()
                val idsArray = obj.optJSONArray("songIds")
                if (idsArray != null) {
                    for (j in 0 until idsArray.length()) ids.add(idsArray.optString(j))
                }
                list.add(Playlist(obj.optString("name", "Playlist"), ids))
            }
        } catch (e: Exception) {
        }
        return list
    }

    private fun savePlaylists() {
        val array = JSONArray()
        playlists.forEach { playlist ->
            val ids = JSONArray()
            playlist.songIds.forEach { ids.put(it) }
            array.put(JSONObject().put("name", playlist.name).put("songIds", ids))
        }
        prefs().edit().putString(KEY_PLAYLISTS, array.toString()).apply()
    }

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

    private fun showPlaylistMenu(playlist: Playlist) {
        val options = arrayOf("Tocar tudo", "Renomear", "Apagar playlist")
        AlertDialog.Builder(this)
            .setTitle(playlist.name)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        val songs = playlistSongs(playlist)
                        if (songs.isEmpty()) {
                            Toast.makeText(this, "Playlist vazia.", Toast.LENGTH_SHORT).show()
                        } else playSongs(songs, 0)
                    }
                    1 -> promptPlaylistName("Renomear playlist", playlist.name) { name ->
                        val index = playlists.indexOf(playlist)
                        if (index >= 0) {
                            playlists[index] = Playlist(name, playlist.songIds)
                            savePlaylists()
                            refreshList()
                        }
                    }
                    2 -> AlertDialog.Builder(this)
                        .setTitle("Apagar playlist")
                        .setMessage("Apagar a playlist " + playlist.name + "? As músicas continuam no aparelho.")
                        .setPositiveButton("Apagar") { _, _ ->
                            playlists.remove(playlist)
                            savePlaylists()
                            refreshList()
                            Toast.makeText(this, "Playlist apagada", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("Cancelar", null)
                        .show()
                }
            }
            .show()
    }

    private fun showSongMenu(song: Song) {
        val inPlaylist = currentPlaylist != null
        val options = if (inPlaylist) {
            arrayOf("Adicionar a outra playlist", "Remover desta playlist", "Favoritar")
        } else {
            arrayOf("Adicionar à playlist", "Favoritar")
        }
        AlertDialog.Builder(this)
            .setTitle(song.title)
            .setItems(options) { _, which ->
                when {
                    which == 0 -> choosePlaylistFor(song)
                    inPlaylist && which == 1 -> {
                        currentPlaylist?.songIds?.remove(song.id.toString())
                        savePlaylists()
                        groupSongs = currentPlaylist?.let { playlistSongs(it) }
                        refreshList()
                        Toast.makeText(this, "Removida da playlist", Toast.LENGTH_SHORT).show()
                    }
                    else -> {
                        val id = song.id.toString()
                        if (favSongIds.contains(id)) favSongIds.remove(id) else favSongIds.add(id)
                        saveFavSongs()
                        updateNowPanel()
                        Toast.makeText(this, "Favoritos atualizados", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    private fun choosePlaylistFor(song: Song) {
        val names = playlists.map { it.name }.toMutableList()
        names.add("Nova playlist...")
        AlertDialog.Builder(this)
            .setTitle("Adicionar à playlist")
            .setItems(names.toTypedArray()) { _, which ->
                if (which == names.lastIndex) {
                    promptPlaylistName("Nova playlist", "") { name ->
                        playlists.add(Playlist(name, mutableListOf(song.id.toString())))
                        savePlaylists()
                        Toast.makeText(this, "Adicionada a " + name, Toast.LENGTH_SHORT).show()
                    }
                } else {
                    val playlist = playlists[which]
                    if (playlist.songIds.contains(song.id.toString())) {
                        Toast.makeText(this, "Já está nessa playlist", Toast.LENGTH_SHORT).show()
                    } else {
                        playlist.songIds.add(song.id.toString())
                        savePlaylists()
                        Toast.makeText(this, "Adicionada a " + playlist.name, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    private fun askNotificationPermission() {
        if (askedNotif) return
        askedNotif = true
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 43)
        }
    }

    // ---------- painel tocando agora ----------

    private fun updateNowPanel() {
        val current = PlayerService.currentItem
        if (current == null || current.isRadio) {
            panelNow.visibility = View.GONE
            handler.removeCallbacks(pollRunnable)
            return
        }
        panelNow.visibility = View.VISIBLE
        tvNowTitle.text = current.title
        tvNowArtist.text = current.subtitle
        btnNowPlay.setImageResource(if (PlayerService.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        btnShuffle.alpha = if (PlayerService.shuffle) 1f else 0.45f
        btnRepeat.alpha = if (PlayerService.repeatMode == 0) 0.45f else 1f
        tvRepeatState.text = when (PlayerService.repeatMode) {
            1 -> "todas"
            2 -> "uma"
            else -> "off"
        }
        tvRepeatState.setTextColor(getColor(if (PlayerService.repeatMode == 0) R.color.muted else R.color.accent))
        btnFavSong.setImageResource(
            if (favSongIds.contains(current.id)) R.drawable.ic_star_filled else R.drawable.ic_star
        )
        loadArtInto(ivNowArt, current.artUri, 256)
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
            seekNow.progress = if (dur > 0) (pos.toLong() * 1000 / dur).toInt().coerceIn(0, 1000) else 0
        }
    }

    private fun formatTime(ms: Long): String {
        if (ms <= 0) return "0:00"
        val totalSec = ms / 1000
        val min = totalSec / 60
        val sec = totalSec % 60
        return String.format(Locale.ROOT, "%d:%02d", min, sec)
    }

    private fun toggleFavCurrentSong() {
        val current = PlayerService.currentItem ?: return
        if (favSongIds.contains(current.id)) favSongIds.remove(current.id) else favSongIds.add(current.id)
        saveFavSongs()
        updateNowPanel()
    }

    // ---------- favoritos de música ----------

    private fun prefs() = getSharedPreferences("dust_music", Context.MODE_PRIVATE)

    private fun loadFavSongs(): MutableSet<String> {
        val raw = prefs().getString(KEY_FAV_SONGS, null) ?: return mutableSetOf()
        val set = mutableSetOf<String>()
        try {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) set.add(array.optString(i))
        } catch (e: Exception) {
            // JSON inválido: começa vazio
        }
        return set
    }

    private fun saveFavSongs() {
        val array = JSONArray()
        favSongIds.forEach { array.put(it) }
        prefs().edit().putString(KEY_FAV_SONGS, array.toString()).apply()
    }

    // ---------- capas ----------

    private fun loadArtInto(imageView: ImageView, artUri: String?, sizePx: Int) {
        imageView.setImageResource(R.drawable.ic_album)
        if (artUri.isNullOrBlank()) return
        val cacheKey = artUri + "@" + sizePx
        thumbCache.get(cacheKey)?.let {
            imageView.setImageBitmap(it)
            return
        }
        imageView.tag = cacheKey
        Thread {
            val bitmap = decodeArt(Uri.parse(artUri), sizePx)
            if (bitmap != null) {
                thumbCache.put(cacheKey, bitmap)
                runOnUiThread {
                    if (imageView.tag == cacheKey) imageView.setImageBitmap(bitmap)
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
                    while (bounds.outWidth / (sample * 2) >= sizePx && bounds.outHeight / (sample * 2) >= sizePx) {
                        sample *= 2
                    }
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    // ---------- adapter ----------

    private inner class MusicAdapter : BaseAdapter() {
        override fun getCount(): Int = when {
            tab == 4 && groupSongs == null -> visiblePlaylists.size
            showingGroups -> visibleGroups.size
            else -> visibleSongs.size
        }
        override fun getItem(position: Int): Any = when {
            tab == 4 && groupSongs == null -> visiblePlaylists[position]
            showingGroups -> visibleGroups[position]
            else -> visibleSongs[position]
        }
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(this@MusicActivity)
                .inflate(R.layout.item_song, parent, false)
            val ivArt = view.findViewById<ImageView>(R.id.ivSongArt)
            val tvTitle = view.findViewById<TextView>(R.id.tvSongTitle)
            val tvInfo = view.findViewById<TextView>(R.id.tvSongInfo)
            val tvDur = view.findViewById<TextView>(R.id.tvSongDur)

            if (tab == 4 && groupSongs == null) {
                val playlist = visiblePlaylists[position]
                val songs = playlistSongs(playlist)
                ivArt.setPadding(0, 0, 0, 0)
                if (songs.isNotEmpty()) {
                    loadArtInto(ivArt, songs.first().artUri(), 128)
                } else {
                    ivArt.tag = null
                    ivArt.setImageResource(R.drawable.ic_playlist)
                    ivArt.setPadding(10, 10, 10, 10)
                }
                tvTitle.text = playlist.name
                tvTitle.setTextColor(getColor(R.color.text))
                tvTitle.typeface = Typeface.DEFAULT_BOLD
                tvInfo.text = if (songs.size == 1) "1 música" else songs.size.toString() + " músicas"
                tvDur.text = ""
                view.setBackgroundColor(0)
            } else if (showingGroups) {
                val group = visibleGroups[position]
                ivArt.tag = null
                ivArt.setImageResource(
                    when (tab) {
                        1 -> R.drawable.ic_album
                        3 -> R.drawable.ic_folder
                        else -> R.drawable.ic_music
                    }
                )
                ivArt.setPadding(10, 10, 10, 10)
                tvTitle.text = group.name
                tvTitle.setTextColor(getColor(R.color.text))
                tvTitle.typeface = Typeface.DEFAULT
                tvInfo.text = if (group.songs.size == 1) "1 música" else group.songs.size.toString() + " músicas"
                tvDur.text = ""
                view.setBackgroundColor(0)
            } else {
                val song = visibleSongs[position]
                val current = PlayerService.currentItem
                val isCurrent = current != null && !current.isRadio && current.id == song.id.toString()
                ivArt.setPadding(0, 0, 0, 0)
                loadArtInto(ivArt, song.artUri(), 128)
                tvTitle.text = song.title
                tvTitle.setTextColor(getColor(if (isCurrent) R.color.accent else R.color.text))
                tvTitle.typeface = if (isCurrent) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                tvInfo.text = song.artist + " • " + song.album
                tvDur.text = formatTime(song.durationMs)
                view.setBackgroundColor(if (isCurrent) getColor(R.color.surface) else 0)
            }
            return view
        }
    }

    companion object {
        private const val KEY_ASKED = "asked_audio_permission"
        private const val KEY_FAV_SONGS = "fav_song_ids"
        private const val KEY_PLAYLISTS = "playlists"
    }
}
