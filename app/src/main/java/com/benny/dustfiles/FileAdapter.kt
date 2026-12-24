package com.benny.dustfiles

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors

/**
 * Item da lista: pode ser arquivo/pasta real, item ".." ou entrada dentro de um zip.
 */
data class FileItem(
    val name: String,
    val isDirectory: Boolean,
    val size: Long = 0,
    val date: Long = 0,
    val file: File? = null,
    val zipEntryPath: String? = null,
    val isParent: Boolean = false,
    val subtitleOverride: String? = null
) {
    val key: String get() = file?.absolutePath ?: ("zip:" + (zipEntryPath ?: name))
}

class FileAdapter(
    context: Context,
    items: List<FileItem>,
    private val selectionMode: Boolean = false,
    private val selectedKeys: Set<String> = emptySet()
) : ArrayAdapter<FileItem>(context, 0, items) {

    companion object {
        private val thumbCache = LruCache<String, Bitmap>(64)
        private val metaCache = java.util.Collections.synchronizedMap(HashMap<String, String>())
        private val executor = Executors.newFixedThreadPool(2)
        private val mainHandler = Handler(Looper.getMainLooper())
    }

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val view = convertView ?: LayoutInflater.from(context)
            .inflate(R.layout.item_file, parent, false)
        val item = getItem(position)!!
        val ivIcon = view.findViewById<ImageView>(R.id.ivIcon)
        val ivThumb = view.findViewById<ImageView>(R.id.ivThumb)
        val tvName = view.findViewById<TextView>(R.id.tvName)
        val tvInfo = view.findViewById<TextView>(R.id.tvInfo)
        val tvSize = view.findViewById<TextView>(R.id.tvSize)
        val cb = view.findViewById<CheckBox>(R.id.cbSelect)

        tvName.text = item.name
        tvSize.text = when {
            item.isParent -> ""
            item.isDirectory -> "<DIR>"
            else -> Utils.formatSize(item.size)
        }

        val dateText = Utils.formatDate(item.date)
        val extra = item.file?.let { metaCache[it.absolutePath] } ?: ""
        tvInfo.text = item.subtitleOverride ?: listOf(dateText, extra)
            .filter { it.isNotEmpty() }.joinToString("  •  ")

        cb.visibility = if (selectionMode && !item.isParent) View.VISIBLE else View.GONE
        cb.isChecked = item.key in selectedKeys

        // ícone / miniatura
        ivThumb.visibility = View.GONE
        ivIcon.visibility = View.VISIBLE
        ivIcon.setImageResource(
            if (item.isParent) R.drawable.ic_folder_parent
            else Utils.iconResForName(item.name, item.isDirectory)
        )
        ivThumb.tag = item.key

        val f = item.file
        if (f != null && !item.isDirectory) {
            val cached = thumbCache.get(f.absolutePath)
            if (cached != null) {
                ivThumb.setImageBitmap(cached)
                ivThumb.visibility = View.VISIBLE
                ivIcon.visibility = View.GONE
            } else if (Utils.isImageName(f.name) || Utils.isVideoName(f.name) || Utils.isApk(f)) {
                loadThumbAsync(f, ivThumb, ivIcon)
            }
            if (metaCache[f.absolutePath] == null &&
                (Utils.isImageName(f.name) || Utils.isVideoName(f.name) || Utils.isAudioName(f.name))
            ) {
                loadMetaAsync(f)
            }
        }
        return view
    }

    private fun loadThumbAsync(file: File, iv: ImageView, icon: ImageView) {
        val key = file.absolutePath
        executor.execute {
            val bmp = try {
                when {
                    Utils.isImageName(file.name) -> decodeSampled(file, 128)
                    Utils.isVideoName(file.name) ->
                        @Suppress("DEPRECATION")
                        ThumbnailUtils.createVideoThumbnail(
                            file.absolutePath, MediaStore.Video.Thumbnails.MINI_KIND
                        )
                    Utils.isApk(file) -> apkIcon(file)
                    else -> null
                }
            } catch (e: Exception) {
                null
            }
            if (bmp != null) {
                thumbCache.put(key, bmp)
                mainHandler.post {
                    if (iv.tag == key) {
                        iv.setImageBitmap(bmp)
                        iv.visibility = View.VISIBLE
                        icon.visibility = View.GONE
                    }
                }
            }
        }
    }

    private fun loadMetaAsync(file: File) {
        val key = file.absolutePath
        metaCache[key] = "" // marca pra não repetir
        executor.execute {
            val meta = try {
                when {
                    Utils.isImageName(file.name) -> {
                        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(file.absolutePath, opts)
                        if (opts.outWidth > 0) "${opts.outWidth}×${opts.outHeight}" else ""
                    }
                    Utils.isVideoName(file.name) || Utils.isAudioName(file.name) -> {
                        val r = MediaMetadataRetriever()
                        try {
                            r.setDataSource(file.absolutePath)
                            val dur = r.extractMetadata(
                                MediaMetadataRetriever.METADATA_KEY_DURATION
                            )?.toLongOrNull() ?: 0
                            val w = r.extractMetadata(
                                MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH
                            )
                            val h = r.extractMetadata(
                                MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT
                            )
                            val dim = if (w != null && h != null) "  •  ${w}×${h}" else ""
                            (if (dur > 0) "▶ " + Utils.formatDuration(dur) else "") + dim
                        } finally {
                            if (android.os.Build.VERSION.SDK_INT >= 29) r.release()
                        }
                    }
                    else -> ""
                }
            } catch (e: Exception) {
                ""
            }
            if (meta.isNotEmpty()) {
                metaCache[key] = meta
                mainHandler.post { notifyDataSetChanged() }
            }
        }
    }

    private fun decodeSampled(file: File, maxSize: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        var sample = 1
        while (opts.outWidth / (sample * 2) >= maxSize && opts.outHeight / (sample * 2) >= maxSize) {
            sample *= 2
        }
        val o2 = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeFile(file.absolutePath, o2)
    }

    private fun apkIcon(file: File): Bitmap? {
        val pm = context.packageManager
        val info = pm.getPackageArchiveInfo(file.absolutePath, 0) ?: return null
        val appInfo = info.applicationInfo ?: return null
        appInfo.sourceDir = file.absolutePath
        appInfo.publicSourceDir = file.absolutePath
        val drawable = appInfo.loadIcon(pm)
        if (drawable is BitmapDrawable) return drawable.bitmap
        val w = drawable.intrinsicWidth.coerceAtLeast(96)
        val h = drawable.intrinsicHeight.coerceAtLeast(96)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bmp
    }
}
