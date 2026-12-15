package dev.phoneagent.tts

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AndroidVoicePickerTest {

    @Test
    fun `robotic defaults score zero`() {
        val pico = AndroidVoicePicker.Candidate("Pico TTS", "en-US", network = false, quality = 300)
        val compact = AndroidVoicePicker.Candidate("en-us-x-compact", "en-US", network = false, quality = 400)
        val neural = AndroidVoicePicker.Candidate("en-us-x-neural", "en-US", network = false, quality = 400)
        assertEquals(0, AndroidVoicePicker.score(pico, "en", localOnly = true))
        assertEquals(0, AndroidVoicePicker.score(compact, "en", localOnly = true))
        assertTrue(AndroidVoicePicker.score(neural, "en", localOnly = true) >= 20)
        assertTrue(AndroidVoicePicker.score(neural, "en", localOnly = true) > AndroidVoicePicker.score(pico, "en", localOnly = true))
    }

    @Test
    fun `local-only drops network voices`() {
        val cloud = AndroidVoicePicker.Candidate("en-us-wavenet", "en-US", network = true, quality = 500)
        assertEquals(0, AndroidVoicePicker.score(cloud, "en", localOnly = true))
        assertTrue(AndroidVoicePicker.score(cloud, "en", localOnly = false) >= 20)
    }

    @Test
    fun `seed picks a stable unique voice among natural ones`() {
        val voices = listOf(
            AndroidVoicePicker.Candidate("Pico TTS", "en-US", network = false, quality = 200),
            AndroidVoicePicker.Candidate("en-us-neural-A", "en-US", network = false, quality = 400),
            AndroidVoicePicker.Candidate("en-us-neural-B", "en-US", network = false, quality = 400),
        )
        val a = AndroidVoicePicker.pick(voices, "en", "alice", localOnly = true)
        val b = AndroidVoicePicker.pick(voices, "en", "alice", localOnly = true)
        assertEquals(a, b)
        assertNotNull(a)
        assertTrue(a!!.name.contains("neural"))
    }
}
