package com.benny.dustfiles

import android.graphics.Color
import android.text.Editable
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import java.util.regex.Pattern

/** Destaque de sintaxe rico do editor de código, via spans. */
object Highlighter {

    private val COLOR_KEYWORD = Color.parseColor("#F472B6")   // rosa
    private val COLOR_STRING = Color.parseColor("#FDE68A")    // amarelo suave
    private val COLOR_COMMENT = Color.parseColor("#7C93B8")   // azul-acinzentado
    private val COLOR_NUMBER = Color.parseColor("#FBBF24")    // âmbar
    private val COLOR_FUNCTION = Color.parseColor("#4ADE80")  // verde
    private val COLOR_PROPERTY = Color.parseColor("#22D3EE")  // ciano
    private val COLOR_CONSTANT = Color.parseColor("#C084FC")  // roxo

    private val KEYWORDS = listOf(
        "const", "let", "var", "function", "return", "if", "else", "for", "while",
        "do", "switch", "case", "break", "continue", "new", "class", "extends",
        "import", "from", "export", "default", "async", "await", "try", "catch",
        "finally", "throw", "typeof", "instanceof", "in", "of", "delete", "yield",
        "def", "print", "public", "private", "protected", "static", "void",
        "int", "fun", "val", "when", "object", "package", "echo", "fi", "then"
    ).joinToString("|")

    private val CONSTANTS = "this|null|undefined|true|false|None|True|False|require|module|exports|process|console|global"

    // ordem importa: comentário e string primeiro pra não pintar dentro deles
    private val PATTERN: Pattern = Pattern.compile(
        "(//[^\\n]*|/\\*[\\s\\S]*?\\*/|#[^\\n]*)" +                       // 1 comentário
            "|(\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|`(?:\\\\.|[^`\\\\])*`)" + // 2 string
            "|\\b($KEYWORDS)\\b" +                                       // 3 keyword
            "|\\b($CONSTANTS)\\b" +                                      // 4 constante
            "|([A-Za-z_\$][A-Za-z0-9_\$]*)(?=\\s*\\()" +                 // 5 função
            "|(?<=\\.)([A-Za-z_\$][A-Za-z0-9_\$]*)" +                    // 6 propriedade
            "|\\b(\\d+(?:\\.\\d+)?)\\b"                                  // 7 número
    )

    private val JSON_KEY: Pattern = Pattern.compile("\"([^\"]+)\"\\s*:")

    fun highlight(editable: Editable, isJson: Boolean) {
        highlightRange(editable, isJson, 0, editable.length)
    }

    /**
     * Destaca só a faixa [from, to), expandida pra limites de linha e com
     * margem extra pra comentário/string multilinha não quebrar feio.
     * Limitação aceita: um /* */ gigante que começa muito antes da faixa
     * pode pintar errado dentro dela até a próxima edição/rolagem perto
     * do início dele — trocar isso exigiria varrer o arquivo inteiro,
     * que é justamente o que trava código gigante.
     */
    fun highlightRange(editable: Editable, isJson: Boolean, from: Int, to: Int) {
        val length = editable.length
        if (length == 0) return
        var start = from.coerceIn(0, length)
        var end = to.coerceIn(start, length)
        // margem pra pegar início de string/comentário multilinha próximo
        start = (start - RANGE_MARGIN).coerceAtLeast(0)
        end = (end + RANGE_MARGIN).coerceAtMost(length)
        // expandir pra limites de linha
        while (start > 0 && editable[start - 1] != '\n') start--
        while (end < length && editable[end] != '\n') end++

        val old = editable.getSpans(start, end, ForegroundColorSpan::class.java)
        for (span in old) {
            // só remove span que começa dentro da faixa; span que vem de
            // fora (ex.: comentário gigante) fica, pra não apagar cor boa
            if (editable.getSpanStart(span) >= start) editable.removeSpan(span)
        }

        val text = editable.subSequence(start, end).toString()
        val matcher = PATTERN.matcher(text)
        while (matcher.find()) {
            val color = when {
                matcher.group(1) != null -> COLOR_COMMENT
                matcher.group(2) != null -> COLOR_STRING
                matcher.group(3) != null -> COLOR_KEYWORD
                matcher.group(4) != null -> COLOR_CONSTANT
                matcher.group(5) != null -> COLOR_FUNCTION
                matcher.group(6) != null -> COLOR_PROPERTY
                else -> COLOR_NUMBER
            }
            editable.setSpan(
                ForegroundColorSpan(color),
                start + matcher.start(), start + matcher.end(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        if (isJson) {
            val km = JSON_KEY.matcher(text)
            while (km.find()) {
                editable.setSpan(
                    ForegroundColorSpan(COLOR_PROPERTY),
                    start + km.start(), start + km.start() + km.group(1)!!.length + 2,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        }
    }

    private const val RANGE_MARGIN = 2_000
}
