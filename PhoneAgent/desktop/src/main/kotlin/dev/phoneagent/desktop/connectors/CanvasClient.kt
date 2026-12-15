package dev.phoneagent.desktop.connectors

typealias CanvasClient = dev.phoneagent.connectors.CanvasClient

/** Daily web apps CRADEL can open in the browser (UIA/CDP/os). Tokens stay out of this list. */
object DailyApps {
    data class App(val id: String, val title: String, val url: String)

    val ALL = listOf(
        App("gmail", "Gmail", "https://mail.google.com/"),
        App("calendar", "Google Calendar", "https://calendar.google.com/"),
        App("drive", "Google Drive", "https://drive.google.com/"),
        App("canvas", "Canvas", "https://canvas.instructure.com/"),
        App("whatsapp", "WhatsApp Web", "https://web.whatsapp.com/"),
        App("notion", "Notion", "https://www.notion.so/"),
    )
}
