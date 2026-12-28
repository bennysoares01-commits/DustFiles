package com.benny.dustfiles

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject

/** Uma linha de letra; [timeMs] só existe em letra sincronizada (.lrc). */
data class LyricLine(val timeMs: Long?, val text: String)

/**
 * Letra carregada de uma música.
 * [source]: "local" (editada no app), "lrc" (arquivo ao lado),
 * "online" (sincronizada, buscada na LRCLIB) ou "uslt" (embutida
 * no MP3). [rawText] é o texto original, para editar.
 */
data class Lyrics(
    val lines: List<LyricLine>,
    val synced: Boolean,
    val source: String,
    val rawText: String
) {
    fun firstLine(): String? =
        lines.firstOrNull { it.text.isNotBlank() }?.text?.trim()
}

/**
 * Fonte única de letra do DustMusic, usada pela prévia da tela cheia
 * e pela LyricsActivity.
 *
 * Ordem: letra editada no app (prefs dust_music) -> arquivo .lrc com
 * o mesmo nome ao lado da música -> letra sincronizada online
 * (LRCLIB, fonte pública gratuita, com cache no aparelho) -> letra
 * embutida no ID3 (USLT). A online vem antes da embutida porque a
 * embutida quase nunca tem tempos; com tempos, a tela destaca a
 * linha atual e rola junto com a música.
 * Chamar [load] fora da thread principal (lê arquivo e pode usar a
 * internet quando [allowOnline] é true).
 */
object LyricsLoader {

    private const val PREFS = "dust_music"
    private const val KEY_PREFIX = "dust_lyrics_"
    private const val ONLINE_PREFIX = "dust_lyrics_online_"
    private const val BLOCKED_PREFIX = "dust_lyrics_blocked_"

    private val TIME_TAG = Regex("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?\\]")
    private val OFFSET_TAG = Regex("\\[offset:\\s*([+-]?\\d+)\\]", RegexOption.IGNORE_CASE)
    private val META_TAG = Regex("^\\[[a-zA-Z#]+:.*\\]\\s*")

    fun load(
        context: Context,
        item: PlayItem,
        durationMs: Long = 0L,
        allowOnline: Boolean = true
    ): Lyrics? {
        // 1) Letra editada no app (vale mais que o arquivo).
        try {
            val local = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_PREFIX + item.id, null)
            if (!local.isNullOrBlank()) {
                parse(local, "local")?.let { return it }
            }
        } catch (e: Exception) {
        }
        // 2) Arquivo .lrc ao lado da música.
        val path = localPath(item)
        if (path != null) {
            try {
                val songFile = File(path)
                val lrc = File(
                    songFile.parentFile,
                    songFile.nameWithoutExtension + ".lrc"
                )
                if (lrc.isFile) {
                    val text = lrc.readText(Charsets.UTF_8)
                    if (text.isNotBlank()) {
                        parse(text, "lrc")?.let { return it }
                    }
                }
            } catch (e: Exception) {
            }
        }
        // 3) Letra sincronizada online (cache primeiro; rede se permitido).
        try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (!prefs.getBoolean(BLOCKED_PREFIX + item.id, false)) {
                val cached = prefs.getString(ONLINE_PREFIX + item.id, null)
                if (!cached.isNullOrBlank()) {
                    parse(cached, "online")?.let { if (it.synced) return it }
                }
                if (allowOnline) {
                    val fetched = fetchOnline(item, durationMs)
                    if (fetched != null) {
                        prefs.edit()
                            .putString(ONLINE_PREFIX + item.id, fetched)
                            .apply()
                        parse(fetched, "online")?.let { return it }
                    }
                }
            }
        } catch (e: Exception) {
        }
        // 4) Letra embutida no ID3 (USLT), pelo caminho ou pelo URI.
        try {
            val embedded = when {
                path != null && File(path).isFile ->
                    File(path).inputStream().use { readId3Lyrics(it) }
                item.uri.startsWith("content://") ->
                    context.contentResolver.openInputStream(Uri.parse(item.uri))
                        ?.use { readId3Lyrics(it) }
                else -> null
            }
            if (!embedded.isNullOrBlank()) {
                return parse(embedded, "uslt")
            }
        } catch (e: Exception) {
        }
        return null
    }

    /**
     * Salva a letra editada: tenta o .lrc ao lado da música (se a pasta
     * for gravável); senão guarda no aparelho (prefs). Retorna onde
     * salvou, para o toast ser honesto.
     */
    fun save(context: Context, item: PlayItem, text: String): String {
        val clean = text.trim()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(BLOCKED_PREFIX + item.id)
            .remove(ONLINE_PREFIX + item.id)
            .apply()
        val path = localPath(item)
        if (path != null) {
            try {
                val songFile = File(path)
                val parent = songFile.parentFile
                val lrc = File(parent, songFile.nameWithoutExtension + ".lrc")
                val writable = (lrc.isFile && lrc.canWrite()) ||
                    (parent != null && parent.canWrite())
                if (writable) {
                    lrc.writeText(clean + "\n", Charsets.UTF_8)
                    clearLocal(context, item.id)
                    return "Letra salva no arquivo .lrc ao lado da música."
                }
            } catch (e: Exception) {
                // Cai para a cópia local abaixo.
            }
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_PREFIX + item.id, clean).commit()
        return "Letra salva neste aparelho."
    }

    /**
     * Apaga a letra editada no app, o .lrc ao lado (se gravável) e a
     * cópia online em cache, bloqueando a busca online desta música
     * até a pessoa editar/adicionar uma letra de novo.
     * Letra embutida no MP3 (USLT) não é apagada aqui; quem chama
     * recarrega e avisa se ela continuar aparecendo.
     * Retorna true se algo foi apagado.
     */
    fun delete(context: Context, item: PlayItem): Boolean {
        var removed = clearLocal(context, item.id)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.contains(ONLINE_PREFIX + item.id)) removed = true
        // Sem bloquear, a busca online traria a letra de volta na hora.
        prefs.edit()
            .remove(ONLINE_PREFIX + item.id)
            .putBoolean(BLOCKED_PREFIX + item.id, true)
            .commit()
        val path = localPath(item)
        if (path != null) {
            try {
                val songFile = File(path)
                val lrc = File(
                    songFile.parentFile,
                    songFile.nameWithoutExtension + ".lrc"
                )
                if (lrc.isFile && lrc.delete()) removed = true
            } catch (e: Exception) {
            }
        }
        return removed
    }

    private fun clearLocal(context: Context, id: String): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_PREFIX + id)) return false
        prefs.edit().remove(KEY_PREFIX + id).commit()
        return true
    }

    private fun localPath(item: PlayItem): String? {
        if (item.path.isNotBlank()) return item.path
        if (item.uri.startsWith("file://")) {
            return try {
                Uri.parse(item.uri).path
            } catch (e: Exception) {
                null
            }
        }
        if (item.uri.startsWith("/")) return item.uri
        return null
    }

    /** Interpreta .lrc com tempos ou texto puro (USLT). */
    fun parse(raw: String, source: String): Lyrics? {
        val text = raw.replace("\r\n", "\n").replace('\r', '\n')
        val offsetMs = OFFSET_TAG.find(text)
            ?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val timed = mutableListOf<LyricLine>()
        val plain = mutableListOf<LyricLine>()
        for (rawLine in text.split("\n")) {
            val tags = TIME_TAG.findAll(rawLine).toList()
            if (tags.isNotEmpty()) {
                val content = TIME_TAG.replace(rawLine, "").trim()
                if (content.isEmpty()) continue
                for (tag in tags) {
                    val minutes = tag.groupValues[1].toLongOrNull() ?: continue
                    val seconds = tag.groupValues[2].toLongOrNull() ?: continue
                    val fraction = tag.groupValues[3]
                    val fractionMs = when (fraction.length) {
                        0 -> 0L
                        1 -> (fraction.toLongOrNull() ?: 0L) * 100L
                        2 -> (fraction.toLongOrNull() ?: 0L) * 10L
                        else -> fraction.take(3).toLongOrNull() ?: 0L
                    }
                    val timeMs = minutes * 60_000L + seconds * 1000L +
                        fractionMs - offsetMs
                    timed.add(LyricLine(timeMs.coerceAtLeast(0L), content))
                }
            } else {
                val content = META_TAG.replace(rawLine, "").trimEnd()
                plain.add(LyricLine(null, content))
            }
        }
        if (timed.isNotEmpty()) {
            timed.sortBy { it.timeMs ?: 0L }
            return Lyrics(timed, true, source, text.trim())
        }
        val lines = plain
            .dropWhile { it.text.isBlank() }
            .dropLastWhile { it.text.isBlank() }
        if (lines.none { it.text.isNotBlank() }) return null
        return Lyrics(lines, false, source, text.trim())
    }


    // ---------- letra sincronizada online (LRCLIB) ----------

    /**
     * Busca na LRCLIB (lrclib.net, base pública e gratuita de letras
     * sincronizadas). Tenta a consulta exata (artista + título + álbum
     * + duração) e depois a busca, escolhendo o resultado com tempos
     * e duração mais perto. Retorna o texto .lrc, ou a letra sem
     * tempos se só houver essa; null se não achar/sem internet.
     */
    private fun fetchOnline(item: PlayItem, durationMs: Long): String? {
        val (artist, title) = cleanArtistTitle(item)
        if (title.isBlank()) return null
        val durationSec = if (durationMs > 0) durationMs / 1000 else 0L
        // 1) Consulta exata.
        if (artist.isNotBlank()) {
            val query = StringBuilder("https://lrclib.net/api/get?")
            query.append("artist_name=").append(enc(artist))
            query.append("&track_name=").append(enc(title))
            if (item.album.isNotBlank() &&
                !item.album.equals("<unknown>", true)
            ) {
                query.append("&album_name=").append(enc(item.album.trim()))
            }
            if (durationSec > 0) query.append("&duration=").append(durationSec)
            val exact = httpGetJson(query.toString()) as? JSONObject
            lyricsFromJson(exact)?.let { return it }
            val cachedUrl = query.toString()
                .replace("/api/get?", "/api/get-cached?")
            val cached = httpGetJson(cachedUrl) as? JSONObject
            lyricsFromJson(cached)?.let { return it }
        }
        // 2) Busca (pega título/artista um pouco diferentes do arquivo).
        val searchUrl = "https://lrclib.net/api/search?track_name=" +
            enc(title) +
            if (artist.isNotBlank()) "&artist_name=" + enc(artist) else ""
        val results = httpGetJson(searchUrl) as? JSONArray ?: return null
        var bestSynced: String? = null
        var bestDiff = Long.MAX_VALUE
        var firstPlain: String? = null
        for (i in 0 until results.length()) {
            val obj = results.optJSONObject(i) ?: continue
            if (obj.optBoolean("instrumental", false)) continue
            val synced = obj.optString("syncedLyrics", "")
            val plain = obj.optString("plainLyrics", "")
            if (firstPlain == null && plain.isNotBlank()) firstPlain = plain
            if (synced.isBlank()) continue
            val diff = if (durationSec > 0) {
                kotlin.math.abs(obj.optLong("duration", 0L) - durationSec)
            } else 0L
            if (diff < bestDiff) {
                bestDiff = diff
                bestSynced = synced
            }
        }
        // Duração muito longe provavelmente é outra versão da música.
        if (bestSynced != null && (durationSec == 0L || bestDiff <= 15L)) {
            return bestSynced
        }
        if (firstPlain != null) return firstPlain
        // 3) Último recurso: letra sem tempos de outra fonte pública.
        if (artist.isNotBlank()) {
            val plainUrl = "https://api.lyrics.ovh/v1/" +
                enc(artist).replace("+", "%20") + "/" +
                enc(title).replace("+", "%20")
            val obj = httpGetJson(plainUrl) as? JSONObject
            val plain = obj?.optString("lyrics", "") ?: ""
            if (plain.isNotBlank()) return plain
        }
        return null
    }

    private fun lyricsFromJson(obj: JSONObject?): String? {
        if (obj == null || obj.optBoolean("instrumental", false)) return null
        val synced = obj.optString("syncedLyrics", "")
        if (synced.isNotBlank()) return synced
        val plain = obj.optString("plainLyrics", "")
        return plain.ifBlank { null }
    }

    private fun httpGetJson(url: String): Any? {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.setRequestProperty(
                "User-Agent",
                "DustFiles v3.8.0 (app de musica do Benny)"
            )
            if (conn.responseCode != 200) return null
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
            val trimmed = text.trim()
            when {
                trimmed.startsWith("{") -> JSONObject(trimmed)
                trimmed.startsWith("[") -> JSONArray(trimmed)
                else -> null
            }
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun enc(value: String): String =
        URLEncoder.encode(value, "UTF-8")

    /**
     * Limpa título/artista do arquivo para a busca: tira extensão,
     * número da faixa, "(Official Video)", "[Audio]", "feat. ..." e
     * separa "Artista - Título" quando o artista veio vazio/desconhecido.
     */
    private fun cleanArtistTitle(item: PlayItem): Pair<String, String> {
        var title = item.title.trim()
        var artist = item.subtitle.trim()
        title = title.replace(
            Regex("(?i)\\.(mp3|m4a|aac|ogg|opus|flac|wav)$"), ""
        )
        if ((artist.isBlank() || artist.equals("<unknown>", true)) &&
            title.contains(" - ")
        ) {
            val parts = title.split(" - ", limit = 2)
            artist = parts[0].trim()
            title = parts[1].trim()
        }
        title = title.replace(Regex("^\\d{1,3}[\\s._-]+"), "")
        title = title.replace(
            Regex(
                "(?i)\\s*[\\(\\[][^\\)\\]]*(official|video|audio|" +
                    "lyric|letra|visualizer|clipe|hd|4k)[^\\)\\]]*[\\)\\]]"
            ), ""
        )
        title = title.replace(
            Regex("(?i)\\s+(feat\\.?|ft\\.?|part\\.?)\\s+.*$"), ""
        )
        artist = artist.replace(
            Regex("(?i)\\s+(feat\\.?|ft\\.?|part\\.?)\\s+.*$"), ""
        )
        if (artist.equals("<unknown>", true)) artist = ""
        return artist.trim() to title.trim()
    }

    // ---------- ID3 USLT ----------

    /** Lê o frame USLT de um MP3 com ID3v2.2/2.3/2.4. */
    private fun readId3Lyrics(input: InputStream): String? {
        val header = ByteArray(10)
        if (readFully(input, header) < 10) return null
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
        if (toRead <= 0) return null
        val body = ByteArray(toRead)
        val read = readFully(input, body)
        if (read <= 0) return null
        var pos = 0
        // ID3v2.2 usa IDs de 3 letras e tamanho de 3 bytes (ULT).
        val headerSize = if (major <= 2) 6 else 10
        while (pos + headerSize <= read) {
            val frameId: String
            val frameSize: Int
            if (major <= 2) {
                frameId = String(body, pos, 3, Charsets.ISO_8859_1)
                frameSize = ((body[pos + 3].toInt() and 0xFF) shl 16) or
                    ((body[pos + 4].toInt() and 0xFF) shl 8) or
                    (body[pos + 5].toInt() and 0xFF)
            } else {
                frameId = String(body, pos, 4, Charsets.ISO_8859_1)
                frameSize = if (major >= 4) {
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
            }
            if (frameId[0] == '\u0000') break
            if (frameSize <= 0 || pos + headerSize + frameSize > read) break
            if (frameId == "USLT" || frameId == "ULT") {
                return decodeUslt(
                    body.copyOfRange(pos + headerSize, pos + headerSize + frameSize)
                )
            }
            pos += headerSize + frameSize
        }
        return null
    }

    private fun readFully(input: InputStream, buffer: ByteArray): Int {
        var read = 0
        while (read < buffer.size) {
            val n = input.read(buffer, read, buffer.size - read)
            if (n < 0) break
            read += n
        }
        return read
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
}
