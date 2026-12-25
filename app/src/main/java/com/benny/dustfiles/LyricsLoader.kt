package com.benny.dustfiles

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.InputStream

/** Uma linha de letra; [timeMs] só existe em letra sincronizada (.lrc). */
data class LyricLine(val timeMs: Long?, val text: String)

/**
 * Letra carregada de uma música.
 * [source]: "local" (editada no app), "lrc" (arquivo ao lado) ou
 * "uslt" (embutida no MP3). [rawText] é o texto original, para editar.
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
 * e pela LyricsActivity. Sem busca online.
 *
 * Ordem: letra editada no app (prefs dust_music) -> arquivo .lrc com
 * o mesmo nome ao lado da música -> letra embutida no ID3 (USLT).
 * Chamar [load] fora da thread principal (lê arquivo).
 */
object LyricsLoader {

    private const val PREFS = "dust_music"
    private const val KEY_PREFIX = "dust_lyrics_"

    private val TIME_TAG = Regex("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?\\]")
    private val OFFSET_TAG = Regex("\\[offset:\\s*([+-]?\\d+)\\]", RegexOption.IGNORE_CASE)
    private val META_TAG = Regex("^\\[[a-zA-Z#]+:.*\\]\\s*")

    fun load(context: Context, item: PlayItem): Lyrics? {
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
        // 3) Letra embutida no ID3 (USLT), pelo caminho ou pelo URI.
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
     * Apaga a letra editada no app e o .lrc ao lado (se gravável).
     * Letra embutida no MP3 (USLT) não é apagada aqui; quem chama
     * recarrega e avisa se ela continuar aparecendo.
     * Retorna true se algo foi apagado.
     */
    fun delete(context: Context, item: PlayItem): Boolean {
        var removed = clearLocal(context, item.id)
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
