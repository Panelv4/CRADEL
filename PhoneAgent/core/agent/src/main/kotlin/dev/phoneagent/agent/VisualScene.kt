package dev.phoneagent.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.booleanOrNull

/** A deliberately small, bounded drawing language; model output is data, never code. */
data class VisualShape(
    val type: String,
    val x: Float,
    val y: Float,
    val x2: Float = 0f,
    val y2: Float = 0f,
    val radius: Float = 0f,
    val color: String = "#FFFFFF",
    val text: String = "",
    val width: Float = 0.008f,
    val cx: Float = 0f,
    val cy: Float = 0f,
    val fill: Boolean = false,
)
data class VisualScene(val message: String, val shapes: List<VisualShape>, val state: JsonObject = JsonObject(emptyMap()))

object VisualSceneParser {
    private val colorPattern = Regex("#[0-9a-fA-F]{6}")
    fun parse(raw: String): VisualScene? {
        if (raw.length > 60_000) return null
        val body = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
        val message = (root["message"] as? JsonPrimitive)?.contentOrNull?.take(600).orEmpty()
        val state = root["state"]?.let { it as? JsonObject ?: return null } ?: JsonObject(emptyMap())
        if (state.toString().length > 4_000) return null
        val array = root["shapes"] as? JsonArray ?: return null
        if (array.size > 120) return null
        fun JsonObject.number(key: String): Float? =
            (this[key] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() && it in 0.0..1.0 }?.toFloat()
        fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
        val shapes = array.map { item ->
            val o = item as? JsonObject ?: return null
            val type = o.str("type") ?: return null
            if (type !in setOf("line", "rect", "circle", "text", "curve")) return null
            val x = o.number("x") ?: return null
            val y = o.number("y") ?: return null
            val x2 = if (type == "line" || type == "rect" || type == "curve") o.number("x2") ?: return null else 0f
            val y2 = if (type == "line" || type == "rect" || type == "curve") o.number("y2") ?: return null else 0f
            val radius = if (type == "circle") o.number("radius") ?: return null else 0f
            val color = o.str("color") ?: "#FFFFFF"
            if (!colorPattern.matches(color)) return null
            val text = if (type == "text") o.str("text")?.take(100) ?: return null else ""
            val width = o.number("width")?.coerceIn(0.002f, 0.04f) ?: 0.008f
            val cx = if (type == "curve") o.number("cx") ?: return null else 0f
            val cy = if (type == "curve") o.number("cy") ?: return null else 0f
            val fill = (o["fill"] as? JsonPrimitive)?.booleanOrNull ?: false
            VisualShape(type, x, y, x2, y2, radius, color, text, width, cx, cy, fill)
        }
        return VisualScene(message, shapes, state)
    }
}
