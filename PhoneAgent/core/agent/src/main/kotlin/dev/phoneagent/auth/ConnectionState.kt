package dev.phoneagent.auth

/**
 * Health of the "Connect with ChatGPT" connection, derived from real request outcomes.
 *
 * [SignedOut] is the baseline (no account connected, guest mode). The other four are the
 * states the product surfaces; each has a non-technical recovery action in the UI.
 */
enum class ConnectionState(val recovery: String) {
    SIGNED_OUT("Connect with ChatGPT or add your own API key to use cloud answers."),
    GRANTED("Connected. Cloud answers use your ChatGPT plan."),
    CAPPED_OR_EXHAUSTED("You've reached your ChatGPT plan limit for now. Try again later, or add your own API key."),
    NOT_ELIGIBLE("Your ChatGPT account can't share plan usage with this app. Check your plan, or add your own API key."),
    REVOKED("Your ChatGPT connection was revoked or expired. Reconnect to continue.");
}

/** Outcome of one request, as seen by the connection state machine. */
sealed class ConnectionEvent {
    /** A request on plan usage succeeded. */
    object RequestSucceeded : ConnectionEvent()

    /** HTTP error from an OpenAI call. */
    data class HttpError(val code: Int, val body: String = "") : ConnectionEvent()

    /** Refresh token exchange failed with `invalid_grant` (revoked/expired refresh token). */
    object RefreshRejected : ConnectionEvent()

    /** Sign-in completed; [planUsageGranted] reflects the token's plan-sharing grant. */
    data class SignedIn(val planUsageGranted: Boolean, val planUsageRequested: Boolean) : ConnectionEvent()

    /** User logged out (local state cleared, after revocation). */
    object LoggedOut : ConnectionEvent()
}

/**
 * Pure transition function. Returns the new state, or null when the event is transient and
 * must NOT change the state (e.g. a network timeout or a 5xx — we don't want a flaky network to
 * tell the user their account was revoked).
 */
object ConnectionStateMachine {
    fun next(current: ConnectionState, event: ConnectionEvent): ConnectionState? = when (event) {
        is ConnectionEvent.RequestSucceeded ->
            if (current == ConnectionState.SIGNED_OUT) null else ConnectionState.GRANTED

        is ConnectionEvent.HttpError -> when (event.code) {
            401 -> ConnectionState.REVOKED
            402, 429 -> ConnectionState.CAPPED_OR_EXHAUSTED
            403 -> if (looksLikeEligibility(event.body)) ConnectionState.NOT_ELIGIBLE else ConnectionState.REVOKED
            else -> null
        }

        is ConnectionEvent.RefreshRejected -> ConnectionState.REVOKED

        is ConnectionEvent.SignedIn -> when {
            event.planUsageRequested && !event.planUsageGranted -> ConnectionState.NOT_ELIGIBLE
            else -> ConnectionState.GRANTED
        }

        is ConnectionEvent.LoggedOut -> ConnectionState.SIGNED_OUT
    }

    private fun looksLikeEligibility(body: String): Boolean {
        val b = body.lowercase()
        return "not_eligible" in b || "eligib" in b || ("plan" in b && "not" in b)
    }
}
