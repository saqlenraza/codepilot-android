package com.example.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiffEngineHunkTest {

    @Test
    fun computeDiffHunks_returnsEmptyWhenTextsMatch() {
        val text = "line 1\nline 2\nline 3"
        assertTrue(DiffEngine.computeDiffHunks(text, text).isEmpty())
    }

    @Test
    fun computeDiffHunks_splitsDistantEditsIntoDiscreteHunks() {
        val baseLines = (1..20).map { "line $it" }
        val modifiedLines = baseLines.toMutableList().apply {
            this[1] = "line 2 modified"
            this[18] = "line 19 modified"
        }

        val oldText = baseLines.joinToString("\n")
        val newText = modifiedLines.joinToString("\n")

        val hunks = DiffEngine.computeDiffHunks(oldText, newText, contextLines = 1)
        assertEquals(2, hunks.size)
        assertEquals(0, hunks[0].index)
        assertEquals(1, hunks[1].index)
        assertEquals(1, hunks[0].addedCount)
        assertEquals(1, hunks[0].removedCount)
        assertTrue(hunks[0].header.startsWith("@@ -"))
        assertTrue(hunks[1].header.startsWith("@@ -"))
    }

    @Test
    fun applyHunkDecisions_supportsPartialAcceptAndReject() {
        val baseLines = (1..20).map { "line $it" }
        val modifiedLines = baseLines.toMutableList().apply {
            this[1] = "ALPHA"
            this[18] = "OMEGA"
        }
        val oldText = baseLines.joinToString("\n")
        val newText = modifiedLines.joinToString("\n")

        val hunks = DiffEngine.computeDiffHunks(oldText, newText, contextLines = 1)
        assertEquals(2, hunks.size)

        // Accept only first hunk, reject second hunk
        val onlyFirst = DiffEngine.applyHunkDecisions(oldText, hunks, setOf(hunks[0].id))
        val onlyFirstLines = onlyFirst.split("\n")
        assertEquals("ALPHA", onlyFirstLines[1])
        assertEquals("line 19", onlyFirstLines[18])

        // Reject all hunks -> original text
        val rejectAll = DiffEngine.applyHunkDecisions(oldText, hunks, emptySet())
        assertEquals(oldText, rejectAll)

        // Accept all hunks -> full new text
        val acceptAll = DiffEngine.applyHunkDecisions(oldText, hunks, hunks.map { it.id }.toSet())
        assertEquals(newText, acceptAll)
    }

    @Test
    fun resolveContentWithHunkStates_respectsAcceptedRejectedAndPending() {
        val baseLines = (1..20).map { "row $it" }
        val modifiedLines = baseLines.toMutableList().apply {
            this[2] = "NEW_THREE"
            this[17] = "NEW_EIGHTEEN"
        }
        val oldText = baseLines.joinToString("\n")
        val newText = modifiedLines.joinToString("\n")
        val hunks = DiffEngine.computeDiffHunks(oldText, newText, contextLines = 1)

        val reviewed = listOf(
            hunks[0].copy(status = DiffHunkStatus.REJECTED),
            hunks[1].copy(status = DiffHunkStatus.ACCEPTED)
        )
        val resolved = DiffEngine.resolveContentWithHunkStates(oldText, reviewed, keepPendingAsNew = false)
        val lines = resolved.split("\n")
        assertEquals("row 3", lines[2])
        assertEquals("NEW_EIGHTEEN", lines[17])
    }
}
