package dev.phoneagent.auth

/** Which tab of the sign-in screen is showing. Both tabs use the same OpenAI sign-in. */
enum class AuthTab { LOG_IN, SIGN_UP }

/** The one primary action the sign-in screen offers right now. */
enum class PrimaryAction {
    /** Start OpenAI sign-in (log in or create the account on OpenAI's page). */
    CONNECT,
    /** Start sign-in again because the connection expired, was revoked, or needs re-approval. */
    RECONNECT,
    /** Nothing to do: the connection is healthy. */
    NONE,
    /** Sign-in is not configured in this build, so no action is possible. */
    UNAVAILABLE,
}

/**
 * What the sign-in screen shows. Pure, so the copy and the enabled action are unit-tested
 * without Android.
 */
data class AuthScreenModel(
    val title: String,
    val primary: PrimaryAction,
    val primaryLabel: String,
    val note: String,
    val showSignOut: Boolean,
) {
    companion object {
        fun build(tab: AuthTab, state: ConnectionState, signedIn: Boolean, configured: Boolean): AuthScreenModel {
            if (signedIn) {
                val primary = when {
                    state == ConnectionState.GRANTED -> PrimaryAction.NONE
                    !configured -> PrimaryAction.UNAVAILABLE
                    else -> PrimaryAction.RECONNECT
                }
                return AuthScreenModel(
                    title = "Your ChatGPT account",
                    primary = primary,
                    primaryLabel = if (primary == PrimaryAction.RECONNECT) "Reconnect with ChatGPT" else "",
                    note = state.recovery,
                    showSignOut = true,
                )
            }
            if (!configured) {
                return AuthScreenModel(
                    title = "Log in or sign up",
                    primary = PrimaryAction.UNAVAILABLE,
                    primaryLabel = "Unavailable in this build",
                    note = "Sign-in is not set up in this build yet. Local tools work without an account. " +
                        "For cloud answers, add your own API key in Settings → Providers.",
                    showSignOut = false,
                )
            }
            return when (tab) {
                AuthTab.LOG_IN -> AuthScreenModel(
                    title = "Log in",
                    primary = PrimaryAction.CONNECT,
                    primaryLabel = "Log in with ChatGPT",
                    note = "You'll continue on OpenAI's sign-in page, then return here. " +
                        "Local tools work without an account.",
                    showSignOut = false,
                )
                AuthTab.SIGN_UP -> AuthScreenModel(
                    title = "Sign up",
                    primary = PrimaryAction.CONNECT,
                    primaryLabel = "Create account with ChatGPT",
                    note = "New to ChatGPT? You'll create your account on OpenAI's page, then return here " +
                        "signed in. Plan limits apply. Local tools work without an account.",
                    showSignOut = false,
                )
            }
        }
    }
}
