package dev.phoneagent.desktop.suggest

import java.io.BufferedReader

/**
 * The actual terminal loop: prints a [SurfaceTurn], then reads command
 * lines until `quit`. Reader/writer injected so CI tests drive it with
 * strings — no real stdin in tests.
 */
class SuggestionRepl(
    private val controller: SuggestionSurfaceController,
    private val input: BufferedReader,
    private val output: Appendable,
) {
    /** Renders the turn, then runs the command loop; returns 0 on quit. */
    fun run(turn: SurfaceTurn): Int {
        if (turn.rendered.isEmpty()) {
            val held = SuggestionView.renderHeld(turn.heldCount, "surface control")
            if (held.isNotEmpty()) output.append(held).append('\n')
            else output.append("no suggestions this pass\n")
        } else {
            turn.rendered.forEach { output.append(it).append("\n\n") }
            if (turn.heldCount > 0) {
                output.append(SuggestionView.renderHeld(turn.heldCount, "surface control"))
                    .append('\n')
            }
        }
        output.append(SuggestionCommands.HELP_TEXT).append('\n')
        while (true) {
            output.append("> ")
            val line = input.readLine() ?: return 0
            val response = controller.handle(line)
            output.append(response.text).append('\n')
            if (response.quit) return 0
        }
    }
}
