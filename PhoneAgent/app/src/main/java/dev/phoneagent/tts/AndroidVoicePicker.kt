package dev.phoneagent.tts

/**
 * Pick a **natural** on-device TTS voice instead of Pico / compact / robotic
 * defaults. Among the good ones, [seed] picks a stable unique voice so CRADEL
 * does not sound identical on every phone.
 */
object AndroidVoicePicker {

    data class Candidate(
        val name: String,
        val localeTag: String,
        val network: Boolean,
        val quality: Int,
    )

    private val ROBOT = listOf("pico", "compact", "robot", "eSpeak", "svox")
    private val NATURAL = listOf("neural", "natural", "wavenet", "journey", "echo", "onyx")

    fun score(c: Candidate, wantLang: String, localOnly: Boolean): Int {
        val n = c.name.lowercase()
        if (ROBOT.any { n.contains(it.lowercase()) }) return 0
        if (localOnly && c.network) return 0
        var s = 5 + (c.quality / 100).coerceIn(0, 5)
        val lang = wantLang.lowercase().take(2)
        if (c.localeTag.lowercase().startsWith(lang)) s += 15
        for (hint in NATURAL) if (n.contains(hint)) s += 20
        return s
    }

    fun pick(
        voices: List<Candidate>,
        wantLang: String,
        seed: String,
        localOnly: Boolean,
    ): Candidate? {
        val ranked = voices.sortedByDescending { score(it, wantLang, localOnly) }
        val good = ranked.filter { score(it, wantLang, localOnly) >= 20 }
        val pool = good.ifEmpty { ranked.filter { score(it, wantLang, localOnly) > 0 }.ifEmpty { ranked } }
        if (pool.isEmpty()) return null
        val idx = (seed.hashCode().toLong() and 0x7fffffffL).toInt() % pool.size
        return pool[idx]
    }
}
