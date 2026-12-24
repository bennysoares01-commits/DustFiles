package com.benny.dustfiles

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object ZipUtils {

    data class EntryInfo(val name: String, val size: Long, val isDirectory: Boolean)

    fun listEntries(zip: File): List<EntryInfo> {
        val result = mutableListOf<EntryInfo>()
        ZipFile(zip).use { zf ->
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                result.add(EntryInfo(e.name, e.size, e.isDirectory))
            }
        }
        return result
    }

    /** Extrai em [destDir] com proteção contra zip-slip. Retorna nº de arquivos. */
    fun extract(zip: File, destDir: File): Int {
        if (!destDir.exists()) destDir.mkdirs()
        val canonicalDest = destDir.canonicalPath
        var count = 0
        ZipInputStream(BufferedInputStream(FileInputStream(zip))).use { zis ->
            var entry: ZipEntry? = zis.nextEntry
            while (entry != null) {
                val outFile = File(destDir, entry.name)
                // Proteção zip-slip: nunca sair da pasta de destino
                if (!outFile.canonicalPath.startsWith(canonicalDest + File.separator) &&
                    outFile.canonicalPath != canonicalDest
                ) {
                    zis.closeEntry()
                    entry = zis.nextEntry
                    continue
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    BufferedOutputStream(FileOutputStream(outFile)).use { out ->
                        zis.copyTo(out, 64 * 1024)
                    }
                    if (entry.time > 0) outFile.setLastModified(entry.time)
                    count++
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return count
    }

    /** Compacta [source] (arquivo ou pasta) em [zipOut]. */
    fun compress(source: File, zipOut: File): Boolean {
        return try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(zipOut))).use { zos ->
                if (source.isDirectory) {
                    addDirectory(zos, source, source.name)
                } else {
                    addFile(zos, source, source.name)
                }
            }
            true
        } catch (e: Exception) {
            zipOut.delete()
            false
        }
    }

    private fun addDirectory(zos: ZipOutputStream, dir: File, prefix: String) {
        val children = dir.listFiles()
        if (children.isNullOrEmpty()) {
            zos.putNextEntry(ZipEntry("$prefix/"))
            zos.closeEntry()
            return
        }
        for (child in children) {
            val path = "$prefix/${child.name}"
            if (child.isDirectory) addDirectory(zos, child, path) else addFile(zos, child, path)
        }
    }

    private fun addFile(zos: ZipOutputStream, file: File, path: String) {
        val entry = ZipEntry(path)
        entry.time = file.lastModified()
        zos.putNextEntry(entry)
        BufferedInputStream(FileInputStream(file)).use { input ->
            input.copyTo(zos, 64 * 1024)
        }
        zos.closeEntry()
    }
}
