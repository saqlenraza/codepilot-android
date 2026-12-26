package com.example.runtime

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

sealed interface VoiceInputState {
    data object Idle : VoiceInputState
    data class Listening(val rmsDb: Float = 0f, val localeTag: String = "en-IN") : VoiceInputState
    data class Partial(val transcript: String, val rmsDb: Float = 0f) : VoiceInputState
    data class Error(val message: String, val canRetry: Boolean = true) : VoiceInputState
}

/**
 * Pure state-transition helper for [VoiceInputController] so voice UX logic is
 * deterministic and unit-testable without hardware microphone access.
 */
object VoiceInputStateReducer {
    fun onStart(localeTag: String): VoiceInputState =
        VoiceInputState.Listening(rmsDb = 0f, localeTag = localeTag)

    fun onRmsChanged(current: VoiceInputState, rmsDb: Float): VoiceInputState {
        val clamped = rmsDb.coerceIn(-2f, 12f)
        return when (current) {
            is VoiceInputState.Listening -> current.copy(rmsDb = clamped)
            is VoiceInputState.Partial -> current.copy(rmsDb = clamped)
            else -> current
        }
    }

    fun onPartialTranscript(current: VoiceInputState, raw: String): VoiceInputState {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return current
        val rms = when (current) {
            is VoiceInputState.Listening -> current.rmsDb
            is VoiceInputState.Partial -> current.rmsDb
            else -> 0f
        }
        return VoiceInputState.Partial(transcript = trimmed, rmsDb = rms)
    }

    fun onErrorCode(errorCode: Int): VoiceInputState = when (errorCode) {
        SpeechRecognizer.ERROR_AUDIO ->
            VoiceInputState.Error("Audio recording error. Check microphone access.")
        SpeechRecognizer.ERROR_CLIENT ->
            VoiceInputState.Error("Speech recognition stopped unexpectedly.")
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
            VoiceInputState.Error("Microphone permission is required for voice input.", canRetry = false)
        SpeechRecognizer.ERROR_NETWORK,
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
            VoiceInputState.Error("Network unavailable for speech recognition. Retry when online.")
        SpeechRecognizer.ERROR_NO_MATCH ->
            VoiceInputState.Error("Didn't catch that. Tap mic and try again.")
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
            VoiceInputState.Error("Speech recognizer is busy. Wait a moment and retry.")
        SpeechRecognizer.ERROR_SERVER ->
            VoiceInputState.Error("Speech service error. Please try again.")
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
            VoiceInputState.Error("No speech detected. Tap mic to speak again.")
        else ->
            VoiceInputState.Error("Voice input unavailable (code $errorCode).")
    }

    fun preferredLocales(deviceLocale: Locale = Locale.getDefault()): List<String> {
        val tag = deviceLocale.toLanguageTag()
        return buildList {
            if (tag.isNotBlank()) add(tag)
            if ("en-IN" !in this) add("en-IN")
            if ("hi-IN" !in this) add("hi-IN")
            if ("en-US" !in this) add("en-US")
        }
    }

    fun mergeTranscript(existingDraft: String, spoken: String): String {
        val cleanSpoken = spoken.trim()
        if (cleanSpoken.isEmpty()) return existingDraft
        val cleanBase = existingDraft.trimEnd()
        return if (cleanBase.isEmpty()) cleanSpoken else "$cleanBase $cleanSpoken"
    }
}

/**
 * Real Android [SpeechRecognizer] controller supporting partial transcript streaming,
 * live RMS volume feedback for waveform rendering, and English + Hindi/Hinglish fallback.
 */
class VoiceInputController(
    private val context: Context,
    private val onPartialResult: (String) -> Unit = {},
    private val onFinalResult: (String) -> Unit = {}
) {
    private val _state = MutableStateFlow<VoiceInputState>(VoiceInputState.Idle)
    val state: StateFlow<VoiceInputState> = _state.asStateFlow()

    private var recognizer: SpeechRecognizer? = null
    private var localeIndex: Int = 0
    private val localeCandidates: List<String> = VoiceInputStateReducer.preferredLocales()
    private var hasRetriedLocale: Boolean = false

    val activeLocaleTag: String
        get() = localeCandidates.getOrElse(localeIndex) { "en-IN" }

    fun isAvailable(): Boolean = runCatching {
        SpeechRecognizer.isRecognitionAvailable(context)
    }.getOrDefault(false)

    fun startListening(preferredLocaleTag: String? = null) {
        if (!isAvailable()) {
            _state.value = VoiceInputState.Error(
                message = "Speech recognition is not available on this device.",
                canRetry = false
            )
            return
        }
        val selectedTag = preferredLocaleTag?.takeIf { it.isNotBlank() } ?: activeLocaleTag
        hasRetriedLocale = false
        startInternal(selectedTag)
    }

    fun cycleLocale(): String {
        localeIndex = (localeIndex + 1) % localeCandidates.size
        return activeLocaleTag
    }

    private fun startInternal(localeTag: String) {
        stopInternal(destroyOnly = true)
        val instance = runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull()
        if (instance == null) {
            _state.value = VoiceInputState.Error(
                message = "Could not initialize speech recognizer.",
                canRetry = false
            )
            return
        }
        recognizer = instance
        instance.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                _state.value = VoiceInputStateReducer.onStart(localeTag)
            }

            override fun onBeginningOfSpeech() = Unit

            override fun onRmsChanged(rmsdB: Float) {
                _state.value = VoiceInputStateReducer.onRmsChanged(_state.value, rmsdB)
            }

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() = Unit

            override fun onError(error: Int) {
                // Retry once with Hindi/Hinglish fallback on language-related no-match
                if (!hasRetriedLocale &&
                    error == SpeechRecognizer.ERROR_NO_MATCH &&
                    localeCandidates.size > 1
                ) {
                    hasRetriedLocale = true
                    val fallback = if (localeTag.startsWith("hi", ignoreCase = true)) "en-IN" else "hi-IN"
                    if (fallback != localeTag) {
                        startInternal(fallback)
                        return
                    }
                }
                _state.value = VoiceInputStateReducer.onErrorCode(error)
            }

            override fun onResults(results: Bundle?) {
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                _state.value = VoiceInputState.Idle
                if (text.isNotEmpty()) {
                    onFinalResult(text)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (partial.isNotEmpty()) {
                    _state.value = VoiceInputStateReducer.onPartialTranscript(_state.value, partial)
                    onPartialResult(partial)
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, localeTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, localeTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }

        _state.value = VoiceInputStateReducer.onStart(localeTag)
        runCatching { instance.startListening(intent) }.onFailure { err ->
            _state.value = VoiceInputState.Error(
                message = err.message ?: "Failed to start voice recognition."
            )
        }
    }

    fun stopListening() {
        runCatching { recognizer?.stopListening() }
        if (_state.value is VoiceInputState.Listening || _state.value is VoiceInputState.Partial) {
            _state.value = VoiceInputState.Idle
        }
    }

    fun cancel() {
        stopInternal(destroyOnly = false)
        _state.value = VoiceInputState.Idle
    }

    fun dismissError() {
        if (_state.value is VoiceInputState.Error) {
            _state.value = VoiceInputState.Idle
        }
    }

    fun destroy() {
        stopInternal(destroyOnly = true)
        _state.value = VoiceInputState.Idle
    }

    private fun stopInternal(destroyOnly: Boolean) {
        val current = recognizer
        recognizer = null
        if (current != null) {
            runCatching { if (!destroyOnly) current.cancel() }
            runCatching { current.destroy() }
        }
    }
}
