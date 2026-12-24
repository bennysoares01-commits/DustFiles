package com.benny.dustfiles

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class RadioActivity : Activity() {

    data class Station(
        val uuid: String,
        val name: String,
        val state: String,
        val bitrate: Int,
        val url: String,
        val favicon: String,
        val tags: String
    ) {
        fun place(): String = state.ifBlank { tags.substringBefore(",").trim() }
        fun info(): String {
            val parts = mutableListOf<String>()
            if (place().isNotBlank()) parts.add(place())
            if (bitrate > 0) parts.add("$bitrate kbps")
            return parts.joinToString(" • ").ifBlank { "Rádio online" }
        }
        fun toJson(): JSONObject = JSONObject()
            .put("uuid", uuid).put("name", name).put("state", state)
            .put("bitrate", bitrate).put("url", url).put("favicon", favicon)
            .put("tags", tags)
    }

    private lateinit var listStations: ListView
    private lateinit var tvStatus: TextView
    private lateinit var tvEmpty: TextView
    private lateinit var etSearch: EditText
    private lateinit var btnTabAll: Button
    private lateinit var btnTabFav: Button
    private lateinit var btnTabRecent: Button

    private var tab = 0 // 0 todas, 1 favoritas, 2 recentes
    private var allStations: List<Station> = emptyList()
    private var visible: List<Station> = emptyList()
    private var favorites: MutableList<Station> = mutableListOf()
    private var recents: MutableList<Station> = mutableListOf()
    private var loadToken = 0
    private var askedNotif = false

    private val playerListener: () -> Unit = {
        runOnUiThread { (listStations.adapter as? StationAdapter)?.notifyDataSetChanged() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_radio)

        listStations = findViewById(R.id.listStations)
        tvStatus = findViewById(R.id.tvRadioStatus)
        tvEmpty = findViewById(R.id.tvRadioEmpty)
        etSearch = findViewById(R.id.etRadioSearch)
        btnTabAll = findViewById(R.id.btnTabAll)
        btnTabFav = findViewById(R.id.btnTabFav)
        btnTabRecent = findViewById(R.id.btnTabRecent)

        favorites = loadStations(KEY_FAV)
        recents = loadStations(KEY_RECENT)
        listStations.adapter = StationAdapter()

        findViewById<ImageButton>(R.id.btnRadioBack).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.btnRadioSearch).setOnClickListener { doSearch() }
        etSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) { doSearch(); true } else false
        }
        btnTabAll.setOnClickListener { selectTab(0) }
        btnTabFav.setOnClickListener { selectTab(1) }
        btnTabRecent.setOnClickListener { selectTab(2) }

        listStations.setOnItemClickListener { _, _, position, _ ->
            val station = visible.getOrNull(position) ?: return@setOnItemClickListener
            playStation(station, position)
        }

        MiniPlayer.bind(this)
        PlayerService.addListener(playerListener)
        selectTab(0)
        loadStationsFromApi("")
    }

    override fun onDestroy() {
        PlayerService.removeListener(playerListener)
        super.onDestroy()
    }

    // ---------- abas / lista ----------

    private fun selectTab(newTab: Int) {
        tab = newTab
        styleTab(btnTabAll, tab == 0)
        styleTab(btnTabFav, tab == 1)
        styleTab(btnTabRecent, tab == 2)
        refreshList()
    }

    private fun styleTab(button: Button, active: Boolean) {
        button.setTextColor(getColor(if (active) R.color.accent else R.color.muted))
        button.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        button.setBackgroundColor(if (active) getColor(R.color.surface2) else 0)
    }

    private fun refreshList() {
        visible = when (tab) {
            1 -> favorites.toList()
            2 -> recents.toList()
            else -> allStations
        }
        (listStations.adapter as? StationAdapter)?.notifyDataSetChanged()
        tvEmpty.visibility = if (visible.isEmpty() && tvStatus.visibility != View.VISIBLE) View.VISIBLE else View.GONE
        tvEmpty.text = when (tab) {
            1 -> "Nenhuma estação favorita ainda.\nToque na estrela de uma estação para favoritar."
            2 -> "Nenhuma estação recente ainda.\nToque numa estação para ouvir."
            else -> "Nenhuma estação encontrada."
        }
    }

    private fun doSearch() {
        val query = etSearch.text.toString().trim()
        if (tab != 0) selectTab(0)
        loadStationsFromApi(query)
    }

    // ---------- API Radio Browser ----------

    private fun loadStationsFromApi(query: String) {
        val token = ++loadToken
        tvStatus.text = "Carregando estações..."
        tvStatus.visibility = View.VISIBLE
        tvEmpty.visibility = View.GONE
        Thread {
            var result: List<Station>? = null
            var error: String? = null
            try {
                result = if (query.isBlank()) {
                    fetchStations(baseUrl() + "&limit=100")
                } else {
                    val encoded = URLEncoder.encode(query, "UTF-8")
                    val byName = fetchStations(baseUrl() + "&name=$encoded&limit=100")
                    if (byName.isNotEmpty()) byName
                    else fetchStations(baseUrl() + "&state=$encoded&limit=100")
                }
            } catch (e: Exception) {
                error = e.message
            }
            runOnUiThread {
                if (token != loadToken || isFinishing || isDestroyed) return@runOnUiThread
                if (result != null) {
                    allStations = result
                    tvStatus.visibility = View.GONE
                } else {
                    tvStatus.text = "Sem conexão ou erro ao carregar as estações. " +
                        "Confira a internet e tente de novo. Suas favoritas e recentes continuam disponíveis nas abas."
                    tvStatus.visibility = View.VISIBLE
                }
                refreshList()
                if (result == null && tab == 0 && visible.isEmpty()) {
                    // mantém a mensagem de erro visível acima da lista vazia
                    tvEmpty.visibility = View.GONE
                }
            }
        }.start()
    }

    private fun baseUrl(): String =
        "https://de1.api.radio-browser.info/json/stations/search" +
            "?country=Brazil&hidebroken=true&order=clickcount&reverse=true"

    private fun fetchStations(urlText: String): List<Station> {
        val conn = URL(urlText).openConnection() as HttpURLConnection
        conn.connectTimeout = 10000
        conn.readTimeout = 10000
        conn.setRequestProperty("User-Agent", "DustFiles/3.2")
        try {
            if (conn.responseCode !in 200..299) throw Exception("HTTP " + conn.responseCode)
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).readText()
            val array = JSONArray(body)
            val stations = mutableListOf<Station>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val url = obj.optString("url_resolved").trim()
                val name = obj.optString("name").trim()
                if (url.isEmpty() || name.isEmpty()) continue
                stations.add(
                    Station(
                        uuid = obj.optString("stationuuid").ifBlank { url },
                        name = name,
                        state = obj.optString("state").trim(),
                        bitrate = obj.optInt("bitrate", 0),
                        url = url,
                        favicon = obj.optString("favicon").trim(),
                        tags = obj.optString("tags").trim()
                    )
                )
            }
            return stations
        } finally {
            conn.disconnect()
        }
    }

    // ---------- reprodução / favoritos / recentes ----------

    private fun playStation(station: Station, index: Int) {
        // Feedback garantido: o toast é a PRIMEIRA coisa, antes de
        // permissão, fila ou qualquer outro caminho que possa falhar.
        Toast.makeText(this, "Carregando " + station.name + "...", Toast.LENGTH_SHORT).show()
        val queue = visible.map { s ->
            PlayItem(
                uri = s.url,
                title = s.name,
                subtitle = s.place().ifBlank { "Rádio" },
                artUri = s.favicon.takeIf { it.startsWith("http") },
                isRadio = true,
                id = s.uuid
            )
        }
        PlayerService.playQueue(this, queue, index)
        askNotificationPermission()
        recents.removeAll { it.uuid == station.uuid }
        recents.add(0, station)
        while (recents.size > 10) recents.removeAt(recents.lastIndex)
        saveStations(KEY_RECENT, recents)
        if (tab == 2) refreshList()
        (listStations.adapter as? StationAdapter)?.notifyDataSetChanged()
    }

    private fun toggleFavorite(station: Station) {
        val existing = favorites.firstOrNull { it.uuid == station.uuid }
        if (existing != null) {
            favorites.remove(existing)
            Toast.makeText(this, "Removida das favoritas", Toast.LENGTH_SHORT).show()
        } else {
            favorites.add(0, station)
            Toast.makeText(this, "Adicionada às favoritas", Toast.LENGTH_SHORT).show()
        }
        saveStations(KEY_FAV, favorites)
        refreshList()
    }

    private fun isFavorite(station: Station): Boolean = favorites.any { it.uuid == station.uuid }

    private fun askNotificationPermission() {
        if (askedNotif) return
        askedNotif = true
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 41)
        }
    }

    // ---------- persistência ----------

    private fun prefs() = getSharedPreferences("dust_radio", Context.MODE_PRIVATE)

    private fun loadStations(key: String): MutableList<Station> {
        val raw = prefs().getString(key, null) ?: return mutableListOf()
        val list = mutableListOf<Station>()
        try {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val url = obj.optString("url")
                if (url.isEmpty()) continue
                list.add(
                    Station(
                        uuid = obj.optString("uuid").ifBlank { url },
                        name = obj.optString("name"),
                        state = obj.optString("state"),
                        bitrate = obj.optInt("bitrate", 0),
                        url = url,
                        favicon = obj.optString("favicon"),
                        tags = obj.optString("tags")
                    )
                )
            }
        } catch (e: Exception) {
            // JSON inválido: começa vazio
        }
        return list
    }

    private fun saveStations(key: String, stations: List<Station>) {
        val array = JSONArray()
        stations.forEach { array.put(it.toJson()) }
        prefs().edit().putString(key, array.toString()).apply()
    }

    // ---------- adapter ----------

    private inner class StationAdapter : BaseAdapter() {
        override fun getCount(): Int = visible.size
        override fun getItem(position: Int): Station = visible[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(this@RadioActivity)
                .inflate(R.layout.item_station, parent, false)
            val station = visible[position]
            val tvName = view.findViewById<TextView>(R.id.tvStationName)
            val tvInfo = view.findViewById<TextView>(R.id.tvStationInfo)
            val btnFav = view.findViewById<ImageButton>(R.id.btnStationFav)
            val ivIcon = view.findViewById<ImageView>(R.id.ivStationIcon)

            val current = PlayerService.currentItem
            val isCurrent = current != null && current.isRadio &&
                (current.id == station.uuid || current.uri == station.url)

            tvName.text = station.name
            tvName.setTextColor(getColor(if (isCurrent) R.color.accent else R.color.text))
            tvName.typeface = if (isCurrent) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            tvInfo.text = if (isCurrent) {
                when {
                    PlayerService.isBuffering -> "Carregando... • " + station.info()
                    PlayerService.isPlaying -> "Tocando agora • " + station.info()
                    else -> "Pausada • " + station.info()
                }
            } else station.info()
            ivIcon.alpha = if (isCurrent) 1f else 0.75f
            view.setBackgroundColor(if (isCurrent) getColor(R.color.surface) else 0)

            btnFav.setImageResource(if (isFavorite(station)) R.drawable.ic_star_filled else R.drawable.ic_star)
            // Estrela com clique próprio: consome o toque e não dispara
            // o clique da linha. focusable=false + blocksDescendants no
            // layout impedem que ela roube o foco/clique da lista.
            btnFav.isFocusable = false
            btnFav.isFocusableInTouchMode = false
            btnFav.setOnClickListener { toggleFavorite(station) }
            // Clique direto na linha (redundante com o onItemClick do
            // ListView): mesmo se o filho clicável engolir o clique da
            // lista, tocar na estação sempre chama playStation.
            // station/position são recapturados a cada getView, então a
            // reciclagem nunca toca a estação errada.
            view.setOnClickListener { playStation(station, position) }
            return view
        }
    }

    companion object {
        private const val KEY_FAV = "favorites"
        private const val KEY_RECENT = "recents"
    }
}
