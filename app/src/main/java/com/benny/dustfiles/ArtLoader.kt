package com.benny.dustfiles

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import java.io.File

/**
 * Carregamento de capa do DustMusic, num lugar só para a tela cheia,
 * a lista, o mini-player e a notificação usarem o mesmo caminho.
 *
 * Ordem (a que funciona no aparelho):
 * 1. openInputStream no URI da capa (albumart) — é o caminho do
 *    setImageURI que já mostrava a capa no mini-player. O
 *    loadThumbnail nesse URI falhava e a tela cheia caía no
 *    placeholder mesmo com a música tendo capa.
 * 2. Capa embutida no arquivo (MediaMetadataRetriever.embeddedPicture).
 * 3. loadThumbnail no URI da música (não no da capa).
 *
 * Chamar fora da thread principal quando possível; o cache evita
 * decodificar de novo (a notificação chama em toda atualização).
 */
object ArtLoader {

    private val cache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private fun cacheKey(item: PlayItem, sizePx: Int): String =
        item.id + "|" + item.uri + "|" + (item.artUri ?: "") + "@" + sizePx

    /** Capa já em cache, sem decodificar nada (null se não houver). */
    fun cached(item: PlayItem, sizePx: Int): Bitmap? = cache.get(cacheKey(item, sizePx))

    /** Decodifica a capa do item (pode bloquear: chamar em background). */
    fun decode(context: Context, item: PlayItem, sizePx: Int): Bitmap? {
        cached(item, sizePx)?.let { return it }
        val bitmap = decodeUncached(context, item, sizePx) ?: return null
        cache.put(cacheKey(item, sizePx), bitmap)
        return bitmap
    }

    private fun decodeUncached(context: Context, item: PlayItem, sizePx: Int): Bitmap? {
        // 1) URI da capa (albumart) via openInputStream.
        val artUri = item.artUri
        if (!artUri.isNullOrBlank() &&
            (artUri.startsWith("content://") || artUri.startsWith("file://"))
        ) {
            decodeUri(context, Uri.parse(artUri), sizePx)?.let { return it }
        }
        if (item.isRadio) return null
        // 2) Capa embutida no próprio arquivo da música.
        embeddedPicture(context, item, sizePx)?.let { return it }
        // 3) Miniatura do sistema a partir do URI da música.
        if (Build.VERSION.SDK_INT >= 29 &&
            (item.uri.startsWith("content://") || item.uri.startsWith("file://"))
        ) {
            try {
                return context.contentResolver.loadThumbnail(
                    Uri.parse(item.uri), Size(sizePx, sizePx), null
                )
            } catch (e: Exception) {
                // sem miniatura: placeholder
            }
        }
        return null
    }

    /** Decodifica uma imagem content:// ou file:// já reduzida. */
    private fun decodeUri(context: Context, uri: Uri, sizePx: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, bounds)
            } ?: return null
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= sizePx &&
                bounds.outHeight / (sample * 2) >= sizePx
            ) sample *= 2
            context.contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(
                    input, null,
                    BitmapFactory.Options().apply { inSampleSize = sample }
                )
            }
        } catch (e: Exception) {
            null
        }
    }

    /** Capa embutida (APIC/USLT picture) via MediaMetadataRetriever. */
    private fun embeddedPicture(context: Context, item: PlayItem, sizePx: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            var sourceSet = false
            if (item.uri.startsWith("content://") || item.uri.startsWith("file://")) {
                try {
                    retriever.setDataSource(context, Uri.parse(item.uri))
                    sourceSet = true
                } catch (e: Exception) {
                    sourceSet = false
                }
            }
            if (!sourceSet && item.path.isNotBlank() && File(item.path).isFile) {
                retriever.setDataSource(item.path)
                sourceSet = true
            }
            if (!sourceSet && item.uri.startsWith("/")) {
                retriever.setDataSource(item.uri)
                sourceSet = true
            }
            if (!sourceSet) return null
            val bytes = retriever.embeddedPicture ?: return null
            decodeBytes(bytes, sizePx)
        } catch (e: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (e: Exception) {
            }
        }
    }

    private fun decodeBytes(bytes: ByteArray, sizePx: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= sizePx &&
                bounds.outHeight / (sample * 2) >= sizePx
            ) sample *= 2
            BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )
        } catch (e: Exception) {
            null
        }
    }
}
