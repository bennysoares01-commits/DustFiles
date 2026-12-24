package com.benny.dustfiles

import android.webkit.MimeTypeMap
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Utils {

    fun formatSize(bytes: Long): String {
        if (bytes < 0) return "?"
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble() / 1024.0
        var i = 0
        while (value >= 1024.0 && i < units.lastIndex) {
            value /= 1024.0
            i++
        }
        return if (value >= 100) String.format(Locale.US, "%.0f %s", value, units[i])
        else String.format(Locale.US, "%.1f %s", value, units[i])
    }

    fun formatDate(millis: Long): String {
        if (millis <= 0) return ""
        return SimpleDateFormat("dd/MM/yyyy HH:mm", Locale("pt", "BR")).format(Date(millis))
    }

    fun extension(file: File): String = file.extension.lowercase(Locale.ROOT)

    private val textExtensions = setOf(
        "js", "mjs", "cjs", "json", "md", "txt", "html", "htm", "css", "py", "sh",
        "xml", "yml", "yaml", "java", "kt", "kts", "gradle", "properties", "env",
        "gitignore", "log", "csv", "ts", "tsx", "jsx", "php", "rb", "go", "rs",
        "c", "cpp", "h", "ini", "cfg", "conf", "toml", "sql", "bat", "ps1"
    )

    fun isTextFile(file: File): Boolean {
        if (file.isDirectory) return false
        val name = file.name.lowercase(Locale.ROOT)
        if (name in setOf(".gitignore", ".env", "dockerfile", "makefile", "readme", "license")) return true
        return extension(file) in textExtensions
    }

    fun isZip(file: File): Boolean = extension(file) in setOf("zip", "jar")
    fun isApk(file: File): Boolean = extension(file) == "apk"
    fun extOf(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    fun isTextName(name: String): Boolean {
        val n = name.lowercase(Locale.ROOT)
        if (n in setOf(".gitignore", ".env", "dockerfile", "makefile", "readme", "license")) return true
        return extOf(name) in textExtensions
    }
    fun isImageName(name: String): Boolean = extOf(name) in setOf("jpg","jpeg","png","gif","webp","bmp")
    fun isVideoName(name: String): Boolean = extOf(name) in setOf("mp4","mkv","avi","mov","webm","3gp")
    fun isAudioName(name: String): Boolean = extOf(name) in setOf("mp3","ogg","wav","m4a","flac","opus","aac")
    fun formatDuration(ms: Long): String {
        if (ms <= 0) return ""
        val s = ms / 1000
        return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s/3600, (s%3600)/60, s%60)
        else String.format(Locale.US, "%d:%02d", s/60, s%60)
    }
    fun tabIcon(name: String): String = when (extOf(name)) {
        "js","mjs","cjs","ts","tsx","jsx" -> "JS"
        "json" -> "{ }"
        "xml","html","htm" -> "</>"
        "css" -> "#"
        "py" -> "PY"
        "sh" -> "\$_"
        "md" -> "MD"
        "txt","log" -> "TXT"
        else -> extOf(name).uppercase(Locale.ROOT).take(4).ifEmpty { "TXT" }
    }

    /** Icone vetorial profissional por tipo (sem emoji). */
    fun iconResForName(name: String, isDir: Boolean): Int {
        if (isDir) return R.drawable.ic_folder
        return when (extOf(name)) {
            "js", "mjs", "cjs", "ts", "tsx", "jsx" -> R.drawable.ic_file_js
            "json" -> R.drawable.ic_file_json
            "md" -> R.drawable.ic_file_md
            "txt", "log" -> R.drawable.ic_file_txt
            "html", "htm", "css", "py", "sh", "bat", "xml", "yml", "yaml",
            "kt", "kts", "java", "gradle", "properties", "php", "rb", "go",
            "rs", "c", "cpp", "h", "ini", "cfg", "conf", "toml", "sql", "ps1"
                -> R.drawable.ic_file_code
            "zip", "rar", "7z", "tar", "gz", "xz", "jar" -> R.drawable.ic_file_zip
            "apk" -> R.drawable.ic_file_apk
            "jpg", "jpeg", "png", "gif", "webp", "bmp", "svg" -> R.drawable.ic_file_image
            "mp4", "mkv", "avi", "mov", "webm", "3gp" -> R.drawable.ic_file_video
            "mp3", "ogg", "wav", "m4a", "flac", "opus", "aac" -> R.drawable.ic_file_audio
            "pdf" -> R.drawable.ic_file_pdf
            else -> R.drawable.ic_file
        }
    }

    fun mimeType(file: File): String {
        val ext = extension(file)
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
    }

    /** Tamanho total (arquivo ou pasta inteira). Chamar em background. */
    fun totalSize(file: File): Long {
        if (!file.isDirectory) return file.length()
        var total = 0L
        val stack = ArrayDeque<File>()
        stack.add(file)
        while (stack.isNotEmpty()) {
            val f = stack.removeLast()
            val children = f.listFiles() ?: continue
            for (child in children) {
                if (child.isDirectory) stack.add(child) else total += child.length()
            }
        }
        return total
    }

    fun countItems(dir: File): Int = dir.list()?.size ?: 0

    fun copyRecursively(src: File, dst: File): Boolean {
        return try {
            if (src.isDirectory) {
                if (!dst.exists()) dst.mkdirs()
                val children = src.listFiles() ?: emptyArray()
                var ok = true
                for (child in children) {
                    if (!copyRecursively(child, File(dst, child.name))) ok = false
                }
                ok
            } else {
                dst.parentFile?.mkdirs()
                src.inputStream().use { input ->
                    dst.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
                }
                dst.setLastModified(src.lastModified())
                true
            }
        } catch (e: Exception) {
            false
        }
    }

    /** Nome livre em [dir]: se já existir, adiciona " (1)", " (2)"... */
    fun freeName(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val base = name.substringBeforeLast('.', name)
        val ext = if (name.contains('.')) "." + name.substringAfterLast('.') else ""
        var i = 1
        while (candidate.exists()) {
            candidate = File(dir, "$base ($i)$ext")
            i++
        }
        return candidate
    }
}
