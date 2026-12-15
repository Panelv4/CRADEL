package dev.phoneagent.tts

import android.os.Build
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Applies [AndroidVoicePicker] to a ready [TextToSpeech] engine. */
object AndroidTts {

    fun applyNaturalVoice(
        engine: TextToSpeech,
        localOnly: Boolean,
        seed: String = Build.MODEL,
    ) {
        val locale = Locale.getDefault()
        val voices = runCatching { engine.voices?.toList().orEmpty() }.getOrDefault(emptyList())
        val candidates = voices.map { voice ->
            AndroidVoicePicker.Candidate(
                name = voice.name,
                localeTag = runCatching { voice.locale.toLanguageTag() }.getOrDefault(voice.locale.language),
                network = voice.isNetworkConnectionRequired,
                quality = voice.quality,
            )
        }
        val pick = AndroidVoicePicker.pick(candidates, locale.toLanguageTag(), seed, localOnly)
        val chosen = pick?.let { selected -> voices.firstOrNull { it.name == selected.name } }
        if (chosen != null) engine.voice = chosen else engine.language = locale
        engine.setSpeechRate(0.94f)
        engine.setPitch(1.04f)
    }
}
