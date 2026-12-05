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
        password: Boolean = false
    ) = Observation(
        packageName = pkg,
        activityName = activity,
        treeText = tree,
        hash = "h",
        nodeCount = nodes,
        truncated = false,
        passwordFieldPresent = password
    )

    private fun engine(
        allow: Set<String> = emptySet(),
        deny: Set<String> = emptySet(),
        confirm: Boolean = true
    ) = PolicyEngine(
        PolicyEngine.PolicyConfig(
            allowlist = allow,
            denylist = deny,
            confirmRiskyActions = confirm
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
    fun `payment screen requires approval`() {
        val decision = engine().checkAction(
            Action.TapNode("n2"),
            obs(pkg = "com.example.shop", activity = null, tree = "n2 Button \"Pay now\" tap")
        )
        assertTrue(decision is ActionDecision.RequireApproval)
        assertEquals(RiskClass.FINANCIAL, (decision as ActionDecision.RequireApproval).risk)
    }

    @Test
    fun `delete control is escalated to destructive`() {
        val decision = engine().checkAction(
            Action.TapNode("n4"),
            obs(pkg = "com.example.notes", activity = null, tree = "n4 Button \"Delete note\" tap")
        )
        assertEquals(
            RiskClass.DESTRUCTIVE,
            (decision as ActionDecision.RequireApproval).risk
        )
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
        val decision = engine().checkAction(
            Action.TapNode("n1"),
            obs(pkg = "com.android.settings", activity = "com.android.settings.password.ConfirmLockPassword",
                tree = "n1 Button \"Delete all\" tap n2 TextView \"payment\"")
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
        assertTrue((decision as ActionDecision.Deny).reason.contains("Confirmations are off"))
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
}
