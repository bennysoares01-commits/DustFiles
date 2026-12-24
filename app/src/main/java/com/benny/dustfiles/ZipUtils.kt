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

    data class EntryInfo(val name: String, val size: Long, val isDirectory: Boolean, val compressedSize: Long = -1, val time: Long = 0)

    fun listEntries(zip: File): List<EntryInfo> {
        val result = mutableListOf<EntryInfo>()
        ZipFile(zip).use { zf ->
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                result.add(EntryInfo(e.name, e.size, e.isDirectory, e.compressedSize, e.time))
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

    /** Testa integridade: lê todas as entradas (CRC é conferido na leitura). */
    fun test(zip: File): Pair<Boolean, String> {
        return try {
            var count = 0
            ZipFile(zip).use { zf ->
                val entries = zf.entries()
                val buf = ByteArray(64 * 1024)
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    if (!e.isDirectory) {
                        zf.getInputStream(e).use { input ->
                            while (input.read(buf) != -1) { /* lê até o fim */ }
                        }
                        count++
                    }
                }
            }
            true to "Zip íntegro: $count arquivos testados, nenhum erro."
        } catch (e: Exception) {
            false to "Erro no zip: ${e.message}"
        }
    }

    /** Extrai só as entradas sob [prefix] (arquivo ou pasta interna) em [destDir]. */
    fun extractPrefix(zip: File, prefix: String, destDir: File): Int {
        if (!destDir.exists()) destDir.mkdirs()
        val canonicalDest = destDir.canonicalPath
        var count = 0
        ZipFile(zip).use { zf ->
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                if (!e.name.startsWith(prefix)) continue
                val rel = e.name.removePrefix(prefix).trimStart('/')
                val outName = if (rel.isEmpty()) e.name.trimEnd('/').substringAfterLast('/') else rel
                if (outName.isEmpty()) continue
                val outFile = File(destDir, outName)
                if (!outFile.canonicalPath.startsWith(canonicalDest + File.separator)) continue
                if (e.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    zf.getInputStream(e).use { input ->
                        BufferedOutputStream(FileOutputStream(outFile)).use { out ->
                            input.copyTo(out, 64 * 1024)
                        }
                    }
                    if (e.time > 0) outFile.setLastModified(e.time)
                    count++
                }
            }
        }
        return count
    }

    /** Lê uma entrada pra memória (com limite). Null se passar do limite. */
    fun readEntry(zip: File, entryName: String, maxBytes: Long): ByteArray? {
        ZipFile(zip).use { zf ->
            val e = zf.getEntry(entryName) ?: return null
            if (e.size > maxBytes) return null
            return zf.getInputStream(e).use { it.readBytes() }
        }
    }

    /** Compacta vários arquivos/pastas num zip só. */
    fun compressMany(sources: List<File>, zipOut: File): Boolean {
        return try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(zipOut))).use { zos ->
                for (source in sources) {
                    if (source.isDirectory) addDirectory(zos, source, source.name)
                    else addFile(zos, source, source.name)
                }
            }
            true
        } catch (e: Exception) {
            zipOut.delete()
            false
        }
    }
}
