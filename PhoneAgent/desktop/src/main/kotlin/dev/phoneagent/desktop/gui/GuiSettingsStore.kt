package dev.phoneagent.desktop.gui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * In-memory settings the GUI edits and the controller reads at run start.
 * The API key never leaves this process, is never logged, and the settings
 * line ([GuiRunSettings.modelLine]) never includes it.
 */
class GuiSettingsStore(initial: GuiRunSettings = GuiRunSettings()) {
    private val _value = MutableStateFlow(initial)
    val flow: StateFlow<GuiRunSettings> = _value.asStateFlow()
    val value: GuiRunSettings get() = _value.value

    fun update(transform: (GuiRunSettings) -> GuiRunSettings) {
        _value.update(transform)
    }
}
