package com.example.agent

/**
 * Smart surgical patching engine used by `patch_file` and `multi_edit`.
 * Strategy:
 * 1. Exact substring match (`replaceFirst`)
 * 2. CRLF/LF line-ending normalized exact match
 * 3. Line-trimmed whitespace-tolerant block match (only when unambiguous / unique)
 *
 * Also supports atomic multi-hunk patching where all hunks succeed or none are applied.
 */
object SmartPatchEngine {

    sealed class PatchResult {
        data class Applied(val content: String, val matchMode: String) : PatchResult()
        data class Failed(val reason: String) : PatchResult()
    }

    fun applyPatch(original: String, search: String, replace: String): PatchResult {
        if (search.isEmpty()) {
            return PatchResult.Failed("Search block cannot be empty.")
        }

        // Pass 1: exact match
        val exactIdx = original.indexOf(search)
        if (exactIdx >= 0) {
            val updated = buildString(original.length - search.length + replace.length) {
                append(original, 0, exactIdx)
                append(replace)
                append(original, exactIdx + search.length, original.length)
            }
            return PatchResult.Applied(updated, "exact")
        }

        // Pass 2: normalize CRLF -> LF and check exact
        val usesCrlf = original.contains("\r\n")
        val normOrig = original.replace("\r\n", "\n")
        val normSearch = search.replace("\r\n", "\n")
        val normReplace = replace.replace("\r\n", "\n")

        val normExactIdx = normOrig.indexOf(normSearch)
        if (normExactIdx >= 0) {
            val updatedLf = buildString(normOrig.length - normSearch.length + normReplace.length) {
                append(normOrig, 0, normExactIdx)
                append(normReplace)
                append(normOrig, normExactIdx + normSearch.length, normOrig.length)
            }
            val finalContent = if (usesCrlf) updatedLf.replace("\n", "\r\n") else updatedLf
            return PatchResult.Applied(finalContent, "line-ending-normalized")
        }

        // Pass 3: line-trimmed whitespace-tolerant block match
        val origLines = normOrig.split("\n")
        val searchLines = normSearch.split("\n")
        val replaceLines = normReplace.split("\n")

        if (searchLines.all { it.isBlank() }) {
            return PatchResult.Failed("Search block only contains whitespace and was not found verbatim.")
        }

        val trimmedSearch = searchLines.map { it.trim() }
        val matchStartIndices = mutableListOf<Int>()
        val maxStart = origLines.size - searchLines.size
        for (start in 0..maxStart) {
            var matched = true
            for (k in searchLines.indices) {
                if (origLines[start + k].trim() != trimmedSearch[k]) {
                    matched = false
                    break
                }
            }
            if (matched) {
                matchStartIndices.add(start)
            }
        }

        if (matchStartIndices.isEmpty()) {
            val firstNonBlank = trimmedSearch.firstOrNull { it.isNotEmpty() }
            val hint = if (firstNonBlank != null) {
                val nearLine = origLines.indexOfFirst { it.trim().contains(firstNonBlank) }
                if (nearLine >= 0) " Hint: similar line found around line ${nearLine + 1}." else ""
            } else ""
            return PatchResult.Failed(
                "Search block was not found verbatim or with whitespace normalization.$hint Call read_file to inspect exact lines."
            )
        }

        if (matchStartIndices.size > 1) {
            val lineNums = matchStartIndices.take(5).joinToString(", ") { "line ${it + 1}" }
            return PatchResult.Failed(
                "Search block matched ${matchStartIndices.size} locations ($lineNums) under whitespace normalization. Include 1-2 surrounding lines to make the target unique."
            )
        }

        val matchStart = matchStartIndices.first()
        val adjustedReplace = adjustReplacementIndentation(
            matchedOriginalSlice = origLines.subList(matchStart, matchStart + searchLines.size),
            searchLines = searchLines,
            replaceLines = replaceLines
        )

        val rebuiltLines = ArrayList<String>(origLines.size - searchLines.size + adjustedReplace.size)
        for (i in 0 until matchStart) rebuiltLines.add(origLines[i])
        rebuiltLines.addAll(adjustedReplace)
        for (i in (matchStart + searchLines.size) until origLines.size) rebuiltLines.add(origLines[i])

        val updatedLf = rebuiltLines.joinToString("\n")
        val finalContent = if (usesCrlf) updatedLf.replace("\n", "\r\n") else updatedLf
        return PatchResult.Applied(finalContent, "whitespace-normalized")
    }

    fun applyMultiEdit(
        original: String,
        edits: List<Pair<String, String>>
    ): PatchResult {
        if (edits.isEmpty()) {
            return PatchResult.Failed("No edits provided in multi_edit.")
        }
        var working = original
        val modes = linkedSetOf<String>()
        for ((index, pair) in edits.withIndex()) {
            when (val res = applyPatch(working, pair.first, pair.second)) {
                is PatchResult.Applied -> {
                    working = res.content
                    modes.add(res.matchMode)
                }
                is PatchResult.Failed -> {
                    return PatchResult.Failed(
                        "Edit #${index + 1} of ${edits.size} failed: ${res.reason} No edits were written (atomic rollback)."
                    )
                }
            }
        }
        return PatchResult.Applied(working, modes.joinToString("+"))
    }

    private fun adjustReplacementIndentation(
        matchedOriginalSlice: List<String>,
        searchLines: List<String>,
        replaceLines: List<String>
    ): List<String> {
        val anchorIdx = searchLines.indexOfFirst { it.isNotBlank() }
        if (anchorIdx < 0 || anchorIdx >= matchedOriginalSlice.size) return replaceLines
        val origIndent = leadingWhitespace(matchedOriginalSlice[anchorIdx])
        val searchIndent = leadingWhitespace(searchLines[anchorIdx])
        if (origIndent == searchIndent) return replaceLines

        return replaceLines.map { line ->
            if (line.isBlank()) {
                line
            } else if (searchIndent.isNotEmpty() && line.startsWith(searchIndent)) {
                origIndent + line.removePrefix(searchIndent)
            } else if (searchIndent.isEmpty()) {
                origIndent + line
            } else {
                line
            }
        }
    }

    private fun leadingWhitespace(line: String): String {
        var i = 0
        while (i < line.length && (line[i] == ' ' || line[i] == '\t')) i++
        return line.substring(0, i)
    }
}
