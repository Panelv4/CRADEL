package dev.phoneagent.policy

import dev.phoneagent.actions.Action
import dev.phoneagent.agent.Observation

/**
 * The rules. Everything the model can do passes through here, before the executor sees it.
 *
 * Ordering per action:
 *  1. Deny — hard stops that the user cannot talk their way past in-dialog (denylisted app,
 *     unreadable/secure screen, password entry).
 *  2. RequireApproval — anything in a risk class the user has asked to confirm.
 *  3. Allow.
 *
 * This class is pure: no Android, no I/O, no timers. That is what makes it testable, and it is
 * the only place that should ever decide "is this allowed".
 */
class PolicyEngine(private val config: PolicyConfig) {

    data class PolicyConfig(
        val allowlist: Set<String> = emptySet(),
        val denylist: Set<String> = emptySet(),
        val confirmRiskyActions: Boolean = true,
        val packageName: String = "dev.phoneagent"
    )

    fun checkScreen(observation: Observation): ScreenDecision {
        val pkg = observation.packageName

        // 1. Explicit user deny wins over everything, including the allowlist.
        if (pkg != null && isDenylisted(pkg)) {
            return ScreenDecision.Deny(
                "$pkg is on your deny list. PhoneAgent will not read or act on this screen."
            )
        }

        // 2. Nothing readable: secure window, blank screen, or a dying app.
        if (observation.nodeCount == 0 || observation.treeText.isBlank()) {
            return ScreenDecision.Deny(
                "This screen cannot be read (secure window, lock screen, or still loading). " +
                    "Handing control back to you."
            )
        }

        // 3. Category default-deny: banking, wallets, password managers, authenticators.
        val category = AppClassification.classify(pkg, observation.activityName)
        if (category == AppClassification.Category.FINANCIAL_OR_SECRETS &&
            (pkg == null || !isAllowlisted(pkg))
        ) {
            return ScreenDecision.Deny(
                "Blocked by default: ${AppClassification.describe(category)} ($pkg). " +
                    "Add it to the allow list in Settings if you really want PhoneAgent here."
            )
        }
        // Security screens stay readable (the agent may need to open Settings), but every
        // action on them is escalated in checkAction().

        return ScreenDecision.Allow
    }

    fun checkAction(action: Action, observation: Observation): ActionDecision {
        val pkg = observation.packageName
        val category = AppClassification.classify(pkg, observation.activityName)

        // ---------------------------------------------------------------- hard denials
        if (pkg != null && isDenylisted(pkg)) {
            return ActionDecision.Deny(
                RiskClass.SENSITIVE,
                "$pkg is on your deny list; no actions are performed there."
            )
        }
        if (action is Action.TypeText && observation.passwordFieldPresent) {
            return ActionDecision.Deny(
                RiskClass.AUTH,
                "A password field is on screen and PhoneAgent never types into password fields."
            )
        }
        if (action is Action.OpenUrl && !isHttp(action.url)) {
            return ActionDecision.Deny(RiskClass.SENSITIVE, "Only http(s) URLs may be opened.")
        }

        // ---------------------------------------------------------------- escalations
        var risk = RiskClass.BENIGN
        var reason = ""

        fun escalate(newRisk: RiskClass, newReason: String) {
            if (newRisk.rank > risk.rank) {
                risk = newRisk
                reason = newReason
            }
        }

        if (category == AppClassification.Category.FINANCIAL_OR_SECRETS) {
            escalate(
                RiskClass.FINANCIAL,
                "This screen belongs to ${AppClassification.describe(category)} ($pkg)."
            )
        }
        if (category == AppClassification.Category.SECURITY_SETTINGS) {
            escalate(
                RiskClass.SECURITY_SETTINGS,
                "This is a device security screen; changes here can lock you out or weaken the phone."
            )
        }

        val hint = screenHint(observation.treeText)

        when (action) {
            is Action.TypeText -> {
                if (containsAny(hint, DELETE_WORDS)) {
                    escalate(RiskClass.DESTRUCTIVE, "Typing into a screen that can delete data.")
                }
                if (containsAny(hint, PAYMENT_WORDS)) {
                    escalate(RiskClass.FINANCIAL, "Typing on a payment screen.")
                }
                if (containsAny(hint, AUTH_WORDS)) {
                    escalate(RiskClass.AUTH, "Typing on a login/credential screen.")
                }
            }

            is Action.Tap, is Action.TapNode -> {
                if (containsAny(hint, AUTH_WORDS)) {
                    escalate(RiskClass.AUTH, "Tapping on a login/credential screen.")
                }
                if (containsAny(hint, PAYMENT_WORDS)) {
                    escalate(RiskClass.FINANCIAL, "Tapping on a payment screen.")
                }
                if (containsAny(hint, INSTALL_WORDS)) {
                    escalate(RiskClass.INSTALL, "Tapping an install/uninstall control.")
                }
                if (containsAny(hint, DELETE_WORDS)) {
                    escalate(RiskClass.DESTRUCTIVE, "Tapping a delete/erase control.")
                }
                if (containsAny(hint, PERMISSION_WORDS)) {
                    escalate(RiskClass.SECURITY_SETTINGS, "Granting or changing permissions.")
                }
                if (containsAny(hint, SEND_WORDS)) {
                    escalate(RiskClass.SENSITIVE, "Tapping a send/post/share control.")
                }
            }

            is Action.Press -> {
                // Back/home/recents are navigation and always fine.
                if (action.button == "lock") {
                    escalate(RiskClass.SENSITIVE, "Locking the screen.")
                }
            }

            is Action.OpenApp -> {
                val target = action.packageOrName.lowercase()
                if (MONEY_TOKENS.any { target.contains(it) }) {
                    escalate(RiskClass.FINANCIAL, "Opening what looks like a money/secret app.")
                }
            }

            is Action.OpenUrl -> {
                escalate(RiskClass.SENSITIVE, "Opening a link from screen content.")
            }

            is Action.Swipe, is Action.Scroll, is Action.Wait,
            is Action.AskUser, is Action.Done, is Action.Fail,
            // P5-3: no device effect — BENIGN default stands; denylist/password
            // hard denials above still apply to the screen it would capture.
            is Action.RequestScreenshot -> Unit
        }

        // ---------------------------------------------------------------- decision
        if (risk == RiskClass.BENIGN) return ActionDecision.Allow

        // Hard classes are refused outright when confirmations are disabled, and something the
        // user already denied can never be approved in-dialog either.
        val hardBlocked = hardBlockedRisks().contains(risk)

        if (!isConfirmationOn()) {
            // The user turned confirmations off. Unrecoverable classes still stop.
            return if (hardBlocked) {
                ActionDecision.Deny(
                    risk,
                    "Confirmations are off, so PhoneAgent refuses ${risk.label} actions " +
                        "outright instead of doing them unattended. ($reason)"
                )
            } else {
                ActionDecision.Allow
            }
        }

        return ActionDecision.RequireApproval(risk, reason)
    }

    /** Risks that must be approved even when the user disabled confirmations. */
    fun hardBlockedRisks(): Set<RiskClass> =
        setOf(RiskClass.DESTRUCTIVE, RiskClass.INSTALL, RiskClass.AUTH, RiskClass.SECURITY_SETTINGS)

    private fun isConfirmationOn(): Boolean = config.confirmRiskyActions

    private fun isAllowlisted(pkg: String): Boolean =
        config.allowlist.any { it.equals(pkg, ignoreCase = true) }

    private fun isDenylisted(pkg: String): Boolean =
        config.denylist.any { it.equals(pkg, ignoreCase = true) }

    private fun isHttp(url: String) = url.startsWith("http://") || url.startsWith("https://")

    /** Only the visible text, lowercased, for keyword screens. Never leaves the device. */
    private fun screenHint(treeText: String): String = treeText.lowercase()

    private fun containsAny(haystack: String, needles: List<String>) =
        needles.any { haystack.contains(it) }

    companion object {
        val PAYMENT_WORDS = listOf(
            "pay", "payment", "checkout", "confirm order", "place order", "buy now",
            "subscribe", "upi", "amount", "₹", "credit card", "cvv"
        )
        val SEND_WORDS = listOf(
            "send", "share", "post", "publish", "submit", "reply", "forward", "call"
        )
        val DELETE_WORDS = listOf(
            "delete", "remove", "erase", "wipe", "clear data", "uninstall", "reset",
            "format", "discard"
        )
        val INSTALL_WORDS = listOf(
            "install", "update app", "download and install", "package installer", "apk"
        )
        val PERMISSION_WORDS = listOf(
            "allow", "permission", "grant", "deny", "access to", "while using the app"
        )
        val AUTH_WORDS = listOf(
            "password", "passcode", "pin", "sign in", "log in", "login", "otp",
            "verification code", "2fa", "authenticate"
        )
        val MONEY_TOKENS = listOf(
            "bank", "pay", "wallet", "upi", "password", "authenticator", "broker", "crypto"
        )
    }
}
