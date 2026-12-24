package com.benny.dustfiles

import android.graphics.Color
import android.text.Editable
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import java.util.regex.Pattern

/** Destaque de sintaxe básico pra JS/JSON e afins, via spans. */
object Highlighter {

    private val COLOR_KEYWORD = Color.parseColor("#C084FC")
    private val COLOR_STRING = Color.parseColor("#86EFAC")
    private val COLOR_COMMENT = Color.parseColor("#64748B")
    private val COLOR_NUMBER = Color.parseColor("#FBBF24")
    private val COLOR_KEY = Color.parseColor("#38BDF8")

    private val KEYWORDS = listOf(
        "const", "let", "var", "function", "return", "if", "else", "for", "while",
        "do", "switch", "case", "break", "continue", "new", "class", "extends",
        "import", "from", "export", "default", "async", "await", "try", "catch",
        "finally", "throw", "typeof", "instanceof", "in", "of", "this", "null",
        "undefined", "true", "false", "require", "module", "exports", "def",
        "print", "None", "True", "False", "public", "private", "static", "void",
        "int", "fun", "val", "when", "object", "package"
    ).joinToString("|")

    // ordem importa: comentário e string primeiro pra não pintar dentro deles
    private val PATTERN: Pattern = Pattern.compile(
        "(//[^\\n]*|/\\*[\\s\\S]*?\\*/|#[^\\n]*)" +          // 1 comentário
            "|(\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|`(?:\\\\.|[^`\\\\])*`)" + // 2 string
            "|\\b($KEYWORDS)\\b" +                              // 3 keyword
            "|\\b(\\d+(?:\\.\\d+)?)\\b"                         // 4 número
    )

    private val JSON_KEY: Pattern = Pattern.compile("\"([^\"]+)\"\\s*:")

    fun highlight(editable: Editable, isJson: Boolean) {
        // remove spans antigos
        val old = editable.getSpans(0, editable.length, ForegroundColorSpan::class.java)
        for (span in old) editable.removeSpan(span)

        val text = editable.toString()
        val matcher = PATTERN.matcher(text)
        while (matcher.find()) {
            val color = when {
                matcher.group(1) != null -> COLOR_COMMENT
                matcher.group(2) != null -> COLOR_STRING
                matcher.group(3) != null -> COLOR_KEYWORD
                else -> COLOR_NUMBER
            }
            editable.setSpan(
                ForegroundColorSpan(color),
                matcher.start(), matcher.end(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        if (isJson) {
            val km = JSON_KEY.matcher(text)
            while (km.find()) {
                editable.setSpan(
                    ForegroundColorSpan(COLOR_KEY),
                    km.start(), km.start() + km.group(1)!!.length + 2,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        }
    }
}
