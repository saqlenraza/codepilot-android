package com.example.agent

import org.xml.sax.InputSource
import org.xml.sax.SAXParseException
import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Pure Kotlin/JVM instant post-edit static verifier (<20ms).
 * Runs automatically after write_file / patch_file / multi_edit so the coding agent
 * catches broken syntax, missing relative HTML assets, duplicate IDs, and unbalanced
 * delimiters immediately without needing external compilers or shell tools.
 */
object WorkspaceStaticVerifier {

    fun verify(
        relativePath: String,
        content: String,
        workspaceFilePaths: Set<String> = emptySet()
    ): List<String> {
        val ext = relativePath.substringAfterLast('.', "").lowercase()
        if (content.isBlank()) return emptyList()
        return when (ext) {
            "json" -> verifyJson(relativePath, content)
            "xml", "svg", "xhtml" -> verifyXml(relativePath, content)
            "html", "htm" -> verifyHtml(relativePath, content, workspaceFilePaths)
            "js", "mjs", "cjs", "ts" -> verifyBalancedDelimiters(relativePath, content, allowLineComments = true, allowTemplateStrings = true, allowRegexLiterals = true, isJsx = false)
            "jsx", "tsx" -> verifyBalancedDelimiters(relativePath, content, allowLineComments = true, allowTemplateStrings = true, allowRegexLiterals = true, isJsx = true)
            "css", "scss" -> verifyBalancedDelimiters(relativePath, content, allowLineComments = (ext == "scss"), allowTemplateStrings = false, allowRegexLiterals = false, isJsx = false)
            else -> emptyList()
        }
    }

    private fun verifyJson(path: String, content: String): List<String> {
        val validator = StrictJsonValidator(content)
        val err = validator.validate()
        return if (err == null) emptyList() else listOf("JSON syntax error in $path: $err")
    }

    private class StrictJsonValidator(private val src: String) {
        private var pos = 0
        private var line = 1

        fun validate(): String? {
            return try {
                skipWs()
                if (pos >= src.length) return "empty JSON document"
                if (src[pos] != '{' && src[pos] != '[') {
                    return "line $line: JSON root must start with '{' or '['"
                }
                parseValue()
                skipWs()
                if (pos < src.length) {
                    "line $line: unexpected trailing character '${src[pos]}'"
                } else {
                    null
                }
            } catch (e: IllegalArgumentException) {
                e.message ?: "invalid JSON at line $line"
            }
        }

        private fun fail(msg: String): Nothing = throw IllegalArgumentException("line $line: $msg")

        private fun skipWs() {
            while (pos < src.length) {
                when (src[pos]) {
                    ' ', '\t', '\r' -> pos++
                    '\n' -> { line++; pos++ }
                    else -> return
                }
            }
        }

        private fun parseValue() {
            skipWs()
            if (pos >= src.length) fail("unexpected end of JSON")
            when (src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> expectLiteral("true")
                'f' -> expectLiteral("false")
                'n' -> expectLiteral("null")
                '-', in '0'..'9' -> parseNumber()
                else -> fail("unexpected character '${src[pos]}'")
            }
        }

        private fun parseObject() {
            pos++ // '{'
            skipWs()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return
            }
            while (true) {
                skipWs()
                if (pos >= src.length || src[pos] != '"') fail("expected double-quoted property name")
                parseString()
                skipWs()
                if (pos >= src.length || src[pos] != ':') fail("expected ':' after property name")
                pos++
                parseValue()
                skipWs()
                if (pos >= src.length) fail("unclosed object '{'")
                when (src[pos]) {
                    ',' -> {
                        pos++
                        skipWs()
                        if (pos < src.length && src[pos] == '}') fail("trailing comma before '}'")
                    }
                    '}' -> { pos++; return }
                    else -> fail("expected ',' or '}' in object")
                }
            }
        }

        private fun parseArray() {
            pos++ // '['
            skipWs()
            if (pos < src.length && src[pos] == ']') {
                pos++
                return
            }
            while (true) {
                parseValue()
                skipWs()
                if (pos >= src.length) fail("unclosed array '['")
                when (src[pos]) {
                    ',' -> {
                        pos++
                        skipWs()
                        if (pos < src.length && src[pos] == ']') fail("trailing comma before ']'")
                    }
                    ']' -> { pos++; return }
                    else -> fail("expected ',' or ']' in array")
                }
            }
        }

        private fun parseString() {
            pos++ // opening '"'
            while (pos < src.length) {
                val c = src[pos]
                when {
                    c == '"' -> { pos++; return }
                    c == '\\' -> {
                        pos++
                        if (pos >= src.length) fail("unterminated escape sequence")
                        when (src[pos]) {
                            '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> pos++
                            'u' -> {
                                pos++
                                repeat(4) {
                                    if (pos >= src.length || src[pos] !in "0123456789abcdefABCDEF") {
                                        fail("invalid unicode escape in string")
                                    }
                                    pos++
                                }
                            }
                            else -> fail("invalid escape '\\${src[pos]}' in string")
                        }
                    }
                    c.code < 0x20 -> fail("unescaped control character in string")
                    else -> pos++
                }
            }
            fail("unclosed string literal")
        }

        private fun parseNumber() {
            if (src[pos] == '-') pos++
            if (pos >= src.length || src[pos] !in '0'..'9') fail("invalid number")
            if (src[pos] == '0') {
                pos++
            } else {
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            if (pos < src.length && src[pos] == '.') {
                pos++
                if (pos >= src.length || src[pos] !in '0'..'9') fail("invalid decimal number")
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                if (pos >= src.length || src[pos] !in '0'..'9') fail("invalid exponent in number")
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
        }

        private fun expectLiteral(lit: String) {
            if (!src.startsWith(lit, pos)) fail("expected '$lit'")
            pos += lit.length
        }
    }

    private fun verifyXml(path: String, content: String): List<String> {
        return try {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                runCatching { isXIncludeAware = false }
                runCatching { isExpandEntityReferences = false }
                runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
                runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            }
            val builder = factory.newDocumentBuilder()
            builder.setErrorHandler(null)
            builder.parse(InputSource(StringReader(content)))
            emptyList()
        } catch (e: SAXParseException) {
            val msg = e.message.orEmpty()
            // Ignore DOCTYPE prohibition for legitimate SVG/XHTML doctypes
            if (msg.contains("DOCTYPE", ignoreCase = true)) {
                emptyList()
            } else {
                listOf("XML syntax error in $path at line ${e.lineNumber}, col ${e.columnNumber}: $msg")
            }
        } catch (e: UnsupportedOperationException) {
            // Android's XML parser may reject optional JAXP features; never report that as bad user XML
            emptyList()
        } catch (e: javax.xml.parsers.ParserConfigurationException) {
            emptyList()
        } catch (e: Exception) {
            val msg = e.message.orEmpty()
            if (msg.contains("DOCTYPE", ignoreCase = true) ||
                msg.contains("not supported", ignoreCase = true) ||
                msg.contains("not recognized", ignoreCase = true)
            ) {
                emptyList()
            } else {
                listOf("XML parse warning in $path: ${msg.ifBlank { "malformed XML" }}")
            }
        }
    }

    private fun verifyHtml(
        path: String,
        content: String,
        workspaceFilePaths: Set<String>
    ): List<String> {
        val warnings = mutableListOf<String>()

        // 1. Check balanced <script> and <style> open/close counts
        val scriptOpens = Regex("(?i)<script\\b[^>]*>").findAll(content).count { !it.value.trimEnd().endsWith("/>") }
        val scriptCloses = Regex("(?i)</script\\s*>").findAll(content).count()
        if (scriptOpens != scriptCloses) {
            warnings.add("HTML warning in $path: unbalanced <script> tags ($scriptOpens open vs $scriptCloses closing).")
        }

        val styleOpens = Regex("(?i)<style\\b[^>]*>").findAll(content).count { !it.value.trimEnd().endsWith("/>") }
        val styleCloses = Regex("(?i)</style\\s*>").findAll(content).count()
        if (styleOpens != styleCloses) {
            warnings.add("HTML warning in $path: unbalanced <style> tags ($styleOpens open vs $styleCloses closing).")
        }

        // Strip <script>...</script>, <style>...</style>, and HTML comments before inspecting DOM attributes
        val domOnly = content
            .replace(Regex("(?is)<!--.*?-->"), "")
            .replace(Regex("(?is)<script\\b[^>]*>.*?</script\\s*>"), "")
            .replace(Regex("(?is)<style\\b[^>]*>.*?</style\\s*>"), "")

        // 2. Duplicate element IDs
        val seenIds = mutableSetOf<String>()
        val duplicateIds = linkedSetOf<String>()
        Regex("""(?i)\bid\s*=\s*["']([^"'\s]+)["']""").findAll(domOnly).forEach { m ->
            val idVal = m.groupValues[1]
            if (!idVal.contains("\${") && !idVal.contains("{{")) {
                if (!seenIds.add(idVal)) duplicateIds.add(idVal)
            }
        }
        if (duplicateIds.isNotEmpty()) {
            warnings.add("HTML warning in $path: duplicate id attribute(s): ${duplicateIds.take(5).joinToString(", ")}.")
        }

        // 3. Verify local relative <script src>, <link href>, <img src> against workspace files
        if (workspaceFilePaths.isNotEmpty()) {
            val normalizedFiles = workspaceFilePaths.map { it.trimStart('/').replace('\\', '/') }.toSet()
            val htmlDir = path.replace('\\', '/').substringBeforeLast('/', "")
            val assetRefs = linkedSetOf<Pair<String, String>>() // tag -> rawRef

            Regex("""(?i)<script\b[^>]*\bsrc\s*=\s*["']([^"']+)["']""").findAll(content).forEach {
                assetRefs.add("script" to it.groupValues[1].trim())
            }
            Regex("""(?i)<link\b[^>]*\bhref\s*=\s*["']([^"']+)["']""").findAll(domOnly).forEach { match ->
                val fullTag = match.value.lowercase()
                // Skip preconnect/dns-prefetch/canonical/icon optional links if external or missing
                if (!fullTag.contains("preconnect") && !fullTag.contains("dns-prefetch") && !fullTag.contains("canonical")) {
                    assetRefs.add("link" to match.groupValues[1].trim())
                }
            }
            Regex("""(?i)<img\b[^>]*\bsrc\s*=\s*["']([^"']+)["']""").findAll(domOnly).forEach {
                assetRefs.add("img" to it.groupValues[1].trim())
            }

            for ((tag, rawRef) in assetRefs) {
                if (rawRef.isEmpty()) continue
                val lower = rawRef.lowercase()
                if (lower.startsWith("http://") || lower.startsWith("https://") ||
                    lower.startsWith("//") || lower.startsWith("data:") ||
                    lower.startsWith("blob:") || lower.startsWith("mailto:") ||
                    lower.startsWith("#") || rawRef.contains("\${") || rawRef.contains("{{")
                ) continue

                val cleanRef = rawRef.substringBefore('?').substringBefore('#').trim()
                if (cleanRef.isEmpty()) continue
                val resolved = resolveRelative(htmlDir, cleanRef)
                if (resolved != null && resolved !in normalizedFiles && cleanRef.trimStart('/') !in normalizedFiles) {
                    // Skip favicon.ico noise
                    if (!resolved.endsWith("favicon.ico", ignoreCase = true)) {
                        warnings.add("HTML asset check in $path: <$tag> references '$rawRef' (resolved: '$resolved'), which does not exist in the workspace yet.")
                    }
                }
            }
        }

        return warnings.take(6)
    }

    private fun resolveRelative(baseDir: String, ref: String): String? {
        val raw = if (ref.startsWith("/")) {
            ref.trimStart('/')
        } else if (baseDir.isEmpty()) {
            ref
        } else {
            "$baseDir/$ref"
        }
        val stack = ArrayDeque<String>()
        for (part in raw.replace('\\', '/').split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (stack.isNotEmpty()) stack.removeLast() else return null
                else -> stack.addLast(part)
            }
        }
        return stack.joinToString("/")
    }

    private fun verifyBalancedDelimiters(
        path: String,
        content: String,
        allowLineComments: Boolean,
        allowTemplateStrings: Boolean,
        allowRegexLiterals: Boolean,
        isJsx: Boolean = false
    ): List<String> {
        val stack = ArrayDeque<Pair<Char, Int>>() // opener -> 1-based line
        var line = 1
        var i = 0
        val n = content.length
        var lastSignificantChar = '\n'
        var lastWord = StringBuilder()

        fun canStartRegex(): Boolean {
            if (!allowRegexLiterals) return false
            if (isJsx && (lastSignificantChar == '<' || lastSignificantChar == '>')) return false
            if (isJsx && i + 1 < n && content[i + 1] == '>') return false
            val w = lastWord.toString()
            if (w in setOf("return", "case", "throw", "in", "of", "typeof", "void", "delete", "await", "yield", "new")) {
                return true
            }
            return lastSignificantChar in setOf('\n', '(', '[', '{', ',', ';', ':', '=', '!', '&', '|', '?', '+', '-', '*', '%', '^', '~', '<', '>')
        }

        while (i < n) {
            val c = content[i]
            if (c == '\n') {
                line++
                i++
                continue
            }

            // Line comment //
            if (allowLineComments && c == '/' && i + 1 < n && content[i + 1] == '/') {
                i += 2
                while (i < n && content[i] != '\n') i++
                continue
            }

            // Block comment /* ... */
            if (c == '/' && i + 1 < n && content[i + 1] == '*') {
                val startLine = line
                i += 2
                var closed = false
                while (i + 1 < n) {
                    if (content[i] == '\n') line++
                    if (content[i] == '*' && content[i + 1] == '/') {
                        i += 2
                        closed = true
                        break
                    }
                    i++
                }
                if (!closed) {
                    return listOf("Syntax warning in $path: unclosed block comment '/*' starting at line $startLine.")
                }
                continue
            }

            // Single or double quoted string
            if (c == '\'' || c == '"') {
                // In JSX/TSX text nodes, English apostrophes like "Don't", "Let's", "users'"
                // are plain prose rather than JS string delimiters.
                if (isJsx && c == '\'' && i > 0 && content[i - 1].isLetter()) {
                    i++
                    continue
                }
                val quote = c
                val startLine = line
                val quoteStartIdx = i
                i++
                var closed = false
                while (i < n) {
                    val ch = content[i]
                    if (ch == '\\') {
                        i += 2
                        continue
                    }
                    if (ch == '\n') {
                        // Unescaped newline inside single/double string in JS/CSS
                        line++
                        break
                    }
                    if (ch == quote) {
                        i++
                        closed = true
                        break
                    }
                    i++
                }
                if (!closed) {
                    val exprContextOp = lastSignificantChar in setOf(
                        '=', '(', '[', '{', ',', ';', ':', '?', '!', '&', '|', '+', '-', '*', '/', '%'
                    )
                    val exprKeyword = lastWord.toString() in setOf(
                        "return", "case", "throw", "import", "from", "export", "in", "of", "typeof", "new"
                    )
                    if (isJsx && quote == '\'' && !exprContextOp && !exprKeyword) {
                        // Treat stray apostrophe in JSX prose (e.g., <p>'90s hits</p>) as text punctuation.
                        i = quoteStartIdx + 1
                        line = startLine
                        continue
                    }
                    return listOf("Syntax warning in $path: unclosed string literal ($quote) at line $startLine.")
                }
                lastSignificantChar = quote
                lastWord.clear()
                continue
            }

            // JS Template literal `...` (skips static chars, tracks ${...} nested expressions)
            if (allowTemplateStrings && c == '`') {
                val startLine = line
                i++
                var closed = false
                while (i < n) {
                    val ch = content[i]
                    if (ch == '\\') {
                        if (i + 1 < n && content[i + 1] == '\n') line++
                        i += 2
                        continue
                    }
                    if (ch == '\n') {
                        line++
                        i++
                        continue
                    }
                    if (ch == '$' && i + 1 < n && content[i + 1] == '{') {
                        // Skip balanced ${...} expression inside template literal
                        i += 2
                        var exprDepth = 1
                        while (i < n && exprDepth > 0) {
                            val ec = content[i]
                            if (ec == '\n') line++
                            else if (ec == '\\') {
                                i += 2
                                continue
                            } else if (ec == '\'' || ec == '"') {
                                val q = ec
                                i++
                                while (i < n && content[i] != q && content[i] != '\n') {
                                    if (content[i] == '\\') i++
                                    i++
                                }
                            } else if (ec == '{') exprDepth++
                            else if (ec == '}') exprDepth--
                            i++
                        }
                        continue
                    }
                    if (ch == '`') {
                        i++
                        closed = true
                        break
                    }
                    i++
                }
                if (!closed) {
                    return listOf("Syntax warning in $path: unclosed template literal (`) starting at line $startLine.")
                }
                lastSignificantChar = '`'
                lastWord.clear()
                continue
            }

            // JS Regex literal /pattern/flags
            if (allowRegexLiterals && c == '/' && canStartRegex()) {
                var j = i + 1
                var inCharClass = false
                var closedRegex = false
                while (j < n && content[j] != '\n') {
                    val rc = content[j]
                    if (rc == '\\') {
                        j += 2
                        continue
                    }
                    if (rc == '[') inCharClass = true
                    else if (rc == ']') inCharClass = false
                    else if (rc == '/' && !inCharClass) {
                        closedRegex = true
                        j++
                        while (j < n && content[j].isLetter()) j++
                        break
                    }
                    j++
                }
                if (closedRegex) {
                    i = j
                    lastSignificantChar = '/'
                    lastWord.clear()
                    continue
                }
            }

            when (c) {
                '{', '(', '[' -> {
                    stack.addLast(c to line)
                    lastSignificantChar = c
                    lastWord.clear()
                }
                '}', ')', ']' -> {
                    val expected = when (c) {
                        '}' -> '{'
                        ')' -> '('
                        else -> '['
                    }
                    val top = stack.lastOrNull()
                    if (top == null) {
                        return listOf("Syntax warning in $path at line $line: unexpected closing '$c' with no matching '$expected'.")
                    }
                    if (top.first != expected) {
                        return listOf("Syntax warning in $path at line $line: mismatched closing '$c' (expected match for '${top.first}' opened at line ${top.second}).")
                    }
                    stack.removeLast()
                    lastSignificantChar = c
                    lastWord.clear()
                }
                else -> {
                    if (!c.isWhitespace()) {
                        lastSignificantChar = c
                        if (c.isLetterOrDigit() || c == '_' || c == '$') {
                            if (lastWord.length < 16) lastWord.append(c)
                        } else {
                            lastWord.clear()
                        }
                    }
                }
            }
            i++
        }

        if (stack.isNotEmpty()) {
            val unclosed = stack.last()
            return listOf("Syntax warning in $path: unclosed '${unclosed.first}' opened at line ${unclosed.second}.")
        }
        return emptyList()
    }
}
