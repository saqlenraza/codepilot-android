package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.ai.ProviderClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `read string from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("CodePilot", appName)
    }

    @Test
    fun mainActivity_bootsWithoutCrashing() {
        val controller = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        assertFalse(activity.isFinishing)
        controller.pause().stop().destroy()
    }

    @Test
    fun providerClient_sanitizesMcpJsonSchemaForGeminiAndOpenAi() {
        val rawMcpSchema = JSONObject(
            """
            {
              "${"$"}schema": "https://json-schema.org/draft/2020-12/schema",
              "type": "object",
              "additionalProperties": false,
              "properties": {
                "query": {
                  "type": ["string", "null"],
                  "description": "Search query",
                  "minLength": 1,
                  "default": "hello"
                },
                "tags": {
                  "type": "array"
                }
              },
              "required": ["query", "nonexistent_field"]
            }
            """.trimIndent()
        )

        val cleanGemini = ProviderClient.sanitizeSchemaForGemini(rawMcpSchema)
        assertFalse(cleanGemini.has("\$schema"))
        assertFalse(cleanGemini.has("additionalProperties"))
        assertEquals("object", cleanGemini.getString("type"))

        val props = cleanGemini.getJSONObject("properties")
        val queryProp = props.getJSONObject("query")
        assertEquals("string", queryProp.getString("type"))
        assertTrue(queryProp.getBoolean("nullable"))
        assertFalse(queryProp.has("minLength"))
        assertFalse(queryProp.has("default"))

        val tagsProp = props.getJSONObject("tags")
        assertEquals("array", tagsProp.getString("type"))
        assertEquals("string", tagsProp.getJSONObject("items").getString("type"))

        val req = cleanGemini.getJSONArray("required")
        assertEquals(1, req.length())
        assertEquals("query", req.getString(0))

        val cleanOpenAi = ProviderClient.sanitizeSchemaForOpenAi(rawMcpSchema)
        assertFalse(cleanOpenAi.has("\$schema"))
        assertEquals("object", cleanOpenAi.getString("type"))
    }
}
