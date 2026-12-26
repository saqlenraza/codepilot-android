package com.example.editor

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import com.example.ui.theme.SyntaxColors

enum class CodeLanguage(val displayName: String, val extensions: Set<String>) {
    JAVASCRIPT("JavaScript", setOf("js", "mjs", "cjs", "jsx")),
    TYPESCRIPT("TypeScript", setOf("ts", "tsx")),
    HTML("HTML", setOf("html", "htm")),
    CSS("CSS", setOf("css", "scss")),
    PYTHON("Python", setOf("py")),
    JAVA("Java", setOf("java")),
    KOTLIN("Kotlin", setOf("kt", "kts")),
    JSON("JSON", setOf("json")),
    YAML("YAML", setOf("yaml", "yml")),
    MARKDOWN("Markdown", setOf("md", "markdown")),
    XML("XML", setOf("xml", "svg")),
    SHELL("Shell", setOf("sh", "bash", "zsh")),
    SQL("SQL", setOf("sql")),
    PLAIN("Plain Text", emptySet());

    companion object {
        fun fromPath(path: String): CodeLanguage {
            val ext = path.substringAfterLast('.', "").lowercase()
            return entries.firstOrNull { ext in it.extensions } ?: PLAIN
        }
    }
}

/**
 * Native Kotlin syntax highlighter and keyword completion engine supporting all 13 target languages.
 */
object SyntaxHighlighter {

    private val keywordsByLang: Map<CodeLanguage, Set<String>> = mapOf(
        CodeLanguage.KOTLIN to setOf(
            "package", "import", "class", "interface", "object", "fun", "val", "var", "if", "else",
            "when", "for", "while", "do", "return", "try", "catch", "finally", "throw", "data",
            "sealed", "enum", "override", "suspend", "private", "public", "internal", "protected",
            "companion", "null", "true", "false", "is", "in", "as", "by", "this", "super", "init"
        ),
        CodeLanguage.JAVA to setOf(
            "package", "import", "class", "interface", "enum", "public", "private", "protected",
            "static", "final", "void", "return", "if", "else", "switch", "case", "for", "while",
            "try", "catch", "finally", "new", "extends", "implements", "throws", "throw", "this",
            "super", "null", "true", "false", "boolean", "int", "long", "double", "String"
        ),
        CodeLanguage.JAVASCRIPT to setOf(
            "const", "let", "var", "function", "return", "if", "else", "for", "while", "switch",
            "case", "break", "continue", "class", "extends", "new", "import", "export", "default",
            "from", "async", "await", "try", "catch", "finally", "throw", "true", "false", "null",
            "undefined", "typeof", "this", "document", "window", "console"
        ),
        CodeLanguage.TYPESCRIPT to setOf(
            "const", "let", "var", "function", "return", "if", "else", "for", "while", "switch",
            "case", "class", "interface", "type", "enum", "implements", "extends", "import", "export",
            "default", "from", "async", "await", "try", "catch", "public", "private", "readonly",
            "string", "number", "boolean", "void", "any", "unknown", "never", "true", "false", "null"
        ),
        CodeLanguage.PYTHON to setOf(
            "def", "class", "return", "if", "elif", "else", "for", "while", "in", "not", "and", "or",
            "import", "from", "as", "try", "except", "finally", "with", "yield", "lambda", "pass",
            "break", "continue", "async", "await", "True", "False", "None", "self", "print", "raise"
        ),
        CodeLanguage.SQL to setOf(
            "SELECT", "FROM", "WHERE", "INSERT", "INTO", "VALUES", "UPDATE", "SET", "DELETE",
            "CREATE", "TABLE", "ALTER", "DROP", "JOIN", "LEFT", "RIGHT", "INNER", "ON", "GROUP",
            "BY", "ORDER", "ASC", "DESC", "LIMIT", "AND", "OR", "NOT", "NULL", "PRIMARY", "KEY"
        ),
        CodeLanguage.SHELL to setOf(
            "if", "then", "else", "elif", "fi", "for", "do", "done", "while", "case", "esac",
            "function", "export", "local", "echo", "exit", "return", "cd", "ls", "grep", "git", "npm"
        ),
        CodeLanguage.CSS to setOf(
            "display", "flex", "grid", "color", "background", "margin", "padding", "border", "width",
            "height", "position", "font-family", "font-size", "border-radius", "@media", "@keyframes"
        ),
        CodeLanguage.YAML to setOf("true", "false", "null", "yes", "no")
    )

    private val numberRegex = Regex("""\b\d+(\.\d+)?\b""")
    private val stringRegex = Regex("""("([^"\\]|\\.)*"|'([^'\\]|\\.)*'|`([^`\\]|\\.)*`)""")
    private val tagRegex = Regex("""</?[A-Za-z][A-Za-z0-9\-:]*\b|/?>""")
    private val commentRegexSlash = Regex("""//.*|/\*[\s\S]*?\*/""")
    private val commentRegexHash = Regex("""#.*""")
    private val commentRegexSql = Regex("""--.*""")
    private val wordRegex = Regex("""\b[A-Za-z_@][A-Za-z0-9_\-]*\b""")
    private val jsonKeyRegex = Regex(""""([^"\\]|\\.)*"\s*:""")

    fun highlight(code: String, language: CodeLanguage, colors: SyntaxColors): AnnotatedString {
        if (code.length > 60_000) return AnnotatedString(code)
        return buildAnnotatedString {
            append(code)
            val keywords = keywordsByLang[language].orEmpty()

            // Numbers
            numberRegex.findAll(code).forEach {
                addStyle(SpanStyle(color = colors.number), it.range.first, it.range.last + 1)
            }

            // Keywords & types
            if (keywords.isNotEmpty()) {
                wordRegex.findAll(code).forEach { match ->
                    val word = match.value
                    val isMatch = if (language == CodeLanguage.SQL) {
                        word.uppercase() in keywords
                    } else {
                        word in keywords
                    }
                    if (isMatch) {
                        addStyle(
                            SpanStyle(color = colors.keyword, fontWeight = FontWeight.SemiBold),
                            match.range.first,
                            match.range.last + 1
                        )
                    } else if (word.first().isUpperCase() && word.length > 1 && language in setOf(
                            CodeLanguage.KOTLIN, CodeLanguage.JAVA, CodeLanguage.TYPESCRIPT
                        )
                    ) {
                        addStyle(SpanStyle(color = colors.type), match.range.first, match.range.last + 1)
                    }
                }
            }

            // HTML / XML tags
            if (language == CodeLanguage.HTML || language == CodeLanguage.XML || language == CodeLanguage.TYPESCRIPT || language == CodeLanguage.JAVASCRIPT) {
                tagRegex.findAll(code).forEach {
                    addStyle(SpanStyle(color = colors.tag), it.range.first, it.range.last + 1)
                }
            }

            // Markdown headings
            if (language == CodeLanguage.MARKDOWN) {
                Regex("""^#{1,6}\s+.*$""", RegexOption.MULTILINE).findAll(code).forEach {
                    addStyle(SpanStyle(color = colors.keyword, fontWeight = FontWeight.Bold), it.range.first, it.range.last + 1)
                }
            }

            // Strings
            stringRegex.findAll(code).forEach {
                addStyle(SpanStyle(color = colors.string), it.range.first, it.range.last + 1)
            }

            // JSON keys override string color for clarity
            if (language == CodeLanguage.JSON) {
                jsonKeyRegex.findAll(code).forEach {
                    addStyle(SpanStyle(color = colors.type, fontWeight = FontWeight.Medium), it.range.first, it.range.last)
                }
            }

            // Comments (applied last so they win over nested tokens)
            val commentPattern = when (language) {
                CodeLanguage.PYTHON, CodeLanguage.YAML, CodeLanguage.SHELL -> commentRegexHash
                CodeLanguage.SQL -> commentRegexSql
                CodeLanguage.HTML, CodeLanguage.XML -> Regex("""<!--[\s\S]*?-->""")
                else -> commentRegexSlash
            }
            commentPattern.findAll(code).forEach {
                addStyle(SpanStyle(color = colors.comment, fontStyle = FontStyle.Italic), it.range.first, it.range.last + 1)
            }
        }
    }

    fun completionsFor(language: CodeLanguage, prefix: String, documentText: String): List<String> {
        val clean = prefix.trim()
        val keywords = keywordsByLang[language].orEmpty()
        val docSymbols = wordRegex.findAll(documentText)
            .map { it.value }
            .filter { it.length >= 3 }
            .distinct()
            .take(80)
            .toList()
        val pool = (keywords + docSymbols).distinct()
        return if (clean.isEmpty()) {
            pool.take(8)
        } else {
            pool.filter { it.startsWith(clean, ignoreCase = true) && it != clean }.take(8)
        }
    }
}
