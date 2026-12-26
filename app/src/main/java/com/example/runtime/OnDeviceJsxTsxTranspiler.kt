package com.example.runtime

import org.json.JSONObject
import java.io.File

/**
 * Pure-Kotlin, zero-native-dependency on-device transpiler for Live Preview.
 * Enables React + TypeScript + JSX/TSX projects (including Vite-style starters) to render
 * directly inside Android WebView without desktop ELF binaries like esbuild or rollup.
 *
 * Capabilities:
 * - Injects a clean ES Module `<script type="importmap">` + CSS loader shim into `index.html`
 *   when serving module projects that use React/TSX/JSX.
 * - Transforms CSS side-effect imports (`import './styles.css'`) into live `<link>` injection.
 * - Strips TypeScript interfaces, type aliases, `import type`, type annotations, generics on
 *   function calls/declarations, and `as Type` assertions outside string literals & comments.
 * - Compiles JSX elements (`<Tag a="1" b={x}>...</Tag>`), self-closing tags, fragments (`<>...</>`),
 *   and spread props (`{...props}`) into `React.createElement(...)` calls.
 */
object OnDeviceJsxTsxTranspiler {

    private val CSS_IMPORT_REGEX = Regex(
        """(?m)^[ \t]*import[ \t]+['"]([^'"]+\.css)['"][ \t]*;?[ \t]*$"""
    )
    private val IMPORT_TYPE_REGEX = Regex(
        """(?m)^[ \t]*import[ \t]+type[ \t]+[\s\S]*?from[ \t]+['"][^'"]+['"][ \t]*;?[ \t]*$"""
    )
    private val EXPORT_TYPE_REGEX = Regex(
        """(?m)^[ \t]*export[ \t]+type[ \t]+\{[^}]*\}(?:[ \t]+from[ \t]+['"][^'"]+['"])?[ \t]*;?[ \t]*$"""
    )
    private val INLINE_TYPE_SPECIFIER_REGEX = Regex(
        """\btype\s+([A-Za-z_$][A-Za-z0-9_$]*(?:\s+as\s+[A-Za-z_$][A-Za-z0-9_$]*)?)\s*,?"""
    )
    private val HAS_REACT_IMPORT_REGEX = Regex(
        """(?m)^\s*import\s+(?:React\b|\*\s+as\s+React\b)"""
    )
    private val MODULE_TSX_SCRIPT_REGEX = Regex(
        """(?i)<script\b[^>]*type\s*=\s*['"]module['"][^>]*src\s*=\s*['"][^'"]+\.(?:tsx|jsx|ts)['"]"""
    )

    fun needsTranspilation(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return ext == "tsx" || ext == "jsx" || ext == "ts"
    }

    /**
     * Enhances an HTML entry document with an `<script type="importmap">` and CSS loader helper
     * whenever the project uses ES module `.tsx`/`.jsx`/`.ts` scripts or has a React `package.json`.
     */
    fun enhanceHtmlForModulePreview(html: String, projectRoot: File): String {
        val pkgFile = File(projectRoot, "package.json")
        val hasTsxScript = MODULE_TSX_SCRIPT_REGEX.containsMatchIn(html)
        val pkgDeps = if (pkgFile.exists() && pkgFile.isFile) parsePackageDependencies(pkgFile) else emptyMap()
        val usesReact = "react" in pkgDeps || "react-dom" in pkgDeps
        if (!hasTsxScript && !usesReact) return html

        val sb = StringBuilder()
        val hasImportMap = html.contains("type=\"importmap\"", ignoreCase = true) ||
            html.contains("type='importmap'", ignoreCase = true)

        if (!hasImportMap) {
            val importsObj = buildImportMapEntries(pkgDeps)
            sb.appendLine("  <script type=\"importmap\">")
            sb.appendLine(JSONObject().put("imports", importsObj).toString(2).replace("\\/", "/"))
            sb.appendLine("  </script>")
        }

        if (!html.contains("__cpLoadCss")) {
            sb.appendLine(
                """  <script>
window.__cpLoadCss = function(href, baseUrl) {
  try {
    var resolved = baseUrl ? new URL(href, baseUrl).href : href;
    if (document.querySelector('link[data-cp-css="' + resolved + '"]')) return;
    var link = document.createElement('link');
    link.rel = 'stylesheet';
    link.href = resolved;
    link.setAttribute('data-cp-css', resolved);
    document.head.appendChild(link);
  } catch (e) {
    console.warn('[CodePilot Preview] CSS load failed:', href, e);
  }
};
if (!window.__cpErrorOverlayInstalled) {
  window.__cpErrorOverlayInstalled = true;
  function showPreviewErr(kind, msg) {
    if (document.getElementById('__cp_err_overlay')) {
      var pre = document.getElementById('__cp_err_pre');
      if (pre) pre.textContent += '\n\n[' + kind + '] ' + msg;
      return;
    }
    var box = document.createElement('div');
    box.id = '__cp_err_overlay';
    box.style.cssText = 'position:fixed;inset:12px;z-index:2147483647;background:#1b1114;color:#ffd9de;border:1px solid #ff6b81;border-radius:12px;padding:16px;font-family:monospace;font-size:12px;overflow:auto;box-shadow:0 12px 32px rgba(0,0,0,0.5)';
    var hdr = document.createElement('div');
    hdr.style.cssText = 'display:flex;justify-content:space-between;align-items:center;margin-bottom:10px;font-weight:bold;color:#ff8fa3';
    hdr.textContent = 'Live Preview Error';
    var btn = document.createElement('button');
    btn.textContent = 'Dismiss';
    btn.style.cssText = 'background:#3a1f26;color:#fff;border:1px solid #ff6b81;border-radius:6px;padding:4px 10px;cursor:pointer';
    btn.onclick = function() { box.remove(); };
    hdr.appendChild(btn);
    var pre = document.createElement('pre');
    pre.id = '__cp_err_pre';
    pre.style.cssText = 'margin:0;white-space:pre-wrap;word-break:break-word;line-height:1.45';
    pre.textContent = '[' + kind + '] ' + msg;
    box.appendChild(hdr);
    box.appendChild(pre);
    (document.body || document.documentElement).appendChild(box);
  }
  window.addEventListener('error', function(ev) {
    showPreviewErr('Runtime', (ev && ev.message) ? ev.message + (ev.filename ? ' (' + ev.filename + ':' + ev.lineno + ')' : '') : String(ev));
  });
  window.addEventListener('unhandledrejection', function(ev) {
    var reason = ev && ev.reason;
    showPreviewErr('Promise', (reason && reason.stack) ? reason.stack : String(reason));
  });
}
</script>"""
            )
        }

        val injection = sb.toString()
        if (injection.isBlank()) return html

        val headCloseIdx = html.indexOf("</head>", ignoreCase = true)
        return if (headCloseIdx >= 0) {
            html.substring(0, headCloseIdx) + "\n" + injection + html.substring(headCloseIdx)
        } else {
            injection + "\n" + html
        }
    }

    private fun parsePackageDependencies(pkgFile: File): Map<String, String> {
        return runCatching {
            val root = JSONObject(pkgFile.readText())
            val map = LinkedHashMap<String, String>()
            val deps = root.optJSONObject("dependencies")
            if (deps != null) {
                val keys = deps.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = deps.optString(k).trim().trimStart('^', '~', '>', '=', '<', ' ')
                    map[k] = v.ifBlank { "latest" }
                }
            }
            map
        }.getOrDefault(emptyMap())
    }

    private fun buildImportMapEntries(pkgDeps: Map<String, String>): JSONObject {
        val reactVer = pkgDeps["react"]?.takeIf { it.firstOrNull()?.isDigit() == true } ?: "18.3.1"
        val imports = JSONObject()
        imports.put("react", "https://esm.sh/react@$reactVer")
        imports.put("react/jsx-runtime", "https://esm.sh/react@$reactVer/jsx-runtime")
        imports.put("react-dom", "https://esm.sh/react-dom@$reactVer?deps=react@$reactVer")
        imports.put("react-dom/client", "https://esm.sh/react-dom@$reactVer/client?deps=react@$reactVer")

        for ((pkg, ver) in pkgDeps) {
            if (pkg == "react" || pkg == "react-dom") continue
            val cleanVer = if (ver.firstOrNull()?.isDigit() == true) "@$ver" else ""
            val depQuery = if (pkg.startsWith("lucide") || pkg.contains("react") || pkg == "framer-motion") {
                "?deps=react@$reactVer,react-dom@$reactVer"
            } else {
                ""
            }
            imports.put(pkg, "https://esm.sh/$pkg$cleanVer$depQuery")
        }
        return imports
    }

    /**
     * Transpiles a `.tsx`, `.jsx`, or `.ts` module into standard browser-runnable ES module JavaScript.
     */
    fun transpileModule(source: String, fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val isTs = ext == "ts" || ext == "tsx"
        val isJsx = ext == "jsx" || ext == "tsx"

        var code = source.replace("\r\n", "\n")

        // 1. Rewrite CSS side-effect imports to live <link> loader
        code = CSS_IMPORT_REGEX.replace(code) { m ->
            val href = m.groupValues[1].replace("'", "\\'")
            "window.__cpLoadCss && window.__cpLoadCss('$href', import.meta.url);"
        }

        // 2. Rewrite Vite's import.meta.env references outside strings & comments
        code = transformNonStringCode(code, protectImportsAndExports = false) { segment ->
            segment.replace("import.meta.env", "({ MODE: 'development', DEV: true, PROD: false, BASE_URL: '/' })")
        }

        // 3. Strip TypeScript-only syntax when .ts or .tsx
        if (isTs) {
            code = stripTypeScript(code)
        }

        // 4. Compile JSX syntax when .jsx or .tsx
        var compiledJsx = false
        if (isJsx) {
            val transformed = compileJsx(code)
            if (transformed != code) {
                compiledJsx = true
                code = transformed
            }
        }

        // 5. Ensure React is in scope for React.createElement / React.Fragment calls
        if (compiledJsx && !HAS_REACT_IMPORT_REGEX.containsMatchIn(code)) {
            code = "import React from 'react';\n" + code
        }

        return code
    }

    internal fun stripTypeScript(input: String): String {
        var code = IMPORT_TYPE_REGEX.replace(input, "")
        code = EXPORT_TYPE_REGEX.replace(code, "")

        // Strip inline `import { type Foo, Bar }` -> `import { Bar }`
        code = Regex("""(?m)^(import\s+\{)([^}]+)(\}\s+from\s+['"][^'"]+['"])""").replace(code) { m ->
            val cleaned = INLINE_TYPE_SPECIFIER_REGEX.replace(m.groupValues[2], "")
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString(", ")
            if (cleaned.isEmpty()) "" else "${m.groupValues[1]} $cleaned ${m.groupValues[3]}"
        }

        // Remove `interface Name { ... }` and `export interface Name { ... }` blocks (brace-balanced)
        code = stripInterfaceAndTypeDeclarations(code)

        // Strip parameter type annotations inside function/arrow parameter lists: `(a: string, b?: number)`
        code = stripParameterAndReturnTypes(code)

        // Apply remaining TypeScript regex transforms ONLY outside strings, comments, and import/export aliases
        code = transformNonStringCode(code, protectImportsAndExports = true) { masked ->
            var s = masked
            // Strip nested generic type arguments on hooks, constructors, and helper calls
            // e.g. useState<Record<string, User[]>>({}) -> useState({})
            s = stripNestedCallGenerics(s)

            // Strip React.FC<Props> / FC<Props> variable type annotations (supports nested generics)
            s = Regex("""(?m)\b(const|let|var)\s+([A-Za-z_$][A-Za-z0-9_$]*)\s*:\s*(?:React\.)?(?:FC|FunctionComponent)(?:<[^>\n]+>)?\s*=""")
                .replace(s, "$1 $2 =")

            // Strip typed variable declarations: `const x: string = ...` or `let items: Foo[] = ...`
            // Avoid matching optional chaining `?.` or ternary `? :`
            s = Regex("""(?m)\b(const|let|var)\s+([A-Za-z_$][A-Za-z0-9_$]*)\s*:\s*[A-Za-z_$][A-Za-z0-9_$.\[\]|&<> ,?]*?\s*=""")
                .replace(s, "$1 $2 =")

            // Strip `as Type` assertions (e.g. `as HTMLElement`, `as const`, `as unknown as Foo`)
            s = Regex("""\s+as\s+(?:const|[A-Za-z_$][A-Za-z0-9_$.\[\]|&<> ]*(?=[,;)\]}\n]))""")
                .replace(s, "")

            // Strip non-null assertions right after DOM queries like `document.getElementById('root')!`
            s = Regex("""(\)|])\s*!(?=\s*[.;,\n)])""").replace(s, "$1")
            s
        }

        return code
    }

    /**
     * Strips balanced nested generic type argument lists on common hooks, built-ins, and
     * function declarations (e.g., `useState<Map<string, Item[]>>()`, `function id<T extends Foo>(`)
     * while preserving relational comparisons like `a < b && c > d` and optional chaining `a?.b()`.
     */
    private fun stripNestedCallGenerics(src: String): String {
        val genericCallNames = setOf(
            "useState", "useRef", "useMemo", "useCallback", "useReducer", "useContext",
            "createContext", "forwardRef", "memo", "Array", "Set", "Map", "Promise", "Record",
            "querySelector", "querySelectorAll", "getElementById", "reduce", "flatMap"
        )
        val out = StringBuilder(src.length)
        var i = 0
        val n = src.length
        while (i < n) {
            val ch = src[i]
            if (ch.isLetter() || ch == '_' || ch == '$') {
                val start = i
                while (i < n && (src[i].isLetterOrDigit() || src[i] == '_' || src[i] == '$')) i++
                val ident = src.substring(start, i)
                out.append(ident)
                // Handle generic function declaration: `function name<T>(...)`
                if (ident == "function") {
                    var ws = i
                    while (ws < n && (src[ws] == ' ' || src[ws] == '\t')) ws++
                    if (ws < n && (src[ws].isLetter() || src[ws] == '_' || src[ws] == '$')) {
                        var nameEnd = ws
                        while (nameEnd < n && (src[nameEnd].isLetterOrDigit() || src[nameEnd] == '_' || src[nameEnd] == '$')) nameEnd++
                        var afterName = nameEnd
                        while (afterName < n && (src[afterName] == ' ' || src[afterName] == '\t')) afterName++
                        if (afterName < n && src[afterName] == '<') {
                            val angleEnd = findMatchingAngleBracket(src, afterName)
                            if (angleEnd > afterName) {
                                var afterAngle = angleEnd
                                while (afterAngle < n && (src[afterAngle] == ' ' || src[afterAngle] == '\t')) afterAngle++
                                if (afterAngle < n && src[afterAngle] == '(') {
                                    out.append(src, i, afterName)
                                    i = afterAngle
                                    continue
                                }
                            }
                        }
                    }
                }
                if (ident in genericCallNames) {
                    var ws = i
                    while (ws < n && (src[ws] == ' ' || src[ws] == '\t')) ws++
                    if (ws < n && src[ws] == '<') {
                        val angleEnd = findMatchingAngleBracket(src, ws)
                        if (angleEnd > ws) {
                            var afterAngle = angleEnd
                            while (afterAngle < n && (src[afterAngle] == ' ' || src[afterAngle] == '\t')) afterAngle++
                            // Optional chaining call `fn<T>?.(...)` or regular call `fn<T>(...)`
                            val isCallAhead = afterAngle < n && (
                                src[afterAngle] == '(' ||
                                    (src[afterAngle] == '?' && afterAngle + 2 < n && src[afterAngle + 1] == '.' && src[afterAngle + 2] == '(')
                                )
                            if (isCallAhead) {
                                i = afterAngle
                                continue
                            }
                        }
                    }
                }
                continue
            }
            out.append(ch)
            i++
        }
        return out.toString()
    }

    private fun findMatchingAngleBracket(src: String, openIdx: Int): Int {
        var depth = 0
        var i = openIdx
        val n = src.length
        while (i < n) {
            val ch = src[i]
            if (ch == '\n' || ch == ';') return -1
            if (ch == '\'' || ch == '"' || ch == '`') {
                i = scanStringLiteral(src, i)
                continue
            }
            if (ch == '<') depth++
            else if (ch == '>') {
                // Skip arrow `=>` inside function type arguments
                if (i > 0 && src[i - 1] == '=') {
                    i++
                    continue
                }
                depth--
                if (depth == 0) return i + 1
            }
            i++
        }
        return -1
    }

    /**
     * Masks string literals, comments, and (optionally) ES6 `import`/`export` statements with
     * private-use placeholders so regex-based TypeScript stripping never mutates user-facing text,
     * comments, or `import { Foo as Bar }` / `export { Foo as Bar }` aliases.
     */
    private fun transformNonStringCode(
        src: String,
        protectImportsAndExports: Boolean,
        transform: (String) -> String
    ): String {
        val tokens = mutableListOf<String>()
        val masked = StringBuilder(src.length)
        var i = 0
        val n = src.length

        fun addToken(raw: String) {
            val idx = tokens.size
            tokens.add(raw)
            masked.append('\uE000').append("CPMASK").append(idx).append('\uE001')
        }

        while (i < n) {
            val ch = src[i]
            val atLineStart = i == 0 || src[i - 1] == '\n'

            // Protect entire ES6 import / re-export statements so `as` aliases stay intact
            if (protectImportsAndExports && atLineStart) {
                var ws = i
                while (ws < n && (src[ws] == ' ' || src[ws] == '\t')) ws++
                val isImportLine = src.startsWith("import", ws) &&
                    ws + 6 < n && (src[ws + 6].isWhitespace() || src[ws + 6] == '{' || src[ws + 6] == '*')
                val isExportAliasLine = src.startsWith("export", ws) &&
                    ws + 6 < n && src[ws + 6].isWhitespace() &&
                    run {
                        var k = ws + 6
                        while (k < n && (src[k] == ' ' || src[k] == '\t')) k++
                        k < n && (src[k] == '{' || src[k] == '*')
                    }
                if (isImportLine || isExportAliasLine) {
                    var j = ws
                    while (j < n) {
                        val sc = src[j]
                        if (sc == '\'' || sc == '"' || sc == '`') {
                            j = scanStringLiteral(src, j)
                            continue
                        }
                        if (sc == ';' || sc == '\n') {
                            if (sc == ';') j++
                            break
                        }
                        j++
                    }
                    addToken(src.substring(i, j))
                    i = j
                    continue
                }
            }

            if (ch == '\'' || ch == '"') {
                val end = scanStringLiteral(src, i)
                addToken(src.substring(i, end))
                i = end
                continue
            }
            if (ch == '`') {
                // Mask static chunks of template literals while leaving `${...}` expressions transformable
                var j = i + 1
                var chunkStart = i
                while (j < n) {
                    val tc = src[j]
                    if (tc == '\\') {
                        j += 2
                        continue
                    }
                    if (tc == '$' && j + 1 < n && src[j + 1] == '{') {
                        addToken(src.substring(chunkStart, j + 2))
                        val exprClose = findMatchingDelimiter(src, j + 1, '{', '}')
                        if (exprClose > j + 1) {
                            masked.append(src, j + 2, exprClose - 1)
                            chunkStart = exprClose - 1
                            j = exprClose
                            continue
                        } else {
                            j += 2
                            continue
                        }
                    }
                    if (tc == '`') {
                        j++
                        break
                    }
                    j++
                }
                addToken(src.substring(chunkStart, minOf(j, n)))
                i = minOf(j, n)
                continue
            }
            if (ch == '/' && i + 1 < n && (src[i + 1] == '/' || src[i + 1] == '*')) {
                val end = scanComment(src, i)
                addToken(src.substring(i, end))
                i = end
                continue
            }
            masked.append(ch)
            i++
        }

        val transformed = transform(masked.toString())
        if (tokens.isEmpty()) return transformed

        return Regex("""\uE000CPMASK(\d+)\uE001""").replace(transformed) { m ->
            val idx = m.groupValues[1].toIntOrNull()
            if (idx != null && idx in tokens.indices) {
                Regex.escapeReplacement(tokens[idx])
            } else {
                m.value
            }
        }
    }

    private fun stripInterfaceAndTypeDeclarations(src: String): String {
        val out = StringBuilder(src.length)
        var i = 0
        val n = src.length
        while (i < n) {
            // Preserve strings & comments verbatim
            val ch = src[i]
            if (ch == '\'' || ch == '"' || ch == '`') {
                val end = scanStringLiteral(src, i)
                out.append(src, i, end)
                i = end
                continue
            }
            if (ch == '/' && i + 1 < n && (src[i + 1] == '/' || src[i + 1] == '*')) {
                val end = scanComment(src, i)
                out.append(src, i, end)
                i = end
                continue
            }

            // Check at line start for `[export] interface Name ... { ... }` or `[export] type Name = ...;`
            val atLineStart = i == 0 || src[i - 1] == '\n'
            if (atLineStart) {
                val lineSlice = src.substring(i, minOf(n, i + 120))
                val ifaceMatch = Regex("""^[ \t]*(?:export[ \t]+)?(?:declare[ \t]+)?interface[ \t]+[A-Za-z_$]""").find(lineSlice)
                if (ifaceMatch != null) {
                    val braceStart = src.indexOf('{', i + ifaceMatch.range.last)
                    if (braceStart >= 0) {
                        val braceEnd = findMatchingDelimiter(src, braceStart, '{', '}')
                        i = if (braceEnd > braceStart) braceEnd else braceStart + 1
                        continue
                    }
                }
                val typeMatch = Regex("""^[ \t]*(?:export[ \t]+)?(?:declare[ \t]+)?type[ \t]+[A-Za-z_$][A-Za-z0-9_$]*(?:<[^>]*>)?[ \t]*=""").find(lineSlice)
                if (typeMatch != null) {
                    i = skipTypeAliasBody(src, i + typeMatch.range.last + 1)
                    continue
                }
            }

            out.append(ch)
            i++
        }
        return out.toString()
    }

    private fun skipTypeAliasBody(src: String, start: Int): Int {
        var i = start
        val n = src.length
        var braceDepth = 0
        var parenDepth = 0
        var angleDepth = 0
        while (i < n) {
            val ch = src[i]
            if (ch == '\'' || ch == '"' || ch == '`') {
                i = scanStringLiteral(src, i)
                continue
            }
            when (ch) {
                '{' -> braceDepth++
                '}' -> {
                    if (braceDepth > 0) braceDepth--
                    if (braceDepth == 0 && parenDepth == 0 && angleDepth == 0) {
                        i++
                        if (i < n && src[i] == ';') i++
                        return i
                    }
                }
                '(' -> parenDepth++
                ')' -> if (parenDepth > 0) parenDepth--
                '<' -> angleDepth++
                '>' -> if (angleDepth > 0) angleDepth--
                ';' -> if (braceDepth == 0 && parenDepth == 0 && angleDepth == 0) return i + 1
                '\n' -> {
                    if (braceDepth == 0 && parenDepth == 0 && angleDepth == 0) {
                        // Look ahead: if next non-space char doesn't continue a union/intersection (`|` or `&`), stop
                        var j = i + 1
                        while (j < n && (src[j] == ' ' || src[j] == '\t')) j++
                        if (j >= n || (src[j] != '|' && src[j] != '&')) return i + 1
                    }
                }
            }
            i++
        }
        return n
    }

    private fun stripParameterAndReturnTypes(src: String): String {
        // Strip parameter types on `function foo(a: string, { x }: Props): ReturnType {`
        // and arrow functions `({ a, b }: Props) =>` or `(e: React.ChangeEvent<HTMLInputElement>) =>`
        val out = StringBuilder(src.length)
        var i = 0
        val n = src.length
        while (i < n) {
            val ch = src[i]
            if (ch == '\'' || ch == '"' || ch == '`') {
                val end = scanStringLiteral(src, i)
                out.append(src, i, end)
                i = end
                continue
            }
            if (ch == '/' && i + 1 < n && (src[i + 1] == '/' || src[i + 1] == '*')) {
                val end = scanComment(src, i)
                out.append(src, i, end)
                i = end
                continue
            }
            if (ch == '(') {
                val close = findMatchingDelimiter(src, i, '(', ')')
                if (close > i) {
                    var after = close
                    while (after < n && (src[after] == ' ' || src[after] == '\t')) after++
                    val isFunctionParams = isArrowOrFuncBodyAhead(src, after)
                    if (isFunctionParams) {
                        val inner = src.substring(i + 1, close - 1)
                        val cleanedInner = stripParamListTypes(inner)
                        out.append('(').append(cleanedInner).append(')')
                        // Also strip optional return type `: ReturnType` before `=>` or `{`
                        if (after < n && src[after] == ':') {
                            val bodyIdx = findReturnTypeEnd(src, after + 1)
                            if (bodyIdx > after) {
                                out.append(' ')
                                i = bodyIdx
                                continue
                            }
                        }
                        i = close
                        continue
                    }
                }
            }
            out.append(ch)
            i++
        }
        return out.toString()
    }

    private fun isArrowOrFuncBodyAhead(src: String, pos: Int): Boolean {
        val n = src.length
        if (pos >= n) return false
        if (src.startsWith("=>", pos) || src[pos] == '{') return true
        if (src[pos] == ':') {
            val end = findReturnTypeEnd(src, pos + 1)
            return end > pos && (src.startsWith("=>", end) || (end < n && src[end] == '{'))
        }
        return false
    }

    private fun findReturnTypeEnd(src: String, start: Int): Int {
        var i = start
        val n = src.length
        var angle = 0
        var brace = 0
        var paren = 0
        while (i < n) {
            val ch = src[i]
            if (ch == '\n' && angle == 0 && brace == 0 && paren == 0) return -1
            if (ch == '=' && i + 1 < n && src[i + 1] == '>' && angle == 0 && brace == 0 && paren == 0) {
                return i
            }
            if (ch == '{' && angle == 0 && brace == 0 && paren == 0) {
                return i
            }
            when (ch) {
                '<' -> angle++
                '>' -> if (angle > 0) angle--
                '{' -> brace++
                '}' -> if (brace > 0) brace--
                '(' -> paren++
                ')' -> if (paren > 0) paren--
                ';' -> return -1
            }
            i++
        }
        return -1
    }

    private fun stripParamListTypes(paramList: String): String {
        if (!paramList.contains(':')) return paramList
        val params = splitTopLevel(paramList, ',')
        return params.joinToString(", ") { rawParam ->
            val p = rawParam.trim()
            if (p.isEmpty()) return@joinToString ""
            // Handle destructured param `{ a, b }: Props` or `{ a, b = 1 }: Props = {}`
            if (p.startsWith("{") || p.startsWith("[")) {
                val closeChar = if (p.startsWith("{")) '}' else ']'
                val closeEnd = findMatchingDelimiter(p, 0, p[0], closeChar)
                if (closeEnd > 0 && closeEnd < p.length) {
                    val rest = p.substring(closeEnd).trimStart()
                    if (rest.startsWith(":")) {
                        val eqIdx = findTopLevelChar(rest, '=')
                        return@joinToString if (eqIdx >= 0) {
                            p.substring(0, closeEnd) + " " + rest.substring(eqIdx)
                        } else {
                            p.substring(0, closeEnd)
                        }
                    }
                }
                return@joinToString p
            }
            // Regular param `name?: Type = default`
            val colonIdx = findTopLevelChar(p, ':')
            if (colonIdx < 0) return@joinToString p
            val left = p.substring(0, colonIdx).trimEnd().removeSuffix("?")
            val right = p.substring(colonIdx + 1)
            val eqIdx = findTopLevelChar(right, '=')
            if (eqIdx >= 0) {
                "$left ${right.substring(eqIdx).trim()}"
            } else {
                left
            }
        }
    }

    // =========================================================================
    // Recursive-descent JSX -> React.createElement compiler
    // =========================================================================

    internal fun compileJsx(src: String): String {
        val out = StringBuilder(src.length + 128)
        var i = 0
        val n = src.length
        while (i < n) {
            val ch = src[i]
            if (ch == '\'' || ch == '"' || ch == '`') {
                val end = scanStringLiteral(src, i)
                out.append(src, i, end)
                i = end
                continue
            }
            if (ch == '/' && i + 1 < n && (src[i + 1] == '/' || src[i + 1] == '*')) {
                val end = scanComment(src, i)
                out.append(src, i, end)
                i = end
                continue
            }
            if (ch == '<' && isLikelyJsxStart(src, i)) {
                val parsed = parseJsxElement(src, i)
                if (parsed != null) {
                    out.append(parsed.first)
                    i = parsed.second
                    continue
                }
            }
            out.append(ch)
            i++
        }
        return out.toString()
    }

    private fun isLikelyJsxStart(src: String, idx: Int): Boolean {
        val n = src.length
        if (idx + 1 >= n) return false
        val next = src[idx + 1]
        // Fragment `<>` or tag `<div` / `<MyComp`
        if (next != '>' && !next.isLetter() && next != '_' && next != '$') return false

        // Look backwards past whitespace to make sure `<` is in an expression position (not `a < b`)
        var prev = idx - 1
        while (prev >= 0 && src[prev].isWhitespace()) prev--
        if (prev < 0) return true
        val p = src[prev]
        if (p == '.' && prev > 0 && src[prev - 1] == '?') return false // optional chaining `foo?.<T>()`
        if (p in setOf('(', '[', '{', ',', '=', ':', '?', '!', '&', '|', ';', '>')) return true
        // Allow right after `return`, `=>`, `case`, `yield`, `default`, `else`
        if (p.isLetterOrDigit() || p == '_') {
            var wordStart = prev
            while (wordStart > 0 && (src[wordStart - 1].isLetterOrDigit() || src[wordStart - 1] == '_')) {
                wordStart--
            }
            val word = src.substring(wordStart, prev + 1)
            return word in setOf("return", "case", "yield", "else", "default", "await", "export")
        }
        return false
    }

    private fun parseJsxElement(src: String, start: Int): Pair<String, Int>? {
        val n = src.length
        if (start >= n || src[start] != '<') return null

        // Fragment <> ... </>
        if (start + 1 < n && src[start + 1] == '>') {
            val (children, endIdx) = parseJsxChildren(src, start + 2, "") ?: return null
            val args = buildList {
                add("React.Fragment")
                add("null")
                addAll(children)
            }
            return "React.createElement(${args.joinToString(", ")})" to endIdx
        }

        // Opening tag name (e.g. `div`, `App`, `Icons.Check`)
        var i = start + 1
        while (i < n && (src[i].isLetterOrDigit() || src[i] == '_' || src[i] == '$' || src[i] == '-' || src[i] == '.')) {
            i++
        }
        val tagName = src.substring(start + 1, i)
        if (tagName.isEmpty()) return null

        val tagExpr = if (tagName[0].isUpperCase() || tagName.contains('.')) {
            tagName
        } else {
            "\"$tagName\""
        }

        // Parse attributes until `>` or `/>`
        val propChunks = mutableListOf<String>()
        val regularProps = mutableListOf<String>()

        fun flushRegularProps() {
            if (regularProps.isNotEmpty()) {
                propChunks.add("{ ${regularProps.joinToString(", ")} }")
                regularProps.clear()
            }
        }

        var selfClosing = false
        while (i < n) {
            while (i < n && src[i].isWhitespace()) i++
            // Skip inline/block comments inside multiline JSX opening tags
            if (i + 1 < n && src[i] == '/' && (src[i + 1] == '/' || src[i + 1] == '*')) {
                i = scanComment(src, i)
                continue
            }
            if (i >= n) return null

            if (src[i] == '/' && i + 1 < n && src[i + 1] == '>') {
                selfClosing = true
                i += 2
                break
            }
            if (src[i] == '>') {
                i += 1
                break
            }

            // Spread prop `{...obj}`
            if (src[i] == '{') {
                val close = findMatchingDelimiter(src, i, '{', '}')
                if (close <= i) return null
                val inner = src.substring(i + 1, close - 1).trim()
                if (inner.startsWith("...")) {
                    flushRegularProps()
                    propChunks.add(compileJsx(inner.removePrefix("...").trim()))
                }
                i = close
                continue
            }

            // Attribute name
            val attrStart = i
            while (i < n && (src[i].isLetterOrDigit() || src[i] == '_' || src[i] == '$' || src[i] == '-' || src[i] == ':')) {
                i++
            }
            val attrName = src.substring(attrStart, i)
            if (attrName.isEmpty()) return null

            while (i < n && src[i].isWhitespace()) i++
            val keyExpr = if (attrName.contains('-') || attrName.contains(':')) "\"$attrName\"" else attrName

            if (i < n && src[i] == '=') {
                i++
                while (i < n && src[i].isWhitespace()) i++
                if (i >= n) return null
                when (src[i]) {
                    '"', '\'' -> {
                        val strEnd = scanStringLiteral(src, i)
                        regularProps.add("$keyExpr: ${src.substring(i, strEnd)}")
                        i = strEnd
                    }
                    '{' -> {
                        val close = findMatchingDelimiter(src, i, '{', '}')
                        if (close <= i) return null
                        val expr = compileJsx(src.substring(i + 1, close - 1).trim())
                        regularProps.add("$keyExpr: ($expr)")
                        i = close
                    }
                    else -> return null
                }
            } else {
                // Boolean shorthand attribute e.g. `disabled`
                regularProps.add("$keyExpr: true")
            }
        }

        flushRegularProps()
        val propsExpr = when (propChunks.size) {
            0 -> "null"
            1 -> propChunks[0]
            else -> "Object.assign({}, ${propChunks.joinToString(", ")})"
        }

        if (selfClosing) {
            return "React.createElement($tagExpr, $propsExpr)" to i
        }

        val (children, endIdx) = parseJsxChildren(src, i, tagName) ?: return null
        val args = buildList {
            add(tagExpr)
            add(propsExpr)
            addAll(children)
        }
        return "React.createElement(${args.joinToString(", ")})" to endIdx
    }

    private fun parseJsxChildren(src: String, start: Int, expectedCloseTag: String): Pair<List<String>, Int>? {
        val children = mutableListOf<String>()
        var i = start
        val n = src.length
        val textBuf = StringBuilder()

        fun flushText() {
            if (textBuf.isEmpty()) return
            val raw = textBuf.toString()
            textBuf.clear()
            // Normalize JSX multiline whitespace cleanly (skip pure indentation newlines)
            val normalized = raw.replace(Regex("""[ \t]*\n[ \t]*"""), " ")
            if (normalized.isNotBlank()) {
                children.add(quoteJsString(normalized))
            }
        }

        while (i < n) {
            // Closing tag `</tag>` or `</>`
            if (src[i] == '<' && i + 1 < n && src[i + 1] == '/') {
                flushText()
                var j = i + 2
                while (j < n && src[j].isWhitespace()) j++
                val closeStart = j
                while (j < n && src[j] != '>' && !src[j].isWhitespace()) j++
                val closeTag = src.substring(closeStart, j)
                while (j < n && src[j].isWhitespace()) j++
                if (j < n && src[j] == '>' && closeTag == expectedCloseTag) {
                    return children to (j + 1)
                }
                return null
            }

            // Child JSX element or fragment
            if (src[i] == '<') {
                flushText()
                val child = parseJsxElement(src, i) ?: return null
                children.add(child.first)
                i = child.second
                continue
            }

            // Expression child `{ ... }`
            if (src[i] == '{') {
                flushText()
                val close = findMatchingDelimiter(src, i, '{', '}')
                if (close <= i) return null
                val rawExpr = src.substring(i + 1, close - 1).trim()
                // Ignore empty JSX comments like `{/* comment */}`
                val withoutComments = rawExpr.replace(Regex("""(?s)/\*.*?\*/"""), "").trim()
                if (withoutComments.isNotEmpty()) {
                    children.add(compileJsx(withoutComments))
                }
                i = close
                continue
            }

            textBuf.append(src[i])
            i++
        }
        return null
    }

    private fun quoteJsString(text: String): String {
        val sb = StringBuilder(text.length + 2)
        sb.append('"')
        for (ch in text) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(ch)
            }
        }
        sb.append('"')
        return sb.toString()
    }

    private fun scanStringLiteral(src: String, start: Int): Int {
        val quote = src[start]
        var i = start + 1
        val n = src.length
        while (i < n) {
            val ch = src[i]
            if (ch == '\\') {
                i += 2
                continue
            }
            if (ch == quote) return i + 1
            if (quote == '`' && ch == '$' && i + 1 < n && src[i + 1] == '{') {
                val close = findMatchingDelimiter(src, i + 1, '{', '}')
                i = if (close > i + 1) close else i + 2
                continue
            }
            i++
        }
        return n
    }

    private fun scanComment(src: String, start: Int): Int {
        val n = src.length
        if (start + 1 >= n) return n
        if (src[start + 1] == '/') {
            val nl = src.indexOf('\n', start + 2)
            return if (nl >= 0) nl else n
        }
        if (src[start + 1] == '*') {
            val end = src.indexOf("*/", start + 2)
            return if (end >= 0) end + 2 else n
        }
        return start + 1
    }

    private fun findMatchingDelimiter(src: String, openIdx: Int, openCh: Char, closeCh: Char): Int {
        var depth = 0
        var i = openIdx
        val n = src.length
        while (i < n) {
            val ch = src[i]
            if (ch == '\'' || ch == '"' || ch == '`') {
                i = scanStringLiteral(src, i)
                continue
            }
            if (ch == '/' && i + 1 < n && (src[i + 1] == '/' || src[i + 1] == '*')) {
                i = scanComment(src, i)
                continue
            }
            if (ch == openCh) depth++
            else if (ch == closeCh) {
                depth--
                if (depth == 0) return i + 1
            }
            i++
        }
        return -1
    }

    private fun splitTopLevel(input: String, delimiter: Char): List<String> {
        val result = mutableListOf<String>()
        var depth = 0
        var start = 0
        var i = 0
        val n = input.length
        while (i < n) {
            val ch = input[i]
            if (ch == '\'' || ch == '"' || ch == '`') {
                i = scanStringLiteral(input, i)
                continue
            }
            when (ch) {
                '(', '[', '{', '<' -> depth++
                ')', ']', '}', '>' -> if (depth > 0) depth--
                delimiter -> if (depth == 0) {
                    result.add(input.substring(start, i))
                    start = i + 1
                }
            }
            i++
        }
        result.add(input.substring(start))
        return result
    }

    private fun findTopLevelChar(input: String, target: Char): Int {
        var depth = 0
        var i = 0
        val n = input.length
        while (i < n) {
            val ch = input[i]
            if (ch == '\'' || ch == '"' || ch == '`') {
                i = scanStringLiteral(input, i)
                continue
            }
            if (ch == target && depth == 0) return i
            when (ch) {
                '(', '[', '{', '<' -> depth++
                ')', ']', '}', '>' -> if (depth > 0) depth--
            }
            i++
        }
        return -1
    }
}
