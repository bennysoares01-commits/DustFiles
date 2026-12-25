package com.benny.dustfiles

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Fonte única e persistente dos dados do DustMusic (prefs "dust_music").
 *
 * Regra de ouro (correção do bug da playlist vazia): NENHUMA tela guarda
 * cópia mutável destes dados para salvar por cima depois. Toda mutação
 * relê o estado fresco das prefs, altera e grava com commit() (síncrono),
 * então adicionar uma música pela tela cheia e voltar para a lista nunca
 * mostra playlist velha nem apaga o que foi salvo em outra tela.
 *
 * Compatível com o formato antigo:
 *  - "playlists":    JSON [{"name": "...", "songIds": ["123", ...]}]
 *  - "fav_song_ids": JSON ["123", ...]
 * Chaves novas na mesma prefs:
 *  - "hidden_song_ids": JSON ["123", ...]
 *  - "recent_song_ids": JSON ["123", ...] (mais recente primeiro, máx. 50)
 *  - "meta_overrides":  JSON {"123": {"title":..,"artist":..,"album":..}}
 *  - "playback_speed":  Float (padrão 1.0)
 *
 * IDs são sempre String (id do MediaStore convertido).
 * Playlists são identificadas pelo nome: criar com nome já existente não
 * duplica, só devolve a existente (e adiciona a música, se vier uma).
 */
object MusicStore {

    data class Playlist(val name: String, val songIds: MutableList<String>)

    data class MetaOverride(val title: String, val artist: String, val album: String)

    private const val PREFS = "dust_music"
    private const val KEY_PLAYLISTS = "playlists"
    private const val KEY_FAV = "fav_song_ids"
    private const val KEY_HIDDEN = "hidden_song_ids"
    private const val KEY_RECENT = "recent_song_ids"
    private const val KEY_OVERRIDES = "meta_overrides"
    private const val KEY_SPEED = "playback_speed"
    private const val MAX_RECENTS = 50

    /** Serializa leituras/mutações para duas telas não se atropelarem. */
    private val lock = Any()

    // Cache de parse dos overrides: overrideFor() é chamado música a
    // música ao montar a lista; só reparseia se o JSON cru mudou.
    private var overridesCacheRaw: String? = null
    private var overridesCache: Map<String, MetaOverride> = emptyMap()

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---------- playlists ----------

    fun loadPlaylists(ctx: Context): MutableList<Playlist> = synchronized(lock) {
        parsePlaylists(prefs(ctx).getString(KEY_PLAYLISTS, null))
    }

    /** Grava a lista dada (commit). Prefira as mutações pontuais abaixo. */
    fun savePlaylists(ctx: Context, list: List<Playlist>) {
        synchronized(lock) { writePlaylists(ctx, list) }
    }

    /**
     * Cria a playlist (com [songId] dentro, se dado), salva com commit e
     * retorna a playlist já persistida. Nome já existente: retorna a
     * existente, adicionando [songId] se ainda não estiver nela.
     */
    fun createPlaylist(ctx: Context, name: String, songId: String? = null): Playlist =
        synchronized(lock) {
            val clean = name.trim().ifEmpty { "Playlist" }
            val list = parsePlaylists(prefs(ctx).getString(KEY_PLAYLISTS, null))
            val existing = list.firstOrNull { it.name == clean }
            if (existing != null) {
                if (!songId.isNullOrBlank() && !existing.songIds.contains(songId)) {
                    existing.songIds.add(songId)
                    writePlaylists(ctx, list)
                }
                return@synchronized Playlist(existing.name, existing.songIds.toMutableList())
            }
            val created = Playlist(
                clean,
                if (songId.isNullOrBlank()) mutableListOf() else mutableListOf(songId)
            )
            list.add(created)
            writePlaylists(ctx, list)
            Playlist(created.name, created.songIds.toMutableList())
        }

    /**
     * Adiciona [songId] à playlist [playlistName] relendo do disco.
     * Retorna false se a playlist não existe ou a música já estava nela.
     */
    fun addToPlaylist(ctx: Context, playlistName: String, songId: String): Boolean =
        synchronized(lock) {
            if (songId.isBlank()) return@synchronized false
            val list = parsePlaylists(prefs(ctx).getString(KEY_PLAYLISTS, null))
            val playlist = list.firstOrNull { it.name == playlistName }
                ?: return@synchronized false
            if (playlist.songIds.contains(songId)) return@synchronized false
            playlist.songIds.add(songId)
            writePlaylists(ctx, list)
            true
        }

    fun removeFromPlaylist(ctx: Context, playlistName: String, songId: String) {
        synchronized(lock) {
            val list = parsePlaylists(prefs(ctx).getString(KEY_PLAYLISTS, null))
            val playlist = list.firstOrNull { it.name == playlistName } ?: return
            if (playlist.songIds.remove(songId)) writePlaylists(ctx, list)
        }
    }

    /** Renomeia; nome novo vazio ou já usado por outra playlist: não faz nada. */
    fun renamePlaylist(ctx: Context, oldName: String, newName: String) {
        synchronized(lock) {
            val clean = newName.trim()
            if (clean.isEmpty() || clean == oldName) return
            val list = parsePlaylists(prefs(ctx).getString(KEY_PLAYLISTS, null))
            if (list.any { it.name == clean }) return
            val index = list.indexOfFirst { it.name == oldName }
            if (index < 0) return
            list[index] = Playlist(clean, list[index].songIds)
            writePlaylists(ctx, list)
        }
    }

    fun deletePlaylist(ctx: Context, name: String) {
        synchronized(lock) {
            val list = parsePlaylists(prefs(ctx).getString(KEY_PLAYLISTS, null))
            if (list.removeAll { it.name == name }) writePlaylists(ctx, list)
        }
    }

    // ---------- favoritos ----------

    fun favIds(ctx: Context): MutableSet<String> = synchronized(lock) {
        parseIdSet(prefs(ctx).getString(KEY_FAV, null))
    }

    /** Alterna o favorito e retorna o NOVO estado (true = favoritada). */
    fun toggleFav(ctx: Context, id: String): Boolean = synchronized(lock) {
        val set = parseIdSet(prefs(ctx).getString(KEY_FAV, null))
        val nowFav = if (set.contains(id)) {
            set.remove(id)
            false
        } else {
            set.add(id)
            true
        }
        prefs(ctx).edit().putString(KEY_FAV, idArray(set).toString()).commit()
        nowFav
    }

    // ---------- escondidas ----------

    fun hiddenIds(ctx: Context): MutableSet<String> = synchronized(lock) {
        parseIdSet(prefs(ctx).getString(KEY_HIDDEN, null))
    }

    fun setHidden(ctx: Context, id: String, hidden: Boolean) {
        synchronized(lock) {
            val set = parseIdSet(prefs(ctx).getString(KEY_HIDDEN, null))
            val changed = if (hidden) set.add(id) else set.remove(id)
            if (changed) {
                prefs(ctx).edit().putString(KEY_HIDDEN, idArray(set).toString()).commit()
            }
        }
    }

    // ---------- recentes ----------

    fun recentIds(ctx: Context): MutableList<String> = synchronized(lock) {
        parseIdList(prefs(ctx).getString(KEY_RECENT, null))
    }

    /** Põe [id] na frente dos recentes, sem duplicar, máximo de 50. */
    fun addRecent(ctx: Context, id: String) {
        if (id.isBlank()) return
        synchronized(lock) {
            val list = parseIdList(prefs(ctx).getString(KEY_RECENT, null))
            list.remove(id)
            list.add(0, id)
            while (list.size > MAX_RECENTS) list.removeAt(list.lastIndex)
            prefs(ctx).edit().putString(KEY_RECENT, idArray(list).toString()).commit()
        }
    }

    // ---------- metadados editados pelo usuário ----------

    fun overrideFor(ctx: Context, id: String): MetaOverride? = synchronized(lock) {
        overridesMap(ctx)[id]
    }

    /** Salva o override; os três campos vazios removem o override. */
    fun saveOverride(ctx: Context, id: String, o: MetaOverride) {
        synchronized(lock) {
            val map = overridesMap(ctx).toMutableMap()
            val clean = MetaOverride(o.title.trim(), o.artist.trim(), o.album.trim())
            if (clean.title.isEmpty() && clean.artist.isEmpty() && clean.album.isEmpty()) {
                map.remove(id)
            } else {
                map[id] = clean
            }
            val root = JSONObject()
            map.forEach { (key, value) ->
                root.put(
                    key,
                    JSONObject()
                        .put("title", value.title)
                        .put("artist", value.artist)
                        .put("album", value.album)
                )
            }
            val raw = root.toString()
            prefs(ctx).edit().putString(KEY_OVERRIDES, raw).commit()
            overridesCacheRaw = raw
            overridesCache = map
        }
    }

    // ---------- velocidade de reprodução ----------

    fun speed(ctx: Context): Float {
        val value = prefs(ctx).getFloat(KEY_SPEED, 1f)
        return if (value.isNaN() || value <= 0f) 1f else value.coerceIn(0.25f, 4f)
    }

    fun saveSpeed(ctx: Context, s: Float) {
        val clean = if (s.isNaN() || s <= 0f) 1f else s.coerceIn(0.25f, 4f)
        prefs(ctx).edit().putFloat(KEY_SPEED, clean).commit()
    }

    // ---------- remoção total de uma música ----------

    /**
     * Tira a música de playlists, favoritos, recentes, escondidas e
     * overrides, relendo tudo fresco e gravando num commit só.
     */
    fun removeSongEverywhere(ctx: Context, id: String) {
        synchronized(lock) {
            val p = prefs(ctx)
            val playlists = parsePlaylists(p.getString(KEY_PLAYLISTS, null))
            playlists.forEach { it.songIds.remove(id) }
            val fav = parseIdSet(p.getString(KEY_FAV, null)).apply { remove(id) }
            val hidden = parseIdSet(p.getString(KEY_HIDDEN, null)).apply { remove(id) }
            val recents = parseIdList(p.getString(KEY_RECENT, null)).apply { remove(id) }
            val overrides = overridesMap(ctx).toMutableMap().apply { remove(id) }
            val overridesRoot = JSONObject()
            overrides.forEach { (key, value) ->
                overridesRoot.put(
                    key,
                    JSONObject()
                        .put("title", value.title)
                        .put("artist", value.artist)
                        .put("album", value.album)
                )
            }
            val overridesRaw = overridesRoot.toString()
            p.edit()
                .putString(KEY_PLAYLISTS, playlistsJson(playlists).toString())
                .putString(KEY_FAV, idArray(fav).toString())
                .putString(KEY_HIDDEN, idArray(hidden).toString())
                .putString(KEY_RECENT, idArray(recents).toString())
                .putString(KEY_OVERRIDES, overridesRaw)
                .commit()
            overridesCacheRaw = overridesRaw
            overridesCache = overrides
        }
    }

    // ---------- parse / escrita (sempre sob lock) ----------

    private fun writePlaylists(ctx: Context, list: List<Playlist>) {
        prefs(ctx).edit().putString(KEY_PLAYLISTS, playlistsJson(list).toString()).commit()
    }

    private fun playlistsJson(list: List<Playlist>): JSONArray {
        val array = JSONArray()
        list.forEach { playlist ->
            val ids = JSONArray()
            playlist.songIds.forEach { ids.put(it) }
            array.put(JSONObject().put("name", playlist.name).put("songIds", ids))
        }
        return array
    }

    private fun parsePlaylists(raw: String?): MutableList<Playlist> {
        val list = mutableListOf<Playlist>()
        if (raw.isNullOrBlank()) return list
        try {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val name = obj.optString("name", "Playlist").trim()
                if (name.isEmpty()) continue
                val ids = mutableListOf<String>()
                val idsArray = obj.optJSONArray("songIds")
                if (idsArray != null) {
                    for (j in 0 until idsArray.length()) {
                        val id = idsArray.optString(j).trim()
                        if (id.isNotEmpty() && !ids.contains(id)) ids.add(id)
                    }
                }
                // Nome repetido no formato antigo: funde na primeira.
                val existing = list.firstOrNull { it.name == name }
                if (existing != null) {
                    ids.forEach { if (!existing.songIds.contains(it)) existing.songIds.add(it) }
                } else {
                    list.add(Playlist(name, ids))
                }
            }
        } catch (e: Exception) {
            // JSON inválido: começa vazio em vez de derrubar a tela.
        }
        return list
    }

    private fun parseIdSet(raw: String?): MutableSet<String> =
        parseIdList(raw).toMutableSet()

    private fun parseIdList(raw: String?): MutableList<String> {
        val list = mutableListOf<String>()
        if (raw.isNullOrBlank()) return list
        try {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val id = array.optString(i).trim()
                if (id.isNotEmpty() && !list.contains(id)) list.add(id)
            }
        } catch (e: Exception) {
            // JSON inválido: começa vazio.
        }
        return list
    }

    private fun idArray(ids: Collection<String>): JSONArray {
        val array = JSONArray()
        ids.forEach { array.put(it) }
        return array
    }

    private fun overridesMap(ctx: Context): Map<String, MetaOverride> {
        val raw = prefs(ctx).getString(KEY_OVERRIDES, null)
        if (raw == overridesCacheRaw) return overridesCache
        val map = mutableMapOf<String, MetaOverride>()
        if (!raw.isNullOrBlank()) {
            try {
                val root = JSONObject(raw)
                val keys = root.keys()
                while (keys.hasNext()) {
                    val id = keys.next()
                    val obj = root.optJSONObject(id) ?: continue
                    val override = MetaOverride(
                        obj.optString("title", "").trim(),
                        obj.optString("artist", "").trim(),
                        obj.optString("album", "").trim()
                    )
                    if (override.title.isNotEmpty() ||
                        override.artist.isNotEmpty() ||
                        override.album.isNotEmpty()
                    ) {
                        map[id] = override
                    }
                }
            } catch (e: Exception) {
                // JSON inválido: sem overrides.
            }
        }
        overridesCacheRaw = raw
        overridesCache = map
        return map
    }
}
