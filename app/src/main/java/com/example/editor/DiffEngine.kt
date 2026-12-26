package com.example.editor

enum class DiffLineType { CONTEXT, ADDED, REMOVED }

enum class DiffHunkStatus { PENDING, ACCEPTED, REJECTED }

data class DiffLine(
    val type: DiffLineType,
    val oldLineNumber: Int?,
    val newLineNumber: Int?,
    val text: String
)

/**
 * Discrete, addressable block of contiguous edits (plus surrounding context)
 * enabling Cursor-style per-hunk Accept / Reject patching.
 */
data class DiffHunk(
    val id: String,
    val index: Int,
    val oldStart: Int,
    val oldCount: Int,
    val newStart: Int,
    val newCount: Int,
    val lines: List<DiffLine>,
    val status: DiffHunkStatus = DiffHunkStatus.PENDING
) {
    val header: String
        get() = "@@ -$oldStart,$oldCount +$newStart,$newCount @@"

    val addedCount: Int
        get() = lines.count { it.type == DiffLineType.ADDED }

    val removedCount: Int
        get() = lines.count { it.type == DiffLineType.REMOVED }
}

/**
 * Computes line-level unified diffs and addressable [DiffHunk] blocks using
 * Longest Common Subsequence (LCS) for code editor inline diffs, approval previews,
 * Git diffs, and checkpoint inspection.
 */
object DiffEngine {

    fun computeUnifiedDiff(oldText: String, newText: String): List<DiffLine> {
        val oldLines = splitLines(oldText)
        val newLines = splitLines(newText)

        // Guard memory on very large files by falling back to prefix/suffix diff
        if (oldLines.size.toLong() * newLines.size.toLong() > 400_000L) {
            return computeCompactDiff(oldLines, newLines)
        }

        val m = oldLines.size
        val n = newLines.size
        val dp = Array(m + 1) { IntArray(n + 1) }

        for (i in m - 1 downTo 0) {
            for (j in n - 1 downTo 0) {
                dp[i][j] = if (oldLines[i] == newLines[j]) {
                    dp[i + 1][j + 1] + 1
                } else {
                    maxOf(dp[i + 1][j], dp[i][j + 1])
                }
            }
        }

        val result = mutableListOf<DiffLine>()
        var i = 0
        var j = 0
        while (i < m && j < n) {
            when {
                oldLines[i] == newLines[j] -> {
                    result.add(DiffLine(DiffLineType.CONTEXT, i + 1, j + 1, oldLines[i]))
                    i++
                    j++
                }
                dp[i + 1][j] >= dp[i][j + 1] -> {
                    result.add(DiffLine(DiffLineType.REMOVED, i + 1, null, oldLines[i]))
                    i++
                }
                else -> {
                    result.add(DiffLine(DiffLineType.ADDED, null, j + 1, newLines[j]))
                    j++
                }
            }
        }
        while (i < m) {
            result.add(DiffLine(DiffLineType.REMOVED, i + 1, null, oldLines[i]))
            i++
        }
        while (j < n) {
            result.add(DiffLine(DiffLineType.ADDED, null, j + 1, newLines[j]))
            j++
        }
        return result
    }

    /**
     * Groups a unified diff into discrete [DiffHunk] blocks with up to [contextLines]
     * lines of unchanged context around each changed region.
     */
    fun computeDiffHunks(
        oldText: String,
        newText: String,
        contextLines: Int = 3
    ): List<DiffHunk> {
        val diff = computeUnifiedDiff(oldText, newText)
        if (diff.none { it.type != DiffLineType.CONTEXT }) return emptyList()

        val ctx = contextLines.coerceAtLeast(0)
        val changedIndices = diff.indices.filter { diff[it].type != DiffLineType.CONTEXT }
        val ranges = mutableListOf<IntRange>()

        var start = (changedIndices.first() - ctx).coerceAtLeast(0)
        var end = (changedIndices.first() + ctx).coerceAtMost(diff.lastIndex)
        for (idx in changedIndices.drop(1)) {
            val nextStart = (idx - ctx).coerceAtLeast(0)
            val nextEnd = (idx + ctx).coerceAtMost(diff.lastIndex)
            if (nextStart <= end + 1) {
                end = maxOf(end, nextEnd)
            } else {
                ranges.add(start..end)
                start = nextStart
                end = nextEnd
            }
        }
        ranges.add(start..end)

        return ranges.mapIndexed { hunkIndex, range ->
            val hunkLines = diff.subList(range.first, range.last + 1).toList()
            val oldCount = hunkLines.count { it.type != DiffLineType.ADDED }
            val newCount = hunkLines.count { it.type != DiffLineType.REMOVED }
            val oldStart = hunkLines.firstOrNull { it.oldLineNumber != null }?.oldLineNumber ?: 1
            val newStart = hunkLines.firstOrNull { it.newLineNumber != null }?.newLineNumber ?: 1
            DiffHunk(
                id = "hunk_${hunkIndex}_${oldStart}_${newStart}",
                index = hunkIndex,
                oldStart = oldStart,
                oldCount = oldCount,
                newStart = newStart,
                newCount = newCount,
                lines = hunkLines,
                status = DiffHunkStatus.PENDING
            )
        }
    }

    /**
     * Reconstructs file content by applying only the hunks whose IDs are in [acceptedHunkIds]
     * (all other hunks keep the original [oldText] lines).
     */
    fun applyHunkDecisions(
        oldText: String,
        hunks: List<DiffHunk>,
        acceptedHunkIds: Set<String>
    ): String {
        if (hunks.isEmpty()) return oldText
        val originalLines = splitLines(oldText)
        val result = mutableListOf<String>()
        var cursor = 0 // 0-based index into originalLines

        val sortedHunks = hunks.sortedBy { it.oldStart }
        for (hunk in sortedHunks) {
            val hunkOldStartIdx = if (hunk.oldCount == 0) {
                (hunk.oldStart - 1).coerceIn(0, originalLines.size)
            } else {
                (hunk.oldStart - 1).coerceIn(0, originalLines.size)
            }

            // Copy unchanged lines before this hunk
            while (cursor < hunkOldStartIdx && cursor < originalLines.size) {
                result.add(originalLines[cursor])
                cursor++
            }

            val accept = hunk.id in acceptedHunkIds
            if (accept) {
                for (line in hunk.lines) {
                    if (line.type != DiffLineType.REMOVED) {
                        result.add(line.text)
                    }
                }
            } else {
                for (line in hunk.lines) {
                    if (line.type != DiffLineType.ADDED) {
                        result.add(line.text)
                    }
                }
            }
            cursor = (hunkOldStartIdx + hunk.oldCount).coerceAtMost(originalLines.size)
        }

        // Copy remaining trailing lines
        while (cursor < originalLines.size) {
            result.add(originalLines[cursor])
            cursor++
        }

        return result.joinToString("\n")
    }

    /**
     * Convenience helper returning the new content when a single hunk's status changes
     * in a pending-diff review session.
     * Hunks marked ACCEPTED apply the new lines; REJECTED or PENDING keep the chosen default.
     */
    fun resolveContentWithHunkStates(
        oldText: String,
        hunks: List<DiffHunk>,
        keepPendingAsNew: Boolean = true
    ): String {
        val acceptedIds = hunks
            .filter {
                it.status == DiffHunkStatus.ACCEPTED ||
                    (keepPendingAsNew && it.status == DiffHunkStatus.PENDING)
            }
            .map { it.id }
            .toSet()
        return applyHunkDecisions(oldText, hunks, acceptedIds)
    }

    fun formatAsUnifiedText(path: String, oldText: String, newText: String, maxLines: Int = 80): String {
        val diff = computeUnifiedDiff(oldText, newText)
        val changed = diff.filter { it.type != DiffLineType.CONTEXT }
        if (changed.isEmpty()) return "No changes in $path"
        val sb = StringBuilder()
        sb.appendLine("--- a/$path")
        sb.appendLine("+++ b/$path")
        diff.take(maxLines).forEach { line ->
            val prefix = when (line.type) {
                DiffLineType.ADDED -> "+"
                DiffLineType.REMOVED -> "-"
                DiffLineType.CONTEXT -> " "
            }
            sb.appendLine("$prefix ${line.text}")
        }
        if (diff.size > maxLines) {
            sb.appendLine("... (${diff.size - maxLines} more lines)")
        }
        return sb.toString().trimEnd()
    }

    private fun splitLines(text: String): List<String> =
        if (text.isEmpty()) emptyList() else text.split("\n")

    private fun computeCompactDiff(oldLines: List<String>, newLines: List<String>): List<DiffLine> {
        var prefix = 0
        while (prefix < oldLines.size && prefix < newLines.size && oldLines[prefix] == newLines[prefix]) {
            prefix++
        }
        var oldEnd = oldLines.size - 1
        var newEnd = newLines.size - 1
        while (oldEnd >= prefix && newEnd >= prefix && oldLines[oldEnd] == newLines[newEnd]) {
            oldEnd--
            newEnd--
        }
        val out = mutableListOf<DiffLine>()
        for (k in maxOf(0, prefix - 2) until prefix) {
            out.add(DiffLine(DiffLineType.CONTEXT, k + 1, k + 1, oldLines[k]))
        }
        for (k in prefix..oldEnd) {
            out.add(DiffLine(DiffLineType.REMOVED, k + 1, null, oldLines[k]))
        }
        for (k in prefix..newEnd) {
            out.add(DiffLine(DiffLineType.ADDED, null, k + 1, newLines[k]))
        }
        val suffixStartOld = oldEnd + 1
        val suffixStartNew = newEnd + 1
        for (offset in 0 until minOf(2, oldLines.size - suffixStartOld)) {
            out.add(
                DiffLine(
                    DiffLineType.CONTEXT,
                    suffixStartOld + offset + 1,
                    suffixStartNew + offset + 1,
                    oldLines[suffixStartOld + offset]
                )
            )
        }
        return out
    }
}
