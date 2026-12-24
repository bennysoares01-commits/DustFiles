package com.benny.dustfiles

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var listFiles: ListView
    private lateinit var tvPath: TextView
    private lateinit var tvStorage: TextView
    private lateinit var tvEmpty: TextView
    private lateinit var btnPaste: Button

    private var currentDir: File = Environment.getExternalStorageDirectory()
    private var items: List<FileItem> = emptyList()
    private var showHidden = false
    private var sortMode = 0 // 0 nome, 1 tamanho, 2 data
    private var searching = false

    private var clipboardFile: File? = null
    private var clipboardCut = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        listFiles = findViewById(R.id.listFiles)
        tvPath = findViewById(R.id.tvPath)
        tvStorage = findViewById(R.id.tvStorage)
        tvEmpty = findViewById(R.id.tvEmpty)
        btnPaste = findViewById(R.id.btnPaste)

        findViewById<Button>(R.id.btnUp).setOnClickListener { goUp() }
        findViewById<Button>(R.id.btnSearch).setOnClickListener { showSearchDialog() }
        findViewById<Button>(R.id.btnSort).setOnClickListener { showSortDialog() }
        findViewById<Button>(R.id.btnNew).setOnClickListener { showNewDialog() }
        btnPaste.setOnClickListener { paste() }

        listFiles.setOnItemClickListener { _, _, position, _ ->
            val item = items.getOrNull(position) ?: return@setOnItemClickListener
            openItem(item.file)
        }
        listFiles.setOnItemLongClickListener { _, _, position, _ ->
            val item = items.getOrNull(position) ?: return@setOnItemLongClickListener true
            showActionsDialog(item.file)
            true
        }

        if (!hasStoragePermission()) {
            showPermissionDialog()
        }
        loadDirectory(currentDir)
    }

    override fun onResume() {
        super.onResume()
        if (!searching) loadDirectory(currentDir)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            searching -> {
                searching = false
                loadDirectory(currentDir)
            }
            currentDir.parentFile != null &&
                currentDir.absolutePath != Environment.getExternalStorageDirectory().absolutePath ->
                goUp()
            else -> super.onBackPressed()
        }
    }

    // ---------- permissão ----------

    private fun hasStoragePermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    private fun showPermissionDialog() {
        AlertDialog.Builder(this)
            .setTitle("Permissão de arquivos")
            .setMessage(
                "Pra ver todas as pastas do celular (igual ao ZArchiver), o DustFiles " +
                    "precisa da permissão \"Acesso a todos os arquivos\".\n\n" +
                    "Toque em Permitir e ative a chave na tela seguinte."
            )
            .setPositiveButton("Permitir") { _, _ -> requestStoragePermission() }
            .setNegativeButton("Agora não", null)
            .show()
    }

    private fun requestStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            requestPermissions(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ), 100
            )
        }
    }

    // ---------- navegação ----------

    private fun loadDirectory(dir: File) {
        currentDir = dir
        searching = false
        tvPath.text = dir.absolutePath
        updateStorageInfo()

        val children = dir.listFiles()?.toList() ?: emptyList()
        val visible = children.filter { showHidden || !it.name.startsWith(".") }
        val sorted = visible.sortedWith(
            compareByDescending<File> { it.isDirectory }.thenComparator { a, b ->
                when (sortMode) {
                    1 -> b.length().compareTo(a.length())
                    2 -> b.lastModified().compareTo(a.lastModified())
                    else -> a.name.lowercase(Locale.ROOT)
                        .compareTo(b.name.lowercase(Locale.ROOT))
                }
            }
        )
        items = sorted.map { FileItem(it) }
        listFiles.adapter = FileAdapter(this, items)
        tvEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        tvEmpty.text = if (hasStoragePermission()) "Pasta vazia"
        else "Sem permissão pra ver os arquivos.\nToque em Buscar ou reabra o app pra conceder."
    }

    private fun updateStorageInfo() {
        try {
            val root = Environment.getExternalStorageDirectory()
            val free = root.freeSpace
            val total = root.totalSpace
            tvStorage.text = "Livre ${Utils.formatSize(free)} de ${Utils.formatSize(total)}"
        } catch (e: Exception) {
            tvStorage.text = ""
        }
    }

    private fun goUp() {
        if (searching) {
            searching = false
            loadDirectory(currentDir)
            return
        }
        val parent = currentDir.parentFile
        if (parent != null) loadDirectory(parent)
    }

    private fun openItem(file: File) {
        when {
            file.isDirectory -> loadDirectory(file)
            Utils.isZip(file) -> showZipDialog(file)
            Utils.isTextFile(file) -> openInEditor(file)
            else -> openWithSystem(file)
        }
    }

    private fun openInEditor(file: File) {
        if (file.length() > 2 * 1024 * 1024) {
            AlertDialog.Builder(this)
                .setTitle("Arquivo grande")
                .setMessage(
                    "${file.name} tem ${Utils.formatSize(file.length())}. " +
                        "Abrir no editor pode ficar lento. Abrir mesmo assim?"
                )
                .setPositiveButton("Abrir") { _, _ -> startEditor(file) }
                .setNegativeButton("Cancelar", null)
                .show()
        } else {
            startEditor(file)
        }
    }

    private fun startEditor(file: File) {
        val intent = Intent(this, EditorActivity::class.java)
        intent.putExtra(EditorActivity.EXTRA_PATH, file.absolutePath)
        startActivity(intent)
    }

    private fun openWithSystem(file: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, Utils.mimeType(file))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (e: Exception) {
            AlertDialog.Builder(this)
                .setTitle(file.name)
                .setMessage("Nenhum app sabe abrir esse tipo de arquivo.")
                .setPositiveButton("Abrir no editor") { _, _ -> openInEditor(file) }
                .setNegativeButton("Fechar", null)
                .show()
        }
    }

    // ---------- ações (segurar) ----------

    private fun showActionsDialog(file: File) {
        val options = mutableListOf(
            "Abrir", "Renomear", "Copiar", "Recortar (mover)", "Apagar",
            "Compactar em .zip", "Propriedades", "Compartilhar"
        )
        if (Utils.isZip(file)) options.add(1, "Ver conteúdo do zip")
        if (!file.isDirectory && !Utils.isTextFile(file)) options.add(1, "Abrir no editor")

        AlertDialog.Builder(this)
            .setTitle(file.name)
            .setItems(options.toTypedArray()) { _, which ->
                when (options[which]) {
                    "Abrir" -> openItem(file)
                    "Ver conteúdo do zip" -> showZipContents(file)
                    "Abrir no editor" -> openInEditor(file)
                    "Renomear" -> showRenameDialog(file)
                    "Copiar" -> setClipboard(file, cut = false)
                    "Recortar (mover)" -> setClipboard(file, cut = true)
                    "Apagar" -> confirmDelete(file)
                    "Compactar em .zip" -> compress(file)
                    "Propriedades" -> showProperties(file)
                    "Compartilhar" -> share(file)
                }
            }
            .show()
    }

    private fun inputDialog(
        title: String,
        initial: String,
        hint: String,
        onOk: (String) -> Unit
    ) {
        val input = EditText(this).apply {
            setText(initial)
            setHint(hint)
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(input)
            .setPositiveButton("OK") { _, _ ->
                val value = input.text.toString().trim()
                if (value.isNotEmpty()) onOk(value)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showRenameDialog(file: File) {
        inputDialog("Renomear", file.name, "Novo nome") { newName ->
            val dest = File(file.parentFile, newName)
            if (dest.exists()) {
                toast("Já existe algo com esse nome")
            } else if (file.renameTo(dest)) {
                toast("Renomeado")
                loadDirectory(currentDir)
            } else {
                toast("Não consegui renomear")
            }
        }
    }

    private fun setClipboard(file: File, cut: Boolean) {
        clipboardFile = file
        clipboardCut = cut
        btnPaste.visibility = View.VISIBLE
        btnPaste.text = if (cut) "📋 Mover pra cá" else "📋 Colar aqui"
        toast(if (cut) "Recortado: ${file.name}. Vá até a pasta e toque em Mover pra cá"
        else "Copiado: ${file.name}. Vá até a pasta e toque em Colar aqui")
    }

    private fun paste() {
        val src = clipboardFile ?: return
        if (!src.exists()) {
            toast("O item não existe mais")
            clipboardFile = null
            btnPaste.visibility = View.GONE
            return
        }
        if (src.isDirectory && currentDir.absolutePath.startsWith(src.absolutePath + File.separator)) {
            toast("Não dá pra colar uma pasta dentro dela mesma")
            return
        }
        val dest = Utils.freeName(currentDir, src.name)
        runWithProgress(if (clipboardCut) "Movendo..." else "Copiando...") {
            val ok = if (clipboardCut) {
                src.renameTo(dest) || (Utils.copyRecursively(src, dest) && src.deleteRecursively())
            } else {
                Utils.copyRecursively(src, dest)
            }
            runOnUiThread {
                if (ok) {
                    toast("Pronto: ${dest.name}")
                    if (clipboardCut) {
                        clipboardFile = null
                        btnPaste.visibility = View.GONE
                    }
                } else toast("Falhou ao colar")
                loadDirectory(currentDir)
            }
        }
    }

    private fun confirmDelete(file: File) {
        AlertDialog.Builder(this)
            .setTitle("Apagar?")
            .setMessage(
                if (file.isDirectory)
                    "Apagar a pasta \"${file.name}\" e tudo dentro dela? Não tem volta."
                else "Apagar \"${file.name}\"? Não tem volta."
            )
            .setPositiveButton("Apagar") { _, _ ->
                runWithProgress("Apagando...") {
                    val ok = file.deleteRecursively()
                    runOnUiThread {
                        toast(if (ok) "Apagado" else "Não consegui apagar tudo")
                        loadDirectory(currentDir)
                    }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showProperties(file: File) {
        val progress = ProgressDialog.show(this, null, "Calculando tamanho...", true)
        Thread {
            val size = Utils.totalSize(file)
            val count = if (file.isDirectory) {
                var n = 0
                file.walkTopDown().forEach { if (it != file) n++ }
                n
            } else 0
            runOnUiThread {
                progress.dismiss()
                val msg = buildString {
                    append("Caminho: ${file.absolutePath}\n")
                    append("Tipo: ${if (file.isDirectory) "Pasta" else "Arquivo"}\n")
                    append("Tamanho: ${Utils.formatSize(size)} ($size bytes)\n")
                    if (file.isDirectory) append("Itens dentro: $count\n")
                    append("Modificado: ${Utils.formatDate(file.lastModified())}")
                }
                AlertDialog.Builder(this)
                    .setTitle(file.name)
                    .setMessage(msg)
                    .setPositiveButton("Fechar", null)
                    .show()
            }
        }.start()
    }

    private fun share(file: File) {
        if (file.isDirectory) {
            toast("Pasta não dá pra compartilhar direto — compacte em .zip antes")
            return
        }
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = Utils.mimeType(file)
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Compartilhar ${file.name}"))
        } catch (e: Exception) {
            toast("Não consegui compartilhar")
        }
    }

    // ---------- novo / ordenar / buscar ----------

    private fun showNewDialog() {
        val options = arrayOf("📁 Nova pasta", "📄 Novo arquivo")
        AlertDialog.Builder(this)
            .setTitle("Criar em ${currentDir.name}")
            .setItems(options) { _, which ->
                if (which == 0) {
                    inputDialog("Nova pasta", "", "Nome da pasta") { name ->
                        val dir = File(currentDir, name)
                        if (dir.exists()) toast("Já existe")
                        else if (dir.mkdirs()) {
                            toast("Pasta criada")
                            loadDirectory(currentDir)
                        } else toast("Não consegui criar")
                    }
                } else {
                    inputDialog("Novo arquivo", "", "Ex.: teste.js") { name ->
                        val f = File(currentDir, name)
                        try {
                            if (f.exists()) toast("Já existe")
                            else if (f.createNewFile()) {
                                toast("Arquivo criado")
                                loadDirectory(currentDir)
                                if (Utils.isTextFile(f)) startEditor(f)
                            } else toast("Não consegui criar")
                        } catch (e: Exception) {
                            toast("Não consegui criar: ${e.message}")
                        }
                    }
                }
            }
            .show()
    }

    private fun showSortDialog() {
        val options = arrayOf(
            "Nome (A-Z)", "Tamanho (maior primeiro)", "Data (mais novo primeiro)",
            if (showHidden) "Ocultar arquivos ocultos" else "Mostrar arquivos ocultos"
        )
        AlertDialog.Builder(this)
            .setTitle("Ordenar / exibir")
            .setItems(options) { _, which ->
                if (which == 3) showHidden = !showHidden else sortMode = which
                loadDirectory(currentDir)
            }
            .show()
    }

    private fun showSearchDialog() {
        inputDialog("Buscar em ${currentDir.name} e subpastas", "", "Parte do nome") { query ->
            runWithProgress("Buscando...") {
                val results = mutableListOf<File>()
                val q = query.lowercase(Locale.ROOT)
                currentDir.walkTopDown()
                    .onEnter { showHidden || !it.name.startsWith(".") || it == currentDir }
                    .forEach { f ->
                        if (f != currentDir && f.name.lowercase(Locale.ROOT).contains(q)) {
                            results.add(f)
                        }
                        if (results.size >= 500) return@forEach
                    }
                runOnUiThread {
                    searching = true
                    tvPath.text = "🔍 \"$query\" em ${currentDir.absolutePath} (${results.size})"
                    items = results.map { f ->
                        val info = if (f.isDirectory) "📁 ${f.parent ?: ""}"
                        else "${Utils.formatSize(f.length())} • ${f.parent ?: ""}"
                        FileItem(f, info)
                    }
                    listFiles.adapter = FileAdapter(this, items)
                    tvEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                    tvEmpty.text = "Nada encontrado pra \"$query\""
                }
            }
        }
    }

    // ---------- zip ----------

    private fun showZipDialog(file: File) {
        val options = arrayOf(
            "👀 Ver conteúdo", "📂 Extrair aqui",
            "📁 Extrair em pasta \"${file.nameWithoutExtension}\""
        )
        AlertDialog.Builder(this)
            .setTitle(file.name)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showZipContents(file)
                    1 -> extractZip(file, file.parentFile ?: currentDir)
                    2 -> extractZip(file, File(file.parentFile, file.nameWithoutExtension))
                }
            }
            .show()
    }

    private fun showZipContents(file: File) {
        runWithProgress("Lendo zip...") {
            try {
                val entries = ZipUtils.listEntries(file)
                val total = entries.filter { !it.isDirectory }.sumOf { it.size.coerceAtLeast(0) }
                val text = entries.joinToString("\n") { e ->
                    if (e.isDirectory) "📁 ${e.name}"
                    else "📄 ${e.name}  (${Utils.formatSize(e.size.coerceAtLeast(0))})"
                }
                runOnUiThread {
                    AlertDialog.Builder(this)
                        .setTitle("${file.name} — ${entries.size} itens, ${Utils.formatSize(total)}")
                        .setMessage(if (text.isEmpty()) "Zip vazio" else text)
                        .setPositiveButton("Extrair aqui") { _, _ ->
                            extractZip(file, file.parentFile ?: currentDir)
                        }
                        .setNegativeButton("Fechar", null)
                        .show()
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Não consegui ler o zip: ${e.message}") }
            }
        }
    }

    private fun extractZip(file: File, destDir: File) {
        runWithProgress("Extraindo...") {
            try {
                val count = ZipUtils.extract(file, destDir)
                runOnUiThread {
                    toast("Extraídos $count arquivos em ${destDir.name}")
                    loadDirectory(currentDir)
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Erro ao extrair: ${e.message}") }
            }
        }
    }

    private fun compress(file: File) {
        val defaultName = file.nameWithoutExtension + ".zip"
        inputDialog("Compactar em .zip", defaultName, "Nome do zip") { name ->
            val zipName = if (name.lowercase(Locale.ROOT).endsWith(".zip")) name else "$name.zip"
            val zipOut = Utils.freeName(file.parentFile ?: currentDir, zipName)
            runWithProgress("Compactando...") {
                val ok = ZipUtils.compress(file, zipOut)
                runOnUiThread {
                    toast(if (ok) "Criado ${zipOut.name} (${Utils.formatSize(zipOut.length())})"
                    else "Falhou ao compactar")
                    loadDirectory(currentDir)
                }
            }
        }
    }

    // ---------- util ----------

    private fun runWithProgress(message: String, work: () -> Unit) {
        val progress = ProgressDialog.show(this, null, message, true)
        Thread {
            try {
                work()
            } finally {
                runOnUiThread { progress.dismiss() }
            }
        }.start()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }
}
