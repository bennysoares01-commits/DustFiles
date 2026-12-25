package com.benny.dustfiles

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ImageButton
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.Locale

class EditorActivity : Activity() {

    companion object {
        const val EXTRA_PATH = "path"
        const val EXTRA_READONLY_ZIP = "readonly_zip"
        // Até este tamanho, destaque completo (comportamento de sempre).
        // Acima, destaca só a faixa visível (+ margem) — sem teto: arquivo
        // gigante abre destacando só o começo e colore conforme rola.
        // (Antes, acima de 500 KB o destaque desligava de vez.)
        private const val FULL_HIGHLIGHT_LIMIT = 60 * 1024
        private const val UNDO_STACK_MAX_CHARS = 2 * 1024 * 1024
        private const val PREFS_EDITOR = "dust_editor"
        private const val KEY_WRAP_LINES = "wrap_lines"
        private const val KEY_VIEW_MODE = "view_mode"
        private const val KEY_FONT_SP = "font_sp"
        // Modos: caber na tela (padrão), quebra de linha, livre (zoom manual).
        private const val MODE_FIT = "fit"
        private const val MODE_WRAP = "wrap"
        private const val MODE_FREE = "free"
        private const val BASE_FONT_SP = 13f
        // Piso do caber na tela: 3.8sp faz linha de ~160 caracteres
        // caber inteira num celular comum; linha absurda (minificado)
        // não desce daqui e nesse caso excepcional passa da tela.
        // Pinça amplia pra ler; toque duplo volta a caber.
        private const val MIN_FIT_FONT_SP = 3.8f
        private const val MAX_FONT_SP = 24f
    }

    /** Uma aba aberta: guarda texto, posição, modificado e histórico próprios. */
    private class Tab(
        var file: File,
        var text: String,
        val readOnlyZip: Boolean = false
    ) {
        var modified = false
        var selStart = 0
        var selEnd = 0
        var scrollY = 0
        val undoStack = ArrayDeque<String>()
        val redoStack = ArrayDeque<String>()
        var lastSnapshot = text
        var lastSnapshotTime = 0L
        var lastFindQuery = ""
        var lastFindIndex = -1
        // Zoom lembrado por aba; null = ainda não calculado (caber).
        var fontSp: Float? = null
        var manualZoom = false
        var longestChars = -1
    }

    private lateinit var editor: CodeEditText
    private lateinit var tvTitle: TextView
    private lateinit var tvPath: TextView
    private lateinit var tvPos: TextView
    private lateinit var tvReadOnly: TextView
    private lateinit var tabsBar: LinearLayout
    private lateinit var tabsScroll: HorizontalScrollView
    private lateinit var symbolsScroll: HorizontalScrollView
    private lateinit var btnScrollFab: Button

    private val tabs = mutableListOf<Tab>()
    private var activeIndex = -1
    private val tab: Tab? get() = tabs.getOrNull(activeIndex)

    private var applyingHistory = false
    private var switchingTab = false
    private var viewMode = MODE_FIT
    private var baseFontSp = BASE_FONT_SP
    private var fitRunnable: Runnable? = null
    private val handler = Handler(Looper.getMainLooper())
    private var highlightRunnable: Runnable? = null
    private var scrollHighlightRunnable: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_editor)

        editor = findViewById(R.id.editor)
        tvTitle = findViewById(R.id.tvTitle)
        tvPath = findViewById(R.id.tvPath)
        tvPos = findViewById(R.id.tvPos)
        tvReadOnly = findViewById(R.id.tvReadOnly)
        tabsBar = findViewById(R.id.tabsBar)
        tabsScroll = findViewById(R.id.tabsScroll)
        symbolsScroll = findViewById(R.id.symbolsScroll)
        btnScrollFab = findViewById(R.id.btnScrollFab)

        findViewById<ImageButton>(R.id.btnDrawer).setOnClickListener { showDrawerMenu(it) }
        findViewById<ImageButton>(R.id.btnRename).setOnClickListener { renameCurrent() }
        findViewById<ImageButton>(R.id.btnPlay).setOnClickListener { playCurrent() }
        findViewById<ImageButton>(R.id.btnEditorMenu).setOnClickListener { showEditorMenu(it) }
        findViewById<ImageButton>(R.id.btnMoreTools).setOnClickListener { showToolsMenu(it) }
        findViewById<ImageButton>(R.id.btnToolsMenu).setOnClickListener { showToolsMenu(it) }
        findViewById<ImageButton>(R.id.btnTab).setOnClickListener { insertTab() }
        findViewById<Button>(R.id.btnShift).setOnClickListener { toggleSymbols() }
        findViewById<ImageButton>(R.id.btnUndo).setOnClickListener { undo() }
        findViewById<ImageButton>(R.id.btnRedo).setOnClickListener { redo() }
        findViewById<ImageButton>(R.id.btnFind).setOnClickListener { showFindDialog() }
        findViewById<ImageButton>(R.id.btnSave).setOnClickListener { save() }
        btnScrollFab.setOnClickListener { scrollFab() }
        buildSymbolsBar()
        // Padrão novo (v3.5): caber na tela — linha inteira numa linha
        // só, fonte diminui pra caber sem ir pro lado. Escolha do menu
        // (caber/quebra/livre + fonte) fica salva.
        val prefs = getSharedPreferences(PREFS_EDITOR, MODE_PRIVATE)
        viewMode = prefs.getString(KEY_VIEW_MODE, MODE_FIT) ?: MODE_FIT
        baseFontSp = prefs.getFloat(KEY_FONT_SP, BASE_FONT_SP)
            .coerceIn(MIN_FIT_FONT_SP, MAX_FONT_SP)
        editor.onPinchZoom = { factor -> pinchZoom(factor) }
        editor.onDoubleTapFit = { setViewMode(MODE_FIT) }
        editor.onSizeChangedFit = {
            if (viewMode == MODE_FIT && tab?.manualZoom != true) scheduleFit()
        }
        applyViewMode()

        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (applyingHistory || switchingTab) return
                val t = tab ?: return
                if (!t.modified) {
                    t.modified = true
                    updateTitle()
                    renderTabs()
                }
                snapshotIfNeeded()
                // Digitou linha mais longa: recabe depois de parar
                // de digitar (debounce), sem recalcular a cada tecla.
                if (viewMode == MODE_FIT && !t.manualZoom) scheduleFit(700)
                scheduleHighlight()
                updatePosition()
            }
        })
        editor.setOnClickListener { updatePosition() }
        editor.setOnKeyListener { _, _, _ ->
            updatePosition()
            false
        }
        editor.viewTreeObserver.addOnScrollChangedListener {
            updateFabIcon()
            scheduleScrollHighlight()
        }

        val path = intent.getStringExtra(EXTRA_PATH)
        if (path == null) {
            finish()
            return
        }
        openTab(File(path), intent.getBooleanExtra(EXTRA_READONLY_ZIP, false))
        if (tabs.isEmpty()) finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val path = intent.getStringExtra(EXTRA_PATH) ?: return
        openTab(File(path), intent.getBooleanExtra(EXTRA_READONLY_ZIP, false))
    }

    // ---------- abas ----------

    private fun openTab(file: File, readOnlyZip: Boolean = false) {
        val existing = tabs.indexOfFirst { it.file.absolutePath == file.absolutePath }
        if (existing >= 0) {
            switchToTab(existing)
            return
        }
        val text = try {
            if (file.exists()) file.readText(Charsets.UTF_8) else ""
        } catch (e: Exception) {
            toast("Não consegui abrir ${file.name}: ${e.message}")
            return
        }
        saveCurrentTabState()
        tabs.add(Tab(file, text, readOnlyZip))
        activeIndex = tabs.lastIndex
        showActiveTab()
    }

    private fun saveCurrentTabState() {
        val t = tab ?: return
        t.text = editor.text?.toString() ?: ""
        t.selStart = editor.selectionStart
        t.selEnd = editor.selectionEnd
        t.scrollY = editor.scrollY
        t.fontSp = editor.fontSizeSp()
    }

    // ---------- modos de exibição: caber / quebra / livre ----------

    private fun setViewMode(mode: String) {
        viewMode = mode
        tab?.manualZoom = false
        if (mode == MODE_FIT) tab?.fontSp = null
        getSharedPreferences(PREFS_EDITOR, MODE_PRIVATE).edit()
            .putString(KEY_VIEW_MODE, mode)
            .putBoolean(KEY_WRAP_LINES, mode == MODE_WRAP)
            .apply()
        applyViewMode()
        toast(
            when (mode) {
                MODE_FIT -> "Caber na tela: linha inteira, sem ir pro lado"
                MODE_WRAP -> "Quebra de linha ligada"
                else -> "Zoom livre"
            }
        )
    }

    private fun applyViewMode() {
        editor.fitMode = viewMode == MODE_FIT
        editor.setWrap(viewMode == MODE_WRAP)
        val t = tab
        when {
            t?.manualZoom == true && t.fontSp != null ->
                editor.setFontSizeSp(t.fontSp!!)
            viewMode == MODE_FIT -> scheduleFit()
            else -> editor.setFontSizeSp(baseFontSp)
        }
        editor.scrollTo(
            if (viewMode == MODE_FREE) editor.scrollX else 0, editor.scrollY
        )
    }

    private fun scheduleFit(delayMs: Long = 30) {
        fitRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable { fitToScreen() }
        fitRunnable = r
        // Post: espera a largura real (rotação/teclado/aba nova).
        editor.post { handler.postDelayed(r, delayMs) }
    }

    /**
     * Fonte pra linha mais longa caber inteira na largura útil.
     * Arquivo grande: maior linha calculada fora da thread principal,
     * com fonte provisória enquanto isso — abrir não trava.
     */
    private fun fitToScreen() {
        if (viewMode != MODE_FIT || tab?.manualZoom == true) return
        val t = tab ?: return
        if (editor.width <= 0) {
            scheduleFit()
            return
        }
        val textLen = editor.text?.length ?: 0
        if (textLen > 200_000) {
            val forTab = t
            Thread {
                val longest = editor.longestLine()
                runOnUiThread {
                    if (tab === forTab) applyFitSize(longest)
                }
            }.start()
        } else {
            applyFitSize(editor.longestLine())
        }
    }

    private fun applyFitSize(longest: Pair<String, Int>) {
        if (viewMode != MODE_FIT || tab?.manualZoom == true) return
        val t = tab ?: return
        t.longestChars = longest.second
        val usable = editor.width - editor.gutterWidthPx() - 12 -
            editor.paddingRight - 16
        if (usable <= 0 || longest.second == 0) {
            editor.fitOverflows = false
            editor.setFontSizeSp(baseFontSp)
            t.fontSp = baseFontSp
            return
        }
        // Mede a maior linha uma vez na fonte base e escala linearmente
        // (monoespaçada: largura proporcional ao tamanho da fonte).
        val density = resources.displayMetrics.scaledDensity
        val paint = android.graphics.Paint(editor.paint)
        paint.textSize = baseFontSp * density
        val measured = if (longest.first.length >= longest.second) {
            paint.measureText(longest.first)
        } else {
            // Linha truncada na medição: estima pelo caractere.
            paint.measureText("M") * longest.second
        }
        var sp = if (measured > 0) baseFontSp * usable / measured else baseFontSp
        sp = sp.coerceAtMost(baseFontSp)
        editor.fitOverflows = sp < MIN_FIT_FONT_SP
        sp = sp.coerceAtLeast(MIN_FIT_FONT_SP)
        editor.setFontSizeSp(sp)
        t.fontSp = sp
        editor.setWrap(false)
        if (!editor.fitOverflows) editor.scrollTo(0, editor.scrollY)
    }

    private fun pinchZoom(factor: Float) {
        val t = tab ?: return
        val newSp = (editor.fontSizeSp() * factor)
            .coerceIn(MIN_FIT_FONT_SP, MAX_FONT_SP)
        if (newSp == editor.fontSizeSp()) return
        // Pinça vira zoom manual da aba; toque duplo volta a caber.
        t.manualZoom = true
        t.fontSp = newSp
        if (viewMode == MODE_WRAP) {
            viewMode = MODE_FREE
            editor.fitMode = false
            editor.setWrap(false)
        }
        editor.setFontSizeSp(newSp)
    }

    private fun stepFont(delta: Float) {
        baseFontSp = (baseFontSp + delta).coerceIn(MIN_FIT_FONT_SP, MAX_FONT_SP)
        getSharedPreferences(PREFS_EDITOR, MODE_PRIVATE).edit()
            .putFloat(KEY_FONT_SP, baseFontSp).apply()
        tab?.manualZoom = false
        tab?.fontSp = null
        applyViewMode()
        toast("Fonte: ${baseFontSp.toInt()}sp")
    }

    private fun switchToTab(index: Int) {
        if (index == activeIndex || index !in tabs.indices) return
        saveCurrentTabState()
        activeIndex = index
        showActiveTab()
    }

    private fun showActiveTab() {
        val t = tab ?: return
        switchingTab = true
        editor.setText(t.text)
        val selStart = t.selStart.coerceIn(0, t.text.length)
        val selEnd = t.selEnd.coerceIn(selStart, t.text.length)
        editor.setSelection(selStart, selEnd)
        editor.post {
            editor.scrollTo(if (viewMode == MODE_FREE) editor.scrollX else 0, t.scrollY)
            // mostra a barra de rolagem rápida um instante ao abrir a aba
            editor.showScrollbar()
            // arquivo grande: colore a faixa onde a aba reabriu
            if (t.text.length > FULL_HIGHLIGHT_LIMIT) scheduleHighlight()
        }
        switchingTab = false
        // Zoom lembrado por aba; no caber, recalcula pra este arquivo.
        applyViewMode()
        updateTitle()
        renderTabs()
        scheduleHighlight(immediate = true)
        updatePosition()
        updateFabIcon()
    }

    private fun renderTabs() {
        tabsBar.removeAllViews()
        tabs.forEachIndexed { index, t ->
            val isActive = index == activeIndex
            val tabLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(28, 0, 8, 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, 48.dp()
                )
                if (isActive) setBackgroundResource(R.drawable.bg_tab_active)
                setOnClickListener { switchToTab(index) }
            }
            val label = TextView(this).apply {
                text = "${Utils.tabIcon(t.file.name)}  ${t.file.name}" +
                    if (t.modified) " ●" else ""
                textSize = 14f
                setTextColor(
                    Color.parseColor(if (isActive) "#E6EDF7" else "#94A3B8")
                )
                maxLines = 1
            }
            val close = TextView(this).apply {
                text = "  ✕"
                textSize = 14f
                setTextColor(Color.parseColor("#94A3B8"))
                setPadding(12, 12, 16, 12)
                setOnClickListener { closeTab(index) }
            }
            tabLayout.addView(label)
            tabLayout.addView(close)
            tabsBar.addView(tabLayout)
        }
        tabsScroll.post {
            val child = tabsBar.getChildAt(activeIndex) ?: return@post
            tabsScroll.smoothScrollTo(child.left - 40, 0)
        }
    }

    private fun Int.dp(): Int = (this * resources.displayMetrics.density).toInt()

    private fun closeTab(index: Int) {
        val t = tabs.getOrNull(index) ?: return
        if (index == activeIndex) saveCurrentTabState()
        if (t.modified) {
            AlertDialog.Builder(this)
                .setTitle("Fechar sem salvar?")
                .setMessage("\"${t.file.name}\" foi modificado e ainda não foi salvo.")
                .setPositiveButton("Salvar e fechar") { _, _ ->
                    switchToTab(index)
                    save()
                    doCloseTab(index)
                }
                .setNegativeButton("Fechar sem salvar") { _, _ -> doCloseTab(index) }
                .setNeutralButton("Cancelar", null)
                .show()
        } else {
            doCloseTab(index)
        }
    }

    private fun doCloseTab(index: Int) {
        if (index !in tabs.indices) return
        val wasActive = index == activeIndex
        tabs.removeAt(index)
        if (tabs.isEmpty()) {
            finish()
            return
        }
        activeIndex = when {
            wasActive -> index.coerceAtMost(tabs.lastIndex)
            index < activeIndex -> activeIndex - 1
            else -> activeIndex
        }
        showActiveTab()
    }

    private fun updateTitle() {
        val t = tab ?: return
        tvTitle.text = (if (t.modified) "● " else "") + t.file.name
        tvPath.text = if (t.readOnlyZip) "dentro do zip (cópia temporária)"
        else t.file.parent ?: t.file.absolutePath
        tvReadOnly.visibility = if (t.readOnlyZip) View.VISIBLE else View.GONE
        tvReadOnly.text = "zip: salvar grava cópia fora"
    }

    private fun updatePosition() {
        val editable = editor.text ?: return
        val sel = editor.selectionStart.coerceIn(0, editable.length)
        // linha lógica pelo cache do CodeEditText (busca binária), sem
        // copiar/contar o texto inteiro a cada tecla; coluna varre pra
        // trás só até o começo da linha atual
        val line = editor.logicalLineForOffset(sel)
        var col = 1
        var i = sel - 1
        while (i >= 0 && editable[i] != '\n') {
            col++
            i--
        }
        tvPos.text = "Ln $line, Col $col"
    }

    // ---------- destaque de sintaxe ----------

    private fun scheduleHighlight(immediate: Boolean = false) {
        editor.text ?: return
        highlightRunnable?.let { handler.removeCallbacks(it) }
        val runnable = Runnable {
            val e = editor.text ?: return@Runnable
            val selStart = editor.selectionStart
            val selEnd = editor.selectionEnd
            val isJson = Utils.extension(tab?.file ?: File("")) == "json"
            applyingHistory = true
            if (e.length <= FULL_HIGHLIGHT_LIMIT) {
                Highlighter.highlight(e, isJson)
            } else {
                // arquivo grande: só a faixa visível + margem de 40 linhas
                val layout = editor.layout
                if (layout == null) {
                    // abertura, layout ainda não existe: só o começo
                    Highlighter.highlightRange(e, isJson, 0, minOf(e.length, 30_000))
                } else {
                    val first = layout.getLineForVertical(editor.scrollY)
                    val last = layout.getLineForVertical(editor.scrollY + editor.height)
                    val fromLine = (first - 40).coerceAtLeast(0)
                    val toLine = (last + 40).coerceAtMost(layout.lineCount - 1)
                    Highlighter.highlightRange(
                        e, isJson,
                        layout.getLineStart(fromLine),
                        layout.getLineEnd(toLine)
                    )
                }
            }
            applyingHistory = false
            if (selStart in 0..e.length && selEnd in 0..e.length) {
                editor.setSelection(selStart, selEnd)
            }
        }
        highlightRunnable = runnable
        if (immediate) runnable.run() else handler.postDelayed(runnable, 300)
    }

    /** Ao rolar arquivo grande, colore a faixa nova (com debounce). */
    private fun scheduleScrollHighlight() {
        val length = editor.text?.length ?: return
        if (length <= FULL_HIGHLIGHT_LIMIT) return
        scrollHighlightRunnable?.let { handler.removeCallbacks(it) }
        val runnable = Runnable { scheduleHighlight(immediate = true) }
        scrollHighlightRunnable = runnable
        handler.postDelayed(runnable, 250)
    }

    // ---------- desfazer / refazer ----------

    private fun snapshotIfNeeded() {
        val t = tab ?: return
        val now = System.currentTimeMillis()
        // checa o tempo ANTES de copiar o texto: copiar arquivo gigante a
        // cada tecla era parte do travamento. Snapshot no máximo a cada 1,5 s.
        if (now - t.lastSnapshotTime <= 1_500) return
        val current = editor.text?.toString() ?: return
        if (current != t.lastSnapshot) {
            t.undoStack.addLast(t.lastSnapshot)
            // teto da pilha: no máximo 50 passos e ~2 MB somados
            var total = t.undoStack.sumOf { it.length }
            while (t.undoStack.size > 1 &&
                (t.undoStack.size > 50 || total > UNDO_STACK_MAX_CHARS)
            ) {
                total -= t.undoStack.removeFirst().length
            }
            t.redoStack.clear()
            t.lastSnapshot = current
            t.lastSnapshotTime = now
        }
    }

    private fun applyText(text: String) {
        val t = tab ?: return
        applyingHistory = true
        val sel = editor.selectionStart.coerceAtMost(text.length)
        editor.setText(text)
        editor.setSelection(sel)
        applyingHistory = false
        t.lastSnapshot = text
        t.modified = true
        updateTitle()
        renderTabs()
        scheduleHighlight()
        updatePosition()
    }

    private fun undo() {
        val t = tab ?: return
        if (t.undoStack.isEmpty()) {
            toast("Nada pra desfazer")
            return
        }
        t.redoStack.addLast(editor.text?.toString() ?: "")
        applyText(t.undoStack.removeLast())
    }

    private fun redo() {
        val t = tab ?: return
        if (t.redoStack.isEmpty()) {
            toast("Nada pra refazer")
            return
        }
        t.undoStack.addLast(editor.text?.toString() ?: "")
        applyText(t.redoStack.removeLast())
    }

    // ---------- salvar / renomear / play ----------

    private fun save() {
        val t = tab ?: return
        if (t.readOnlyZip) {
            AlertDialog.Builder(this)
                .setTitle("Arquivo de dentro do zip")
                .setMessage(
                    "Este arquivo foi aberto de dentro de um zip, então não dá pra " +
                        "salvar de volta dentro dele.\n\nSalvar uma cópia em " +
                        "Download/DustFiles/${t.file.name}?"
                )
                .setPositiveButton("Salvar cópia") { _, _ ->
                    val destDir = File(
                        Environment.getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_DOWNLOADS
                        ), "DustFiles"
                    )
                    val dest = Utils.freeName(destDir, t.file.name)
                    writeTabTo(t, dest)
                    t.file = dest
                    updateTitle()
                    renderTabs()
                }
                .setNegativeButton("Cancelar", null)
                .show()
            return
        }
        writeTabTo(t, t.file)
    }

    private fun writeTabTo(t: Tab, dest: File) {
        try {
            dest.parentFile?.mkdirs()
            dest.writeText(editor.text?.toString() ?: "", Charsets.UTF_8)
            t.modified = false
            t.text = editor.text?.toString() ?: ""
            t.lastSnapshot = t.text
            updateTitle()
            renderTabs()
            toast("Salvo ${dest.name} (${Utils.formatSize(dest.length())})")
        } catch (e: Exception) {
            toast("Erro ao salvar: ${e.message}")
        }
    }

    private fun saveAs() {
        val t = tab ?: return
        val input = EditText(this).apply {
            setText(t.file.name)
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle("Salvar como (na mesma pasta)")
            .setView(input)
            .setPositiveButton("Salvar") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) return@setPositiveButton
                val dest = File(t.file.parentFile, name)
                if (dest.exists() && dest.absolutePath != t.file.absolutePath) {
                    AlertDialog.Builder(this)
                        .setTitle("Já existe")
                        .setMessage("\"$name\" já existe. Sobrescrever?")
                        .setPositiveButton("Sobrescrever") { _, _ ->
                            t.file = dest
                            writeTabTo(t, dest)
                            updateTitle()
                            renderTabs()
                        }
                        .setNegativeButton("Cancelar", null)
                        .show()
                } else {
                    t.file = dest
                    writeTabTo(t, dest)
                    updateTitle()
                    renderTabs()
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun renameCurrent() {
        val t = tab ?: return
        if (t.readOnlyZip) {
            toast("Arquivo de dentro do zip: use Salvar pra gravar uma cópia fora")
            return
        }
        val input = EditText(this).apply {
            setText(t.file.name)
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle("Renomear")
            .setView(input)
            .setPositiveButton("Renomear") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty() || name == t.file.name) return@setPositiveButton
                val dest = File(t.file.parentFile, name)
                if (dest.exists()) {
                    toast("Já existe algo com esse nome")
                } else if (t.file.renameTo(dest)) {
                    t.file = dest
                    updateTitle()
                    renderTabs()
                    toast("Renomeado pra $name")
                } else {
                    toast("Não consegui renomear")
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun playCurrent() {
        val t = tab ?: return
        val ext = Utils.extension(t.file)
        if (ext !in setOf("js", "mjs", "cjs", "json", "sh")) {
            toast("▶ é pra arquivos .js/.json/.sh")
            return
        }
        val termuxInstalled = try {
            packageManager.getPackageInfo("com.termux", 0)
            true
        } catch (e: Exception) {
            false
        }
        val builder = AlertDialog.Builder(this)
            .setTitle("▶ Executar ${t.file.name}")
            .setMessage(
                "O DustFiles ainda não executa código — isso vem no app de rodar " +
                    "os bots que vamos fazer depois.\n\n" +
                    if (termuxInstalled)
                        "Por enquanto dá pra abrir o Termux e rodar lá:\n" +
                            "cd \"${t.file.parent}\" && node ${t.file.name}"
                    else
                        "Por enquanto rode no Termux:\n" +
                            "cd \"${t.file.parent}\" && node ${t.file.name}"
            )
            .setNegativeButton("Fechar", null)
        if (termuxInstalled) {
            builder.setPositiveButton("Abrir o Termux") { _, _ ->
                try {
                    val intent = packageManager.getLaunchIntentForPackage("com.termux")
                    if (intent != null) startActivity(intent)
                    else toast("Não consegui abrir o Termux")
                } catch (e: Exception) {
                    toast("Não consegui abrir o Termux")
                }
            }
        }
        builder.show()
    }

    // ---------- menus ----------

    private fun showDrawerMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add("Abrir outro arquivo...")
        popup.menu.add("Salvar")
        popup.menu.add("Salvar como...")
        popup.menu.add("Fechar esta aba")
        popup.menu.add("Voltar pros arquivos")
        popup.setOnMenuItemClickListener { mi ->
            when (mi.title.toString()) {
                "Abrir outro arquivo..." -> showOpenFilePicker()
                "Salvar" -> save()
                "Salvar como..." -> saveAs()
                "Fechar esta aba" -> closeTab(activeIndex)
                "Voltar pros arquivos" -> onBackPressed()
            }
            true
        }
        popup.show()
    }

    private fun showEditorMenu(anchor: View) = showToolsMenu(anchor)

    private fun showToolsMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add("Salvar")
        popup.menu.add("Salvar como...")
        popup.menu.add("Buscar no texto")
        popup.menu.add("Ir pra linha")
        popup.menu.add(
            if (viewMode == MODE_FIT) "Caber na tela: ligado"
            else "Caber na tela (linha inteira, sem ir pro lado)"
        )
        popup.menu.add(
            if (viewMode == MODE_WRAP) "Quebra de linha: ligada"
            else "Quebra de linha"
        )
        popup.menu.add("Fonte maior")
        popup.menu.add("Fonte menor")
        popup.menu.add("Renomear arquivo")
        popup.menu.add("Fechar esta aba")
        popup.setOnMenuItemClickListener { mi ->
            val title = mi.title.toString()
            when {
                title == "Salvar" -> save()
                title == "Salvar como..." -> saveAs()
                title == "Buscar no texto" -> showFindDialog()
                title == "Ir pra linha" -> showGotoDialog()
                title.startsWith("Caber na tela") -> setViewMode(MODE_FIT)
                title.startsWith("Quebra de linha") -> setViewMode(MODE_WRAP)
                title == "Fonte maior" -> stepFont(1f)
                title == "Fonte menor" -> stepFont(-1f)
                title == "Renomear arquivo" -> renameCurrent()
                title == "Fechar esta aba" -> closeTab(activeIndex)
            }
            true
        }
        popup.show()
    }

    /** Abrir outro arquivo em nova aba: navega a partir da pasta do arquivo atual. */
    private fun showOpenFilePicker() {
        var dir = tab?.file?.parentFile
            ?: Environment.getExternalStorageDirectory()
        if (tab?.readOnlyZip == true) dir = Environment.getExternalStorageDirectory()
        val list = ListView(this)
        val dialog = AlertDialog.Builder(this)
            .setTitle(dir.absolutePath)
            .setView(list)
            .setNeutralButton("Subir", null)
            .setNegativeButton("Cancelar", null)
            .create()

        fun refresh() {
            dialog.setTitle(dir.absolutePath)
            val children = (dir.listFiles()?.toList() ?: emptyList())
                .filter { it.isDirectory || Utils.isTextFile(it) }
                .sortedWith(
                    compareByDescending<File> { it.isDirectory }
                        .thenBy { it.name.lowercase(Locale.ROOT) }
                )
            val names = children.map {
                if (it.isDirectory) it.name else "${Utils.tabIcon(it.name)} ${it.name}"
            }
            list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, names)
            list.setOnItemClickListener { _, _, pos, _ ->
                val picked = children.getOrNull(pos) ?: return@setOnItemClickListener
                if (picked.isDirectory) {
                    dir = picked
                    refresh()
                } else {
                    dialog.dismiss()
                    openTab(picked)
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

    // ---------- ferramentas da barra inferior ----------

    private fun insertTab() {
        val editable = editor.text ?: return
        val start = editor.selectionStart.coerceIn(0, editable.length)
        val end = editor.selectionEnd.coerceIn(start, editable.length)
        if (start == end) {
            editable.insert(start, "    ")
            editor.setSelection(start + 4)
        } else {
            // indenta todas as linhas selecionadas
            val text = editable.toString()
            val lineStart = text.lastIndexOf('\n', start - 1) + 1
            val block = text.substring(lineStart, end)
            val indented = block.split("\n").joinToString("\n") { "    $it" }
            editable.replace(lineStart, end, indented)
            editor.setSelection(lineStart, lineStart + indented.length)
        }
        editor.requestFocus()
    }

    private fun toggleSymbols() {
        symbolsScroll.visibility =
            if (symbolsScroll.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    private fun buildSymbolsBar() {
        val bar = findViewById<LinearLayout>(R.id.symbolsBar)
        val symbols = listOf(
            "{", "}", "(", ")", "[", "]", ";", ",", ".", ":", "=", "=>",
            "'", "\"", "`", "<", ">", "/", "\\", "|", "&", "!", "?", "$",
            "#", "@", "+", "-", "*", "_"
        )
        for (symbol in symbols) {
            val btn = Button(this).apply {
                text = symbol
                textSize = 16f
                setTextColor(Color.parseColor("#E6EDF7"))
                setBackgroundColor(Color.TRANSPARENT)
                minWidth = 0
                setPadding(28, 8, 28, 8)
                setOnClickListener { insertText(symbol) }
            }
            bar.addView(btn)
        }
    }

    private fun insertText(text: String) {
        val editable = editor.text ?: return
        val start = editor.selectionStart.coerceIn(0, editable.length)
        val end = editor.selectionEnd.coerceIn(start, editable.length)
        editable.replace(start, end, text)
        editor.setSelection(start + text.length)
        editor.requestFocus()
    }

    private fun scrollFab() {
        val layout = editor.layout ?: return
        val maxScroll = (layout.height - editor.height + editor.paddingTop +
            editor.paddingBottom).coerceAtLeast(0)
        if (editor.scrollY >= maxScroll - 10 && maxScroll > 0) {
            editor.scrollTo(if (viewMode == MODE_FREE) editor.scrollX else 0, 0)
            editor.setSelection(0)
        } else {
            editor.scrollTo(if (viewMode == MODE_FREE) editor.scrollX else 0, maxScroll)
            editor.setSelection(editor.text?.length ?: 0)
        }
        updateFabIcon()
        updatePosition()
    }

    private fun updateFabIcon() {
        val layout = editor.layout ?: return
        val maxScroll = (layout.height - editor.height).coerceAtLeast(0)
        btnScrollFab.text = if (maxScroll > 0 && editor.scrollY >= maxScroll - 10) "⌃" else "⌄"
    }

    // ---------- buscar / ir pra linha ----------

    private fun showFindDialog() {
        val t = tab ?: return
        val input = EditText(this).apply {
            setText(t.lastFindQuery)
            hint = "Texto pra buscar"
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle("Buscar no arquivo")
            .setView(input)
            .setPositiveButton("Buscar próximo") { _, _ ->
                val query = input.text.toString()
                if (query.isEmpty()) return@setPositiveButton
                if (query != t.lastFindQuery) {
                    t.lastFindQuery = query
                    t.lastFindIndex = -1
                }
                findNext(query)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun findNext(query: String) {
        val t = tab ?: return
        val text = editor.text?.toString() ?: return
        val lowerText = text.lowercase(Locale.ROOT)
        val lowerQuery = query.lowercase(Locale.ROOT)
        var idx = lowerText.indexOf(lowerQuery, t.lastFindIndex + 1)
        if (idx < 0) idx = lowerText.indexOf(lowerQuery, 0)
        if (idx < 0) {
            toast("Não achei \"$query\"")
            t.lastFindIndex = -1
            return
        }
        t.lastFindIndex = idx
        editor.requestFocus()
        editor.setSelection(idx, idx + query.length)
        scrollToSelection(idx)
        updatePosition()
    }

    private fun showGotoDialog() {
        val totalLines = (editor.text?.toString()?.count { it == '\n' } ?: 0) + 1
        val input = EditText(this).apply {
            hint = "Linha (1 a $totalLines)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        AlertDialog.Builder(this)
            .setTitle("Ir pra linha")
            .setView(input)
            .setPositiveButton("Ir") { _, _ ->
                val line = input.text.toString().toIntOrNull() ?: return@setPositiveButton
                gotoLine(line)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun gotoLine(line: Int) {
        val text = editor.text?.toString() ?: return
        var current = 1
        var idx = 0
        while (current < line && idx < text.length) {
            if (text[idx] == '\n') current++
            idx++
        }
        editor.requestFocus()
        editor.setSelection(idx)
        scrollToSelection(idx)
        updatePosition()
    }

    private fun scrollToSelection(index: Int) {
        editor.post {
            val layout = editor.layout ?: return@post
            val line = layout.getLineForOffset(index)
            val y = layout.getLineTop(line) - editor.height / 3
            editor.scrollTo(if (viewMode == MODE_FREE) editor.scrollX else 0, y.coerceAtLeast(0))
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        saveCurrentTabState()
        val unsaved = tabs.filter { it.modified }
        if (unsaved.isEmpty()) {
            super.onBackPressed()
            return
        }
        val names = unsaved.joinToString(", ") { it.file.name }
        AlertDialog.Builder(this)
            .setTitle("Sair sem salvar?")
            .setMessage("Modificado e não salvo: $names")
            .setPositiveButton("Salvar tudo e sair") { _, _ ->
                // salva cada aba modificada (a ativa pelo texto atual)
                for (t in unsaved) {
                    if (t == tab) {
                        if (t.readOnlyZip) {
                            toast("${t.file.name} é de dentro do zip: não salvou")
                        } else {
                            writeTabTo(t, t.file)
                        }
                    } else if (!t.readOnlyZip) {
                        try {
                            t.file.parentFile?.mkdirs()
                            t.file.writeText(t.text, Charsets.UTF_8)
                            t.modified = false
                        } catch (e: Exception) {
                            toast("Erro ao salvar ${t.file.name}")
                        }
                    }
                }
                finish()
            }
            .setNegativeButton("Sair sem salvar") { _, _ -> finish() }
            .setNeutralButton("Cancelar", null)
            .show()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }
}
