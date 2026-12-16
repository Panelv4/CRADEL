package dev.phoneagent.desktop

import dev.phoneagent.agent.ActionRunner
import dev.phoneagent.agent.AgentLoop
import dev.phoneagent.agent.Observation
import dev.phoneagent.agent.RunOutcome
import dev.phoneagent.agent.RunSnapshot
import dev.phoneagent.agent.ScreenObserver
import dev.phoneagent.actions.Action
import dev.phoneagent.desktop.context.CdpBrowserProvider
import dev.phoneagent.desktop.context.ContextPayload
import dev.phoneagent.desktop.context.ContextPermission
import dev.phoneagent.desktop.context.ContextPermissionRegistry
import dev.phoneagent.desktop.context.ContextRecord
import dev.phoneagent.desktop.context.SharePolicy
import dev.phoneagent.desktop.context.TaskStateProvider
import dev.phoneagent.desktop.gui.hasDisplay
import dev.phoneagent.desktop.proactive.PipelineInput
import dev.phoneagent.desktop.proactive.buildPipeline
import dev.phoneagent.desktop.suggest.SuggestionRepl
import dev.phoneagent.desktop.suggest.SuggestionSurfaceController
import dev.phoneagent.desktop.surface.cdp.CdpSurface
import dev.phoneagent.desktop.surface.mac.MacAxSurface
import dev.phoneagent.desktop.surface.uia.UiaSurface
import dev.phoneagent.llm.ProviderProtocol
import dev.phoneagent.llm.createBackend
import dev.phoneagent.policy.ActionDecision
import dev.phoneagent.policy.AppPolicyEngine
import dev.phoneagent.policy.ApprovalHandler
import dev.phoneagent.policy.PolicyEngine
import dev.phoneagent.policy.PolicyExplainer
import dev.phoneagent.policy.RiskClass
import dev.phoneagent.service.GuardedActionRunner
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlin.system.exitProcess

/**
 * Phase B headless CLI: boots the SAME AgentLoop + GuardedActionRunner choke
 * point the Android app uses, against a real or scripted endpoint, and writes
 * contract-shaped audit JSONL. No OS control yet — actions land on [StubSurface]
 * (Phase C adds the CDP browser surface); no Compose UI yet (Phase D).
 *
 * Exit codes: 0 success · 1 failed/aborted/timed-out · 2 usage error ·
 * 3 needs-input (ask_user) · 130 stopped by user.
 */
data class CliConfig(
    val task: String,
    val endpoint: String,
    val protocol: ProviderProtocol,
    val model: String,
    val apiKey: String?,
    val maxSteps: Int,
    val dryRun: Boolean,
    val approveAll: Boolean,
    val auditDir: String,
    val help: Boolean,
    /** "stub" (CI default), "cdp" (Chromium), or "uia" (Windows UI Automation). */
    val surface: String = "stub",
    /** DevTools HTTP endpoint for --surface cdp. */
    val cdpUrl: String = "http://localhost:9222",
    /** CHECKPOINT 4: post-run terminal suggestion session (§8). */
    val suggest: Boolean = false,
)

object CliArgs {
    const val USAGE = """CRADEL desktop (Phase B — headless)

Usage:
  craedel-desktop --task <text> --endpoint <url> --model <name> [options]

Required:
  --task <text>         what the agent should accomplish
  --endpoint <url>      OpenAI-compatible or Gemini base URL (e.g. http://localhost:11434/v1)
  --model <name>        model name the endpoint serves

Options:
  --protocol <p>        openai | gemini            (default: openai)
  --api-key <k>         API key; falls back to env CRADEL_API_KEY
  --max-steps <n>       loop step budget           (default: 30)
  --audit-dir <path>    audit JSONL output dir     (default: ./audit)
  --surface <s>         stub | cdp | uia | ax      (default: stub)
  --cdp-url <url>       DevTools endpoint for --surface cdp
                        (default: http://localhost:9222)
  --dry-run             plan only — the loop never executes actions
  --approve-all         auto-approve policy prompts (CI/scripted use only!)
  --suggest             after the run, open the terminal suggestion session
                        (accept prepares a proposal — nothing runs without
                        your approval)
  --gui                 launch the desktop GUI instead of the CLI (also the
                        default when the app starts with no arguments on a
                        machine with a display)
  -h, --help            this text

Surface: stub records actions without executing them; cdp observes and drives
one Chromium page started with --remote-debugging-port=9222; uia is the
Windows UI Automation tree (native apps, tree-first, no screenshots);
ax is macOS Accessibility (System Events), also tree-first.
Approvals without --approve-all prompt on stdin.
Exit codes: 0 ok · 1 failed · 2 usage · 3 needs input · 130 stopped."""

    fun parse(argv: Array<String>): CliConfig {
        var task: String? = null
        var endpoint: String? = null
        var model: String? = null
        var protocol = ProviderProtocol.OPENAI_COMPAT
        var apiKey: String? = null
        var maxSteps = 30
        var dryRun = false
        var approveAll = false
        var auditDir = "audit"
        var help = false
        var surface = "stub"
        var cdpUrl = "http://localhost:9222"
        var suggest = false

        var i = 0
        while (i < argv.size) {
            val flag = argv[i]
            fun value(): String {
                if (i + 1 >= argv.size) throw IllegalArgumentException("missing value for $flag")
                return argv[++i]
            }
            when (flag) {
                "--task" -> task = value()
                "--endpoint" -> endpoint = value()
                "--model" -> model = value()
                "--protocol" -> when (val p = value().lowercase()) {
                    "openai", "openai-compat", "openai_compat" -> protocol = ProviderProtocol.OPENAI_COMPAT
                    "gemini" -> protocol = ProviderProtocol.GEMINI
                    else -> throw IllegalArgumentException("unknown protocol '$p' (openai | gemini)")
                }
                "--api-key" -> apiKey = value()
                "--max-steps" -> maxSteps = value().toIntOrNull()
                    ?: throw IllegalArgumentException("--max-steps needs a number")
                "--audit-dir" -> auditDir = value()
                "--surface" -> when (val s = value().lowercase()) {
                    "stub", "cdp", "uia", "win", "windows", "ax", "mac", "macos" ->
                        surface = when (s) {
                            "win", "windows" -> "uia"
                            "mac", "macos" -> "ax"
                            else -> s
                        }
                    else -> throw IllegalArgumentException("unknown surface '$s' (stub | cdp | uia | ax)")
                }
                "--cdp-url" -> cdpUrl = value()
                "--suggest" -> suggest = true
                "--dry-run" -> dryRun = true
                "--approve-all" -> approveAll = true
                "-h", "--help" -> help = true
                else -> throw IllegalArgumentException("unknown flag '$flag'")
            }
            i++
        }

        if (help) {
            return CliConfig(
                task = "", endpoint = "", protocol = protocol, model = "",
                apiKey = null, maxSteps = maxSteps, dryRun = dryRun,
                approveAll = approveAll, auditDir = auditDir, help = true,
                surface = surface, cdpUrl = cdpUrl,
            )
        }
        val t = task ?: throw IllegalArgumentException("--task is required")
        val e = endpoint ?: throw IllegalArgumentException("--endpoint is required")
        val m = model ?: throw IllegalArgumentException("--model is required")
        return CliConfig(
            task = t, endpoint = e, protocol = protocol, model = m,
            apiKey = apiKey ?: System.getenv("CRADEL_API_KEY"),
            maxSteps = maxSteps, dryRun = dryRun, approveAll = approveAll,
            auditDir = auditDir, help = false,
            surface = surface, cdpUrl = cdpUrl, suggest = suggest,
        )
    }
}

/** stdin approval prompt; --approve-all auto-grants (still recorded in the ledger). */
class CliApprovalHandler(private val approveAll: Boolean) : ApprovalHandler {
    override suspend fun request(risk: RiskClass, reason: String, detail: String): Boolean {
        if (approveAll) {
            println("  [auto-approve] ${risk.label}: $reason — $detail")
            return true
        }
        print("APPROVAL REQUIRED [${risk.label}] $reason — $detail — proceed? [y/N] ")
        val line = readLine() ?: return false
        return line.trim().equals("yes", true) || line.trim().equals("y", true)
    }
}

fun main(args: Array<String>) {
    // GUI dispatch (desktop GUI phase): `--gui`, or NO arguments on a machine
    // with a display, opens the Swing GUI. CliArgs.parse is untouched — every
    // existing flag and exit code keeps working, and a headless no-args
    // invocation still falls through to the usage error (exit 2) exactly as
    // before, so CI behavior is unchanged. See docs/DESKTOP_GUI_PLAN.md.
    val wantGui = args.contains("--gui") || (args.isEmpty() && hasDisplay())
    if (wantGui) {
        if (!hasDisplay()) {
            System.err.println("error: --gui needs a display (headless environment)")
            exitProcess(2)
        }
        dev.phoneagent.desktop.gui.GuiMain.launch()
        return
    }
    val cfg = try {
        CliArgs.parse(args)
    } catch (e: IllegalArgumentException) {
        System.err.println("error: ${e.message}")
        System.err.println()
        System.err.println(CliArgs.USAGE)
        exitProcess(2)
    }
    if (cfg.help) {
        println(CliArgs.USAGE)
        exitProcess(0)
    }
    exitProcess(runBlocking { execute(cfg) })
}

internal suspend fun execute(cfg: CliConfig): Int {
    val runId = "desktop-" + UUID.randomUUID().toString().take(8)
    val backend = createBackend(
        protocol = cfg.protocol,
        baseUrl = cfg.endpoint,
        apiKey = cfg.apiKey,
        modelName = cfg.model,
        localOnly = false,
        grammar = null,
        schemaEnabled = true,
        toolCallsEnabled = false,
    )
    // Same defaults Android applies at run start; per-task settings UI = Phase D.
    AppPolicyEngine.configure(PolicyEngine.PolicyConfig())

    val surface: DesktopSurface = when (cfg.surface) {
        "cdp" -> CdpSurface(cfg.cdpUrl)
        "uia" -> UiaSurface()
        "ax" -> MacAxSurface()
        else -> StubSurface()
    }
    var pendingDecision: ActionDecision = ActionDecision.Allow
    var pendingExplain: String? = null
    val runner: ActionRunner = GuardedActionRunner(
        gate = AppPolicyEngine,
        approvals = CliApprovalHandler(cfg.approveAll),
        execute = { action -> surface.execute(action) },
        currentObservation = { surface.lastObservation },
        onDecision = { action, decision ->
            pendingDecision = decision
            pendingExplain = PolicyExplainer.toJson(action, decision)
        },
        taskId = { runId },
        stopRequested = { false }, // desktop STOP surface arrives with the Phase D UI
    )

    val loop = AgentLoop(
        backend = backend,
        observer = surface,
        runner = runner,
        config = dev.phoneagent.agent.LoopConfig(
            task = cfg.task,
            surface = desktopAgentSurface(cfg.surface),
            maxSteps = cfg.maxSteps,
            dryRun = cfg.dryRun,
        ),
        options = dev.phoneagent.agent.AgentLoopOptions(
            speed = dev.phoneagent.agent.ActionSpeed.DEFAULT,
            enableSpeculative = false,
        ),
    )

    println("CRADEL desktop — run $runId")
    println("  task:     ${cfg.task}")
    println("  endpoint: ${cfg.endpoint} (${cfg.protocol}, model=${cfg.model})")
    println(
        "  surface:  ${cfg.surface}" + when (cfg.surface) {
            "stub" -> " — actions are recorded, not executed"
            "cdp" -> " — browser via CDP"
            "uia" -> " — Windows UI Automation (tree-first)"
            "ax" -> " — macOS Accessibility (tree-first)"
            else -> ""
        },
    )

    val outcome = try {
        loop.run()
    } finally {
        surface.close()
    }
    val snapshot = loop.state.value

    // Post-run audit assembly — mirrors AgentRuntime's block field-for-field.
    val providerId = backend.description
    val providerKind = cfg.protocol.name
    val risk = (pendingDecision as? ActionDecision.RequireApproval)?.risk?.label
    val decisionLabel = when (pendingDecision) {
        is ActionDecision.Deny -> "deny"
        is ActionDecision.RequireApproval -> "approval"
        ActionDecision.Allow -> "allow"
    }
    val approval = runner.lastApproval()
    val lines = snapshot.steps.map { step ->
        DesktopAudit.stepLine(
            runId = runId,
            step = step,
            decision = decisionLabel,
            risk = risk,
            approval = approval,
            policyExplain = pendingExplain,
            providerId = providerId,
            providerKind = providerKind,
        )
    } + DesktopAudit.endLine(
        runId = runId,
        stepCount = snapshot.stepCount,
        currentPackage = snapshot.currentPackage,
        result = "$outcome | ${snapshot.metrics.summary()}",
        providerId = providerId,
        providerKind = providerKind,
    )
    val auditFile = DesktopAudit.write(File(cfg.auditDir), runId, lines)

    // CHECKPOINT 4: opt-in terminal suggestion session (§8). Prepare-only —
    // accept yields a proposal routed through the approval flow, never an
    // executed action. Failures never change the run's exit code.
    if (cfg.suggest) {
        runSuggestSession(cfg, surface, snapshot)
    }

    return when (outcome) {
        is RunOutcome.Success -> {
            println("DONE: ${outcome.summary}")
            println("audit: ${auditFile.absolutePath}")
            0
        }
        is RunOutcome.NeedsInput -> {
            println("NEEDS INPUT: ${outcome.question}")
            println("audit: ${auditFile.absolutePath}")
            3
        }
        RunOutcome.StoppedByUser -> {
            println("STOPPED by user")
            println("audit: ${auditFile.absolutePath}")
            130
        }
        else -> {
            System.err.println("FAILED: $outcome")
            System.err.println("audit: ${auditFile.absolutePath}")
            1
        }
    }
}

/**
 * CHECKPOINT 4 (§8): the opt-in terminal suggestion session. Builds the
 * Stage 1/2 pipeline over the run's own task state (plus the browser tab
 * when the user opted into --surface cdp), runs one pass, and drives the
 * text-first command loop. Prepare-only by construction: `accept` returns a
 * PreparedProposal that requires the existing approval flow — this function
 * holds no runner and executes nothing.
 */
internal suspend fun runSuggestSession(
    cfg: CliConfig,
    surface: DesktopSurface,
    snapshot: RunSnapshot,
) {
    try {
        val registry = ContextPermissionRegistry()
        registry.set(ContextPermission(providerId = TaskStateProvider.ID, observe = true))
        val now = System.currentTimeMillis()
        val context = mutableListOf(
            ContextRecord(
                providerId = TaskStateProvider.ID,
                payload = ContextPayload.TaskState(
                    task = snapshot.task.ifEmpty { cfg.task },
                    stepCount = snapshot.stepCount,
                    status = snapshot.status.name,
                    currentPackage = snapshot.currentPackage,
                ),
                observedAtMs = now,
                ttlMs = 60_000,
                sharePolicy = SharePolicy.LOCAL_ONLY,
            ),
        )
        // Browser context only when the user already opted into the CDP tab.
        if (surface is CdpSurface) {
            val ref = surface.lastPageRef
            val obs = surface.lastObservation
            if (ref != null && obs != null) {
                registry.set(
                    ContextPermission(providerId = CdpBrowserProvider.ID, observe = true),
                )
                context += ContextRecord(
                    providerId = CdpBrowserProvider.ID,
                    payload = ContextPayload.BrowserTab(
                        url = ref.url,
                        title = ref.title,
                        excerpt = obs.treeText.take(500),
                        nodeCount = obs.nodeCount,
                    ),
                    observedAtMs = now,
                    ttlMs = 60_000,
                    sharePolicy = SharePolicy.AGENT_VISIBLE,
                )
            }
        }
        val pipeline = buildPipeline(permissions = registry, logDir = File(cfg.auditDir))
        val controller = SuggestionSurfaceController(pipeline = pipeline)
        val turn = controller.step(PipelineInput(nowMs = now, context = context))
        val repl = SuggestionRepl(
            controller = controller,
            input = System.`in`.bufferedReader(),
            output = System.out,
        )
        repl.run(turn)
        println("suggestions log: ${File(cfg.auditDir, "suggestions.jsonl").absolutePath}")
    } catch (e: Exception) {
        // A suggestion session must never change the run's exit code (AC7).
        System.err.println("suggest session failed: ${e.message ?: e::class.simpleName}")
    }
}
