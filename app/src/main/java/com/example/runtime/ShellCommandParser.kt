package com.example.runtime

/**
 * POSIX-style shell command tokenizer, chain splitter (`&&`, `;`), inline env parser,
 * and localhost dev-server URL detector for CodePilot's execution engine.
 */
object ShellCommandParser {

    enum class ChainOperator {
        NONE,
        AND,
        SEMICOLON
    }

    data class ChainedSegment(
        val rawCommand: String,
        val operatorBefore: ChainOperator
    )

    data class ParsedInvocation(
        val inlineEnv: Map<String, String>,
        val tokens: List<String>,
        val runInBackground: Boolean
    ) {
        val executable: String get() = tokens.firstOrNull().orEmpty()
        val args: List<String> get() = if (tokens.size > 1) tokens.drop(1) else emptyList()
    }

    private val envAssignRegex = Regex("^[A-Za-z_][A-Za-z0-9_]*=.*$")

    /**
     * Splits a command line on top-level `&&` and `;` operators outside single/double quotes.
     * Leaves pipes `|`, redirections `>`, subshells `$(...)` intact inside a segment so
     * `/system/bin/sh` can execute full POSIX shell syntax untouched.
     */
    fun splitChainedCommands(command: String): List<ChainedSegment> {
        val result = mutableListOf<ChainedSegment>()
        val buf = StringBuilder()
        var inSingle = false
        var inDouble = false
        var escaped = false
        var pendingOp = ChainOperator.NONE
        var i = 0
        while (i < command.length) {
            val ch = command[i]
            if (escaped) {
                buf.append(ch)
                escaped = false
                i++
                continue
            }
            if (ch == '\\' && !inSingle) {
                buf.append(ch)
                escaped = true
                i++
                continue
            }
            if (ch == '\'' && !inDouble) {
                inSingle = !inSingle
                buf.append(ch)
                i++
                continue
            }
            if (ch == '"' && !inSingle) {
                inDouble = !inDouble
                buf.append(ch)
                i++
                continue
            }
            if (!inSingle && !inDouble) {
                if (ch == '&' && i + 1 < command.length && command[i + 1] == '&') {
                    val seg = buf.toString().trim()
                    if (seg.isNotEmpty()) {
                        result.add(ChainedSegment(seg, pendingOp))
                    }
                    buf.setLength(0)
                    pendingOp = ChainOperator.AND
                    i += 2
                    continue
                }
                if (ch == ';') {
                    val seg = buf.toString().trim()
                    if (seg.isNotEmpty()) {
                        result.add(ChainedSegment(seg, pendingOp))
                    }
                    buf.setLength(0)
                    pendingOp = ChainOperator.SEMICOLON
                    i++
                    continue
                }
            }
            buf.append(ch)
            i++
        }
        val tail = buf.toString().trim()
        if (tail.isNotEmpty()) {
            result.add(ChainedSegment(tail, pendingOp))
        }
        return result
    }

    /**
     * Returns true if the segment uses shell-only features (pipes, redirections, command substitution,
     * OR `||` / glob redirections) that should stay in `/system/bin/sh` rather than direct runtime dispatch.
     */
    fun containsShellMetacharacters(segment: String): Boolean {
        var inSingle = false
        var inDouble = false
        var escaped = false
        for (i in segment.indices) {
            val ch = segment[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (ch == '\\' && !inSingle) {
                escaped = true
                continue
            }
            if (ch == '\'' && !inDouble) {
                inSingle = !inSingle
                continue
            }
            if (ch == '"' && !inSingle) {
                inDouble = !inDouble
                continue
            }
            if (!inSingle && !inDouble) {
                if (ch == '|' || ch == '>' || ch == '<' || ch == '`') return true
                if (ch == '$' && i + 1 < segment.length && segment[i + 1] == '(') return true
            }
        }
        return false
    }

    /**
     * Tokenizes a single shell command honoring single quotes, double quotes, and backslash escapes.
     */
    fun tokenize(segment: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var inSingle = false
        var inDouble = false
        var escaped = false
        var tokenStarted = false

        for (i in segment.indices) {
            val ch = segment[i]
            if (escaped) {
                current.append(ch)
                escaped = false
                tokenStarted = true
                continue
            }
            if (ch == '\\' && !inSingle) {
                escaped = true
                tokenStarted = true
                continue
            }
            if (ch == '\'' && !inDouble) {
                inSingle = !inSingle
                tokenStarted = true
                continue
            }
            if (ch == '"' && !inSingle) {
                inDouble = !inDouble
                tokenStarted = true
                continue
            }
            if (!inSingle && !inDouble && ch.isWhitespace()) {
                if (tokenStarted) {
                    tokens.add(current.toString())
                    current.setLength(0)
                    tokenStarted = false
                }
                continue
            }
            current.append(ch)
            tokenStarted = true
        }
        if (tokenStarted) {
            tokens.add(current.toString())
        }
        return tokens
    }

    /**
     * Extracts leading `KEY=VALUE` assignments, executable + args, and trailing `&` background flag.
     */
    fun parseInvocation(segment: String): ParsedInvocation {
        val rawTrimmed = segment.trim()
        val hasTrailingBg = rawTrimmed.endsWith("&") && !rawTrimmed.endsWith("&&")
        val effective = if (hasTrailingBg) rawTrimmed.dropLast(1).trimEnd() else rawTrimmed
        val allTokens = tokenize(effective)
        val env = LinkedHashMap<String, String>()
        var idx = 0
        while (idx < allTokens.size && envAssignRegex.matches(allTokens[idx])) {
            val pair = allTokens[idx]
            val eq = pair.indexOf('=')
            env[pair.substring(0, eq)] = pair.substring(eq + 1)
            idx++
        }
        return ParsedInvocation(
            inlineEnv = env,
            tokens = allTokens.drop(idx),
            runInBackground = hasTrailingBg
        )
    }

    /**
     * Expands `$VAR` and `${VAR}` references in a token using [env].
     */
    fun expandEnvVars(input: String, env: Map<String, String>): String {
        val braced = Regex("""\$\{([A-Za-z_][A-Za-z0-9_]*)\}""")
        val simple = Regex("""\$([A-Za-z_][A-Za-z0-9_]*)""")
        var out = braced.replace(input) { m -> env[m.groupValues[1]].orEmpty() }
        out = simple.replace(out) { m -> env[m.groupValues[1]].orEmpty() }
        return out
    }

    /**
     * Detects localhost/loopback server URLs emitted by Node.js, Express, Python http.server, etc.
     */
    fun detectLocalServerUrl(line: String): String? {
        val clean = line.replace(Regex("""\u001B\[[0-9;]*[A-Za-z]"""), "")
        val directUrl = Regex(
            """https?://(?:localhost|127\.0\.0\.1|0\.0\.0\.0|\[::\]):(\d{2,5})(/[^\s"'<>]*)?""",
            RegexOption.IGNORE_CASE
        ).find(clean)
        if (directUrl != null) {
            val port = directUrl.groupValues[1].toIntOrNull()
            if (port != null && port in 80..65535) {
                val path = directUrl.groupValues.getOrNull(2).orEmpty().ifBlank { "/" }
                return "http://127.0.0.1:$port$path"
            }
        }
        val pyHttp = Regex("""Serving HTTP on\s+\S+\s+port\s+(\d{2,5})""", RegexOption.IGNORE_CASE).find(clean)
        if (pyHttp != null) {
            val port = pyHttp.groupValues[1].toIntOrNull()
            if (port != null && port in 80..65535) {
                return "http://127.0.0.1:$port/"
            }
        }
        val listeningPort = Regex(
            """(?:listening|running|started|serving)\s+(?:on|at)\s+(?:https?://\S*:|port\s+|:)(\d{2,5})\b""",
            RegexOption.IGNORE_CASE
        ).find(clean)
        if (listeningPort != null) {
            val port = listeningPort.groupValues[1].toIntOrNull()
            if (port != null && port in 80..65535) {
                return "http://127.0.0.1:$port/"
            }
        }
        return null
    }
}
