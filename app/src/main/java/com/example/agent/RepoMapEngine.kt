package com.example.agent

import com.example.data.local.ProjectEntity
import com.example.filesystem.WorkspaceFileSystem
import com.example.filesystem.WorkspaceNode
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class ExtractedSymbol(
    val name: String,
    val kind: String,      // "function", "class", "interface", "type", "const", "method", "id", "ref"
    val line: Int,
    val signature: String,
    val relativePath: String
)

data class FileCodeIndex(
    val relativePath: String,
    val lastModified: Long,
    val sizeBytes: Long,
    val contentHash: Int,
    val symbols: List<ExtractedSymbol>,
    val imports: List<String>
)

data class RepoMapBuildResult(
    val mapText: String,
    val filesScanned: Int,
    val cacheHits: Int,
    val cacheMisses: Int,
    val totalSymbols: Int,
    val buildTimeMs: Long
)

data class SymbolSearchResult(
    val formattedOutput: String,
    val totalMatches: Int,
    val shownMatches: Int
)

/**
 * Zero-native-library code intelligence engine providing:
 * 1. Lightweight regex symbol extraction for JS/TS, Python, Kotlin/Java, and HTML.
 * 2. Import/require/from dependency graph with in-degree ranking + session/mention/open-file boosts.
 * 3. Per-file caching by lastModified/size/hash, capped at 500 scanned files and skipping excluded dirs.
 * 4. Paged, capped `search_symbols` and grep-backed `find_references` tools.
 */
class RepoMapEngine(
    private val fileSystem: WorkspaceFileSystem
) {
    private val fileCache = ConcurrentHashMap<String, FileCodeIndex>()

    fun clearCache(projectId: String? = null) {
        if (projectId == null) {
            fileCache.clear()
        } else {
            val prefix = "$projectId:"
            fileCache.keys.removeIf { it.startsWith(prefix) }
        }
    }

    suspend fun buildRepoMap(
        project: ProjectEntity,
        nodes: List<WorkspaceNode>? = null,
        maxTokens: Int = DEFAULT_MAX_TOKENS,
        editedFiles: Set<String> = emptySet(),
        mentionedText: String = "",
        activeOpenFilePath: String? = null,
        excludedDirsCsv: String = DEFAULT_EXCLUSIONS
    ): RepoMapBuildResult {
        val startedMs = System.currentTimeMillis()
        val exclusions = parseExclusions(project.excludedDirsCsv, excludedDirsCsv)
        val workspaceNodes = nodes ?: fileSystem.listTree(project, includeHidden = false, maxEntries = 600)
            .getOrDefault(emptyList())

        val sourceNodes = workspaceNodes
            .asSequence()
            .filter { !it.isDirectory }
            .filter { !isExcludedPath(it.relativePath, exclusions) }
            .filter { isSupportedCodeFile(it.relativePath) }
            .filter { it.sizeBytes <= MAX_INDEXABLE_FILE_BYTES }
            .sortedWith(compareBy<WorkspaceNode>({ it.relativePath.lowercase() }, { it.relativePath }))
            .take(MAX_SCAN_FILES)
            .toList()

        if (sourceNodes.isEmpty()) {
            return RepoMapBuildResult(
                mapText = "",
                filesScanned = 0,
                cacheHits = 0,
                cacheMisses = 0,
                totalSymbols = 0,
                buildTimeMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(0L)
            )
        }

        val (indices, cacheHits, cacheMisses) = indexNodes(project, sourceNodes)
        val allPaths = indices.keys
        val inDegree = computeInDegree(indices, allPaths)
        val mentionedLower = mentionedText.lowercase()

        data class RankedFile(val index: FileCodeIndex, val score: Double, val inDeg: Int)

        val ranked = indices.values.map { idx ->
            val path = idx.relativePath
            val fileName = path.substringAfterLast('/').lowercase()
            val deg = inDegree[path] ?: 0
            var score = deg * 3.0 + minOf(idx.symbols.size, 10) * 0.25
            if (path in editedFiles) score += 12.0
            if (!activeOpenFilePath.isNullOrBlank() && path.equals(activeOpenFilePath, ignoreCase = true)) score += 9.0
            if (mentionedLower.isNotBlank() && (mentionedLower.contains(path.lowercase()) || (fileName.length >= 4 && mentionedLower.contains(fileName)))) {
                score += 7.0
            }
            if (fileName in ENTRY_FILE_NAMES) score += 2.0
            RankedFile(idx, score, deg)
        }.sortedWith(
            compareByDescending<RankedFile> { it.score }
                .thenBy { it.index.relativePath.lowercase() }
        )

        val charBudget = (maxTokens.coerceIn(256, 8_192) * 4)
        val sb = StringBuilder()
        sb.appendLine("## Repo Map (${ranked.size} code files indexed; ranked by import graph & relevance)")
        var includedFiles = 0
        for (rf in ranked) {
            val line = buildString {
                append(rf.index.relativePath)
                if (rf.inDeg > 0) append(" [in:${rf.inDeg}]")
                val topSyms = rf.index.symbols.take(12)
                if (topSyms.isNotEmpty()) {
                    append(": ")
                    append(topSyms.joinToString(", ") { "${it.name}:${it.line}" })
                    if (rf.index.symbols.size > topSyms.size) {
                        append(" (+${rf.index.symbols.size - topSyms.size})")
                    }
                }
            }
            if (sb.length + line.length + 2 > charBudget) {
                val remaining = ranked.size - includedFiles
                if (remaining > 0) {
                    sb.appendLine("...($remaining more files omitted to stay within $maxTokens-token budget; use search_symbols or glob_files)")
                }
                break
            }
            sb.appendLine(line)
            includedFiles++
        }

        val totalSymbols = indices.values.sumOf { it.symbols.size }
        return RepoMapBuildResult(
            mapText = sb.toString().trim(),
            filesScanned = sourceNodes.size,
            cacheHits = cacheHits,
            cacheMisses = cacheMisses,
            totalSymbols = totalSymbols,
            buildTimeMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(0L)
        )
    }

    suspend fun searchSymbols(
        project: ProjectEntity,
        query: String,
        pathFilter: String? = null,
        maxResults: Int = DEFAULT_MAX_RESULTS,
        offset: Int = 0,
        excludedDirsCsv: String = DEFAULT_EXCLUSIONS
    ): SymbolSearchResult {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return SymbolSearchResult("Error: search_symbols requires a non-empty 'query'.", 0, 0)
        }
        val exclusions = parseExclusions(project.excludedDirsCsv, excludedDirsCsv)
        val nodes = fileSystem.listTree(project, includeHidden = false, maxEntries = 600)
            .getOrDefault(emptyList())
            .asSequence()
            .filter { !it.isDirectory }
            .filter { !isExcludedPath(it.relativePath, exclusions) }
            .filter { isSupportedCodeFile(it.relativePath) }
            .filter { it.sizeBytes <= MAX_INDEXABLE_FILE_BYTES }
            .filter { node ->
                pathFilter.isNullOrBlank() || node.relativePath.contains(pathFilter.trim(), ignoreCase = true)
            }
            .sortedBy { it.relativePath.lowercase() }
            .take(MAX_SCAN_FILES)
            .toList()

        val (indices, _, _) = indexNodes(project, nodes)
        val qLower = cleanQuery.lowercase()

        val matches = indices.values
            .flatMap { it.symbols }
            .filter { sym ->
                sym.name.lowercase().contains(qLower) || sym.signature.lowercase().contains(qLower)
            }
            .sortedWith(
                compareBy<ExtractedSymbol>(
                    { !it.name.equals(cleanQuery, ignoreCase = true) },
                    { !it.name.startsWith(cleanQuery, ignoreCase = true) },
                    { it.relativePath.lowercase() },
                    { it.line }
                )
            )

        val safeMax = maxResults.coerceIn(1, 200)
        val safeOffset = offset.coerceAtLeast(0)
        if (matches.isEmpty()) {
            return SymbolSearchResult(
                formattedOutput = "No symbols found matching '$cleanQuery'${if (!pathFilter.isNullOrBlank()) " under '$pathFilter'" else ""}.",
                totalMatches = 0,
                shownMatches = 0
            )
        }
        if (safeOffset >= matches.size) {
            return SymbolSearchResult(
                formattedOutput = "Offset $safeOffset is beyond ${matches.size} symbol matches for '$cleanQuery'. Use offset=0.",
                totalMatches = matches.size,
                shownMatches = 0
            )
        }

        val page = matches.drop(safeOffset).take(safeMax)
        val remaining = (matches.size - safeOffset - page.size).coerceAtLeast(0)
        val formatted = buildString {
            appendLine("Symbols matching '$cleanQuery' (${safeOffset + 1}..${safeOffset + page.size} of ${matches.size}):")
            page.forEach { sym ->
                appendLine("${sym.relativePath}:${sym.line} [${sym.kind}] ${sym.signature}")
            }
            if (remaining > 0) {
                appendLine()
                append("...$remaining more matches; narrow with path_filter or use offset=${safeOffset + page.size}.")
            }
        }.trim()

        return SymbolSearchResult(
            formattedOutput = formatted,
            totalMatches = matches.size,
            shownMatches = page.size
        )
    }

    suspend fun findReferences(
        project: ProjectEntity,
        symbol: String,
        pathFilter: String? = null,
        maxResults: Int = DEFAULT_MAX_RESULTS,
        offset: Int = 0,
        excludedDirsCsv: String = DEFAULT_EXCLUSIONS
    ): SymbolSearchResult {
        val cleanSymbol = symbol.trim()
        if (cleanSymbol.isEmpty()) {
            return SymbolSearchResult("Error: find_references requires a non-empty 'symbol'.", 0, 0)
        }
        val exclusions = parseExclusions(project.excludedDirsCsv, excludedDirsCsv)
        val nodes = fileSystem.listTree(project, includeHidden = false, maxEntries = 600)
            .getOrDefault(emptyList())
            .asSequence()
            .filter { !it.isDirectory }
            .filter { !isExcludedPath(it.relativePath, exclusions) }
            .filter { it.sizeBytes <= MAX_INDEXABLE_FILE_BYTES }
            .filter { node ->
                pathFilter.isNullOrBlank() || node.relativePath.contains(pathFilter.trim(), ignoreCase = true)
            }
            .sortedBy { it.relativePath.lowercase() }
            .take(MAX_SCAN_FILES)
            .toList()

        val wordRegex = Regex("""(?<![A-Za-z0-9_$])${Regex.escape(cleanSymbol)}(?![A-Za-z0-9_$])""")
        val defRegex = Regex(
            """^\s*(?:export\s+)?(?:default\s+)?(?:async\s+)?(?:public|private|protected|internal|override|open|suspend|static|final|abstract|data|sealed|enum)?\s*(?:function|class|interface|type|enum|def|fun|object|const|let|var)\s+${Regex.escape(cleanSymbol)}\b"""
        )
        val importRegex = Regex("""^\s*(?:import\b|from\s+\S+\s+import\b|const\s+.*require\s*\()""")
        val jsxRegex = Regex("""<\s*${Regex.escape(cleanSymbol)}(?:[\s/>]|$)""")
        val callRegex = Regex("""\b${Regex.escape(cleanSymbol)}\s*\(""")

        data class RefHit(val path: String, val line: Int, val kind: String, val priority: Int, val preview: String)
        val hits = mutableListOf<RefHit>()
        val posixRoot = if (project.accessMode != WorkspaceFileSystem.ACCESS_SAF) {
            runCatching { File(project.locationUriOrPath) }.getOrNull()?.takeIf { it.exists() && it.isDirectory }
        } else {
            null
        }

        for (node in nodes) {
            val content = readTextFast(project, posixRoot, node.relativePath) ?: continue
            if (!content.contains(cleanSymbol)) continue
            val lines = content.split('\n')
            for (i in lines.indices) {
                val ln = lines[i]
                if (wordRegex.containsMatchIn(ln)) {
                    val (kind, prio) = when {
                        defRegex.containsMatchIn(ln) -> "def" to 0
                        importRegex.containsMatchIn(ln) -> "import" to 1
                        jsxRegex.containsMatchIn(ln) -> "jsx" to 2
                        callRegex.containsMatchIn(ln) -> "call" to 3
                        else -> "ref" to 4
                    }
                    hits.add(RefHit(node.relativePath, i + 1, kind, prio, ln.trim().take(180)))
                    if (hits.size >= 1_000) break
                }
            }
            if (hits.size >= 1_000) break
        }

        val sorted = hits.sortedWith(compareBy<RefHit>({ it.priority }, { it.path.lowercase() }, { it.line }))
        val safeMax = maxResults.coerceIn(1, 200)
        val safeOffset = offset.coerceAtLeast(0)
        if (sorted.isEmpty()) {
            return SymbolSearchResult(
                formattedOutput = "No references found for '$cleanSymbol'${if (!pathFilter.isNullOrBlank()) " under '$pathFilter'" else ""}.",
                totalMatches = 0,
                shownMatches = 0
            )
        }
        if (safeOffset >= sorted.size) {
            return SymbolSearchResult(
                formattedOutput = "Offset $safeOffset is beyond ${sorted.size} references for '$cleanSymbol'. Use offset=0.",
                totalMatches = sorted.size,
                shownMatches = 0
            )
        }

        val defFiles = sorted.filter { it.kind == "def" }.map { it.path }.distinct()
        val importFiles = sorted.filter { it.kind == "import" }.map { it.path }.distinct()
        val totalFiles = sorted.map { it.path }.distinct().size
        val page = sorted.drop(safeOffset).take(safeMax)
        val remaining = (sorted.size - safeOffset - page.size).coerceAtLeast(0)
        val formatted = buildString {
            appendLine("References to '$cleanSymbol' (${safeOffset + 1}..${safeOffset + page.size} of ${sorted.size} across $totalFiles file(s)):")
            val defSummary = if (defFiles.isNotEmpty()) defFiles.take(3).joinToString(", ") else "external/unknown"
            appendLine("Impact: defined in [$defSummary], imported by ${importFiles.size} file(s), total ${sorted.size} occurrence(s).")
            page.forEach { hit ->
                appendLine("${hit.path}:${hit.line} [${hit.kind}] ${hit.preview}")
            }
            if (remaining > 0) {
                appendLine()
                append("...$remaining more matches; narrow with path_filter or use offset=${safeOffset + page.size}.")
            }
        }.trim()

        return SymbolSearchResult(
            formattedOutput = formatted,
            totalMatches = sorted.size,
            shownMatches = page.size
        )
    }

    /**
     * Returns a compact structural outline and dependency graph for a single file:
     * declared symbols (with line numbers), outgoing imports, and incoming workspace importers.
     */
    suspend fun getFileOutline(
        project: ProjectEntity,
        relativePath: String,
        excludedDirsCsv: String = DEFAULT_EXCLUSIONS
    ): String {
        val cleanPath = relativePath.trim().removePrefix("./").removePrefix("/")
        if (cleanPath.isEmpty()) return "Error: get_file_outline requires a non-empty 'path'."

        val exclusions = parseExclusions(project.excludedDirsCsv, excludedDirsCsv)
        val nodes = fileSystem.listTree(project, includeHidden = false, maxEntries = 600)
            .getOrDefault(emptyList())
            .asSequence()
            .filter { !it.isDirectory }
            .filter { !isExcludedPath(it.relativePath, exclusions) }
            .filter { isSupportedCodeFile(it.relativePath) }
            .filter { it.sizeBytes <= MAX_INDEXABLE_FILE_BYTES }
            .take(MAX_SCAN_FILES)
            .toList()

        val targetNode = nodes.firstOrNull { it.relativePath == cleanPath }
            ?: nodes.firstOrNull { it.relativePath.equals(cleanPath, ignoreCase = true) }
        val (indices, _, _) = indexNodes(project, nodes)
        val targetIndex = targetNode?.let { indices[it.relativePath] }
            ?: run {
                val content = fileSystem.readFile(project, cleanPath).getOrNull()
                    ?: return "File not found or unreadable: $cleanPath"
                extractFileIndex(cleanPath, content, 0L, content.length.toLong(), content.hashCode())
            }

        val targetStem = cleanPath.substringAfterLast('/').substringBeforeLast('.').lowercase()
        val incomingImporters = indices.values
            .filter { it.relativePath != targetIndex.relativePath }
            .filter { other ->
                other.imports.any { imp ->
                    val impStem = imp.substringAfterLast('/').substringBeforeLast('.').lowercase()
                    impStem == targetStem && targetStem.isNotEmpty()
                }
            }
            .map { it.relativePath }
            .sorted()

        return buildString {
            appendLine("File Outline & Dependencies: ${targetIndex.relativePath}")
            appendLine("Symbols (${targetIndex.symbols.size}):")
            if (targetIndex.symbols.isEmpty()) {
                appendLine("  (none extracted)")
            } else {
                targetIndex.symbols.take(60).forEach { sym ->
                    appendLine("  L${sym.line} [${sym.kind}] ${sym.signature}")
                }
            }
            appendLine("Outgoing Imports (${targetIndex.imports.size}):")
            if (targetIndex.imports.isEmpty()) {
                appendLine("  (none)")
            } else {
                targetIndex.imports.take(40).forEach { imp -> appendLine("  -> $imp") }
            }
            appendLine("Incoming Importers (${incomingImporters.size}):")
            if (incomingImporters.isEmpty()) {
                appendLine("  (none detected)")
            } else {
                incomingImporters.take(30).forEach { src -> appendLine("  <- $src") }
            }
        }.trim()
    }

    /**
     * Semantic codebase search combining:
     * 1. CamelCase/snake_case query tokenization + lightweight stemming & stopword removal.
     * 2. Workspace-wide IDF weighting across file content, file paths (3.5x), and extracted symbols (3.0x).
     * 3. Multi-term coverage bonus + import centrality boost, returning ranked files with matching symbols and top snippets.
     */
    suspend fun searchCodebase(
        project: ProjectEntity,
        query: String,
        pathFilter: String? = null,
        maxResults: Int = DEFAULT_SEMANTIC_RESULTS,
        excludedDirsCsv: String = DEFAULT_EXCLUSIONS
    ): SymbolSearchResult {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return SymbolSearchResult("Error: search_codebase requires a non-empty 'query'.", 0, 0)
        }
        val queryTerms = tokenizeSemanticQuery(cleanQuery)
        if (queryTerms.isEmpty()) {
            return SymbolSearchResult("No meaningful search terms extracted from '$cleanQuery'. Try using more specific domain or code keywords.", 0, 0)
        }

        val exclusions = parseExclusions(project.excludedDirsCsv, excludedDirsCsv)
        val nodes = fileSystem.listTree(project, includeHidden = false, maxEntries = 600)
            .getOrDefault(emptyList())
            .asSequence()
            .filter { !it.isDirectory }
            .filter { !isExcludedPath(it.relativePath, exclusions) }
            .filter { isSemanticSearchableFile(it.relativePath) }
            .filter { it.sizeBytes <= MAX_INDEXABLE_FILE_BYTES }
            .filter { node ->
                pathFilter.isNullOrBlank() || node.relativePath.contains(pathFilter.trim(), ignoreCase = true)
            }
            .sortedBy { it.relativePath.lowercase() }
            .take(MAX_SCAN_FILES)
            .toList()

        if (nodes.isEmpty()) {
            return SymbolSearchResult("No searchable files found${if (!pathFilter.isNullOrBlank()) " under '$pathFilter'" else ""}.", 0, 0)
        }

        val codeNodes = nodes.filter { isSupportedCodeFile(it.relativePath) }
        val (indices, _, _) = indexNodes(project, codeNodes)
        val inDegree = computeInDegree(indices, indices.keys)

        val posixRoot = if (project.accessMode != WorkspaceFileSystem.ACCESS_SAF) {
            runCatching { File(project.locationUriOrPath) }.getOrNull()?.takeIf { it.exists() && it.isDirectory }
        } else {
            null
        }

        data class FileDoc(
            val path: String,
            val lines: List<String>,
            val pathTokens: Set<String>,
            val symbolTokens: Set<String>,
            val termFreqs: Map<String, Int>,
            val symbols: List<ExtractedSymbol>
        )

        val docs = mutableListOf<FileDoc>()
        val docFreq = mutableMapOf<String, Int>()
        val termSet = queryTerms.toSet()

        for (node in nodes) {
            val content = readTextFast(project, posixRoot, node.relativePath) ?: continue
            val lines = content.split('\n')
            val pathTokens = tokenizeSemanticQuery(node.relativePath).toSet()
            val idx = indices[node.relativePath]
            val symbols = idx?.symbols.orEmpty()
            val symbolTokens = symbols
                .flatMap { tokenizeSemanticQuery("${it.name} ${it.signature}") }
                .toSet()

            val tf = mutableMapOf<String, Int>()
            val lowerContent = content.lowercase()
            for (term in termSet) {
                var count = 0
                var startIdx = 0
                while (true) {
                    val found = lowerContent.indexOf(term, startIdx)
                    if (found < 0) break
                    count++
                    startIdx = found + term.length
                    if (count >= 40) break
                }
                if (count > 0) tf[term] = count
            }

            val matchedInDoc = termSet.filter { term ->
                (tf[term] ?: 0) > 0 || pathTokens.any { it.contains(term) } || symbolTokens.any { it.contains(term) }
            }
            if (matchedInDoc.isEmpty()) continue
            matchedInDoc.forEach { t -> docFreq[t] = (docFreq[t] ?: 0) + 1 }

            docs.add(
                FileDoc(
                    path = node.relativePath,
                    lines = lines,
                    pathTokens = pathTokens,
                    symbolTokens = symbolTokens,
                    termFreqs = tf,
                    symbols = symbols
                )
            )
        }

        if (docs.isEmpty()) {
            return SymbolSearchResult(
                formattedOutput = "No semantically relevant files found for '$cleanQuery'${if (!pathFilter.isNullOrBlank()) " under '$pathFilter'" else ""}.",
                totalMatches = 0,
                shownMatches = 0
            )
        }

        val totalDocs = nodes.size.coerceAtLeast(1)

        data class ScoredDoc(
            val doc: FileDoc,
            val score: Double,
            val matchedTerms: Int,
            val matchingSymbols: List<ExtractedSymbol>,
            val bestSnippets: List<Pair<Int, String>>
        )

        val scored = docs.map { doc ->
            var score = 0.0
            var matchedTerms = 0
            for (term in termSet) {
                val df = docFreq[term] ?: 1
                val idf = kotlin.math.ln((totalDocs + 1.0) / (df + 1.0)) + 1.0
                val count = doc.termFreqs[term] ?: 0
                val inPath = doc.pathTokens.any { it.contains(term) }
                val inSym = doc.symbolTokens.any { it.contains(term) }
                if (count > 0 || inPath || inSym) {
                    matchedTerms++
                    if (count > 0) score += (1.0 + kotlin.math.ln(count.toDouble())) * idf
                    if (inPath) score += 3.5 * idf
                    if (inSym) score += 3.0 * idf
                }
            }
            // Coverage bonus when multiple distinct query concepts appear in the same file
            score += 2.0 * (matchedTerms.toDouble() / termSet.size.toDouble())
            // Slight centrality boost for core shared modules
            score += minOf(inDegree[doc.path] ?: 0, 6) * 0.25

            val matchingSymbols = doc.symbols.filter { sym ->
                val lower = "${sym.name} ${sym.signature}".lowercase()
                termSet.any { lower.contains(it) }
            }.take(4)

            val rankedLines = doc.lines.mapIndexedNotNull { lineIdx, rawLine ->
                val trimmed = rawLine.trim()
                if (trimmed.isEmpty()) return@mapIndexedNotNull null
                val lowerLine = trimmed.lowercase()
                val hits = termSet.count { lowerLine.contains(it) }
                if (hits == 0) return@mapIndexedNotNull null
                Triple(hits, lineIdx + 1, trimmed.take(150))
            }.sortedWith(compareByDescending<Triple<Int, Int, String>> { it.first }.thenBy { it.second })
                .take(2)
                .map { it.second to it.third }

            ScoredDoc(doc, score, matchedTerms, matchingSymbols, rankedLines)
        }.sortedWith(
            compareByDescending<ScoredDoc> { it.score }
                .thenBy { it.doc.path.lowercase() }
        )

        val safeMax = maxResults.coerceIn(1, 25)
        val top = scored.take(safeMax)
        val formatted = buildString {
            appendLine("Semantic codebase results for \"$cleanQuery\" (terms: ${queryTerms.joinToString(", ")}; showing ${top.size} of ${scored.size} matching file(s)):")
            top.forEachIndexed { i, item ->
                val scoreStr = String.format(java.util.Locale.US, "%.1f", item.score)
                appendLine("${i + 1}. ${item.doc.path} (score=$scoreStr, terms=${item.matchedTerms}/${termSet.size})")
                if (item.matchingSymbols.isNotEmpty()) {
                    appendLine("   Symbols: ${item.matchingSymbols.joinToString("; ") { "${it.name}:L${it.line}" }}")
                }
                item.bestSnippets.forEach { (lineNo, snippet) ->
                    appendLine("   L$lineNo: $snippet")
                }
            }
        }.trim()

        return SymbolSearchResult(
            formattedOutput = formatted,
            totalMatches = scored.size,
            shownMatches = top.size
        )
    }

    private suspend fun indexNodes(
        project: ProjectEntity,
        nodes: List<WorkspaceNode>
    ): Triple<Map<String, FileCodeIndex>, Int, Int> {
        val result = LinkedHashMap<String, FileCodeIndex>(nodes.size)
        var cacheHits = 0
        var cacheMisses = 0
        val posixRoot = if (project.accessMode != WorkspaceFileSystem.ACCESS_SAF) {
            runCatching { File(project.locationUriOrPath) }.getOrNull()?.takeIf { it.exists() && it.isDirectory }
        } else {
            null
        }

        for (node in nodes) {
            val cacheKey = "${project.id}:${node.relativePath}"
            val cached = fileCache[cacheKey]
            if (cached != null &&
                cached.lastModified == node.lastModified &&
                cached.sizeBytes == node.sizeBytes &&
                node.lastModified > 0L
            ) {
                result[node.relativePath] = cached
                cacheHits++
                continue
            }

            val content = readTextFast(project, posixRoot, node.relativePath) ?: continue
            val hash = content.hashCode()
            if (cached != null && cached.contentHash == hash && cached.sizeBytes == node.sizeBytes) {
                val refreshed = cached.copy(lastModified = node.lastModified)
                fileCache[cacheKey] = refreshed
                result[node.relativePath] = refreshed
                cacheHits++
                continue
            }

            val parsed = extractFileIndex(
                relativePath = node.relativePath,
                content = content,
                lastModified = node.lastModified,
                sizeBytes = node.sizeBytes,
                contentHash = hash
            )
            fileCache[cacheKey] = parsed
            result[node.relativePath] = parsed
            cacheMisses++
        }
        return Triple(result, cacheHits, cacheMisses)
    }

    private suspend fun readTextFast(
        project: ProjectEntity,
        posixRoot: File?,
        relativePath: String
    ): String? {
        if (posixRoot != null) {
            return runCatching {
                val f = fileSystem.resolveSafeChild(posixRoot, relativePath)
                if (!f.exists() || !f.isFile || f.length() > MAX_INDEXABLE_FILE_BYTES) return null
                f.readText(Charsets.UTF_8)
            }.getOrNull()
        }
        return fileSystem.readFile(project, relativePath).getOrNull()
    }

    companion object {
        const val DEFAULT_MAX_TOKENS = 1_024
        const val MAX_SCAN_FILES = 500
        const val DEFAULT_MAX_RESULTS = 40
        const val DEFAULT_SEMANTIC_RESULTS = 8
        private const val MAX_INDEXABLE_FILE_BYTES = 256_000L
        private const val DEFAULT_EXCLUSIONS = "node_modules,.git,build,dist,.gradle,__pycache__,.next,target,.codepilot"

        private val CODE_EXTENSIONS = setOf(
            "js", "jsx", "ts", "tsx", "mjs", "cjs",
            "py",
            "kt", "kts", "java",
            "html", "htm"
        )

        private val SEMANTIC_EXTENSIONS = CODE_EXTENSIONS + setOf(
            "css", "scss", "less", "json", "md", "txt", "xml", "sql", "yaml", "yml", "sh", "gradle", "toml", "vue", "svelte", "go", "rs", "rb", "php", "c", "cpp", "h", "cs", "dart", "swift"
        )

        private val SEMANTIC_STOPWORDS = setOf(
            "a", "an", "and", "are", "as", "at", "be", "by", "can", "do", "does", "for", "from",
            "get", "has", "have", "how", "i", "if", "in", "into", "is", "it", "its", "me", "my",
            "not", "of", "on", "or", "our", "show", "that", "the", "their", "them", "there",
            "these", "they", "this", "to", "us", "was", "we", "what", "when", "where", "which",
            "who", "why", "will", "with", "would", "you", "your", "file", "files", "code", "find"
        )

        private val ENTRY_FILE_NAMES = setOf(
            "index.html", "index.js", "index.ts", "index.tsx", "main.js", "main.ts", "main.tsx",
            "app.js", "app.ts", "app.tsx", "server.js", "main.py", "app.py", "mainactivity.kt", "app.kt"
        )

        // JS / TS patterns
        private val JS_FUNC = Regex("""^\s*(?:export\s+)?(?:default\s+)?(?:async\s+)?function\s+([A-Za-z_$][A-Za-z0-9_$]*)\s*\(([^)]*)\)""")
        private val JS_CLASS = Regex("""^\s*(?:export\s+)?(?:default\s+)?(?:abstract\s+)?(class|interface|type|enum)\s+([A-Za-z_$][A-Za-z0-9_$]*)""")
        private val JS_ARROW_OR_EXPORT_CONST = Regex("""^\s*(?:export\s+)?(?:const|let|var)\s+([A-Za-z_$][A-Za-z0-9_$]*)\s*(?::[^=]+)?=\s*(?:async\s+)?(?:\([^)]*\)|[A-Za-z_$][A-Za-z0-9_$]*)\s*=>""")
        private val JS_EXPORT_CONST = Regex("""^\s*export\s+(?:const|let|var)\s+([A-Za-z_$][A-Za-z0-9_$]*)\b""")
        private val JS_IMPORT = Regex("""(?:import\s+(?:[\s\S]*?\s+from\s+)?|export\s+[\s\S]*?\s+from\s+|require\s*\(\s*|import\s*\(\s*)["']([^"']+)["']""")

        // Python patterns
        private val PY_DEF = Regex("""^\s*(?:async\s+)?def\s+([A-Za-z_][A-Za-z0-9_]*)\s*\(([^)]*)\)""")
        private val PY_CLASS = Regex("""^\s*class\s+([A-Za-z_][A-Za-z0-9_]*)""")
        private val PY_FROM_IMPORT = Regex("""^\s*from\s+([A-Za-z0-9_.]+)\s+import\b""")
        private val PY_IMPORT = Regex("""^\s*import\s+([A-Za-z0-9_.,\s]+)""")

        // Kotlin / Java patterns
        private val JVM_TYPE = Regex("""^\s*(?:(?:public|private|protected|internal|abstract|final|open|sealed|data|enum|inner|annotation|value)\s+)*(class|interface|object)\s+([A-Za-z_][A-Za-z0-9_]*)""")
        private val KT_FUN = Regex("""^\s*(?:(?:public|private|protected|internal|override|suspend|inline|operator|infix|open|final|abstract)\s+)*fun\s+(?:<[^>]+>\s*)?(?:[A-Za-z0-9_<>?.,]+\.)?([A-Za-z_][A-Za-z0-9_]*)\s*\(([^)]*)\)""")
        private val JAVA_METHOD = Regex("""^\s*(?:public|private|protected)\s+(?:static\s+)?(?:final\s+)?(?:synchronized\s+)?[A-Za-z0-9_<>\[\].,?]+\s+([A-Za-z_][A-Za-z0-9_]*)\s*\(([^)]*)\)\s*(?:throws\s+[A-Za-z0-9_,\s]+)?\{""")
        private val JVM_IMPORT = Regex("""^\s*import\s+(?:static\s+)?([A-Za-z0-9_.]+)""")

        // HTML patterns
        private val HTML_ID = Regex("""\bid\s*=\s*["']([A-Za-z0-9_:\-]+)["']""")
        private val HTML_SCRIPT_SRC = Regex("""<script\b[^>]*\bsrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        private val HTML_LINK_HREF = Regex("""<link\b[^>]*\bhref\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)

        fun isSupportedCodeFile(relativePath: String): Boolean {
            val ext = relativePath.substringAfterLast('.', "").lowercase()
            return ext in CODE_EXTENSIONS
        }

        fun isSemanticSearchableFile(relativePath: String): Boolean {
            val ext = relativePath.substringAfterLast('.', "").lowercase()
            return ext in SEMANTIC_EXTENSIONS
        }

        fun tokenizeSemanticQuery(raw: String): List<String> {
            // Split camelCase boundaries first, then split on non-alphanumeric separators
            val splitCamel = raw
                .replace(Regex("""([a-z0-9])([A-Z])"""), "$1 $2")
                .replace(Regex("""([A-Z]+)([A-Z][a-z])"""), "$1 $2")
            val rawTokens = splitCamel
                .lowercase()
                .split(Regex("""[^a-z0-9]+"""))
                .filter { it.length >= 2 && it !in SEMANTIC_STOPWORDS }
            val expanded = linkedSetOf<String>()
            for (tok in rawTokens) {
                expanded.add(tok)
                val stem = when {
                    tok.endsWith("ing") && tok.length >= 6 -> tok.removeSuffix("ing")
                    tok.endsWith("ed") && tok.length >= 5 -> tok.removeSuffix("ed")
                    tok.endsWith("es") && tok.length >= 5 -> tok.removeSuffix("es")
                    tok.endsWith("s") && tok.length >= 4 && !tok.endsWith("ss") -> tok.removeSuffix("s")
                    else -> null
                }
                if (!stem.isNullOrBlank() && stem.length >= 3 && stem !in SEMANTIC_STOPWORDS) {
                    expanded.add(stem)
                }
            }
            return expanded.take(16).toList()
        }

        fun parseExclusions(projectCsv: String, defaultCsv: String): Set<String> {
            return (projectCsv.split(",") + defaultCsv.split(",") + listOf(".codepilot", ".git", "node_modules"))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
        }

        fun isExcludedPath(relativePath: String, exclusions: Set<String>): Boolean {
            val segments = relativePath.replace('\\', '/').split('/')
            return segments.any { seg -> seg in exclusions }
        }

        fun extractFileIndex(
            relativePath: String,
            content: String,
            lastModified: Long = 0L,
            sizeBytes: Long = content.length.toLong(),
            contentHash: Int = content.hashCode()
        ): FileCodeIndex {
            val ext = relativePath.substringAfterLast('.', "").lowercase()
            val symbols = mutableListOf<ExtractedSymbol>()
            val imports = mutableSetOf<String>()
            val lines = content.split('\n')

            when (ext) {
                "js", "jsx", "ts", "tsx", "mjs", "cjs" -> {
                    lines.forEachIndexed { idx, line ->
                        val lineNo = idx + 1
                        JS_FUNC.find(line)?.let { m ->
                            symbols.add(ExtractedSymbol(m.groupValues[1], "function", lineNo, "function ${m.groupValues[1]}(${m.groupValues[2].take(40)})", relativePath))
                        } ?: JS_CLASS.find(line)?.let { m ->
                            symbols.add(ExtractedSymbol(m.groupValues[2], m.groupValues[1], lineNo, "${m.groupValues[1]} ${m.groupValues[2]}", relativePath))
                        } ?: JS_ARROW_OR_EXPORT_CONST.find(line)?.let { m ->
                            symbols.add(ExtractedSymbol(m.groupValues[1], "const", lineNo, "const ${m.groupValues[1]} = (...) =>", relativePath))
                        } ?: JS_EXPORT_CONST.find(line)?.let { m ->
                            symbols.add(ExtractedSymbol(m.groupValues[1], "export", lineNo, "export const ${m.groupValues[1]}", relativePath))
                        }
                        JS_IMPORT.findAll(line).forEach { m ->
                            imports.add(m.groupValues[1].trim())
                        }
                    }
                }
                "py" -> {
                    lines.forEachIndexed { idx, line ->
                        val lineNo = idx + 1
                        PY_CLASS.find(line)?.let { m ->
                            symbols.add(ExtractedSymbol(m.groupValues[1], "class", lineNo, "class ${m.groupValues[1]}", relativePath))
                        } ?: PY_DEF.find(line)?.let { m ->
                            symbols.add(ExtractedSymbol(m.groupValues[1], "function", lineNo, "def ${m.groupValues[1]}(${m.groupValues[2].take(40)})", relativePath))
                        }
                        PY_FROM_IMPORT.find(line)?.let { m ->
                            imports.add(m.groupValues[1].trim())
                        } ?: PY_IMPORT.find(line)?.let { m ->
                            m.groupValues[1].split(',').forEach { raw ->
                                val mod = raw.trim().substringBefore(" as ").trim()
                                if (mod.isNotEmpty()) imports.add(mod)
                            }
                        }
                    }
                }
                "kt", "kts", "java" -> {
                    lines.forEachIndexed { idx, line ->
                        val lineNo = idx + 1
                        JVM_TYPE.find(line)?.let { m ->
                            symbols.add(ExtractedSymbol(m.groupValues[2], m.groupValues[1], lineNo, "${m.groupValues[1]} ${m.groupValues[2]}", relativePath))
                        } ?: KT_FUN.find(line)?.let { m ->
                            symbols.add(ExtractedSymbol(m.groupValues[1], "function", lineNo, "fun ${m.groupValues[1]}(${m.groupValues[2].take(40)})", relativePath))
                        } ?: if (ext == "java") {
                            JAVA_METHOD.find(line)?.let { m ->
                                val name = m.groupValues[1]
                                if (name !in setOf("if", "for", "while", "switch", "catch")) {
                                    symbols.add(ExtractedSymbol(name, "method", lineNo, "$name(${m.groupValues[2].take(40)})", relativePath))
                                }
                            }
                        } else null
                        JVM_IMPORT.find(line)?.let { m ->
                            imports.add(m.groupValues[1].trim())
                        }
                    }
                }
                "html", "htm" -> {
                    lines.forEachIndexed { idx, line ->
                        val lineNo = idx + 1
                        HTML_ID.findAll(line).forEach { m ->
                            val idVal = m.groupValues[1]
                            symbols.add(ExtractedSymbol("#$idVal", "id", lineNo, "id=\"$idVal\"", relativePath))
                        }
                        HTML_SCRIPT_SRC.findAll(line).forEach { m ->
                            val src = m.groupValues[1].trim()
                            imports.add(src)
                            symbols.add(ExtractedSymbol(src.substringAfterLast('/'), "script", lineNo, "<script src=\"$src\">", relativePath))
                        }
                        HTML_LINK_HREF.findAll(line).forEach { m ->
                            val href = m.groupValues[1].trim()
                            imports.add(href)
                            symbols.add(ExtractedSymbol(href.substringAfterLast('/'), "link", lineNo, "<link href=\"$href\">", relativePath))
                        }
                    }
                }
            }

            return FileCodeIndex(
                relativePath = relativePath,
                lastModified = lastModified,
                sizeBytes = sizeBytes,
                contentHash = contentHash,
                symbols = symbols,
                imports = imports.toList()
            )
        }

        fun computeInDegree(
            indices: Map<String, FileCodeIndex>,
            allPaths: Set<String>
        ): Map<String, Int> {
            val counts = mutableMapOf<String, Int>()
            // Build fast suffix lookup by basename without extension
            val byStem = mutableMapOf<String, MutableList<String>>()
            for (p in allPaths) {
                val base = p.substringAfterLast('/')
                val stem = base.substringBeforeLast('.')
                byStem.computeIfAbsent(stem.lowercase()) { mutableListOf() }.add(p)
                byStem.computeIfAbsent(base.lowercase()) { mutableListOf() }.add(p)
            }

            for ((srcPath, idx) in indices) {
                val srcDir = srcPath.substringBeforeLast('/', "")
                val targetsAdded = mutableSetOf<String>()
                for (imp in idx.imports) {
                    val resolved = resolveImportTarget(srcDir, imp, allPaths, byStem)
                    if (resolved != null && resolved != srcPath && targetsAdded.add(resolved)) {
                        counts[resolved] = (counts[resolved] ?: 0) + 1
                    }
                }
            }
            return counts
        }

        private fun resolveImportTarget(
            srcDir: String,
            rawImport: String,
            allPaths: Set<String>,
            byStem: Map<String, List<String>>
        ): String? {
            val clean = rawImport.trim().substringBefore('?').substringBefore('#')
            if (clean.isEmpty() || clean.startsWith("http://") || clean.startsWith("https://")) return null

            // 1. Relative path resolution (JS/TS/HTML)
            if (clean.startsWith("./") || clean.startsWith("../") || clean.contains('/')) {
                val joined = normalizePath(if (clean.startsWith("/")) clean.trimStart('/') else if (srcDir.isEmpty()) clean else "$srcDir/$clean")
                if (joined in allPaths) return joined
                for (ext in listOf(".ts", ".tsx", ".js", ".jsx", ".mjs", ".py", ".kt", ".java", ".html", ".css")) {
                    if ("$joined$ext" in allPaths) return "$joined$ext"
                    if ("$joined/index$ext" in allPaths) return "$joined/index$ext"
                }
            }

            // 2. Dotted module resolution (Python / Kotlin / Java)
            val dotted = clean.trimStart('.').replace('.', '/')
            if (dotted.isNotEmpty()) {
                for (ext in listOf(".py", ".kt", ".java")) {
                    if ("$dotted$ext" in allPaths) return "$dotted$ext"
                    if ("src/$dotted$ext" in allPaths) return "src/$dotted$ext"
                }
                val lastSegment = clean.substringAfterLast('.').substringAfterLast('/').lowercase()
                val candidates = byStem[lastSegment]
                if (candidates != null && candidates.size == 1) {
                    return candidates.first()
                }
            }

            return null
        }

        private fun normalizePath(raw: String): String {
            val parts = ArrayDeque<String>()
            for (seg in raw.replace('\\', '/').split('/')) {
                when {
                    seg.isEmpty() || seg == "." -> Unit
                    seg == ".." -> if (parts.isNotEmpty()) parts.removeLast()
                    else -> parts.addLast(seg)
                }
            }
            return parts.joinToString("/")
        }
    }
}
