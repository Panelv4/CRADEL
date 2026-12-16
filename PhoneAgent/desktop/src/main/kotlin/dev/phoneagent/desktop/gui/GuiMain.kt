package dev.phoneagent.desktop.gui

import dev.phoneagent.collab.CollabNode
import dev.phoneagent.collab.CollabPrefsStore
import dev.phoneagent.collab.PairingStore
import dev.phoneagent.collab.TaskStore
import dev.phoneagent.desktop.context.ContextPermissionRegistry
import dev.phoneagent.desktop.os.MacShell
import dev.phoneagent.desktop.win.WindowsShell
import dev.phoneagent.desktop.proactive.buildPipeline
import dev.phoneagent.desktop.suggest.SuggestionSurfaceController
import java.awt.Dimension
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.File
import java.util.concurrent.CountDownLatch
import javax.swing.JFrame
import javax.swing.SwingUtilities
import javax.swing.WindowConstants

/**
 * Desktop GUI entry point.
 *
 * Launch contract (see docs/DESKTOP_GUI_PLAN.md §2):
 *  - `--gui` on the command line, or launching with NO arguments on a
 *    machine with a display, opens the GUI;
 *  - the CLI path is untouched;
 *  - a headless environment (CI) never builds a window.
 */
object GuiMain {

    fun launch() {
        if (!hasDisplay()) {
            System.err.println("error: the GUI needs a display (headless environment)")
            return
        }
        val shown = CountDownLatch(1)
        SwingUtilities.invokeLater {
            val store = GuiSettingsStore(
                GuiRunSettings(
                    surface = when {
                        WindowsShell.isWindows() -> "uia"
                        MacShell.isMac() -> "ax"
                        else -> "stub"
                    },
                    memoryDir = File(System.getProperty("user.home"), ".craedel").absolutePath,
                ),
                file = File(System.getProperty("user.home"), ".craedel/desktop-settings.properties"),
            )
            val permissions = ContextPermissionRegistry()
            val pipeline = buildPipeline(permissions, File(store.value.auditDir))
            val suggestions = SuggestionSurfaceController(pipeline)
            var frameRef: JFrame? = null
            val controller = AgentRunController(
                presenter = SwingDialogApprovalPresenter({ frameRef }),
                settings = { store.value },
            )
            val collabDir = File(System.getProperty("user.home"), ".craedel/collab")
            val collab = CollabNode(
                pairing = PairingStore(File(collabDir, "pair.json"), "desktop"),
                tasks = TaskStore(File(collabDir, "tasks.json")),
                prefs = CollabPrefsStore(File(collabDir, "prefs.json")),
                executor = DesktopCollabExecutor(controller),
            )
            val panel = DesktopGuiPanel(
                controller = controller,
                settingsStore = store,
                permissions = permissions,
                suggestions = suggestions,
                devices = DevicesPanel(collab),
            )
            val frame = JFrame("CRADEL — Control Studio")
            frameRef = frame
            frame.iconImages = listOf(16, 32, 64, 128).map { LogoRenderer.renderAppIcon(it) }
            frame.contentPane = panel
            frame.size = Dimension(1280, 800)
            frame.minimumSize = Dimension(880, 560)
            frame.setLocationRelativeTo(null)
            frame.defaultCloseOperation = WindowConstants.DO_NOTHING_ON_CLOSE
            frame.addWindowListener(object : WindowAdapter() {
                override fun windowClosing(e: WindowEvent?) {
                    controller.shutdown()
                    panel.shutdown()
                    frame.dispose()
                    System.exit(0)
                }
            })
            frame.isVisible = true
            shown.countDown()
        }
        shown.await()
    }
}
