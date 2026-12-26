package com.example.runtime

import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VoiceInputStateReducerTest {

    @Test
    fun onStartAndRmsClamp_updatesListeningStateSafely() {
        val started = VoiceInputStateReducer.onStart("en-IN")
        assertTrue(started is VoiceInputState.Listening)
        val high = VoiceInputStateReducer.onRmsChanged(started, 99f) as VoiceInputState.Listening
        assertEquals(12f, high.rmsDb, 0.001f)
        val low = VoiceInputStateReducer.onRmsChanged(high, -20f) as VoiceInputState.Listening
        assertEquals(-2f, low.rmsDb, 0.001f)
    }

    @Test
    fun onPartialTranscript_ignoresBlankAndPreservesRms() {
        val listening = VoiceInputState.Listening(rmsDb = 5.5f, localeTag = "hi-IN")
        assertEquals(listening, VoiceInputStateReducer.onPartialTranscript(listening, "   "))

        val partial = VoiceInputStateReducer.onPartialTranscript(listening, "  build a landing page ")
        assertTrue(partial is VoiceInputState.Partial)
        partial as VoiceInputState.Partial
        assertEquals("build a landing page", partial.transcript)
        assertEquals(5.5f, partial.rmsDb, 0.001f)
    }

    @Test
    fun onErrorCode_mapsPermissionAndTransientErrors() {
        val permErr = VoiceInputStateReducer.onErrorCode(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
        assertTrue(permErr is VoiceInputState.Error)
        assertFalse((permErr as VoiceInputState.Error).canRetry)

        val noMatch = VoiceInputStateReducer.onErrorCode(SpeechRecognizer.ERROR_NO_MATCH)
        assertTrue(noMatch is VoiceInputState.Error)
        assertTrue((noMatch as VoiceInputState.Error).canRetry)
    }

    @Test
    fun preferredLocales_includesEnglishAndHindiFallback() {
        val locales = VoiceInputStateReducer.preferredLocales(Locale.US)
        assertTrue("en-US" in locales)
        assertTrue("en-IN" in locales)
        assertTrue("hi-IN" in locales)
    }

    @Test
    fun mergeTranscript_appendsWithSingleSpace() {
        assertEquals("hello world", VoiceInputStateReducer.mergeTranscript("", "hello world"))
        assertEquals("Fix navbar colors", VoiceInputStateReducer.mergeTranscript("Fix navbar  ", "colors"))
        assertEquals("Existing", VoiceInputStateReducer.mergeTranscript("Existing", "   "))
    }
}
