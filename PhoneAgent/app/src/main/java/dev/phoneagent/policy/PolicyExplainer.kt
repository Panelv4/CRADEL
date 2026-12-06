package dev.phoneagent.policy

import dev.phoneagent.actions.Action
import dev.phoneagent.policy.ActionDecision as D

/**
 * P6 — structured explainability for every policy decision. One flat JSON object per
 * decision, audited verbatim, so the log answers: which action, on what target, under
 * which rule, in which permission category, with what decision and denial reason —
 * never a bare "blocked by policy".
 */
object PolicyExplainer {

    /**
     * Rule id for ALLOW decisions (the data classes carry theirs): derived from the
     * action so an allow is as accountable as a deny.
     */
    fun ruleFor(action: Action, decision: ActionDecision): String {
        if (decision is D.Deny && decision.rule.isNotBlank()) return decision.rule
        if (decision is D.RequireApproval && decision.rule.isNotBlank()) return decision.rule
        return when (action) {
            is Action.ReadFile -> "read.allow"
            is Action.Done, is Action.Fail, is Action.AskUser,
            is Action.Wait, is Action.RequestScreenshot -> "loop.control"
            else -> "routine.allow"
        }
    }

    fun categoryFor(action: Action, decision: ActionDecision): PermissionCategory = when (decision) {
        is D.Deny -> decision.category
        is D.RequireApproval -> decision.category
        D.Allow ->
            if (action is Action.ReadFile) PermissionCategory.READ else PermissionCategory.ROUTINE
    }

    fun targetFor(action: Action, decision: ActionDecision): String? = when (decision) {
        is D.Deny -> decision.target
        is D.RequireApproval -> decision.target
        D.Allow -> when (action) {
            is Action.ReadFile -> action.path
            is Action.TapNode -> action.nodeId
            is Action.Tap -> "${action.x},${action.y}"
            is Action.OpenApp -> action.packageOrName
            is Action.OpenUrl -> action.url
            else -> null
        }
    }

    /** Machine + human readable single-line JSON (no external JSON lib needed). */
    fun toJson(action: Action, decision: ActionDecision): String {
        val decisionWord = when (decision) {
            D.Allow -> "allow"
            is D.RequireApproval -> "approval"
            is D.Deny -> "deny"
        }
        val confirmation = when (decision) {
            D.Allow -> "not-needed"
            is D.RequireApproval -> "required"
            is D.Deny -> "forbidden"
        }
        val reason = when (decision) {
            D.Allow -> ""
            is D.Deny -> decision.reason
            is D.RequireApproval -> decision.reason
        }
        return buildString {
            append('{')
            append("\"action\":").append(q(action.name)).append(',')
            append("\"target\":").append(targetFor(action, decision)?.let { q(it) } ?: "null").append(',')
            append("\"rule\":").append(q(ruleFor(action, decision))).append(',')
            append("\"category\":").append(q(categoryFor(action, decision).label)).append(',')
            append("\"decision\":").append(q(decisionWord)).append(',')
            append("\"confirmation\":").append(q(confirmation)).append(',')
            append("\"reason\":").append(q(reason.take(400)))
            append('}')
        }
    }

    private fun q(value: String): String = buildString {
        append('"')
        for (c in value) {
            when (c) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c.code < 0x20) append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else append(c)
            }
        }
        append('"')
    }
}
