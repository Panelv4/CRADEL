package dev.phoneagent.desktop.gui

import java.awt.Dimension
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.util.concurrent.CountDownLatch
import javax.swing.JFrame
import javax.swing.SwingUtilities
import javax.swing.WindowConstants

/**
 * Phase 1 GUI entry point.
 *
 * Launch contract (see docs/DESKTOP_GUI_PLAN.md §2):
 *  - `--gui` on the command line, or launching the app with NO arguments on
 *    a machine with a display, opens the GUI;
 *  - the CLI path is untouched — every existing flag keeps working and
 *    headless no-args still exits 2 exactly as before;
 *  - a headless environment (CI) never builds a window.
 *
 * [launch] posts the frame to the EDT and waits until it is showing so
 * `main` cannot return before the (non-daemon) EDT exists — otherwise the
 * JVM would exit on a race. Window close shuts the controller down and
 * calls [System.exit] so the EDT does not keep the process alive.
 */
object GuiMain {

    fun launch() {
        if (!hasDisplay()) {
            System.err.println("error: the GUI needs a display (headless environment)")
            return
        }
        val shown = CountDownLatch(1)
        SwingUtilities.invokeLater {
            val frame = JFrame("CRADEL Desktop")
            val controller = AgentRunController(
                presenter = SwingDialogApprovalPresenter({ frame }),
                settings = { GuiRunSettings() },
            )
            val panel = DesktopGuiPanel(controller)

            frame.contentPane = panel
            frame.size = Dimension(1180, 760)
            frame.minimumSize = Dimension(880, 560)
            frame.setLocationRelativeTo(null)
            frame.defaultCloseOperation = WindowConstants.DO_NOTHING_ON_CLOSE
            frame.addWindowListener(object : WindowAdapter() {
                override fun windowClosing(e: WindowEvent?) {
                    controller.shutdown()
                    panel.shutdown()
                    frame.dispose()
                    // The Swing EDT never exits on its own — leave no zombies.
                    System.exit(0)
                }
            })
            frame.isVisible = true
            shown.countDown()
        }
        shown.await()
    }
}
