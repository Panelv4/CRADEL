package dev.phoneagent.agent

/**
 * P2 remediation — deterministic task-state and action relevance.
 *
 * Root cause addressed: the loop kept a flat list of steps but no explicit model of
 * WHAT the task is about, so nothing could tell (a) the model or (b) the audit when
 * an action moved away from the task (off-task wandering) versus merely exploring.
 *
 * Design rules (assignment): deterministic code for state; LLM only for language.
 * Everything here is extracted from the task string with conservative, unit-tested
 * rules — no model calls, no inventing intent. A missing anchor yields NO_SIGNAL
 * (we never fabricate relevance), and OFF_TASK is a WARNING fed to the model and
 * recorded in the audit — never an execution block (model proposes, policy
 * disposes; blocking belongs to PolicyEngine, untouched here).
 */

/** Deterministic anchors: what the task text concretely refers to. */
data class TaskAnchors(
    val urls: List<String> = emptyList(),
    val packages: List<String> = emptyList(),
    val phrases: List<String> = emptyList(),
    val apps: List<String> = emptyList(),
) {
    val isEmpty: Boolean
        get() = urls.isEmpty() && packages.isEmpty() && phrases.isEmpty() && apps.isEmpty()

    /** All anchors, strongest kinds first — used for prompt/audit display. */
    fun all(): List<String> = packages + apps + urls + phrases

    /** First anchor contained in [text] (packages, then apps, urls, phrases). */
    fun matchIn(text: String): String? {
        val lower = text.lowercase()
        packages.firstOrNull { lower.contains(it.lowercase()) }?.let { return it }
        apps.firstOrNull { anchor ->
            Regex("\\b${Regex.escape(anchor)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)
        }?.let { return it }
        urls.firstOrNull { lower.contains(it.lowercase()) }?.let { return it }
        phrases.firstOrNull { anchor ->
            Regex("\\b${Regex.escape(anchor)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)
        }?.let { return it }
        return null
    }

    /** First anchor this foreground package belongs to (package id or app name inside it). */
    fun matchPackage(packageName: String): String? {
        val pkg = packageName.lowercase()
        packages.firstOrNull { pkg.contains(it.lowercase()) }?.let { return it }
        apps.firstOrNull { pkg.contains(it.lowercase()) }?.let { return it }
        return null
    }

    companion object {
        private const val MAX_PER_KIND = 4

        /**
         * Words that look Capitalized but are ordinary English — never anchors.
         * Mid-sentence capitalized words outside this set are treated as app names
         * ("Open WhatsApp…" → WhatsApp); the first token of the task is skipped so
         * sentence-initial verbs ("Open", "Turn") never become anchors.
         */
        private val STOPWORDS = setOf(
            "open", "send", "tap", "set", "check", "make", "add", "delete", "create",
            "go", "install", "update", "enable", "disable", "turn", "press", "type",
            "scroll", "swipe", "wait", "done", "fail", "ask", "please", "then", "next",
            "after", "before", "when", "your", "this", "that", "some", "all", "confirm",
            "ensure", "verify", "navigate", "launch", "start", "stop", "reply", "message",
            "the", "and", "for", "with", "from", "into", "onto", "off", "on", "in", "at",
            "my", "me", "you", "it", "is", "are", "was", "were", "be", "been", "will",
            "would", "can", "could", "should", "must", "not", "no", "yes", "app", "apps",
            "page", "screen", "menu", "list", "item", "items", "button",
            "agent", "task", "step", "now", "first", "second", "finally", "also",
            "just", "only", "once", "here", "there", "back", "home",
        )

        private val URL_RE = Regex("""https?://[^\s,;"']+""")
        private val PACKAGE_RE = Regex("""\b[a-z][a-z0-9_]*(?:\.[a-z][a-z0-9_]*)+\b""")
        // Regular string (escaped): a triple-quoted form ending in a literal quote is
        // ambiguous to the Kotlin lexer (quote + closing \"\"\" ends early).
        private val QUOTED_RE = Regex("\"([^\"\\n]{3,40})\"")
        private val APP_BEFORE_RE = Regex("""\b([A-Z][A-Za-z0-9]{2,})\s+apps?\b""")
        private val CAPITALIZED_RE = Regex("""\b([A-Z][A-Za-z0-9]{2,})\b""")

        fun extract(task: String): TaskAnchors {
            if (task.isBlank()) return TaskAnchors()

            val urlMatches = URL_RE.findAll(task).toList()
            // A package-looking token INSIDE a url (example.com) is part of the url,
            // not an independent package anchor.
            val packageMatches = PACKAGE_RE.findAll(task)
                .filter { m -> urlMatches.none { it.range.first <= m.range.last && m.range.first <= it.range.last } }
                .toList()
            val phraseMatches = QUOTED_RE.findAll(task).toList()

            val urls = urlMatches
                .map { it.value.trimEnd('.', ',', ')') }
                .distinct()
                .take(MAX_PER_KIND)

            val packages = packageMatches
                .map { it.value }
                .distinct()
                .take(MAX_PER_KIND)

            val phrases = phraseMatches
                .map { it.groupValues[1].trim() }
                .filter { it.length in 3..40 }
                .distinct()
                .take(MAX_PER_KIND)

            // Ranges already claimed by urls/packages/quoted text — never re-read them
            // as app names (e.g. "Example" inside https://Example.com).
            val reserved = urlMatches.map { it.range } +
                packageMatches.map { it.range } +
                phraseMatches.map { it.range }

            // Strong signal first: "WhatsApp app" → WhatsApp (position-independent).
            val apps = LinkedHashSet<String>()
            for (m in APP_BEFORE_RE.findAll(task)) {
                val candidate = m.groupValues[1]
                if (candidate.lowercase() !in STOPWORDS) apps.add(candidate)
                if (apps.size >= MAX_PER_KIND) break
            }
            if (apps.size < MAX_PER_KIND) {
                val firstWord = task.trim().substringBefore(' ')
                for (m in CAPITALIZED_RE.findAll(task)) {
                    if (apps.size >= MAX_PER_KIND) break
                    val candidate = m.groupValues[1]
                    // The task's first word is almost always an imperative verb
                    // ("Open WhatsApp…") — never an anchor.
                    if (candidate == firstWord) continue
                    if (reserved.any { it.first <= m.range.last && m.range.first <= it.last }) continue
                    if (candidate.lowercase() in STOPWORDS) continue
                    if (urls.any { it.contains(candidate) } || packages.any { it.contains(candidate) }) continue
                    apps.add(candidate)
                }
            }

            return TaskAnchors(
                urls = urls,
                packages = packages,
                phrases = phrases,
                apps = apps.take(MAX_PER_KIND),
            )
        }
    }
}

/** Relevance of the last recorded step to the task anchors. */
enum class Relevance {
    /** No anchors could be extracted — no signal, never fabricated. */
    NO_SIGNAL,
    /** Anchors exist but nothing matched yet (early exploration). */
    NEUTRAL,
    /** The action or resulting screen belongs to a task anchor. */
    ON_TASK,
    /** The run left the anchored app after having engaged it. */
    OFF_TASK;

    /** Audit/StepRecord label; null when there is no signal (keeps audit rows clean). */
    fun label(): String? = when (this) {
        NO_SIGNAL -> null
        NEUTRAL -> "neutral"
        ON_TASK -> "on_task"
        OFF_TASK -> "off_task"
    }
}

/**
 * Maintains task-state across the steps of one run: which anchors exist, which
 * packages were visited, whether the run is currently engaged with an anchor,
 * and the active off-task warning (if any). Pure Kotlin; the loop feeds it the
 * action detail and the resulting foreground package after every step.
 */
class TaskStateTracker(task: String) {

    val anchors: TaskAnchors = TaskAnchors.extract(task)

    private val visited = LinkedHashSet<String>()
    private var engaged: String? = null
    private var warning: String? = null
    private var last: Relevance = Relevance.NO_SIGNAL

    val engagedAnchor: String? get() = engaged
    val visitedPackages: Set<String> get() = visited
    val activeWarning: String? get() = warning
    val lastRelevance: Relevance get() = last

    /**
     * Record one completed step. [actionDetail] is the deterministic describe()
     * of the action; [resultingPackage] is the foreground package after verify
     * (or the current one when nothing could change it).
     */
    fun recordStep(actionDetail: String, resultingPackage: String?): Relevance {
        if (anchors.isEmpty) {
            last = Relevance.NO_SIGNAL
            warning = null
            return last
        }
        resultingPackage?.let { visited.add(it) }

        val match = anchors.matchIn(actionDetail)
            ?: resultingPackage?.let { anchors.matchPackage(it) }

        last = when {
            match != null -> {
                engaged = match
                warning = null
                Relevance.ON_TASK
            }
            engaged != null && resultingPackage != null &&
                anchors.matchPackage(resultingPackage) == null -> {
                warning = "OFF TASK: the task is about \"${engaged}\" but the current app " +
                    "($resultingPackage) does not belong to it. Return to the task's app " +
                    "or use ask_user."
                Relevance.OFF_TASK
            }
            else -> {
                warning = null
                Relevance.NEUTRAL
            }
        }
        return last
    }

    /**
     * Compact line for the next prompt — null until there is something to say
     * (no anchors, or no step recorded yet), so early prompts stay small.
     */
    fun promptLine(): String? {
        if (anchors.isEmpty || (engaged == null && visited.isEmpty())) return null
        return buildString {
            append("TASK STATE: anchors=")
            append(anchors.all().joinToString(", "))
            engaged?.let { append("; engaged=").append(it) }
            if (visited.isNotEmpty()) {
                append("; visited=").append(visited.joinToString(","))
            }
            warning?.let { append(". ").append(it) }
        }
    }
}
