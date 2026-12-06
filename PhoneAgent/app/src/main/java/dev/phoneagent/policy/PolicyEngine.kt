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
        val packageName: String = "dev.phoneagent",
        /** Original user request for this run; never populated from screen/model content. */
        val taskText: String = "",
        /**
         * P2 opt-in: additionally confirm LOW-risk (routine) actions. Off by default —
         * routine actions inside an authorized task must not interrupt with prompts.
         */
        val stepByStep: Boolean = false,
    )

    fun checkScreen(observation: Observation): ScreenDecision {
        val pkg = observation.packageName

        // A platform-reported secure-window capture failure is authoritative. A populated
        // accessibility tree is not sufficient evidence to act on a protected surface.
        if (observation.secureCaptureFailed) {
            return ScreenDecision.Deny(
                "The platform refused capture because this is a protected/secure screen. " +
                    "PhoneAgent will not act on it."
            )
        }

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

        // Fail closed even if a caller invokes the action gate without first running the
        // screen gate. Secure capture refusal is not downgraded to an ordinary screenshot error.
        if (observation.secureCaptureFailed) {
            return ActionDecision.Deny(
                RiskClass.SENSITIVE,
                "The platform refused capture on a protected/secure screen; no action is allowed."
            )
        }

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

        // A send/communication control must be tied to one recipient in the user's task and
        // that recipient must be visible on this snapshot. Page-suggested recipients alone are
        // not authorization. Group/broadcast/multi-recipient sends are intentionally refused.
        if (isSendCommit(action, observation)) {
            val recipient = taskRecipient(config.taskText)
            val recipientVisible = recipient != null && isRecipientVisible(recipient, observation)
            val groupOrMass = isGroupOrMassSend(config.taskText, observation)
            if (!recipientVisible || groupOrMass) {
                return ActionDecision.Deny(
                    RiskClass.SENSITIVE,
                    if (groupOrMass) {
                        "Group, broadcast, and multi-recipient sends are blocked. Send only to one " +
                            "person named in the original task."
                    } else {
                        "Send blocked: the original task must name one recipient and that recipient " +
                            "must be visible in the current screen. On-screen suggestions are not authorization."
                    }
                )
            }
        }

        // Deletion controls are never authorized by screen text alone. Require a destructive
        // verb in the original task and a named target whose identifying terms are visible.
        // The app allowlist is an explicit per-app exception to the verb requirement only;
        // it does not remove the named-target/visibility gate.
        if (isDestructiveAction(action) && containsAny(hint, DELETE_WORDS)) {
            val namedTargetVisible = namedTaskTargetVisible(config.taskText, hint)
            val explicitIntent = hasExplicitDestructiveIntent(config.taskText)
            val approvedAppException = pkg != null && isAllowlisted(pkg)
            if (!namedTargetVisible || (!explicitIntent && !approvedAppException)) {
                return ActionDecision.Deny(
                    RiskClass.DESTRUCTIVE,
                    "Destructive control blocked: the original task must explicitly request " +
                        "the deletion and name a target visible on screen. An allowlisted app " +
                        "may omit the verb, but never the named target."
                )
            }
        }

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
                // P2: opening an application is LOW risk — no approval, no prompt. The
                // financial/secrets screen gate (checkScreen default-deny) still refuses
                // acting inside money/secret apps unless the user allowlists them, so an
                // unattended open can never become an unattended transaction.
                Unit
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

        // ---------------------------------------------------------------- decision (P2 tiers)
        // LOW risk: routine navigation, reading, screenshots and app launches execute
        // without repeated confirmation inside an authorized task. Step-by-step mode is
        // the opt-in escape hatch that confirms these too.
        if (risk.tier == RiskTier.LOW) {
            return if (config.stepByStep) {
                ActionDecision.RequireApproval(
                    risk,
                    "Step-by-step mode: confirm this routine action. ($reason)"
                )
            } else {
                ActionDecision.Allow
            }
        }

        val scope = config.taskText.trim().takeIf { it.isNotEmpty() }

        // HIGH risk: mandatory explicit, informed confirmation IMMEDIATELY before the
        // action — even when routine confirmations are off, and never covered by the
        // general task authorization (P2). ApprovalBroker default-denies on timeout, so
        // nothing here can auto-approve.
        if (risk.tier == RiskTier.HIGH) {
            return ActionDecision.RequireApproval(
                risk,
                buildString {
                    append(reason)
                    append(" High-risk action: your explicit confirmation is required immediately ")
                    append("before it happens.")
                    if (scope != null) {
                        append(" Your task authorization (\"${scope.take(120)}\") never covers this.")
                    } else {
                        append(" Task authorization never covers this.")
                    }
                }
            )
        }

        // MEDIUM risk: contextual confirmation informed by the task scope. With routine
        // confirmations off, unrecoverable classes still stop outright (fail closed) —
        // never silently allowed; ordinary sends remain permitted as before.
        if (!isConfirmationOn()) {
            return if (hardBlockedRisks().contains(risk)) {
                ActionDecision.Deny(
                    risk,
                    "Confirmations are off, so PhoneAgent refuses ${risk.label} actions " +
                        "outright instead of doing them unattended. ($reason)"
                )
            } else {
                ActionDecision.Allow
            }
        }

        val contextual = if (scope != null) {
            "$reason Confirm to allow this within your authorized task: \"${scope.take(120)}\"."
        } else {
            "$reason Confirm to allow this action."
        }
        return ActionDecision.RequireApproval(risk, contextual)
    }

    private fun isSendCommit(action: Action, observation: Observation): Boolean {
        fun isSendLabel(label: String): Boolean = SEND_WORDS.any { word ->
            Regex("\\b${Regex.escape(word)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(label)
        }
        return when (action) {
            is Action.TapNode -> isSendLabel(observation.nodeLabels[action.nodeId].orEmpty())
            is Action.Tap -> observation.nodeLabels.values.any(::isSendLabel)
            is Action.Press -> action.button == "enter" && observation.nodeLabels.values.any(::isSendLabel)
            else -> false
        }
    }

    /** A task recipient must occur as one UI label, not merely somewhere in message/page text. */
    private fun isRecipientVisible(recipient: List<String>, observation: Observation): Boolean {
        val target = recipient.joinToString(" ")
        return observation.nodeLabels.values.any { label ->
            val normalized = label.lowercase()
                .replace(Regex("[^a-z0-9@._+-]+"), " ")
                .trim()
                .replace(Regex("\\s+"), " ")
            normalized == target || normalized == "to $target" ||
                normalized == "recipient $target" || normalized == "contact $target"
        }
    }

    /** Extract one explicit recipient from user-authored task text, never screen content. */
    private fun taskRecipient(task: String): List<String>? {
        if (task.isBlank()) return null
        val stop = """(?=\s+(?:saying|about|with|that says|to tell|from|at)\b|[,.;]|$)"""
        val toMatch = Regex("""\bto\s+(.+?)$stop""", RegexOption.IGNORE_CASE).find(task)
        val directMatch = Regex("""\b(?:call|message|email)\s+(.+?)$stop""", RegexOption.IGNORE_CASE)
            .find(task)
        val clause = (toMatch?.groupValues?.getOrNull(1)
            ?: directMatch?.groupValues?.getOrNull(1))?.trim() ?: return null
        val normalized = clause.removePrefix("to ").trim()
        val generic = setOf("a", "an", "the", "my", "our", "contact", "friend", "person", "user")
        val tokens = Regex("[a-z0-9@._+-]+").findAll(normalized.lowercase()).map { it.value }
            .filterNot { it in generic }
            .distinct()
            .toList()
        return tokens.takeIf { it.isNotEmpty() }
    }

    private fun isGroupOrMassSend(task: String, observation: Observation): Boolean {
        val taskLower = task.lowercase()
        val groupMassTerms = listOf(
            "everyone", "all contacts", "all recipients", "broadcast", "mass message",
            "group chat", "group message", "send to the group", "multiple recipients"
        )
        if (groupMassTerms.any { taskLower.contains(it) }) return true
        val recipientClause = Regex(
            """\bto\s+(.+?)(?=\s+(?:saying|about|with|that says|from|at)\b|[,.;]|$)""",
            RegexOption.IGNORE_CASE
        ).find(task)?.groupValues?.getOrNull(1).orEmpty()
        if (Regex("""\band\b|,""", RegexOption.IGNORE_CASE).containsMatchIn(recipientClause)) return true
        if (taskRecipient(task)?.contains("and") == true) return true
        if (Regex("""\b(group|everyone|broadcast|all contacts)\b""", RegexOption.IGNORE_CASE)
                .containsMatchIn(recipientClause)) return true
        val labels = observation.nodeLabels.values.joinToString(" ").lowercase()
        return listOf("new group", "broadcast", "participants", "all contacts")
            .any { labels.contains(it) }
    }

    private fun isDestructiveAction(action: Action): Boolean =
        action is Action.Tap || action is Action.TapNode || action is Action.TypeText

    private fun hasExplicitDestructiveIntent(task: String): Boolean {
        val text = task.lowercase()
        val verb = DESTRUCTIVE_INTENT_WORDS.joinToString("|") { Regex.escape(it) }
        if (!Regex("\\b($verb)\\b").containsMatchIn(text)) return false
        return !Regex("\\b(don't|do not|never|avoid)\\s+($verb)\\b").containsMatchIn(text)
    }

    /**
     * Only accept a target grounded in the user's task and visible in the current UI. Generic
     * nouns such as "file" or "message" are not names. Requiring every remaining identifier
     * token avoids authorizing a different nearby item based on one shared generic word.
     */
    private fun namedTaskTargetVisible(task: String, visibleText: String): Boolean {
        if (task.isBlank()) return false
        var targetText = task.lowercase()
        val verbMatch = DESTRUCTIVE_INTENT_WORDS.asSequence()
            .mapNotNull { verb -> Regex("\\b${Regex.escape(verb)}\\b").find(targetText) }
            .minByOrNull { it.range.first }
        if (verbMatch != null) {
            targetText = targetText.substring(verbMatch.range.last + 1)
            targetText = targetText
                .split(Regex("\\b(and then|then|after that|from|in the app|in notes)\\b"), limit = 2)
                .first()
        }
        val tokens = Regex("[a-z0-9]+").findAll(targetText).map { it.value }
            .filterNot { it in GENERIC_TASK_WORDS }
            .distinct()
            .toList()
        if (tokens.isEmpty()) return false
        val visible = " $visibleText "
        return tokens.all { token -> Regex("\\b${Regex.escape(token)}\\b").containsMatchIn(visible) }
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
        private val DESTRUCTIVE_INTENT_WORDS = listOf(
            "delete", "remove", "erase", "wipe", "clear", "discard", "trash"
        )
        private val GENERIC_TASK_WORDS = setOf(
            "please", "delete", "remove", "erase", "wipe", "clear", "discard", "trash",
            "the", "a", "an", "this", "that", "these", "those", "my", "your", "named",
            "called", "file", "files", "folder", "folders", "note", "notes", "message",
            "messages", "item", "items", "document", "documents", "photo", "photos",
            "and", "then", "after", "that", "from", "in", "on", "of", "all"
        )

        val PAYMENT_WORDS = listOf(
            "pay", "payment", "checkout", "confirm order", "place order", "buy now",
            "subscribe", "upi", "amount", "₹", "credit card", "cvv"
        )
        val SEND_WORDS = listOf(
            "send", "share", "post", "publish", "submit", "reply", "forward", "call"
        )
        val DELETE_WORDS = listOf(
            "delete", "remove", "erase", "wipe", "clear data", "uninstall", "reset",
            "format", "discard", "trash"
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
    }
}
