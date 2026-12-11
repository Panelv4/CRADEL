package dev.phoneagent.desktop.gui

import dev.phoneagent.policy.RiskClass
import java.awt.Component
import java.awt.GraphicsEnvironment
import javax.swing.JDialog
import javax.swing.JOptionPane
import javax.swing.SwingUtilities
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * The GUI side of the existing approval flow.
 *
 * [dev.phoneagent.policy.ApprovalHandler.request] is suspend; this interface
 * is the presentation seam so the agent controller stays Swing-free and
 * headless-testable (tests inject a fake). Implementations MUST default to
 * deny: returning false is the safe answer, and no implementation may
 * auto-approve.
 */
fun interface ApprovalPresenter {
    suspend fun request(risk: RiskClass, reason: String, detail: String): Boolean

    companion object {
        /** Headless-safe default: never approves (deny-by-default). */
        val DenyAll: ApprovalPresenter = ApprovalPresenter { _, _, _ -> false }
    }
}

/**
 * Swing dialog presenter: shows a modal dialog on the EDT and suspends the
 * calling agent coroutine until the human answers. The Deny button receives
 * initial focus, so an accidental Enter denies. Cancellation (window shutdown)
 * closes the dialog and answers deny — never approve-by-omission.
 *
 * A headless environment (CI) never gets here: [GuiMain] refuses to launch
 * without a display, and tests inject fakes.
 */
class SwingDialogApprovalPresenter(private val owner: () -> Component?) : ApprovalPresenter {

    override suspend fun request(risk: RiskClass, reason: String, detail: String): Boolean =
        suspendCancellableCoroutine { cont ->
            var openDialog: JDialog? = null
            cont.invokeOnCancellation {
                SwingUtilities.invokeLater { openDialog?.dispose() }
            }
            val show = Runnable {
                if (!cont.isActive) return@Runnable
                val pane = JOptionPane(
                    "<html><b>${risk.label}</b> — ${escape(reason)}<br><br>${escape(detail)}</html>",
                    JOptionPane.WARNING_MESSAGE,
                    JOptionPane.YES_NO_OPTION,
                    null,
                    arrayOf("Approve", "Deny"),
                    "Deny", // initial focus + default = deny
                )
                val dialog = pane.createDialog(owner(), "CRADEL — approval required")
                openDialog = dialog
                try {
                    dialog.isAlwaysOnTop = true
                    dialog.isVisible = true // blocks this worker, never the agent coroutine
                } finally {
                    dialog.dispose()
                }
                val approved = pane.value == "Approve"
                if (cont.isActive) cont.resume(approved)
            }
            if (SwingUtilities.isEventDispatchThread()) {
                // Approvals arrive from the agent thread; if that ever changes,
                // never block the EDT — run the dialog on a worker instead.
                Thread(show, "craedel-approval").apply { isDaemon = true; start() }
            } else {
                SwingUtilities.invokeLater(show)
            }
        }

    private fun escape(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}

/** True when a real display exists — used to refuse launching windows on CI. */
fun hasDisplay(): Boolean = !GraphicsEnvironment.isHeadless()
