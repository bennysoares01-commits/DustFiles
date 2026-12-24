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
        else -> "📄"
    }
    fun iconForName(name: String, isDir: Boolean): String {
        if (isDir) return "📁"
        val tmp = File(name)
        return iconFor(tmp)
    }

    fun iconFor(file: File): String {
        if (file.isDirectory) return "📁"
        return when (extension(file)) {
            "js", "mjs", "cjs", "ts", "tsx", "jsx" -> "🟨"
            "json" -> "🧩"
            "md", "txt", "log" -> "📄"
            "html", "htm" -> "🌐"
            "css" -> "🎨"
            "py" -> "🐍"
            "sh", "bat" -> "⌨️"
            "zip", "rar", "7z", "tar", "gz", "xz" -> "🗜️"
            "apk" -> "🤖"
            "jpg", "jpeg", "png", "gif", "webp", "bmp", "svg" -> "🖼️"
            "mp4", "mkv", "avi", "mov", "webm" -> "🎬"
            "mp3", "ogg", "wav", "m4a", "flac", "opus" -> "🎵"
            "pdf" -> "📕"
            "doc", "docx" -> "📘"
            "xls", "xlsx", "csv" -> "📗"
            else -> "📄"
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
