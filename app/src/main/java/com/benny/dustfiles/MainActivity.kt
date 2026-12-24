package com.benny.dustfiles

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.app.ProgressDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ImageButton
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var listFiles: ListView
    private lateinit var tvTitle: TextView
    private lateinit var tvPath: TextView
    private lateinit var tvEmpty: TextView
    private lateinit var tvStatusLeft: TextView
    private lateinit var tvStatusRight: TextView
    private lateinit var barSelection: LinearLayout
    private lateinit var barPaste: LinearLayout
    private lateinit var tvSelected: TextView
    private lateinit var tvClipboard: TextView

    private val rootDir: File = Environment.getExternalStorageDirectory()
    private var currentDir: File = rootDir
    private var items: List<FileItem> = emptyList()
    private var showHidden = false
    private var sortMode = 0 // 0 nome, 1 tamanho, 2 data
    private var searching = false
    private var searchQuery = ""

    // modo zip navegável
    private var zipFile: File? = null
    private var zipInner: String = "" // "" ou "pasta/sub/"
    private var zipEntries: List<ZipUtils.EntryInfo> = emptyList()

    // seleção múltipla
    private var selectionMode = false
    private val selected = LinkedHashSet<String>()

    // área de transferência (vários itens)
    private var clipboard: List<File> = emptyList()
    private var clipboardCut = false

    private var lastBackTime = 0L
    private var statusToken = 0

    // sobe o FAB quando o mini-player está visível, pra não cobrir os controles
    private val fabMarginListener: () -> Unit = {
        runOnUiThread {
            val fab = findViewById<Button>(R.id.btnFab)
            val params = fab.layoutParams as ViewGroup.MarginLayoutParams
            val marginDp = if (PlayerService.currentItem != null) 128 else 64
            params.bottomMargin = (marginDp * resources.displayMetrics.density).toInt()
            fab.layoutParams = params
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        listFiles = findViewById(R.id.listFiles)
        tvTitle = findViewById(R.id.tvTitle)
        tvPath = findViewById(R.id.tvPath)
        tvEmpty = findViewById(R.id.tvEmpty)
        tvStatusLeft = findViewById(R.id.tvStatusLeft)
        tvStatusRight = findViewById(R.id.tvStatusRight)
        barSelection = findViewById(R.id.barSelection)
        barPaste = findViewById(R.id.barPaste)
        tvSelected = findViewById(R.id.tvSelected)
        tvClipboard = findViewById(R.id.tvClipboard)

        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { onBackPressed() }
        findViewById<ImageButton>(R.id.btnMusic).setOnClickListener {
            startActivity(Intent(this, MusicActivity::class.java))
        }
        findViewById<ImageButton>(R.id.btnRadio).setOnClickListener {
            startActivity(Intent(this, RadioActivity::class.java))
        }
        MiniPlayer.bind(this)
        PlayerService.addListener(fabMarginListener)
        fabMarginListener()
        findViewById<ImageButton>(R.id.btnSearch).setOnClickListener { showSearchDialog() }
        findViewById<ImageButton>(R.id.btnSort).setOnClickListener { showSortDialog() }
        findViewById<ImageButton>(R.id.btnSelect).setOnClickListener { toggleSelectionMode() }
        findViewById<ImageButton>(R.id.btnMenu).setOnClickListener { showTopMenu(it) }
        findViewById<Button>(R.id.btnFab).setOnClickListener { showNewDialog() }
        findViewById<Button>(R.id.btnPaste).setOnClickListener { paste() }
        findViewById<ImageButton>(R.id.btnPasteCancel).setOnClickListener {
            clipboard = emptyList()
            updatePasteBar()
        }
        findViewById<ImageButton>(R.id.btnSelClose).setOnClickListener { exitSelectionMode() }
        findViewById<Button>(R.id.btnSelCopy).setOnClickListener { selectionToClipboard(cut = false) }
        findViewById<Button>(R.id.btnSelCut).setOnClickListener { selectionToClipboard(cut = true) }
        findViewById<Button>(R.id.btnSelDelete).setOnClickListener { deleteSelected() }
        findViewById<Button>(R.id.btnSelZip).setOnClickListener { compressSelected() }

        listFiles.setOnItemClickListener { _, _, position, _ ->
            val item = items.getOrNull(position) ?: return@setOnItemClickListener
            if (selectionMode && !item.isParent) {
                toggleSelected(item)
            } else {
                openItem(item)
            }
        }
        listFiles.setOnItemLongClickListener { _, _, position, _ ->
            val item = items.getOrNull(position) ?: return@setOnItemLongClickListener true
            if (!item.isParent) showActionsMenu(item)
            true
        }

        if (!hasStoragePermission()) showPermissionDialog()
        loadDirectory(currentDir)
    }

    override fun onResume() {
        super.onResume()
        if (!searching && zipFile == null) loadDirectory(currentDir, keepScroll = true)
    }

    override fun onDestroy() {
        PlayerService.removeListener(fabMarginListener)
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            selectionMode -> exitSelectionMode()
            searching -> {
                searching = false
                if (zipFile != null) loadZipInner(zipInner) else loadDirectory(currentDir)
            }
            zipFile != null -> {
                if (zipInner.isNotEmpty()) {
                    val trimmed = zipInner.trimEnd('/')
                    val parent = trimmed.substringBeforeLast('/', "")
                    loadZipInner(if (parent.isEmpty()) "" else "$parent/")
                } else {
                    exitZip()
                }
            }
            currentDir.absolutePath == rootDir.absolutePath -> {
                val now = System.currentTimeMillis()
                if (now - lastBackTime < 2000) {
                    super.onBackPressed()
                } else {
                    lastBackTime = now
                    toast("Clique em Voltar para sair")
                }
            }
            currentDir.absolutePath.startsWith(rootDir.absolutePath + File.separator) -> goUp()
            else -> loadDirectory(rootDir)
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
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (e: Exception) {
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                } catch (e2: Exception) {
                    toast("Abra Configurações > Apps > DustFiles > Permissões")
                }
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

    // ---------- navegação em pastas reais ----------

    private fun loadDirectory(dir: File, keepScroll: Boolean = false) {
        currentDir = dir
        searching = false
        zipFile = null
        zipInner = ""
        tvTitle.text = if (dir.absolutePath == rootDir.absolutePath) "Armazenamento interno"
        else dir.name.ifEmpty { dir.absolutePath }
        tvPath.text = dir.absolutePath

        val children = try {
            dir.listFiles()?.toList()
        } catch (e: Exception) {
            null
        }
        if (children == null) {
            items = parentItem(dir)
            refreshList(keepScroll)
            tvEmpty.visibility = View.VISIBLE
            tvEmpty.text = blockedMessage(dir)
            updateStatusBar()
            return
        }
        val visible = children.filter { showHidden || !it.name.startsWith(".") }
        val sorted = sortFiles(visible)
        items = parentItem(dir) + sorted.map { f ->
            FileItem(
                name = f.name,
                isDirectory = f.isDirectory,
                size = if (f.isDirectory) 0 else f.length(),
                date = f.lastModified(),
                file = f
            )
        }
        refreshList(keepScroll)
        tvEmpty.visibility = if (sorted.isEmpty()) View.VISIBLE else View.GONE
        tvEmpty.text = if (hasStoragePermission()) "Pasta vazia"
        else "Sem permissão pra ver os arquivos.\nFeche e abra o app pra conceder."
        updateStatusBar()
    }

    private fun parentItem(dir: File): List<FileItem> {
        return if (dir.parentFile != null) {
            listOf(FileItem(name = "..", isDirectory = true, isParent = true))
        } else emptyList()
    }

    private fun blockedMessage(dir: File): String {
        val path = dir.absolutePath
        return if (path.contains("/Android/data") || path.contains("/Android/obb")) {
            "O Android bloqueia o acesso direto a ${dir.name} " +
                "pra outros apps (proteção do sistema).\n\n" +
                "Isso acontece no ZArchiver também. As pastas em Android/media " +
                "(ex.: com.whatsapp) abrem normal."
        } else if (!hasStoragePermission()) {
            "Sem permissão pra ver os arquivos.\nFeche e abra o app pra conceder."
        } else {
            "Não consegui ler esta pasta.\nPode ser uma pasta protegida pelo Android."
        }
    }

    private fun sortFiles(files: List<File>): List<File> =
        files.sortedWith(
            compareByDescending<File> { it.isDirectory }.thenComparator { a, b ->
                when (sortMode) {
                    1 -> b.length().compareTo(a.length())
                    2 -> b.lastModified().compareTo(a.lastModified())
                    else -> a.name.lowercase(Locale.ROOT)
                        .compareTo(b.name.lowercase(Locale.ROOT))
                }
            }
        )

    private fun refreshList(keepScroll: Boolean = false) {
        val index = if (keepScroll) listFiles.firstVisiblePosition else 0
        val top = if (keepScroll) listFiles.getChildAt(0)?.top ?: 0 else 0
        listFiles.adapter = FileAdapter(this, items, selectionMode, selected)
        if (keepScroll) listFiles.setSelectionFromTop(index, top)
    }

    private fun goUp() {
        val parent = currentDir.parentFile
        if (parent != null) loadDirectory(parent)
    }

    private fun updateStatusBar() {
        val token = ++statusToken
        val zf = zipFile
        if (zf != null) {
            val totalSize = zipEntries.filter { !it.isDirectory }
                .sumOf { it.size.coerceAtLeast(0) }
            val totalCompressed = zipEntries.filter { !it.isDirectory }
                .sumOf { it.compressedSize.coerceAtLeast(0) }
            val rate = if (totalSize > 0) (totalCompressed * 100 / totalSize) else 0
            tvStatusLeft.text = "Arquivo: ${zf.name} • Taxa de compressão: $rate%"
            val innerSize = zipEntries
                .filter { !it.isDirectory && it.name.startsWith(zipInner) }
                .sumOf { it.size.coerceAtLeast(0) }
            val innerName = if (zipInner.isEmpty()) "/" else zipInner.trimEnd('/')
                .substringAfterLast('/')
            tvStatusRight.text = "Pasta: $innerName • Tamanho: ${Utils.formatSize(innerSize)}"
            return
        }
        val free = try { rootDir.freeSpace } catch (e: Exception) { 0L }
        val total = try { rootDir.totalSpace } catch (e: Exception) { 0L }
        tvStatusLeft.text =
            "Tipo: Pasta • Livre: ${Utils.formatSize(free)} / ${Utils.formatSize(total)}"
        val dir = currentDir
        tvStatusRight.text = "Pasta: ${dir.name.ifEmpty { "/" }} • Tamanho: ..."
        Thread {
            val size = Utils.totalSize(dir)
            runOnUiThread {
                if (token == statusToken && zipFile == null && currentDir == dir) {
                    tvStatusRight.text =
                        "Pasta: ${dir.name.ifEmpty { "/" }} • Tamanho: ${Utils.formatSize(size)}"
                }
            }
        }.start()
    }

    // ---------- abrir itens ----------

    private fun openItem(item: FileItem) {
        if (item.isParent) {
            if (zipFile != null) onBackPressed() else goUp()
            return
        }
        if (zipFile != null) {
            openZipItem(item)
            return
        }
        val file = item.file ?: return
        when {
            file.isDirectory -> loadDirectory(file)
            Utils.isApk(file) -> showApkMenu(file)
            Utils.isZip(file) -> enterZip(file)
            Utils.isTextFile(file) -> openInEditor(file)
            Utils.isImageName(file.name) || Utils.isVideoName(file.name) ||
                Utils.isAudioName(file.name) || Utils.extOf(file.name) == "pdf" ->
                openWithSystem(file)
            else -> showUnknownMenu(file)
        }
    }

    private fun showUnknownMenu(file: File) {
        showBottomMenu(
            file.name,
            listOf("Abrir com outro app", "Abrir como texto (editor)", "Propriedades")
        ) { option ->
            when (option) {
                "Abrir com outro app" -> openWithSystem(file, chooser = true)
                "Abrir como texto (editor)" -> openInEditor(file)
                "Propriedades" -> showProperties(file)
            }
        }
    }

    private fun showApkMenu(file: File) {
        showBottomMenu(
            file.name,
            listOf("Instalar APK", "Exibir como zip", "Propriedades", "Compartilhar")
        ) { option ->
            when (option) {
                "Instalar APK" -> installApk(file)
                "Exibir como zip" -> enterZip(file)
                "Propriedades" -> showProperties(file)
                "Compartilhar" -> share(file)
            }
        }
    }

    private fun installApk(file: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (e: Exception) {
            toast("Não consegui abrir o instalador: ${e.message}")
        }
    }

    private fun openInEditor(file: File, readOnlyZip: Boolean = false) {
        if (file.length() > 2 * 1024 * 1024) {
            AlertDialog.Builder(this)
                .setTitle("Arquivo grande")
                .setMessage(
                    "${file.name} tem ${Utils.formatSize(file.length())}. " +
                        "Abrir no editor pode ficar lento. Abrir mesmo assim?"
                )
                .setPositiveButton("Abrir") { _, _ -> startEditor(file, readOnlyZip) }
                .setNegativeButton("Cancelar", null)
                .show()
        } else {
            startEditor(file, readOnlyZip)
        }
    }

    private fun startEditor(file: File, readOnlyZip: Boolean = false) {
        val intent = Intent(this, EditorActivity::class.java)
        intent.putExtra(EditorActivity.EXTRA_PATH, file.absolutePath)
        intent.putExtra(EditorActivity.EXTRA_READONLY_ZIP, readOnlyZip)
        startActivity(intent)
    }

    private fun openWithSystem(file: File, chooser: Boolean = false) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, Utils.mimeType(file))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (chooser) {
                startActivity(Intent.createChooser(intent, "Abrir ${file.name} com"))
            } else {
                startActivity(intent)
            }
        } catch (e: Exception) {
            AlertDialog.Builder(this)
                .setTitle(file.name)
                .setMessage("Nenhum app sabe abrir esse tipo de arquivo.")
                .setPositiveButton("Abrir no editor") { _, _ -> openInEditor(file) }
                .setNegativeButton("Fechar", null)
                .show()
        }
    }

    // ---------- zip navegável ----------

    private fun enterZip(file: File) {
        runWithProgress("Abrindo ${file.name}...") {
            try {
                val entries = ZipUtils.listEntries(file)
                runOnUiThread {
                    zipFile = file
                    zipEntries = entries
                    searching = false
                    loadZipInner("")
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Não consegui abrir o zip: ${e.message}") }
            }
        }
    }

    private fun exitZip() {
        val dir = zipFile?.parentFile ?: currentDir
        zipFile = null
        zipInner = ""
        zipEntries = emptyList()
        loadDirectory(dir)
    }

    private fun loadZipInner(inner: String) {
        val zf = zipFile ?: return
        zipInner = inner
        searching = false
        tvTitle.text = zf.name
        tvPath.text = zf.absolutePath + "/" + inner

        // filhos diretos de [inner]
        val dirs = LinkedHashMap<String, ZipUtils.EntryInfo?>()
        val files = mutableListOf<ZipUtils.EntryInfo>()
        for (e in zipEntries) {
            if (!e.name.startsWith(inner)) continue
            val rest = e.name.removePrefix(inner)
            if (rest.isEmpty()) continue
            val slash = rest.indexOf('/')
            if (slash >= 0) {
                val dirName = rest.substring(0, slash)
                if (!dirs.containsKey(dirName)) {
                    dirs[dirName] = if (rest == "$dirName/") e else null
                }
            } else {
                files.add(e)
            }
        }
        val dirItems = dirs.keys.sortedBy { it.lowercase(Locale.ROOT) }.map { name ->
            FileItem(
                name = name,
                isDirectory = true,
                date = dirs[name]?.time ?: 0,
                zipEntryPath = inner + name + "/"
            )
        }
        val fileItems = files.sortedWith { a, b ->
            when (sortMode) {
                1 -> b.size.compareTo(a.size)
                2 -> b.time.compareTo(a.time)
                else -> a.name.lowercase(Locale.ROOT).compareTo(b.name.lowercase(Locale.ROOT))
            }
        }.map { e ->
            FileItem(
                name = e.name.substringAfterLast('/'),
                isDirectory = false,
                size = e.size.coerceAtLeast(0),
                date = e.time,
                zipEntryPath = e.name
            )
        }
        items = listOf(FileItem(name = "..", isDirectory = true, isParent = true)) +
            dirItems + fileItems
        refreshList()
        tvEmpty.visibility = if (dirItems.isEmpty() && fileItems.isEmpty()) View.VISIBLE
        else View.GONE
        tvEmpty.text = "Pasta vazia dentro do zip"
        updateStatusBar()
    }

    private fun openZipItem(item: FileItem) {
        val zf = zipFile ?: return
        val path = item.zipEntryPath ?: return
        if (item.isDirectory) {
            loadZipInner(path)
            return
        }
        when {
            Utils.isTextName(item.name) -> extractTempAndOpen(zf, path, item.name, editor = true)
            Utils.isImageName(item.name) -> extractTempAndOpen(zf, path, item.name, editor = false)
            else -> showBottomMenu(
                item.name,
                listOf("Extrair aqui", "Abrir como texto (editor)", "Propriedades")
            ) { option ->
                when (option) {
                    "Extrair aqui" -> extractZipPrefix(zf, path, zf.parentFile ?: currentDir)
                    "Abrir como texto (editor)" ->
                        extractTempAndOpen(zf, path, item.name, editor = true)
                    "Propriedades" -> showZipEntryProperties(item)
                }
            }
        }
    }

    private fun extractTempAndOpen(zip: File, entryPath: String, name: String, editor: Boolean) {
        runWithProgress("Abrindo $name...") {
            try {
                val bytes = ZipUtils.readEntry(zip, entryPath, 32L * 1024 * 1024)
                if (bytes == null) {
                    runOnUiThread { toast("Arquivo grande demais pra abrir direto do zip") }
                    return@runWithProgress
                }
                val tempDir = File(cacheDir, "zipview").apply { mkdirs() }
                val temp = File(tempDir, name)
                temp.writeBytes(bytes)
                runOnUiThread {
                    if (editor) {
                        toast("Aberto de dentro do zip: salvar grava uma cópia fora dele")
                        openInEditor(temp, readOnlyZip = true)
                    } else {
                        openWithSystem(temp)
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Erro ao abrir do zip: ${e.message}") }
            }
        }
    }

    private fun showZipEntryProperties(item: FileItem) {
        val entry = zipEntries.firstOrNull { it.name == item.zipEntryPath }
        val msg = buildString {
            append("Dentro de: ${zipFile?.name}\n")
            append("Caminho no zip: ${item.zipEntryPath}\n")
            append("Tipo: ${if (item.isDirectory) "Pasta" else "Arquivo"}\n")
            if (!item.isDirectory) {
                append("Tamanho: ${Utils.formatSize(item.size)}\n")
                if (entry != null && entry.compressedSize >= 0) {
                    append("Compactado: ${Utils.formatSize(entry.compressedSize)}\n")
                }
            }
            append("Modificado: ${Utils.formatDate(item.date)}")
        }
        AlertDialog.Builder(this)
            .setTitle(item.name)
            .setMessage(msg)
            .setPositiveButton("Fechar", null)
            .show()
    }

    // ---------- menu inferior estilo ZArchiver ----------

    private fun showBottomMenu(title: String, options: List<String>, onPick: (String) -> Unit) {
        val dialog = Dialog(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121E33"))
            setPadding(0, 24, 0, 24)
        }
        val tv = TextView(this).apply {
            text = title
            textSize = 17f
            setTextColor(Color.parseColor("#E6EDF7"))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(48, 0, 48, 16)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        layout.addView(tv)
        val list = ListView(this)
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, options)
        list.setOnItemClickListener { _, _, pos, _ ->
            dialog.dismiss()
            onPick(options[pos])
        }
        layout.addView(
            list,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        dialog.setContentView(layout)
        dialog.window?.apply {
            setGravity(Gravity.BOTTOM)
            setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT
            )
        }
        dialog.show()
    }

    private fun showActionsMenu(item: FileItem) {
        if (zipFile != null) {
            val zf = zipFile!!
            val path = item.zipEntryPath ?: return
            val options = listOf(
                "Abrir", "Extrair aqui", "Extrair...", "Propriedades"
            )
            showBottomMenu(item.name, options) { option ->
                when (option) {
                    "Abrir" -> openZipItem(item)
                    "Extrair aqui" -> extractZipPrefix(zf, path, zf.parentFile ?: currentDir)
                    "Extrair..." -> chooseFolder(zf.parentFile ?: currentDir) { dest ->
                        extractZipPrefix(zf, path, dest)
                    }
                    "Propriedades" -> showZipEntryProperties(item)
                }
            }
            return
        }
        val file = item.file ?: return
        val isZipLike = Utils.isZip(file) || Utils.isApk(file)
        val options = mutableListOf<String>()
        options.add("Abrir")
        if (!file.isDirectory && !Utils.isTextFile(file)) options.add("Abrir no editor")
        if (isZipLike) {
            options.add("Exibir")
            options.add("Extrair aqui")
            options.add("Extrair para ./${file.nameWithoutExtension}/")
            options.add("Extrair...")
            options.add("Testar")
        }
        options.add("Compactar para ${file.nameWithoutExtension}.zip")
        options.add("Compactar...")
        options.add("Renomear")
        options.add("Copiar")
        options.add("Recortar (mover)")
        options.add("Apagar")
        options.add("Propriedades")
        options.add("Compartilhar")

        showBottomMenu(file.name, options) { option ->
            when {
                option == "Abrir" -> openItem(item)
                option == "Abrir no editor" -> openInEditor(file)
                option == "Exibir" -> enterZip(file)
                option == "Extrair aqui" ->
                    extractZip(file, file.parentFile ?: currentDir)
                option.startsWith("Extrair para ./") ->
                    extractZip(file, File(file.parentFile, file.nameWithoutExtension))
                option == "Extrair..." -> chooseFolder(file.parentFile ?: currentDir) { dest ->
                    extractZip(file, dest)
                }
                option == "Testar" -> testZip(file)
                option.startsWith("Compactar para ") -> compressTo(file, null)
                option == "Compactar..." -> compressTo(file, askName = true)
                option == "Renomear" -> showRenameDialog(file)
                option == "Copiar" -> setClipboard(listOf(file), cut = false)
                option == "Recortar (mover)" -> setClipboard(listOf(file), cut = true)
                option == "Apagar" -> confirmDelete(listOf(file))
                option == "Propriedades" -> showProperties(file)
                option == "Compartilhar" -> share(file)
            }
        }
    }

    private fun showTopMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add("Nova pasta")
        popup.menu.add("Novo arquivo")
        popup.menu.add(if (showHidden) "Ocultar arquivos ocultos" else "Mostrar arquivos ocultos")
        popup.menu.add("Atualizar")
        popup.menu.add("Propriedades da pasta")
        popup.menu.add("Sobre o DustFiles")
        popup.setOnMenuItemClickListener { mi ->
            when (mi.title.toString()) {
                "Nova pasta" -> createNew(folder = true)
                "Novo arquivo" -> createNew(folder = false)
                "Ocultar arquivos ocultos", "Mostrar arquivos ocultos" -> {
                    showHidden = !showHidden
                    if (zipFile != null) loadZipInner(zipInner) else loadDirectory(currentDir)
                }
                "Atualizar" -> {
                    if (zipFile != null) {
                        val zf = zipFile!!
                        zipFile = null
                        enterZip(zf)
                    } else loadDirectory(currentDir)
                }
                "Propriedades da pasta" -> {
                    if (zipFile != null) toast("Você está dentro de ${zipFile!!.name}")
                    else showProperties(currentDir)
                }
                "Sobre o DustFiles" -> AlertDialog.Builder(this)
                    .setTitle("DustFiles 2.0.0")
                    .setMessage(
                        "Gerenciador de arquivos + editor de código.\n\n" +
                            "Criador: Benny\n" +
                            "Feito pra mexer nos bots direto do celular."
                    )
                    .setPositiveButton("Fechar", null)
                    .show()
            }
            true
        }
        popup.show()
    }

    // ---------- seleção múltipla ----------

    private fun toggleSelectionMode() {
        if (zipFile != null) {
            toast("Seleção múltipla é nas pastas do celular, não dentro do zip")
            return
        }
        if (selectionMode) exitSelectionMode() else {
            selectionMode = true
            barSelection.visibility = View.VISIBLE
            updateSelectionBar()
            refreshList(keepScroll = true)
            toast("Toque nos itens pra marcar")
        }
    }

    private fun exitSelectionMode() {
        selectionMode = false
        selected.clear()
        barSelection.visibility = View.GONE
        refreshList(keepScroll = true)
    }

    private fun toggleSelected(item: FileItem) {
        if (item.key in selected) selected.remove(item.key) else selected.add(item.key)
        updateSelectionBar()
        refreshList(keepScroll = true)
    }

    private fun updateSelectionBar() {
        tvSelected.text = "${selected.size} selecionado(s)"
    }

    private fun selectedFiles(): List<File> =
        items.filter { it.key in selected }.mapNotNull { it.file }

    private fun selectionToClipboard(cut: Boolean) {
        val files = selectedFiles()
        if (files.isEmpty()) {
            toast("Marque pelo menos um item")
            return
        }
        setClipboard(files, cut)
        exitSelectionMode()
    }

    private fun deleteSelected() {
        val files = selectedFiles()
        if (files.isEmpty()) {
            toast("Marque pelo menos um item")
            return
        }
        confirmDelete(files) { exitSelectionMode() }
    }

    private fun compressSelected() {
        val files = selectedFiles()
        if (files.isEmpty()) {
            toast("Marque pelo menos um item")
            return
        }
        val defaultName = if (files.size == 1) files[0].nameWithoutExtension + ".zip"
        else "arquivos.zip"
        inputDialog("Compactar ${files.size} itens em .zip", defaultName, "Nome do zip") { name ->
            val zipName = if (name.lowercase(Locale.ROOT).endsWith(".zip")) name else "$name.zip"
            val zipOut = Utils.freeName(currentDir, zipName)
            runWithProgress("Compactando...") {
                val ok = ZipUtils.compressMany(files, zipOut)
                runOnUiThread {
                    toast(
                        if (ok) "Criado ${zipOut.name} (${Utils.formatSize(zipOut.length())})"
                        else "Falhou ao compactar"
                    )
                    exitSelectionMode()
                    loadDirectory(currentDir)
                }
            }
        }
    }

    // ---------- copiar / mover / apagar ----------

    private fun setClipboard(files: List<File>, cut: Boolean) {
        clipboard = files
        clipboardCut = cut
        updatePasteBar()
        toast(
            if (cut) "Recortado(s) ${files.size} item(ns). Vá até a pasta e toque em Colar aqui"
            else "Copiado(s) ${files.size} item(ns). Vá até a pasta e toque em Colar aqui"
        )
    }

    private fun updatePasteBar() {
        if (clipboard.isEmpty()) {
            barPaste.visibility = View.GONE
        } else {
            barPaste.visibility = View.VISIBLE
            tvClipboard.text = (if (clipboardCut) "Mover: " else "Copiar: ") +
                clipboard.joinToString(", ") { it.name }
        }
    }

    private fun paste() {
        if (zipFile != null) {
            toast("Não dá pra colar dentro de um zip")
            return
        }
        val sources = clipboard.filter { it.exists() }
        if (sources.isEmpty()) {
            toast("Os itens não existem mais")
            clipboard = emptyList()
            updatePasteBar()
            return
        }
        for (src in sources) {
            if (src.isDirectory &&
                (currentDir.absolutePath == src.absolutePath ||
                    currentDir.absolutePath.startsWith(src.absolutePath + File.separator))
            ) {
                toast("Não dá pra colar \"${src.name}\" dentro dela mesma")
                return
            }
        }
        val cut = clipboardCut
        runWithProgress(if (cut) "Movendo..." else "Copiando...") {
            var okCount = 0
            for (src in sources) {
                val dest = Utils.freeName(currentDir, src.name)
                val ok = if (cut) {
                    src.renameTo(dest) || (Utils.copyRecursively(src, dest) && src.deleteRecursively())
                } else {
                    Utils.copyRecursively(src, dest)
                }
                if (ok) okCount++
            }
            runOnUiThread {
                toast("Pronto: $okCount de ${sources.size} item(ns)")
                if (cut) {
                    clipboard = emptyList()
                    updatePasteBar()
                }
                loadDirectory(currentDir)
            }
        }
    }

    private fun confirmDelete(files: List<File>, after: () -> Unit = {}) {
        val msg = if (files.size == 1) {
            val f = files[0]
            if (f.isDirectory) "Apagar a pasta \"${f.name}\" e tudo dentro dela? Não tem volta."
            else "Apagar \"${f.name}\"? Não tem volta."
        } else {
            "Apagar ${files.size} itens? Não tem volta."
        }
        AlertDialog.Builder(this)
            .setTitle("Apagar?")
            .setMessage(msg)
            .setPositiveButton("Apagar") { _, _ ->
                runWithProgress("Apagando...") {
                    var ok = 0
                    for (f in files) if (f.deleteRecursively()) ok++
                    runOnUiThread {
                        toast("Apagado(s): $ok de ${files.size}")
                        after()
                        loadDirectory(currentDir)
                    }
                }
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
                loadDirectory(currentDir, keepScroll = true)
            } else {
                toast("Não consegui renomear")
            }
        }
    }

    private fun showProperties(file: File) {
        val progress = ProgressDialog.show(this, null, "Calculando tamanho...", true)
        Thread {
            val size = Utils.totalSize(file)
            val count = if (file.isDirectory) {
                var n = 0
                try {
                    file.walkTopDown().forEach { if (it != file) n++ }
                } catch (e: Exception) {
                    // pasta protegida: conta o que deu
                }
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
        if (zipFile != null) {
            toast("Dentro do zip não dá pra criar — extraia primeiro")
            return
        }
        showBottomMenu("Criar em ${currentDir.name}", listOf("Nova pasta", "Novo arquivo")) {
            createNew(folder = it.contains("pasta"))
        }
    }

    private fun createNew(folder: Boolean) {
        if (zipFile != null) {
            toast("Dentro do zip não dá pra criar — extraia primeiro")
            return
        }
        if (folder) {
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

    private fun showSortDialog() {
        val options = arrayOf(
            "Nome (A-Z)", "Tamanho (maior primeiro)", "Data (mais novo primeiro)",
            if (showHidden) "Ocultar arquivos ocultos" else "Mostrar arquivos ocultos"
        )
        AlertDialog.Builder(this)
            .setTitle("Ordenar / exibir")
            .setItems(options) { _, which ->
                if (which == 3) showHidden = !showHidden else sortMode = which
                if (zipFile != null) loadZipInner(zipInner) else loadDirectory(currentDir)
            }
            .show()
    }

    private fun showSearchDialog() {
        val where = if (zipFile != null) "dentro de ${zipFile!!.name}" else currentDir.name
        inputDialog("Buscar em $where e subpastas", "", "Parte do nome") { query ->
            searchQuery = query
            if (zipFile != null) searchInZip(query) else searchInFolder(query)
        }
    }

    private fun searchInFolder(query: String) {
        val base = currentDir
        runWithProgress("Buscando...") {
            val results = mutableListOf<File>()
            val q = query.lowercase(Locale.ROOT)
            try {
                base.walkTopDown()
                    .onEnter { showHidden || !it.name.startsWith(".") || it == base }
                    .forEach { f ->
                        if (results.size < 500 && f != base &&
                            f.name.lowercase(Locale.ROOT).contains(q)
                        ) {
                            results.add(f)
                        }
                    }
            } catch (e: Exception) {
                // pastas protegidas são puladas
            }
            runOnUiThread {
                searching = true
                tvTitle.text = "Busca: \"$query\""
                tvPath.text = "em ${base.absolutePath} (${results.size} resultados)"
                items = results.map { f ->
                    FileItem(
                        name = f.name,
                        isDirectory = f.isDirectory,
                        size = if (f.isDirectory) 0 else f.length(),
                        date = f.lastModified(),
                        file = f,
                        subtitleOverride = f.parent ?: ""
                    )
                }
                refreshList()
                tvEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                tvEmpty.text = "Nada encontrado pra \"$query\""
            }
        }
    }

    private fun searchInZip(query: String) {
        val q = query.lowercase(Locale.ROOT)
        val results = zipEntries.filter {
            it.name.substringAfterLast('/').lowercase(Locale.ROOT).contains(q)
        }.take(500)
        searching = true
        tvTitle.text = "Busca: \"$query\""
        tvPath.text = "dentro de ${zipFile!!.name} (${results.size} resultados)"
        items = results.map { e ->
            FileItem(
                name = e.name.trimEnd('/').substringAfterLast('/'),
                isDirectory = e.isDirectory,
                size = e.size.coerceAtLeast(0),
                date = e.time,
                zipEntryPath = e.name,
                subtitleOverride = e.name
            )
        }
        refreshList()
        tvEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        tvEmpty.text = "Nada encontrado pra \"$query\""
    }

    // ---------- operações zip ----------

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

    private fun extractZipPrefix(zip: File, prefix: String, destDir: File) {
        runWithProgress("Extraindo...") {
            try {
                val count = ZipUtils.extractPrefix(zip, prefix, destDir)
                runOnUiThread {
                    toast("Extraídos $count arquivos em ${destDir.name}")
                    if (zipFile == null) loadDirectory(currentDir)
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Erro ao extrair: ${e.message}") }
            }
        }
    }

    private fun testZip(file: File) {
        runWithProgress("Testando ${file.name}...") {
            val (ok, msg) = ZipUtils.test(file)
            runOnUiThread {
                AlertDialog.Builder(this)
                    .setTitle(if (ok) "Teste do zip: OK" else "Teste do zip: falhou")
                    .setMessage(msg)
                    .setPositiveButton("Fechar", null)
                    .show()
            }
        }
    }

    private fun compressTo(file: File, askName: Boolean?) {
        val defaultName = file.nameWithoutExtension + ".zip"
        if (askName == true) {
            inputDialog("Compactar...", defaultName, "Nome do zip") { name ->
                val zipName =
                    if (name.lowercase(Locale.ROOT).endsWith(".zip")) name else "$name.zip"
                doCompress(file, zipName)
            }
        } else {
            doCompress(file, defaultName)
        }
    }

    private fun doCompress(file: File, zipName: String) {
        val zipOut = Utils.freeName(file.parentFile ?: currentDir, zipName)
        runWithProgress("Compactando...") {
            val ok = ZipUtils.compress(file, zipOut)
            runOnUiThread {
                toast(
                    if (ok) "Criado ${zipOut.name} (${Utils.formatSize(zipOut.length())})"
                    else "Falhou ao compactar"
                )
                loadDirectory(currentDir)
            }
        }
    }

    /** Escolher pasta destino (Extrair...): navega nas subpastas e confirma. */
    private fun chooseFolder(start: File, onPick: (File) -> Unit) {
        var dir = start
        val list = ListView(this)
        val dialog = AlertDialog.Builder(this)
            .setTitle(dir.absolutePath)
            .setView(list)
            .setPositiveButton("Extrair aqui") { _, _ -> onPick(dir) }
            .setNeutralButton("Subir", null)
            .setNegativeButton("Cancelar", null)
            .create()

        fun refresh() {
            dialog.setTitle(dir.absolutePath)
            val subdirs = (dir.listFiles()?.filter { it.isDirectory } ?: emptyList())
                .sortedBy { it.name.lowercase(Locale.ROOT) }
            val names = subdirs.map { it.name } +
                listOf("Digitar caminho...")
            list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, names)
            list.setOnItemClickListener { _, _, pos, _ ->
                if (pos < subdirs.size) {
                    dir = subdirs[pos]
                    refresh()
                } else {
                    inputDialog("Caminho da pasta destino", dir.absolutePath, "/storage/emulated/0/...") { path ->
                        val dest = File(path)
                        dialog.dismiss()
                        onPick(dest)
                    }
                }
            }
        }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                dir.parentFile?.let {
                    dir = it
                    refresh()
                }
            }
        }
        refresh()
        dialog.show()
    }

    // ---------- util ----------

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
