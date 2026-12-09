package dev.phoneagent.data

/**
 * Starter tasks, grouped by how risky they are.
 *
 * Small models do far better with concrete goals than with "do something useful", and a user
 * facing a blank box tends to type something too vague. Templates are deliberately short and
 * deterministic (Settings, app launches, reading state) so the first run a person tries is one
 * that can actually succeed, and none of the defaults touch money or messaging.
 *
 * Pure Kotlin, unit tested (uniqueness, placeholder substitution, no accidental overlap).
 */
object TaskTemplates {

    data class Template(
        val id: String,
        val title: String,
        val task: String,
        val category: Category,
        val needsArgHint: String? = null
    )

    enum class Category(val label: String) {
        SETTINGS("Settings"),
        APPS("Apps"),
        INFO("Reading state"),
        MESSAGING("Messaging (asks approval)")
    }

    private val TEMPLATES = listOf(
        Template(
            id = "wifi_on",
            title = "Turn on Wi-Fi",
            task = "Open Settings and turn on Wi-Fi.",
            category = Category.SETTINGS
        ),
        Template(
            id = "wifi_off",
            title = "Turn off Wi-Fi",
            task = "Open Settings and turn off Wi-Fi.",
            category = Category.SETTINGS
        ),
        Template(
            id = "bluetooth_on",
            title = "Turn on Bluetooth",
            task = "Open Settings and turn on Bluetooth.",
            category = Category.SETTINGS
        ),
        Template(
            id = "airplane_on",
            title = "Turn on Airplane mode",
            task = "Open Settings and turn on Airplane mode.",
            category = Category.SETTINGS
        ),
        Template(
            id = "brightness_max",
            title = "Set brightness to maximum",
            task = "Open Settings, go to Display, and set the brightness slider to maximum.",
            category = Category.SETTINGS
        ),
        Template(
            id = "open_settings",
            title = "Open Settings",
            task = "Open the Settings app.",
            category = Category.APPS
        ),
        Template(
            id = "open_app",
            title = "Open an app",
            task = "Open {app}.",
            category = Category.APPS,
            needsArgHint = "app name, e.g. Chrome"
        ),
        Template(
            id = "battery_level",
            title = "Report the battery level",
            task = "Open Settings > Battery and tell me the current battery percentage.",
            category = Category.INFO
        ),
        Template(
            id = "storage",
            title = "Report free storage",
            task = "Open Settings > Storage and tell me how much space is free.",
            category = Category.INFO
        ),
        Template(
            id = "wifi_name",
            title = "Which Wi-Fi am I on?",
            task = "Open Settings > Wi-Fi and tell me the name of the connected network.",
            category = Category.INFO
        ),
        Template(
            id = "send_message",
            title = "Send a message",
            task = "Open {app} and send the message \"{message}\" to {contact}.",
            category = Category.MESSAGING,
            needsArgHint = "app, message, contact"
        )
    )

    fun all(): List<Template> = TEMPLATES

    fun byCategory(): Map<Category, List<Template>> =
        TEMPLATES.groupBy { it.category }

    fun byId(id: String): Template? = TEMPLATES.firstOrNull { it.id == id }

    /** Fills {placeholders}. Unknown placeholders are left visible so the user notices them. */
    fun fill(template: Template, values: Map<String, String>): String {
        var text = template.task
        for ((key, value) in values) {
            if (value.isBlank()) continue
            text = text.replace("{$key}", value.trim())
        }
        return text
    }

    /** Placeholders remaining in a rendered task, e.g. ["app"]. */
    fun missingPlaceholders(rendered: String): List<String> =
        Regex("\\{([a-zA-Z0-9_]+)}").findAll(rendered).map { it.groupValues[1] }.toList()

    /** True when the task is complete enough to run (no unfilled placeholders). */
    fun isRunnable(rendered: String): Boolean = missingPlaceholders(rendered).isEmpty()
}
