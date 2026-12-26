package com.example.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.ai.ProviderType
import com.example.data.local.ProjectEntity
import com.example.editor.DiffEngine
import com.example.filesystem.ProjectTemplate
import com.example.ui.screens.OnboardingQuickStartContent
import com.example.ui.screens.ProjectsScreen
import com.example.ui.screens.workspace.InlineDiffHunkViewer
import com.example.ui.theme.CodePilotTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CodePilotComposeUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun onboardingQuickStart_selectsProviderLaunchesSampleAndSkips() {
        var launchedTemplate: ProjectTemplate? = null
        var skipped = false

        composeTestRule.setContent {
            CodePilotTheme {
                OnboardingQuickStartContent(
                    isTestingConnection = false,
                    connectionTestMessage = null,
                    connectionTestSucceeded = null,
                    onValidateProvider = { _, _, _, _ -> },
                    onSaveProvider = { _, _, _, _ -> },
                    onTrySampleProject = { launchedTemplate = it },
                    onSkip = { skipped = true }
                )
            }
        }

        composeTestRule.onNodeWithTag("onboarding_provider_${ProviderType.OPENROUTER.id.lowercase()}")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()

        composeTestRule.onNodeWithTag("onboarding_sample_web_btn")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals(ProjectTemplate.WEB_STARTER, launchedTemplate)

        composeTestRule.onNodeWithTag("onboarding_skip_btn")
            .performScrollTo()
            .performClick()
        assertTrue(skipped)
    }

    @Test
    fun projectsScreen_rendersProjectCardAndOpensProject() {
        val sampleProject = ProjectEntity(
            id = "proj_demo",
            displayName = "Demo App",
            locationUriOrPath = "/tmp/demo",
            accessMode = "INTERNAL",
            lastOpenedAt = System.currentTimeMillis()
        )
        var openedProjectId: String? = null

        composeTestRule.setContent {
            CodePilotTheme {
                ProjectsScreen(
                    projects = listOf(sampleProject),
                    activeProvider = null,
                    hasActiveProviderKey = false,
                    pathValidation = null,
                    onValidateAndOpenPath = {},
                    onClearPathValidation = {},
                    onLaunchSafPicker = {},
                    onCreateStarterProject = { _, _ -> },
                    onOpenProject = { openedProjectId = it.id },
                    onRenameProject = { _, _ -> },
                    onRemoveFromRecents = {},
                    onOpenSettings = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("project_card_proj_demo")
            .assertIsDisplayed()
            .performClick()
        assertEquals("proj_demo", openedProjectId)
    }

    @Test
    fun inlineDiffHunkViewer_invokesPerHunkAndBulkActions() {
        val oldText = "line 1\nline 2\nline 3"
        val newText = "line 1\nline 2 updated\nline 3"
        val hunks = DiffEngine.computeDiffHunks(oldText, newText, contextLines = 1)
        var acceptedHunkId: String? = null
        var rejectedHunkId: String? = null
        var acceptedAll = false
        var rejectedAll = false

        composeTestRule.setContent {
            CodePilotTheme {
                InlineDiffHunkViewer(
                    fileName = "App.kt",
                    hunks = hunks,
                    onAcceptHunk = { acceptedHunkId = it },
                    onRejectHunk = { rejectedHunkId = it },
                    onAcceptAll = { acceptedAll = true },
                    onRejectAll = { rejectedAll = true }
                )
            }
        }

        composeTestRule.onNodeWithTag("diff_accept_hunk_0").assertIsDisplayed().performClick()
        assertEquals(hunks[0].id, acceptedHunkId)

        composeTestRule.onNodeWithTag("diff_reject_hunk_0").assertIsDisplayed().performClick()
        assertEquals(hunks[0].id, rejectedHunkId)

        composeTestRule.onNodeWithTag("diff_accept_all_btn").assertIsDisplayed().performClick()
        assertTrue(acceptedAll)

        composeTestRule.onNodeWithTag("diff_reject_all_btn").assertIsDisplayed().performClick()
        assertTrue(rejectedAll)
    }
}
