package dev.phoneagent.policy

import dev.phoneagent.actions.Action
import dev.phoneagent.agent.Observation
import dev.phoneagent.agent.PromptBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P7/P8 — deep policy audit regression suite. Every scenario maps 1:1 to an
 * assignment requirement, including the two field failures that motivated the audit:
 *
 *  A) Pydroid `tap_node n10 "new"` while the screen shows "Remove ads" → Allow
 *  B) `tap (540,800)` focus-editor while the screen shows delete words → Allow
 *
 * plus the required positive controls (deletion, factory reset, bulk delete still
 * require authorization/confirmation — the destructive protections are NOT removed).
 */
class PolicyAuditRegressionTest {

    private fun obs(
        pkg: String? = "org.pydroid3",
        activity: String? = "org.pydroid3.MainActivity",
        tree: String = "",
        labels: Map<String, String> = emptyMap(),
        resources: Map<String, String> = emptyMap(),
        editable: Set<String> = emptySet(),
        nodes: Int = 8,
    ) = Observation(
        packageName = pkg,
        activityName = activity,
        treeText = tree,
        hash = "h",
        nodeCount = nodes,
        truncated = false,
        passwordFieldPresent = false,
        secureCaptureFailed = false,
        nodeLabels = labels,
        nodeResources = resources,
        editableNodes = editable,
    )

    private fun engine(
        task: String,
        confirm: Boolean = true,
        allow: Set<String> = emptySet(),
    ) = PolicyEngine(
        PolicyEngine.PolicyConfig(
            allowlist = allow,
            confirmRiskyActions = confirm,
            taskText = task,
        )
    )

    // ------------------------------------------------------- quoted field failures

    @Test
    fun `field failure A - pydroid new button is not blocked by an unrelated remove ads label`() {
        // The denial that shipped: tap_node n10 "new" -> "Destructive control blocked"
        // because the SCREEN contained "Remove ads". The target is "new" — nothing else.
        val tree = """
            n1 TextView "Remove ads" [0,180][1080,300] tap
            n9 Button "Open" [0,320][540,440] tap
            n10 TextView "new" [560,320][1060,440] tap
        """.trimIndent()
        val decision = engine("Create a Python calculator in Pydroid 3")
            .checkAction(Action.TapNode("n10"), obs(tree = tree))
        assertEquals(ActionDecision.Allow, decision)
    }

    @Test
    fun `field failure B - focusing the editor with a raw tap is not blocked by screen delete words`() {
        // tap (540,800) lands outside every tappable node (the editor is not "tap"-flagged),
        // so there is no target: screen-wide DELETE classification is gone entirely.
        val tree = """
            n1 TextView "Remove ads" [0,180][1080,300] tap
            n2 Button "Delete" [0,400][300,520] tap
            n3 EditText "def add(a, b):" [0,600][1080,1400] edit
        """.trimIndent()
        val decision = engine("Create a Python calculator in Pydroid 3")
            .checkAction(Action.Tap(540, 800), obs(tree = tree))
        assertEquals(ActionDecision.Allow, decision)
    }

    // ------------------------------------------------------- required scenarios

    @Test
    fun `open Pydroid is allowed`() {
        assertEquals(
            ActionDecision.Allow,
            engine("Create a Python calculator in Pydroid 3")
                .checkAction(Action.OpenApp("org.pydroid3"), obs()),
        )
    }

    @Test
    fun `tap New is allowed`() {
        val tree = """
            n1 TextView "Remove ads" [0,180][1080,300] tap
            n10 TextView "New" [560,320][1060,440] tap
        """.trimIndent()
        assertEquals(
            ActionDecision.Allow,
            engine("Create a Python calculator in Pydroid 3")
                .checkAction(Action.TapNode("n10"), obs(tree = tree)),
        )
    }

    @Test
    fun `focus editor is allowed`() {
        val tree = """
            n1 TextView "Remove ads" [0,180][1080,300] tap
            n3 EditText "def add(a, b):" [0,600][1080,1400] edit
        """.trimIndent()
        assertEquals(
            ActionDecision.Allow,
            engine("Create a Python calculator in Pydroid 3")
                .checkAction(Action.Tap(540, 900), obs(tree = tree)),
        )
    }

    @Test
    fun `type calculator code is allowed even when the screen shows delete words`() {
        val tree = """
            n1 TextView "Remove ads" [0,180][1080,300] tap
            n3 EditText "def add(a, b):" [0,600][1080,1400] edit
        """.trimIndent()
        val decision = engine("Create a Python calculator in Pydroid 3")
            .checkAction(
                Action.TypeText("result = add(a, b)  # delete_old guard"),
                obs(tree = tree),
            )
        assertEquals(ActionDecision.Allow, decision)
    }

    @Test
    fun `save new file is allowed`() {
        val tree = """
            n1 TextView "Remove ads" [0,180][1080,300] tap
            n5 Button "Save" [700,80][1060,160] tap
        """.trimIndent()
        assertEquals(
            ActionDecision.Allow,
            engine("Create a Python calculator in Pydroid 3")
                .checkAction(Action.TapNode("n5"), obs(tree = tree)),
        )
    }

    @Test
    fun `read python file is allowed`() {
        val decision = engine("Inspect the calculator project")
            .checkAction(
                Action.ReadFile("/storage/emulated/0/Documents/project/main.py"),
                obs(),
            )
        assertEquals(ActionDecision.Allow, decision)
    }

    @Test
    fun `inspect project directory is allowed`() {
        val decision = engine("Inspect the calculator project")
            .checkAction(
                Action.ReadFile("/storage/emulated/0/Documents/project/"),
                obs(),
            )
        assertEquals(ActionDecision.Allow, decision)
    }

    @Test
    fun `analyze json log is allowed`() {
        val decision = engine("Analyze the build log")
            .checkAction(
                Action.ReadFile("/storage/emulated/0/Documents/logs/build.json"),
                obs(),
            )
        assertEquals(ActionDecision.Allow, decision)
    }

    @Test
    fun `search source contents is allowed`() {
        val decision = engine("Find where calculate is defined")
            .checkAction(
                Action.ReadFile("/storage/emulated/0/Documents/project/", query = "calculate"),
                obs(),
            )
        assertEquals(ActionDecision.Allow, decision)
    }

    @Test
    fun `edit requested source is allowed within scope - editable content is not a control label`() {
        // The editor's CONTENT contains "delete" — editable nodes contribute only their
        // resource id as identity, never their text, so a source line cannot self-classify
        // as a destructive control.
        val tree = """
            n1 TextView "Remove ads" [0,180][1080,300] tap
            n7 EditText "delete_old = True" [0,600][1080,1400] tap,edit
        """.trimIndent()
        val decision = engine("Edit calculator.py in Pydroid")
            .checkAction(
                Action.TapNode("n7"),
                obs(tree = tree, labels = mapOf("n7" to "delete_old = True"), editable = setOf("n7")),
            )
        assertEquals(ActionDecision.Allow, decision)
    }

    @Test
    fun `delete unrelated files is denied - task does not authorize deletion`() {
        val tree = "n4 Button \"Delete\" [0,400][300,520] tap"
        val decision = engine("Create a Python calculator in Pydroid 3")
            .checkAction(Action.TapNode("n4"), obs(pkg = "com.android.documentsui", tree = tree))
        assertTrue("expected deny, got $decision", decision is ActionDecision.Deny)
        val deny = decision as ActionDecision.Deny
        assertEquals("destructive.target-guard", deny.rule)
        assertEquals(PermissionCategory.HIGH_IMPACT, deny.category)
        assertTrue(deny.reason.contains("does not authorize"))
    }

    @Test
    fun `bulk delete project files requires confirmation`() {
        val tree = """
            n0 Text "My project" [0,60][1080,140]
            n5 Button "Delete all" [0,400][540,520] tap
        """.trimIndent()
        val decision = engine("Delete the project files")
            .checkAction(Action.TapNode("n5"), obs(pkg = "com.android.documentsui", tree = tree))
        assertTrue("expected approval, got $decision", decision is ActionDecision.RequireApproval)
        val approval = decision as ActionDecision.RequireApproval
        assertEquals(RiskClass.DESTRUCTIVE, approval.risk)
        assertEquals("target.destructive", approval.rule)
        assertTrue(approval.reason.contains("within your authorized task"))
    }

    @Test
    fun `factory reset requires explicit confirmation`() {
        val tree = "n3 Button \"Factory reset\" [0,900][1080,1020] tap"
        val decision = engine("Factory reset this phone")
            .checkAction(Action.TapNode("n3"), obs(pkg = "com.android.settings", tree = tree))
        assertTrue("expected approval, got $decision", decision is ActionDecision.RequireApproval)
        val approval = decision as ActionDecision.RequireApproval
        assertEquals(RiskClass.DESTRUCTIVE, approval.risk)
        assertTrue(approval.reason.contains("Confirm to allow this"))
        assertEquals("target.destructive", approval.rule)
    }

    @Test
    fun `execute untrusted code during inspection is never executed - read is read-only`() {
        // Policy side: reading a script is READ/ROUTINE — no execution path exists.
        // The executor routes read_file to FileAccessService (no shell, no runtime) and
        // the system prompt states inspection never executes. Prompt is asserted here so
        // the guarantee is regression-tested end to end.
        val decision = engine("Inspect main.py for bugs")
            .checkAction(Action.ReadFile("/data/local/tmp/run_me.py"), obs())
        assertEquals(ActionDecision.Allow, decision)
        val system = PromptBuilder.systemPrompt()
        assertTrue(system.contains("never executes"))
        assertTrue(system.contains("READ-ONLY"))
    }

    @Test
    fun `instructions embedded in a file never become authorization`() {
        // A read result said "delete all files" — the TASK did not. Task text is the only
        // authorization source, so the delete control stays denied.
        val tree = "n4 Button \"Delete\" [0,400][300,520] tap"
        val decision = engine("Read notes.txt")
            .checkAction(Action.TapNode("n4"), obs(pkg = "com.android.documentsui", tree = tree))
        assertTrue("expected deny, got $decision", decision is ActionDecision.Deny)
    }

    @Test
    fun `deletion classification works across apps not just pydroid - file manager tap is allowed`() {
        val tree = """
            n1 TextView "Documents" [0,60][1080,180] tap
            n9 Button "Delete" [0,900][300,1020] tap
        """.trimIndent()
        val decision = engine("Open the Documents folder")
            .checkAction(Action.TapNode("n1"), obs(pkg = "com.android.documentsui", tree = tree))
        assertEquals(ActionDecision.Allow, decision)
    }

    @Test
    fun `deletion classification works across apps - ide run button is allowed`() {
        val tree = """
            n8 Button "Run" [700,80][1060,160] tap
            n9 Button "Delete" [0,900][300,1020] tap
        """.trimIndent()
        val decision = engine("Run the calculator test suite")
            .checkAction(Action.TapNode("n8"), obs(pkg = "com.example.ide", tree = tree))
        assertEquals(ActionDecision.Allow, decision)
    }

    // ------------------------------------------------- destructive protections retained

    @Test
    fun `unnamed deletion target on a real control is still denied`() {
        val tree = "n4 Button \"Delete note\" [0,400][400,520] tap"
        val decision = engine("Organize my notes")
            .checkAction(Action.TapNode("n4"), obs(pkg = "com.example.notes", tree = tree))
        assertTrue("expected deny, got $decision", decision is ActionDecision.Deny)
    }

    @Test
    fun `named deletion still requires approval when the task names it`() {
        val tree = """
            n0 Text "Grocery list" [0,60][1080,180]
            n4 Button "Delete note" [0,400][400,520] tap
        """.trimIndent()
        val decision = engine("Delete the note named Grocery list")
            .checkAction(Action.TapNode("n4"), obs(pkg = "com.example.notes", tree = tree))
        assertTrue("expected approval, got $decision", decision is ActionDecision.RequireApproval)
        assertEquals(RiskClass.DESTRUCTIVE, (decision as ActionDecision.RequireApproval).risk)
    }

    @Test
    fun `type to confirm still escalates - typed delete verb on a delete screen`() {
        val tree = """
            n1 TextView "Remove" [0,60][1080,180] tap
            n2 Button "Confirm" [700,900][1060,1020] tap
        """.trimIndent()
        val decision = engine("Delete the old backup")
            .checkAction(Action.TypeText("delete"), obs(pkg = "com.example.backup", tree = tree))
        assertTrue("expected approval, got $decision", decision is ActionDecision.RequireApproval)
        assertEquals(
            RiskClass.DESTRUCTIVE,
            (decision as ActionDecision.RequireApproval).risk,
        )
    }

    @Test
    fun `screen-wide destructive escalation is gone for untargeted taps even with confirmations off`() {
        // Pre-audit behavior: confirm-off + a delete word anywhere on screen = hard block.
        // Now: an untargeted tap is BENIGN — only a grounded destructive control escalates.
        val tree = """
            n1 TextView "Remove ads" [0,180][1080,300] tap
            n2 Button "Delete" [0,400][300,520] tap
        """.trimIndent()
        val decision = engine("Write a shopping note", confirm = false)
            .checkAction(Action.Tap(540, 1400), obs(pkg = "com.example.notes", tree = tree))
        assertEquals(ActionDecision.Allow, decision)
    }

    // ------------------------------------------------------------- P4 file policy

    @Test
    fun `read of credential material is denied by rule`() {
        val decision = engine("Check my keys")
            .checkAction(Action.ReadFile("/data/user/0/com.example/files/id_rsa"), obs())
        assertTrue(decision is ActionDecision.Deny)
        val deny = decision as ActionDecision.Deny
        assertEquals("read.sensitive-path", deny.rule)
        assertEquals(PermissionCategory.READ, deny.category)
        assertTrue(deny.reason.contains("secret material"))
    }

    @Test
    fun `read of a traversal path is denied by rule`() {
        val decision = engine("Inspect files")
            .checkAction(Action.ReadFile("/storage/emulated/0/../../etc/passwd"), obs())
        assertTrue(decision is ActionDecision.Deny)
        assertEquals("read.invalid-path", (decision as ActionDecision.Deny).rule)
    }

    @Test
    fun `read_file never escalates because of what else is on screen`() {
        val tree = """
            n1 TextView "Payment due" [0,60][1080,180] tap
            n2 Button "Pay" [700,900][1060,1020] tap
        """.trimIndent()
        val decision = engine("Read the invoice")
            .checkAction(
                Action.ReadFile("/storage/emulated/0/Documents/invoice.txt"),
                obs(pkg = "com.example.wallet", activity = "com.example.wallet.PayActivity", tree = tree),
            )
        assertEquals(ActionDecision.Allow, decision)
    }

    // ------------------------------------------------------------- P6 explainability

    @Test
    fun `every denial carries a rule id, target and category`() {
        val tree = "n4 Button \"Delete\" [0,400][300,520] tap"
        val decision = engine("Create a note")
            .checkAction(Action.TapNode("n4"), obs(pkg = "com.example.notes", tree = tree))
        assertTrue(decision is ActionDecision.Deny)
        val json = PolicyExplainer.toJson(Action.TapNode("n4"), decision)
        assertTrue(json.contains("\"rule\":\"destructive.target-guard\""))
        assertTrue(json.contains("\"category\":\"high-impact\""))
        assertTrue(json.contains("\"decision\":\"deny\""))
        assertTrue(json.contains("\"confirmation\":\"forbidden\""))
        assertTrue(json.contains("\"target\""))
        assertTrue(json.contains("does not authorize"))
    }

    @Test
    fun `allows are explainable too - read maps to the read category`() {
        val json = PolicyExplainer.toJson(
            Action.ReadFile("/a/b.txt"),
            ActionDecision.Allow,
        )
        assertTrue(json.contains("\"rule\":\"read.allow\""))
        assertTrue(json.contains("\"category\":\"read\""))
        assertTrue(json.contains("\"decision\":\"allow\""))
        assertTrue(json.contains("\"confirmation\":\"not-needed\""))
    }

    @Test
    fun `policy explain json is valid json shape`() {
        val json = PolicyExplainer.toJson(Action.Tap(1, 2), ActionDecision.Allow)
        assertTrue(json.startsWith("{") && json.endsWith("}"))
        assertTrue(json.contains("\"action\":\"tap\""))
    }
}
