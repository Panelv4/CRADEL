package dev.phoneagent.agent

/** Listening / thinking / speaking are exclusive. Conversation, task, and voice share this. */
enum class VoicePhase {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING,
}
