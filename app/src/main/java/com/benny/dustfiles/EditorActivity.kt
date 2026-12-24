package com.benny.dustfiles

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.Locale

class EditorActivity : Activity() {

    companion object {
        const val EXTRA_PATH = "path"
        private const val HIGHLIGHT_LIMIT = 500 * 1024
    }

    private lateinit var editor: CodeEditText
    private lateinit var tvTitle: TextView
    private lateinit var tvPos: TextView
    private lateinit var file: File
    private var modified = false
    private var applyingHistory = false
    private var lastFindQuery = ""
    private var lastFindIndex = -1

    private val undoStack = ArrayDeque<String>()
    private val redoStack = ArrayDeque<String>()
    private var lastSnapshot = ""
    private var lastSnapshotTime = 0L

    private val handler = Handler(Looper.getMainLooper())
    private var highlightRunnable: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_editor)

        editor = findViewById(R.id.editor)
        tvTitle = findViewById(R.id.tvTitle)
        tvPos = findViewById(R.id.tvPos)

        val path = intent.getStringExtra(EXTRA_PATH)
        if (path == null) {
            finish()
            return
        }
        file = File(path)

        findViewById<Button>(R.id.btnSave).setOnClickListener { save() }
        findViewById<Button>(R.id.btnSaveAs).setOnClickListener { saveAs() }
        findViewById<Button>(R.id.btnUndo).setOnClickListener { undo() }
        findViewById<Button>(R.id.btnRedo).setOnClickListener { redo() }
        findViewById<Button>(R.id.btnFind).setOnClickListener { showFindDialog() }
        findViewById<Button>(R.id.btnGoto).setOnClickListener { showGotoDialog() }

        loadFile()
    }

    private fun loadFile() {
        try {
            val text = if (file.exists()) file.readText(Charsets.UTF_8) else ""
            editor.setText(text)
            editor.setSelection(0)
            lastSnapshot = text
            modified = false
            updateTitle()
            scheduleHighlight(immediate = true)
            updatePosition()
        } catch (e: Exception) {
            Toast.makeText(this, "Não consegui abrir: ${e.message}", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (applyingHistory) return
                if (!modified) {
                    modified = true
                    updateTitle()
                }
                snapshotIfNeeded()
                scheduleHighlight()
                updatePosition()
            }
        })
        editor.setOnClickListener { updatePosition() }
        editor.setOnKeyListener { _, _, _ ->
            updatePosition()
            false
        }
    }

    private fun updateTitle() {
        tvTitle.text = (if (modified) "● " else "") + file.name
    }

    private fun updatePosition() {
        val text = editor.text?.toString() ?: ""
        val sel = editor.selectionStart.coerceIn(0, text.length)
        val line = text.substring(0, sel).count { it == '\n' } + 1
        val col = sel - (text.lastIndexOf('\n', sel - 1))
        tvPos.text = "Ln $line, Col $col"
    }

    // ---------- destaque de sintaxe ----------

    private fun scheduleHighlight(immediate: Boolean = false) {
        val editable = editor.text ?: return
        if (editable.length > HIGHLIGHT_LIMIT) return
        highlightRunnable?.let { handler.removeCallbacks(it) }
        val runnable = Runnable {
            val e = editor.text ?: return@Runnable
            val selStart = editor.selectionStart
            val selEnd = editor.selectionEnd
            applyingHistory = true
            Highlighter.highlight(e, Utils.extension(file) == "json")
            applyingHistory = false
            if (selStart in 0..e.length && selEnd in 0..e.length) {
                editor.setSelection(selStart, selEnd)
            }
        }
        highlightRunnable = runnable
        if (immediate) runnable.run() else handler.postDelayed(runnable, 400)
    }

    // ---------- desfazer / refazer ----------

    private fun snapshotIfNeeded() {
        val now = System.currentTimeMillis()
        val current = editor.text?.toString() ?: return
        if (current.length > HIGHLIGHT_LIMIT) return
        if (now - lastSnapshotTime > 800 && current != lastSnapshot) {
            undoStack.addLast(lastSnapshot)
            if (undoStack.size > 50) undoStack.removeFirst()
            redoStack.clear()
            lastSnapshot = current
            lastSnapshotTime = now
        }
    }

    private fun applyText(text: String) {
        applyingHistory = true
        val sel = editor.selectionStart.coerceAtMost(text.length)
        editor.setText(text)
        editor.setSelection(sel)
        applyingHistory = false
        lastSnapshot = text
        scheduleHighlight()
        updatePosition()
    }

    private fun undo() {
        if (undoStack.isEmpty()) {
            Toast.makeText(this, "Nada pra desfazer", Toast.LENGTH_SHORT).show()
            return
        }
        redoStack.addLast(editor.text?.toString() ?: "")
        applyText(undoStack.removeLast())
    }

    private fun redo() {
        if (redoStack.isEmpty()) {
            Toast.makeText(this, "Nada pra refazer", Toast.LENGTH_SHORT).show()
            return
        }
        undoStack.addLast(editor.text?.toString() ?: "")
        applyText(redoStack.removeLast())
    }

    // ---------- salvar ----------

    private fun save() {
        try {
            file.parentFile?.mkdirs()
            file.writeText(editor.text?.toString() ?: "", Charsets.UTF_8)
            modified = false
            lastSnapshot = editor.text?.toString() ?: ""
            updateTitle()
            Toast.makeText(
                this,
                "💾 Salvo ${file.name} (${Utils.formatSize(file.length())})",
                Toast.LENGTH_SHORT
            ).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Erro ao salvar: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun saveAs() {
        val input = EditText(this).apply {
            setText(file.name)
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle("Salvar como (na mesma pasta)")
            .setView(input)
            .setPositiveButton("Salvar") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) return@setPositiveButton
                val dest = File(file.parentFile, name)
                if (dest.exists() && dest.absolutePath != file.absolutePath) {
                    AlertDialog.Builder(this)
                        .setTitle("Já existe")
                        .setMessage("\"$name\" já existe. Sobrescrever?")
                        .setPositiveButton("Sobrescrever") { _, _ ->
                            file = dest
                            save()
                        }
                        .setNegativeButton("Cancelar", null)
                        .show()
                } else {
                    file = dest
                    save()
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ---------- buscar / ir pra linha ----------

    private fun showFindDialog() {
        val input = EditText(this).apply {
            setText(lastFindQuery)
            hint = "Texto pra buscar"
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle("Buscar no arquivo")
            .setView(input)
            .setPositiveButton("Buscar próximo") { _, _ ->
                val query = input.text.toString()
                if (query.isEmpty()) return@setPositiveButton
                if (query != lastFindQuery) {
                    lastFindQuery = query
                    lastFindIndex = -1
                }
                findNext(query)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun findNext(query: String) {
        val text = editor.text?.toString() ?: return
        val lowerText = text.lowercase(Locale.ROOT)
        val lowerQuery = query.lowercase(Locale.ROOT)
        var idx = lowerText.indexOf(lowerQuery, lastFindIndex + 1)
        if (idx < 0) idx = lowerText.indexOf(lowerQuery, 0)
        if (idx < 0) {
            Toast.makeText(this, "Não achei \"$query\"", Toast.LENGTH_SHORT).show()
            lastFindIndex = -1
            return
        }
        lastFindIndex = idx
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
            editor.scrollTo(editor.scrollX, y.coerceAtLeast(0))
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!modified) {
            super.onBackPressed()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Sair sem salvar?")
            .setMessage("\"${file.name}\" foi modificado e ainda não foi salvo.")
            .setPositiveButton("Salvar e sair") { _, _ ->
                save()
                finish()
            }
            .setNegativeButton("Sair sem salvar") { _, _ -> finish() }
            .setNeutralButton("Cancelar", null)
            .show()
    }
}
