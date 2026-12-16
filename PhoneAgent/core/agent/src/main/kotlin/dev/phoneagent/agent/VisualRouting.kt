package dev.phoneagent.agent

/** Route explicit creative and interactive requests to the visual workspace. */
object VisualRouting {
    enum class Mode { CANVAS, CAMERA, AMBIGUOUS }
    private val creative = Regex("""\b(?:draw|sketch|illustrate|paint)\b""", RegexOption.IGNORE_CASE)
    private val camera = Regex("""\b(?:camera|live stream|live view)\b""", RegexOption.IGNORE_CASE)
    private val action = Regex("""\b(?:open|start|show|use|turn on|watch|look|see|stream)\b""", RegexOption.IGNORE_CASE)
    private val play = Regex("""\bplay\b""", RegexOption.IGNORE_CASE)
    private val media = Regex("""\b(?:music|song|songs|video|movie|podcast|playlist|spotify|youtube)\b""", RegexOption.IGNORE_CASE)
    private val gameplay = Regex("""\b(?:game|with me|against me|together)\b""", RegexOption.IGNORE_CASE)
    private val nonArt = Regex("""\b(?:money|cash|funds|blood|conclusions?)\b""", RegexOption.IGNORE_CASE)
    private val advice = Regex("""\b(?:how to|how do|how can|what is|explain|why)\b""", RegexOption.IGNORE_CASE)
    fun match(text: String): Mode? {
        if (advice.containsMatchIn(text)) return null
        if (camera.containsMatchIn(text) && action.containsMatchIn(text)) return Mode.CAMERA
        if (creative.containsMatchIn(text) && !nonArt.containsMatchIn(text)) return Mode.CANVAS
        if (play.containsMatchIn(text) && !media.containsMatchIn(text)) {
            return if (gameplay.containsMatchIn(text)) Mode.CAMERA else Mode.AMBIGUOUS
        }
        return null
    }
}
