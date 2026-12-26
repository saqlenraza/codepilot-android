package com.example.ai

import com.example.data.local.ProviderConfigEntity
import com.example.ui.icons.projectTypeVisualFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ProviderNamingTest {

    @Test
    fun primaryProvider_neverDisplaysBackupSuffix() {
        val legacyBackupPromoted = ProviderConfigEntity(
            id = "provider_fb_1234",
            name = "Google Gemini Backup",
            providerType = ProviderType.GEMINI.id,
            baseUrl = ProviderType.GEMINI.defaultBaseUrl,
            endpointPath = ProviderType.GEMINI.defaultEndpoint,
            modelId = "gemini-3.8-flash",
            authType = ProviderType.GEMINI.defaultAuthType,
            priorityOrder = 0
        )

        val cleaned = legacyBackupPromoted.cleanDisplayName(isPrimary = true)
        assertEquals("Google Gemini", cleaned)
        assertFalse(cleaned.contains("Backup", ignoreCase = true))
    }

    @Test
    fun activeModelDisplayName_formatsKnownAndDynamicModels() {
        val gemini = ProviderType.createPreset(ProviderType.GEMINI, 0, true)
        assertEquals("Gemini 3.8 Flash", gemini.activeModelDisplayName())

        val dynamicGemini = gemini.copy(modelId = "models/gemini-2.5-flash-preview")
        assertEquals("Gemini 2.5 Flash Preview", dynamicGemini.activeModelDisplayName())

        val claude = ProviderType.createPreset(ProviderType.ANTHROPIC, 0, true)
        assertEquals("Claude Sonnet 4", claude.activeModelDisplayName())

        val openai = ProviderType.createPreset(ProviderType.OPENAI, 0, true)
        assertEquals("GPT-4.1", openai.activeModelDisplayName())
    }

    @Test
    fun projectTypeVisualFor_mapsAllSupportedTypes() {
        assertEquals("HTML", projectTypeVisualFor("Web HTML/CSS/JS").shortLabel)
        assertEquals("React", projectTypeVisualFor("React / TypeScript").shortLabel)
        assertEquals("Node", projectTypeVisualFor("Node.js / JS").shortLabel)
        assertEquals("Python", projectTypeVisualFor("Python").shortLabel)
        assertEquals("Kotlin", projectTypeVisualFor("Kotlin / Android").shortLabel)
        assertEquals("Empty", projectTypeVisualFor("Generic").shortLabel)
    }
}
