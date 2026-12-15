package dev.phoneagent.desktop.gui

/**
 * Pick a **natural** installed SAPI voice instead of the robotic defaults
 * (David / Zira / Sam). Among the good ones, [seed] picks a stable unique
 * voice per machine so CRADEL does not sound identical on every PC.
 */
object VoicePicker {

    private val ROBOT = listOf("david", "zira", "sam", "microsoft anna", "lh")
    private val NATURAL = listOf(
        "neural", "natural", "aria", "jenny", "guy", "ryan", "sonia",
        "davis", "jane", "jason", "nancy", "sara", "tony", "onecore",
    )

    fun score(name: String): Int {
        val n = name.lowercase()
        if (ROBOT.any { n.contains(it) }) return 0
        var s = 5
        for (hint in NATURAL) if (n.contains(hint)) s += 20
        if (n.contains("online")) s -= 8 // local natural beats cloud-gated
        return s
    }

    fun pick(voices: List<String>, seed: String): String? {
        val ranked = voices
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sortedByDescending { score(it) }
        val good = ranked.filter { score(it) >= 20 }
        val pool = good.ifEmpty { ranked.filter { score(it) > 0 }.ifEmpty { ranked } }
        if (pool.isEmpty()) return null
        val idx = (seed.hashCode().toLong() and 0x7fffffffL).toInt() % pool.size
        return pool[idx]
    }
}
