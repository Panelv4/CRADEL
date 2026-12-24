package dev.phoneagent.policy

import dev.phoneagent.actions.Action
import dev.phoneagent.agent.Observation
import dev.phoneagent.observation.NodeResolver

/**
 * The rules. Everything the model can do passes through here, before the executor sees it.
 *
 * Ordering per action:
 *  1. Deny — hard stops that the user cannot talk their way past in-dialog (denylisted app,
 *     unreadable/secure screen, password entry, sensitive file paths).
 *  2. RequireApproval — anything in a risk class the user has asked to confirm.
 *  3. Allow.
 *
 * Grounding principle (deep-audit fix): keyword rules match the action's TARGET — the node
 * line the model actually aimed at — never the whole screen. A screen that happens to show
 * "Remove ads", "Delete", or "Login" somewhere must not make unrelated taps dangerous.
 * Screen-wide context is only used when the target is genuinely unknown (raw coordinate
 * tap that no tappable node claims), and never for destructive classification.
 *
 * This class is pure: no Android, no I/O, no timers. That is what makes it testable, and it
 * is the only place that should ever decide "is this allowed".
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
        /**
         * Autopilot trust mode: while ON, the confirm-off refusal for unrecoverable
         * classes is lifted (the user explicitly opted into unattended free-hand).
         * HIGH/MEDIUM approvals are auto-granted by the runner, not silenced here,
         * so every auto-approved step still lands in the approval ledger + audit.
         * Denials from deny-lists, password rules and secure windows happen above
         * this flag and always win.
         */
        val autopilotTrust: Boolean = false,
        /**
         * User opt-in (off by default): routine sends and send/share taps in ordinary
         * apps run without an Allow/Deny popup. Never covers HIGH-tier risks, money
         * or secret apps, payment screens, links, deletes, installs or hard denials.
         */
        val fastMode: Boolean = false,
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
                "The platform refused capture on a protected/secure screen; no action is allowed.",
                rule = "screen.secure-capture",
            )
        }

        // ---------------------------------------------------------------- hard denials
        if (pkg != null && isDenylisted(pkg)) {
            return ActionDecision.Deny(
                RiskClass.SENSITIVE,
                "$pkg is on your deny list; no actions are performed there.",
                rule = "app.denylist",
                target = pkg,
            )
        }
        if (action is Action.TypeText && observation.passwordFieldPresent) {
            return ActionDecision.Deny(
                RiskClass.AUTH,
                "A password field is on screen and PhoneAgent never types into password fields.",
                rule = "auth.password-field",
            )
        }
        if (action is Action.OpenUrl && !isHttp(action.url)) {
            return ActionDecision.Deny(
                RiskClass.SENSITIVE, "Only http(s) URLs may be opened.",
                rule = "url.scheme", target = action.url,
            )
        }

        // ---------------------------------------------------------------- P4 read path
        // Read-only inspection: refused only for invalid or secret-bearing paths. The
        // executor re-checks the path against real grants; policy never guesses access.
        if (action is Action.ReadFile) {
            val normalized = FileInspection.normalize(action.path)
                ?: return ActionDecision.Deny(
                    RiskClass.BENIGN,
                    "Rule read.invalid-path denied this: \"${action.path}\" is not an absolute " +
                        "filesystem path (no \"..\", no relative segments). Name the exact file.",
                    rule = "read.invalid-path", target = action.path,
                    category = PermissionCategory.READ,
                )
            FileInspection.sensitiveReason(normalized)?.let { reason ->
                return ActionDecision.Deny(
                    RiskClass.BENIGN, reason,
                    rule = "read.sensitive-path", target = normalized,
                    category = PermissionCategory.READ,
                )
            }
        }

        // ---------------------------------------------------------------- escalations
        var risk = RiskClass.BENIGN
        var reason = ""
        var rule = ""

        fun escalate(newRisk: RiskClass, newReason: String, newRule: String) {
            if (newRisk.rank > risk.rank) {
                risk = newRisk
                reason = newReason
                rule = newRule
            }
        }

        // READ actions are app-independent: they do not touch the foreground app, so the
        // app's risk category never escalates a pure inspection (the screen gate still
        // governs what is READ from the screen itself). search_contacts is the same
        // class: a ContentProvider query that never interacts with the foreground app.
        // Launching an app, setting an alarm and prefilling a chat do not touch the
        // screen underneath either, so what is in the foreground never escalates them.
        if (action !is Action.ReadFile && action !is Action.SearchContacts &&
            action !is Action.OpenApp && action !is Action.SetAlarm && action !is Action.SendWhatsApp
        ) {
            if (category == AppClassification.Category.FINANCIAL_OR_SECRETS) {
                escalate(
                    RiskClass.FINANCIAL,
                    "This screen belongs to ${AppClassification.describe(category)} ($pkg).",
                    "screen.financial-category",
                )
            }
            if (category == AppClassification.Category.SECURITY_SETTINGS) {
                escalate(
                    RiskClass.SECURITY_SETTINGS,
                    "This is a device security screen; changes here can lock you out or weaken the phone.",
                    "screen.security-category",
                )
            }
        }

        val hint = screenHint(observation.treeText)
        // Password words on CRADEL's own UI or system chrome say nothing about the
        // target app, so they never raise the screen-wide auth rules.
        val authHint = if (pkg == config.packageName || pkg == SYSTEM_UI) "" else hint
        val ground = groundTarget(action, observation)

        // A send/communication control must be tied to one recipient in the user's task and
        // that recipient must be visible on this snapshot. Page-suggested recipients alone
        // are not authorization. Group/broadcast/multi-recipient sends are intentionally
        // refused. Grounded on the TARGET's label — a screen that merely shows a Send
        // button elsewhere never turns an unrelated tap into a send.
        if (isSendCommit(action, observation, ground)) {
            val recipient = taskRecipient(config.taskText)
            val recipientVisible = recipient != null && isRecipientVisible(recipient, observation)
            val groupOrMass = isGroupOrMassSend(config.taskText, observation)
            // Recipient grounding applies when a task exists (real runs always have one).
            // With no task text at all there is nothing to ground against — the SENSITIVE
            // approval below still gates the send under default settings.
            val taskPresent = config.taskText.isNotBlank()
            if (taskPresent && (!recipientVisible || groupOrMass)) {
                return ActionDecision.Deny(
                    RiskClass.SENSITIVE,
                    if (groupOrMass) {
                        "Group, broadcast, and multi-recipient sends are blocked. Send only to one " +
                            "person named in the original task."
                    } else {
                        "Send blocked: the original task must name one recipient and that recipient " +
                            "must be visible in the current screen. On-screen suggestions are not authorization."
                    },
                    rule = if (groupOrMass) "send.group-mass" else "send.recipient-required",
                    target = ground.text.take(120).ifBlank { null },
                )
            }
        }

        // ---------------------------------------------------------------- P3 destructive gate
        // Deletion controls are never authorized by screen text alone — and the screen is
        // not the control: only the TARGET the model actually aimed at is consulted. A
        // "Delete" menu item visible next to a "New" button cannot block "New".
        // Authorization = destructive verb in the original task AND (a named target visible
        // on screen OR the control's own label naming what the task named).
        // The app allowlist is an explicit per-app exception to the verb requirement only;
        // it does not remove the named-target/visibility gate.
        if ((action is Action.Tap || action is Action.TapNode) &&
            ground.resolved && containsAny(ground.text, DELETE_WORDS)
        ) {
            val targetLabel = targetLabel(action, observation)
            val namedTargetVisible = namedTaskTargetVisible(config.taskText, hint)
            val controlNamesTaskTarget = targetAlignedWithTask(config.taskText, targetLabel)
            val explicitIntent = hasExplicitDestructiveIntent(config.taskText)
            val approvedAppException = pkg != null && isAllowlisted(pkg)
            val grounded = namedTargetVisible || controlNamesTaskTarget
            if (!grounded || (!explicitIntent && !approvedAppException)) {
                val taskNote = config.taskText.trim().takeIf { it.isNotBlank() }
                    ?.let { " Your task (\"${it.take(120)}\") does not authorize it." }
                    ?: " There is no task authorization for it."
                return ActionDecision.Deny(
                    RiskClass.DESTRUCTIVE,
                    "Rule destructive.target-guard denied this: you aimed at the destructive " +
                        "control \"${targetLabel.take(60).ifBlank { ground.text.take(60) }}\" " +
                        "but nothing in the task requests deleting data.$taskNote " +
                        "To delete, the task must explicitly request the deletion and name the " +
                        "target. Choose a non-destructive action, or ask the user to confirm " +
                        "the exact target.",
                    rule = "destructive.target-guard",
                    target = targetLabel.take(120).ifBlank { ground.text.take(120) },
                    category = PermissionCategory.HIGH_IMPACT,
                )
            }
        }

        when (action) {
            is Action.TypeText -> {
                // The focused field is unknown, so screen context IS the right evidence
                // for credential/payment typing (password fields are hard-denied above).
                if (containsAny(authHint, AUTH_WORDS)) {
                    escalate(RiskClass.AUTH, "Typing on a login/credential screen.", "screen.auth-typing")
                }
                if (containsAny(hint, PAYMENT_WORDS)) {
                    escalate(RiskClass.FINANCIAL, "Typing on a payment screen.", "screen.payment-typing")
                }
                // Type-to-confirm: the typed TEXT itself is a standalone delete verb —
                // the pattern apps use ("type DELETE to confirm"). Ordinary code or prose
                // that merely mentions deletion never matches (leading token must BE the
                // verb, short phrase, no code punctuation).
                if (isDeleteConfirmationPhrase(action.text)) {
                    escalate(
                        RiskClass.DESTRUCTIVE,
                        "Typing a delete-confirmation phrase (\"${action.text.trim().take(30)}\").",
                        "typed.delete-confirmation",
                    )
                }
            }

            is Action.Tap, is Action.TapNode -> {
                // Grounded evidence: the target's own line when we know the target;
                // screen-wide only as a fallback for an unclaimed coordinate tap —
                // and NEVER screen-wide for deletion (the audited false-positive class).
                val evidence = if (ground.resolved) ground.text else hint
                if (containsAny(if (ground.resolved) ground.text else authHint, AUTH_WORDS)) {
                    escalate(
                        RiskClass.AUTH,
                        if (ground.resolved) "Tapping a login/credential control."
                        else "Tapping an untargeted point on a login/credential screen.",
                        if (ground.resolved) "target.auth" else "screen.auth-fallback",
                    )
                }
                if (containsAny(evidence, PAYMENT_WORDS)) {
                    escalate(
                        RiskClass.FINANCIAL,
                        if (ground.resolved) "Tapping a payment control."
                        else "Tapping an untargeted point on a payment screen.",
                        if (ground.resolved) "target.payment" else "screen.payment-fallback",
                    )
                }
                if (containsAny(evidence, INSTALL_WORDS)) {
                    escalate(
                        RiskClass.INSTALL,
                        if (ground.resolved) "Tapping an install/uninstall control."
                        else "Tapping an untargeted point near an install control.",
                        if (ground.resolved) "target.install" else "screen.install-fallback",
                    )
                }
                if (ground.resolved && containsAny(ground.text, DELETE_WORDS)) {
                    escalate(
                        RiskClass.DESTRUCTIVE,
                        "Tapping the destructive control \"${targetLabel(action, observation).take(60)}\".",
                        "target.destructive",
                    )
                }
                if (containsAny(evidence, PERMISSION_WORDS)) {
                    escalate(
                        RiskClass.SECURITY_SETTINGS,
                        if (ground.resolved) "Tapping a permission-grant control."
                        else "Tapping an untargeted point on a permission dialog.",
                        if (ground.resolved) "target.permission" else "screen.permission-fallback",
                    )
                }
                if (containsAny(evidence, SEND_WORDS)) {
                    escalate(
                        RiskClass.SENSITIVE,
                        if (ground.resolved) "Tapping a send/post/share control."
                        else "Tapping an untargeted point on a screen with send controls.",
                        if (ground.resolved) "target.send" else "screen.send-fallback",
                    )
                }
            }

            is Action.Press -> {
                // Back/home/recents are navigation and always fine.
                if (action.button == "lock") {
                    escalate(RiskClass.SENSITIVE, "Locking the screen.", "press.lock")
                }
            }

            is Action.OpenApp -> {
                // P2: opening an application is LOW risk — no approval, no prompt. The
                // financial/secrets screen gate (checkScreen default-deny) still refuses
                // acting inside money/secret apps unless the user allowlists them, so an
                // unattended open can never become an unattended transaction.
                Unit
            }

            is Action.SetAlarm, is Action.CreateEvent -> {
                // Native clock/calendar intents. They do not send messages or
                // move money. DonePostcondition still refuses to claim success
                // without tree evidence.
                Unit
            }

            is Action.OpenUrl -> {
                escalate(RiskClass.SENSITIVE, "Opening a link from screen content.", "url.open")
            }

            is Action.ReadFile -> {
                // READ category: inspection never escalates because of what else is on
                // screen. Content is returned as untrusted text; nothing is executed.
                Unit
            }

            is Action.SearchContacts -> {
                // Tier-1 ContentProvider read: no screen interaction, so app-independent
                // like read_file (denylist/password hard denials above still apply to
                // the screen that would be captured).
                Unit
            }

            // Prefill only: nothing leaves the phone until the user taps send in WhatsApp.
            is Action.SendWhatsApp -> Unit

            is Action.SendSms -> {
                // Tier-1 message sends: policy binds the confirmation to the resolved
                // recipient + body (describe()), not to a generic tap description.
                escalate(
                    RiskClass.SENSITIVE,
                    "Sends a message to a recipient.",
                    "send.tool",
                )
            }

            is Action.Swipe, is Action.Scroll, is Action.Wait,
            is Action.AskUser, is Action.Done, is Action.Fail,
            // P5-3: no device effect — BENIGN default stands; denylist/password
            // hard denials above still apply to the screen it would capture.
            is Action.RequestScreenshot -> Unit
        }

        // ---------------------------------------------------------------- decision (P2 tiers)
        val ruleUsed = rule.ifBlank {
            if (action is Action.ReadFile || action is Action.SearchContacts) "read.allow" else "routine.allow"
        }
        val categoryUsed = if (
            risk == RiskClass.BENIGN &&
            (action is Action.ReadFile || action is Action.SearchContacts)
        ) {
            PermissionCategory.READ
        } else {
            PermissionCategory.of(risk)
        }

        // LOW risk: routine navigation, reading, screenshots and app launches execute
        // without repeated confirmation inside an authorized task. Step-by-step mode is
        // the opt-in escape hatch that confirms these too.
        if (risk.tier == RiskTier.LOW) {
            return if (config.stepByStep) {
                ActionDecision.RequireApproval(
                    risk,
                    "Step-by-step mode: confirm this routine action. ($reason)",
                    rule = "routine.step-by-step",
                    target = ground.text.take(120).ifBlank { null },
                    category = categoryUsed,
                )
            } else {
                ActionDecision.Allow
            }
        }

        // Auto-approve (Fast Mode): no popups for routine actions or ones the task itself
        // asked for. HIGH tier (money, security, login) and money apps still ask, as does
        // a screen tap on a page that talks about payments.
        val touchesScreen = action is Action.Tap || action is Action.TapNode ||
            action is Action.Press || action is Action.TypeText
        val userAsked = when (risk) {
            RiskClass.BENIGN -> true
            // A link lifted from screen content is not the user's request.
            RiskClass.SENSITIVE -> action !is Action.OpenUrl || action.url in config.taskText
            RiskClass.DESTRUCTIVE -> hasExplicitDestructiveIntent(config.taskText)
            RiskClass.INSTALL -> INSTALL_INTENT.containsMatchIn(config.taskText)
            RiskClass.FINANCIAL, RiskClass.SECURITY_SETTINGS, RiskClass.AUTH -> false
        }
        if (config.fastMode && userAsked && category == AppClassification.Category.NORMAL &&
            !(touchesScreen && containsAny(hint, PAYMENT_WORDS))
        ) {
            return ActionDecision.Allow
        }

        val scope = config.taskText.trim().takeIf { it.isNotEmpty() }
        val targetField = ground.text.take(120).ifBlank { null }

        // HIGH risk: mandatory explicit, informed confirmation IMMEDIATELY before the
        // action — even with routine confirmations are off, and never covered by the
        // general task authorization (P2). ApprovalBroker default-denies on timeout, so
        // nothing here can auto-approve — unless autopilot trust mode is on, in which
        // case the runner grants it instantly with source="autopilot" (still audited).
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
                },
                rule = ruleUsed,
                target = targetField,
                category = categoryUsed,
            )
        }

        // MEDIUM risk: contextual confirmation informed by the task scope. With routine
        // confirmations off, unrecoverable classes still stop outright (fail closed) —
        // never silently allowed; ordinary sends remain permitted as before. Autopilot
        // trust mode is the one explicit override: the user chose unattended free-hand.
        if (!isConfirmationOn()) {
            return if (hardBlockedRisks().contains(risk) && !config.autopilotTrust) {
                ActionDecision.Deny(
                    risk,
                    "Confirmations are off, so PhoneAgent refuses ${risk.label} actions " +
                        "outright instead of doing them unattended. ($reason)",
                    rule = "$ruleUsed.confirm-off",
                    target = targetField,
                    category = categoryUsed,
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
        return ActionDecision.RequireApproval(
            risk, contextual,
            rule = ruleUsed, target = targetField, category = categoryUsed,
        )
    }

    // ------------------------------------------------------------------ target grounding

    /** Whether the action has a known target and, if so, that target's own words. */
    private data class Grounding(val resolved: Boolean, val text: String)

    private fun groundTarget(action: Action, observation: Observation): Grounding = when (action) {
        is Action.TapNode -> Grounding(true, targetEvidenceText(observation, action.nodeId))
        is Action.Tap -> {
            val id = NodeResolver.tapUpgrade(observation.treeText, action.x, action.y)
            if (id != null) Grounding(true, targetEvidenceText(observation, id))
            else Grounding(false, "")
        }
        else -> Grounding(false, "")
    }

    /**
     * Words that count as the target's identity: its tree line (label + resource id),
     * falling back to the label/resource maps when the line was truncated away.
     * Editable nodes contribute ONLY their resource id — their text is content being
     * edited (a source file may contain the word "delete" in a function name), never a
     * control label.
     */
    private fun targetEvidenceText(observation: Observation, nodeId: String): String {
        val editable = nodeId in observation.editableNodes
        if (editable) {
            return observation.nodeResources[nodeId]?.lowercase().orEmpty()
        }
        val line = nodeLine(observation.treeText, nodeId)
        if (line != null) return line.lowercase()
        return listOfNotNull(
            observation.nodeLabels[nodeId],
            observation.nodeResources[nodeId],
        ).joinToString(" ").lowercase()
    }

    /**
     * The target's own segment of the tree — never the rest of the screen. Production
     * formatter output is one node per line; hand-written/dense trees may pack several
     * nodes on one line, so the segment runs from this id to the next `n<N> ` or EOL.
     * (`n1` never matches inside `n10`: boundary lookarounds on both sides.)
     */
    private fun nodeLine(treeText: String, nodeId: String): String? {
        val id = Regex("""(?:^|\s)${Regex.escape(nodeId)}(?=\s|$)""")
        for (line in treeText.lineSequence()) {
            val match = id.find(line) ?: continue
            val rest = line.substring(match.range.last + 1)
            val nextNode = Regex("""\sn\d+\s""").find(rest)
            val segment = rest.substring(0, nextNode?.range?.first ?: rest.length).trim()
            return segment.ifBlank { line.trim() }
        }
        return null
    }

    /** Human label of the target for messages: quoted label, else the cleaned line. */
    private fun targetLabel(action: Action, observation: Observation): String {
        val nodeId = when (action) {
            is Action.TapNode -> action.nodeId
            is Action.Tap -> NodeResolver.tapUpgrade(observation.treeText, action.x, action.y)
            else -> null
        } ?: return ""
        observation.nodeLabels[nodeId]?.let { return it }
        val line = nodeLine(observation.treeText, nodeId) ?: return ""
        if ('"' in line) {
            return line.substringAfter('"').substringBefore('"')
        }
        // Test/hand-written trees without quotes: strip id, class, bounds and flags.
        return line
            .replace(Regex("""^n\d+\s+"""), "")
            .replace(Regex("""\s*\[-?\d+,-?\d+]\[-?\d+,-?\d+]"""), "")
            .replace(Regex("""\s+(?:tap|edit|scroll|checked|disabled)(?:,\w+)*\s*$"""), "")
            .trim()
            .substringAfter(' ')   // drop the simple class name (Button, TextView, ...)
            .trim()
    }

    /**
     * The destructive control's own label must name what the task named — this is what
     * lets "Factory reset this phone" confirm a "Factory reset" control even when the
     * word "phone" is not on screen, while "Delete Grocery list" still refuses a
     * "Delete note" control.
     */
    private fun targetAlignedWithTask(task: String, targetLabel: String): Boolean {
        if (task.isBlank() || targetLabel.isBlank()) return false
        val taskLower = task.lowercase()
        val tokens = Regex("[a-z0-9]+").findAll(targetLabel.lowercase())
            .map { it.value }
            .filterNot { it in GENERIC_TASK_WORDS }
            .distinct()
            .toList()
        if (tokens.isEmpty()) return false
        return tokens.all { Regex("""\b${Regex.escape(it)}\b""").containsMatchIn(taskLower) }
    }

    // ------------------------------------------------------------------ send grounding

    private fun isSendCommit(action: Action, observation: Observation, ground: Grounding): Boolean {
        fun isSendLabel(label: String): Boolean = SEND_WORDS.any { word ->
            Regex("""\b${Regex.escape(word)}\b""", RegexOption.IGNORE_CASE).containsMatchIn(label)
        }
        return when (action) {
            // Grounded: only the aimed-at control's label can make this a send commit.
            // (A screen that merely SHOWS a Send button never converts an unrelated tap.)
            is Action.TapNode, is Action.Tap -> ground.resolved && isSendLabel(ground.text)
            // Enter submits whatever form is focused — screen context is the evidence.
            is Action.Press ->
                action.button == "enter" && observation.nodeLabels.values.any(::isSendLabel)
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
                .replace(Regex("""\s+"""), " ")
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

    private fun hasExplicitDestructiveIntent(task: String): Boolean {
        val text = task.lowercase()
        val verb = DESTRUCTIVE_INTENT_WORDS.joinToString("|") { Regex.escape(it) }
        if (!Regex("""\b($verb)\b""").containsMatchIn(text)) return false
        return !Regex("""\b(don't|do not|never|avoid)\s+($verb)\b""").containsMatchIn(text)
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
            .mapNotNull { verb -> Regex("""\b${Regex.escape(verb)}\b""").find(targetText) }
            .minByOrNull { it.range.first }
        if (verbMatch != null) {
            targetText = targetText.substring(verbMatch.range.last + 1)
            targetText = targetText
                .split(Regex("""\b(and then|then|after that|from|in the app|in notes)\b"""), limit = 2)
                .first()
        }
        val tokens = Regex("[a-z0-9]+").findAll(targetText).map { it.value }
            .filterNot { it in GENERIC_TASK_WORDS }
            .distinct()
            .toList()
        if (tokens.isEmpty()) return false
        val visible = " $visibleText "
        return tokens.all { token -> Regex("""\b${Regex.escape(token)}\b""").containsMatchIn(visible) }
    }

    /**
     * "type DELETE to confirm" — the typed text is a standalone destructive verb as a
     * short phrase without code punctuation. Ordinary source lines ("delete_old = True",
     * "remove(x)", "# delete later") never match.
     */
    private fun isDeleteConfirmationPhrase(text: String): Boolean {
        val trimmed = text.trim().lowercase()
        if (trimmed.isEmpty() || trimmed.length > 60) return false
        if (trimmed.any { it in "=(){}[];#$%\\" }) return false
        val words = trimmed.split(Regex("""[\s.,!?:]+""")).filter { it.isNotEmpty() }
        if (words.size > 4) return false
        return words.first() in DELETE_VERBS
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
        private const val SYSTEM_UI = "com.android.systemui"
        private val INSTALL_INTENT = Regex("""(?i)\b(?:un)?install\b|\bupdate\b""")

        private val DESTRUCTIVE_INTENT_WORDS = listOf(
            "delete", "remove", "erase", "wipe", "clear", "discard", "trash",
            // Audit addition: these ARE destructive tasks and must be able to authorize
            // their own controls ("Factory reset", "Uninstall") instead of being denied
            // outright for lacking a verb the list forgot.
            "reset", "uninstall", "format",
        )
        private val DELETE_VERBS = listOf(
            "delete", "remove", "erase", "wipe", "clear", "reset", "format",
            "discard", "trash", "uninstall",
        )
        private val GENERIC_TASK_WORDS = setOf(
            "please", "delete", "remove", "erase", "wipe", "clear", "discard", "trash",
            "reset", "uninstall", "format",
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
