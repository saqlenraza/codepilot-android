package com.example.runtime

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Lightweight native Android TextToSpeech notifier.
 * Speaks "Your task is done." when an agent task completes and the user has voice alerts enabled.
 */
class TaskVoiceNotifier(context: Context) {

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var isReady: Boolean = false

    @Volatile
    private var pendingPhrase: String? = null

    init {
        runCatching {
            tts = TextToSpeech(context.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale.US
                    isReady = true
                    val queued = pendingPhrase
                    pendingPhrase = null
                    if (!queued.isNullOrBlank()) {
                        tts?.speak(queued, TextToSpeech.QUEUE_FLUSH, null, "codepilot_done")
                    }
                }
            }
        }
    }

    fun speakTaskDone(enabled: Boolean) {
        if (!enabled) return
        val phrase = "Your task is done."
        if (isReady) {
            runCatching {
                tts?.speak(phrase, TextToSpeech.QUEUE_FLUSH, null, "codepilot_done")
            }
        } else {
            pendingPhrase = phrase
        }
    }

    fun shutdown() {
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        isReady = false
    }
}
