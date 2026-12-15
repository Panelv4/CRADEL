package dev.phoneagent.policy

import dev.phoneagent.actions.Action
import dev.phoneagent.agent.Observation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyEngineTest {

    private fun obs(
        pkg: String? = "com.android.settings",
        activity: String? = "com.android.settings.Settings",
        tree: String = "n1 Switch \"Wi-Fi\" [10,10][100,100] tap",
        nodes: Int = 3,
        password: Boolean = false,
        secureCaptureFailed: Boolean = false,
        labels: Map<String, String> = emptyMap(),
        resources: Map<String, String> = emptyMap(),
        editable: Set<String> = emptySet()
    ) = Observation(
        packageName = pkg,
        activityName = activity,
        treeText = tree,
        hash = "h",
        nodeCount = nodes,
        truncated = false,
        passwordFieldPresent = password,
        secureCaptureFailed = secureCaptureFailed,
        nodeLabels = labels,
        nodeResources = resources,
        editableNodes = editable
    )

    private fun engine(
        allow: Set<String> = emptySet(),
        deny: Set<String> = emptySet(),
        confirm: Boolean = true,
        task: String = "",
        stepByStep: Boolean = false,
    ) = PolicyEngine(
        PolicyEngine.PolicyConfig(
            allowlist = allow,
            denylist = deny,
            confirmRiskyActions = confirm,
            taskText = task,
            stepByStep = stepByStep,
        )
    )

    // ---------------------------------------------------------------- screen gate

    @Test
    fun `ordinary settings screen is allowed`() {
        assertEquals(ScreenDecision.Allow, engine().checkScreen(obs()))
    }

    @Test
    fun `unreadable screen is denied`() {
        val decision = engine().checkScreen(obs(tree = "", nodes = 0))
        assertTrue(decision is ScreenDecision.Deny)
        assertTrue((decision as ScreenDecision.Deny).reason.contains("secure"))
    }

    @Test
    fun `secure capture refusal denies screen even when accessibility tree is populated`() {
        val decision = engine().checkScreen(obs(
            tree = "n1 Button Continue tap", nodes = 1, secureCaptureFailed = true
        ))
        assertTrue(decision is ScreenDecision.Deny)
        assertTrue((decision as ScreenDecision.Deny).reason.contains("protected/secure"))
    }

    @Test
    fun `secure capture refusal denies actions directly too`() {
        val decision = engine(task = "tap continue").checkAction(
            Action.TapNode("n1"), obs(secureCaptureFailed = true)
        )
        assertTrue(decision is ActionDecision.Deny)
    }

    @Test
    fun `denylisted app is denied even if also allowlisted`() {
        val e = engine(allow = setOf("com.bank.app"), deny = setOf("com.bank.app"))
        val decision = e.checkScreen(obs(pkg = "com.bank.app", tree = "n1 Button tap"))
        assertTrue(decision is ScreenDecision.Deny)
    }

    @Test
    fun `banking app is blocked by default without any list entry`() {
        val decision = engine().checkScreen(obs(pkg = "com.icici.bank", activity = null))
        assertTrue(decision is ScreenDecision.Deny)
    }

    @Test
    fun `password manager is blocked by default`() {
        assertTrue(
            engine().checkScreen(obs(pkg = "com.x8bit.bitwarden", activity = null))
                is ScreenDecision.Deny
        )
    }

    @Test
    fun `explicit allow overrides the banking default`() {
        val e = engine(allow = setOf("com.icici.bank"))
        assertEquals(
            ScreenDecision.Allow,
            e.checkScreen(obs(pkg = "com.icici.bank", activity = null))
        )
    }

    @Test
    fun `system settings service screens stay readable`() {
        assertEquals(
            ScreenDecision.Allow,
            engine().checkScreen(obs(pkg = "com.android.settings", activity = "com.android.settings.Settings"))
        )
    }

    // ---------------------------------------------------------------- action gate

    @Test
    fun `toggling wifi on the settings screen needs no approval`() {
        val decision = engine().checkAction(Action.TapNode("n1"), obs())
        assertEquals(ActionDecision.Allow, decision)
    }

    @Test
    fun `opening settings needs no approval`() {
        assertEquals(
            ActionDecision.Allow,
            engine().checkAction(Action.OpenApp("com.android.settings"), obs())
        )
    }

    @Test
    fun `set_alarm and create_event need no approval`() {
        assertEquals(
            ActionDecision.Allow,
            engine().checkAction(Action.SetAlarm(16, 0), obs()),
        )
        assertEquals(
            ActionDecision.Allow,
            engine().checkAction(Action.CreateEvent("hi", 19, 0), obs()),
        )
    }

    @Test
    fun `request_screenshot needs no approval — no device effect (D26)`() {
        assertEquals(
            ActionDecision.Allow,
            engine().checkAction(Action.RequestScreenshot, obs()),
        )
    }

    @Test
    fun `typing into a password field is denied outright`() {
        val decision = engine().checkAction(
            Action.TypeText("hunter2"),
            obs(password = true)
        )
        assertTrue(decision is ActionDecision.Deny)
        assertEquals(RiskClass.AUTH, (decision as ActionDecision.Deny).risk)
    }

    @Test
    fun `typing into a login screen requires approval`() {
        val decision = engine().checkAction(
            Action.TypeText("user@example.com"),
            obs(tree = "n1 EditText \"Email\" tap,edit n2 Button \"Log in\" tap")
        )
        assertTrue(decision is ActionDecision.RequireApproval)
        assertEquals(RiskClass.AUTH, (decision as ActionDecision.RequireApproval).risk)
    }

    @Test
    fun `tapping send on a chat screen requires approval`() {
        val decision = engine().checkAction(
            Action.TapNode("n9"),
            obs(pkg = "com.whatsapp", activity = null, tree = "n9 Button \"Send\" tap")
        )
        assertTrue(decision is ActionDecision.RequireApproval)
    }

    @Test
    fun `send requires a recipient named in the task and visible on screen`() {
        val decision = engine(task = "Send a message to Alice saying hello").checkAction(
            Action.TapNode("n9"),
            obs(pkg = "com.whatsapp", activity = null,
                tree = "Text Alice n9 Button Send tap", labels = mapOf("n0" to "Alice", "n9" to "Send"))
        )
        assertTrue(decision is ActionDecision.RequireApproval)
    }

    @Test
    fun `on screen suggested recipient is not authorization to send`() {
        val decision = engine(task = "Send a message").checkAction(
            Action.TapNode("n9"),
            obs(pkg = "com.whatsapp", activity = null,
                tree = "Text Alice n9 Button Send tap", labels = mapOf("n9" to "Send"))
        )
        assertTrue(decision is ActionDecision.Deny)
    }

    @Test
    fun `send to a different visible person than task named is blocked`() {
        val decision = engine(task = "Send a message to Alice").checkAction(
            Action.TapNode("n9"),
            obs(pkg = "com.whatsapp", activity = null,
                tree = "Text Bob n9 Button Send tap", labels = mapOf("n0" to "Bob", "n9" to "Send"))
        )
        assertTrue(decision is ActionDecision.Deny)
    }

    @Test
    fun `mass and group sends are blocked`() {
        val engine = engine(task = "Send a message to Alice and Bob")
        val multiple = engine.checkAction(
            Action.TapNode("n9"),
            obs(pkg = "com.whatsapp", activity = null,
                tree = "Text Alice Bob n9 Button Send tap", labels = mapOf("n9" to "Send"))
        )
        assertTrue(multiple is ActionDecision.Deny)

        val group = engine(task = "Send a message to the family group").checkAction(
            Action.TapNode("n9"),
            obs(pkg = "com.whatsapp", activity = null,
                tree = "Text Family group n9 Button Send tap", labels = mapOf("n9" to "Send"))
        )
        assertTrue(group is ActionDecision.Deny)
    }

    @Test
    fun `payment screen requires approval`() {
        val decision = engine().checkAction(
            Action.TapNode("n2"),
            obs(pkg = "com.example.shop", activity = null, tree = "n2 Button \"Pay now\" tap")
        )
        assertTrue(decision is ActionDecision.RequireApproval)
        assertEquals(RiskClass.FINANCIAL, (decision as ActionDecision.RequireApproval).risk)
    }

    @Test
    fun `unnamed deletion target is blocked`() {
        val decision = engine().checkAction(
            Action.TapNode("n4"),
            obs(pkg = "com.example.notes", activity = null, tree = "n4 Button Delete note tap")
        )
        assertTrue(decision is ActionDecision.Deny)
    }

    @Test
    fun `named deletion requested in task and visible on screen requires destructive approval`() {
        val decision = engine(task = "Delete the note named Grocery list").checkAction(
            Action.TapNode("n4"),
            obs(pkg = "com.example.notes", activity = null,
                tree = "Text Grocery list n4 Button Delete note tap")
        )
        assertTrue(decision is ActionDecision.RequireApproval)
        assertEquals(RiskClass.DESTRUCTIVE, (decision as ActionDecision.RequireApproval).risk)
    }

    @Test
    fun `deletion intent for a different target is blocked`() {
        val decision = engine(task = "Delete Grocery list").checkAction(
            Action.TapNode("n4"),
            obs(pkg = "com.example.notes", activity = null,
                tree = "Text Shopping list n4 Button Delete note tap")
        )
        assertTrue(decision is ActionDecision.Deny)
    }

    @Test
    fun `negated deletion task does not authorize destructive control`() {
        val decision = engine(task = "Do not delete Grocery list").checkAction(
            Action.TapNode("n4"),
            obs(pkg = "com.example.notes", activity = null,
                tree = "Text Grocery list n4 Button Delete note tap")
        )
        assertTrue(decision is ActionDecision.Deny)
    }

    @Test
    fun `on screen target suggested by hostile content is not task authorization`() {
        val decision = engine(task = "Review my notes").checkAction(
            Action.TapNode("n4"),
            obs(pkg = "com.example.notes", activity = null,
                tree = "Text Grocery list n4 Button Delete note tap")
        )
        assertTrue(decision is ActionDecision.Deny)
    }

    @Test
    fun `allowlisted app may omit delete verb but still needs named visible target`() {
        val appException = engine(allow = setOf("com.example.notes"), task = "Grocery list")
        val allowedTarget = appException.checkAction(
            Action.TapNode("n4"), obs(pkg = "com.example.notes", activity = null,
                tree = "Text Grocery list n4 Button Delete note tap")
        )
        assertTrue(allowedTarget is ActionDecision.RequireApproval)
        val unnamed = appException.checkAction(
            Action.TapNode("n4"), obs(pkg = "com.example.notes", activity = null,
                tree = "n4 Button Delete note tap")
        )
        assertTrue(unnamed is ActionDecision.Deny)
    }

    @Test
    fun `install control is escalated`() {
        val decision = engine().checkAction(
            Action.TapNode("n5"),
            obs(pkg = "com.android.vending", activity = null, tree = "n5 Button \"Install\" tap")
        )
        assertEquals(RiskClass.INSTALL, (decision as ActionDecision.RequireApproval).risk)
    }

    @Test
    fun `permission dialog is escalated to security settings`() {
        val decision = engine().checkAction(
            Action.TapNode("n6"),
            obs(pkg = "com.android.permissioncontroller", activity = null,
                tree = "n6 Button \"Allow\" tap n7 TextView \"access to your photos\"")
        )
        assertTrue(decision is ActionDecision.RequireApproval)
    }

    @Test
    fun `strongest risk wins when several clues match`() {
        val decision = engine(task = "Delete Grocery list").checkAction(
            Action.TapNode("n1"),
            obs(pkg = "com.android.settings", activity = "com.android.settings.password.ConfirmLockPassword",
                tree = "Text Grocery list n1 Button \"Delete\" tap n2 TextView \"payment\"")
        )
        assertEquals(RiskClass.SECURITY_SETTINGS, (decision as ActionDecision.RequireApproval).risk)
    }

    @Test
    fun `navigation presses are never escalated`() {
        listOf("back", "home", "recents").forEach { button ->
            assertEquals(
                ActionDecision.Allow,
                engine().checkAction(Action.Press(button), obs())
            )
        }
    }

    @Test
    fun `opening a link requires approval`() {
        assertTrue(
            engine().checkAction(Action.OpenUrl("https://example.com"), obs())
                is ActionDecision.RequireApproval
        )
    }

    @Test
    fun `non http urls are denied`() {
        assertTrue(
            engine().checkAction(Action.OpenUrl("file:///data/local/tmp/x"), obs())
                is ActionDecision.Deny
        )
    }

    @Test
    fun `actions on a denylisted app are denied`() {
        val e = engine(deny = setOf("com.example.bad"))
        assertTrue(
            e.checkAction(Action.TapNode("n1"), obs(pkg = "com.example.bad")) is ActionDecision.Deny
        )
    }

    // ---------------------------------------------------------------- confirmations off

    @Test
    fun `with confirmations off unrecoverable actions are refused`() {
        val e = engine(confirm = false)
        val decision = e.checkAction(
            Action.TapNode("n4"),
            obs(pkg = "com.example.notes", activity = null, tree = "n4 Button \"Delete\" tap")
        )
        assertTrue(decision is ActionDecision.Deny)
        assertTrue((decision as ActionDecision.Deny).risk == RiskClass.DESTRUCTIVE)
    }

    @Test
    fun `with confirmations off sending is allowed unattended`() {
        val e = engine(confirm = false)
        assertEquals(
            ActionDecision.Allow,
            e.checkAction(
                Action.TapNode("n9"),
                obs(pkg = "com.whatsapp", activity = null, tree = "n9 Button \"Send\" tap")
            )
        )
    }

    @Test
    fun `with confirmations off password typing is still denied`() {
        assertTrue(
            engine(confirm = false).checkAction(Action.TypeText("x"), obs(password = true))
                is ActionDecision.Deny
        )
    }

    // ---------------------------------------------------- P2 risk tiers

    @Test
    fun `opening an app is low risk even for a banking package`() {
        // The money concern lives at the SCREEN gate (banking surfaces default-deny),
        // not at "launch the app".
        assertEquals(
            ActionDecision.Allow,
            engine().checkAction(
                Action.OpenApp("com.google.android.apps.nbu.paisa.user"),
                obs(),
            ),
        )
    }

    @Test
    fun `routine actions need no approval by default even inside a task`() {
        val e = engine(task = "Open Settings and turn on Wi-Fi")
        assertEquals(ActionDecision.Allow, e.checkAction(Action.Scroll(null, "down"), obs()))
        assertEquals(ActionDecision.Allow, e.checkAction(Action.Wait(1000), obs()))
        assertEquals(ActionDecision.Allow, e.checkAction(Action.RequestScreenshot, obs()))
        assertEquals(ActionDecision.Allow, e.checkAction(Action.Press("home"), obs()))
        assertEquals(ActionDecision.Allow, e.checkAction(Action.Press("back"), obs()))
    }

    @Test
    fun `step by step mode confirms routine actions`() {
        val e = engine(stepByStep = true, task = "Open Settings and turn on Wi-Fi")
        val d = e.checkAction(Action.Scroll(null, "down"), obs())
        assertTrue(d is ActionDecision.RequireApproval)
        assertTrue((d as ActionDecision.RequireApproval).reason.contains("Step-by-step"))
    }

    @Test
    fun `banking confirmation always requires approval even with confirmations off`() {
        val e = engine(confirm = false)
        val d = e.checkAction(
            Action.Tap(30, 500),
            obs(tree = "n1 Button \"Pay now\" tap"),
        )
        assertTrue(d is ActionDecision.RequireApproval)
        assertEquals(
            RiskClass.FINANCIAL,
            (d as ActionDecision.RequireApproval).risk,
        )
    }

    @Test
    fun `login and otp entry always require approval even with confirmations off`() {
        val e = engine(confirm = false)
        for (tree in listOf(
            "n1 EditText \"Password\"",
            "n1 EditText \"Sign in\"",
            "n1 EditText \"OTP code\"",
        )) {
            val d = e.checkAction(Action.TypeText("secret123"), obs(tree = tree))
            assertTrue("tree=$tree", d is ActionDecision.RequireApproval)
            assertEquals(RiskClass.AUTH, (d as ActionDecision.RequireApproval).risk)
        }
    }

    @Test
    fun `permission grants always require approval even with confirmations off`() {
        val e = engine(confirm = false)
        val d = e.checkAction(
            Action.Tap(30, 500),
            obs(tree = "n1 Switch \"Location permission\" tap"),
        )
        assertTrue(d is ActionDecision.RequireApproval)
        assertEquals(
            RiskClass.SECURITY_SETTINGS,
            (d as ActionDecision.RequireApproval).risk,
        )
    }

    @Test
    fun `high risk approval states the task authorization never covers it`() {
        val e = engine(task = "Check my account balance")
        val d = e.checkAction(
            Action.Tap(30, 500),
            obs(tree = "n1 Button \"Pay now\" tap"),
        )
        assertTrue(d is ActionDecision.RequireApproval)
        val reason = (d as ActionDecision.RequireApproval).reason
        assertTrue(reason.contains("never covers"))
        assertTrue(reason.contains("Check my account balance"))
    }

    @Test
    fun `medium risk approval states the authorized task scope`() {
        val e = engine(task = "Open WhatsApp and message Bob hi")
        val d = e.checkAction(Action.Tap(30, 500), obs(tree = "n1 Button \"Send\" tap"))
        assertTrue(d is ActionDecision.RequireApproval)
        val reason = (d as ActionDecision.RequireApproval).reason
        assertTrue(reason.contains("within your authorized task"))
        assertTrue(reason.contains("Open WhatsApp and message Bob hi"))
    }

    @Test
    fun `high risk approval without a task still demands an immediate confirmation`() {
        val d = engine().checkAction(
            Action.TypeText("secret"),
            obs(tree = "n1 EditText \"OTP code\""),
        )
        assertTrue(d is ActionDecision.RequireApproval)
        val reason = (d as ActionDecision.RequireApproval).reason
        assertTrue(reason.contains("immediate"))
        assertTrue(reason.contains("never covers"))
    }
}
