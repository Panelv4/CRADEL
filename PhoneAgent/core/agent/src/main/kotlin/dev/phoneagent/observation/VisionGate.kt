package dev.phoneagent.observation

import dev.phoneagent.data.ProviderProfile

/**
 * P2-4 — the screenshot consent choke point (closes audit risk R4 / decision D7).
 *
 * An image screenshot may leave the device only when the active provider is
 * LOCAL (loopback — stays on the phone) or the user granted that specific CLOUD
 * provider screenshot consent (D18a: per-provider toggle, default off).
 *
 * This gate runs BEFORE the screenshot is captured, so a blocked capture never
 * even produces the bitmap. Text/screen-tree content is not affected — that is
 * the model's input contract; only images are gated here. Enforcement lives in
 * [dev.phoneagent.agent.AgentRuntime]'s observer, the single capture path.
 */
object VisionGate {

    sealed interface Decision {
        data object Attach : Decision
        data class Block(val reason: String) : Decision
    }

    fun decide(profile: ProviderProfile): Decision =
        if (profile.kind == ProviderProfile.Kind.LOCAL || profile.screenshotsConsented) {
            Decision.Attach
        } else {
            Decision.Block(
                "Image screenshot not sent: '${profile.label}' is a cloud provider and " +
                    "screenshot consent is off (Settings → Providers)."
            )
        }

    fun canAttach(profile: ProviderProfile): Boolean = decide(profile) is Decision.Attach
}
