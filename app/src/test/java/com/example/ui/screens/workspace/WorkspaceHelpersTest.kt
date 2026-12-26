package com.example.ui.screens.workspace

import com.example.agent.AgentPlanStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class WorkspaceHelpersTest {

    @Test
    fun formatShellDisplayPath_hidesAndroidInternalPaths() {
        val root = "/data/user/0/com.aistudio.codepilot.kxvqrm/files/projects/MyApp3"
        assertEquals(
            "~/MyApp3",
            formatShellDisplayPath(root, root, "MyApp3")
        )
        assertEquals(
            "~/MyApp3/src/components",
            formatShellDisplayPath("$root/src/components", root, "MyApp3")
        )
        val saf = "/data/data/com.aistudio.codepilot.kxvqrm/files/saf_staging/uuid-123/lib"
        val formattedSaf = formatShellDisplayPath(saf, null, "Landing page")
        assertEquals("~/Landing page/lib", formattedSaf)
        assertFalse(formattedSaf.contains("/data/data"))
        assertFalse(formattedSaf.contains("/data/user"))
    }

    @Test
    fun deriveAgentStatusPhase_coversAllFiveStates() {
        assertEquals(
            AgentStatusPhase.IDLE,
            deriveAgentStatusPhase(false, "", "", emptyList(), hasCompletedOutput = false)
        )
        assertEquals(
            AgentStatusPhase.DONE,
            deriveAgentStatusPhase(false, "", "", emptyList(), hasCompletedOutput = true)
        )
        assertEquals(
            AgentStatusPhase.PLANNING,
            deriveAgentStatusPhase(true, "Planning edits...", "", emptyList(), hasCompletedOutput = false)
        )
        assertEquals(
            AgentStatusPhase.WRITING_FILES,
            deriveAgentStatusPhase(true, "Writing index.html", "", emptyList(), hasCompletedOutput = false)
        )
        assertEquals(
            AgentStatusPhase.RUNNING,
            deriveAgentStatusPhase(true, "Running npm test", "", emptyList(), hasCompletedOutput = false)
        )
        assertEquals(
            AgentStatusPhase.DONE,
            deriveAgentStatusPhase(
                false,
                "",
                "",
                listOf(AgentPlanStep("Build UI", "completed")),
                hasCompletedOutput = false
            )
        )
    }
}
