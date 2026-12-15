package dev.phoneagent.llm

/**
 * Builds the exact commands the user has to paste into Termux.
 *
 * They are generated (not hard-coded in the UI) so they always match the port and model the user
 * actually configured — a guide that disagrees with the settings is worse than no guide.
 *
 * Pure Kotlin, unit tested: shell quoting mistakes and wrong flags are the most likely reason a
 * user gives up, so they are worth testing.
 */
object TermuxGuide {

    data class Step(val title: String, val command: String, val note: String)

    /** Everything needed to get from a fresh Termux to a reachable server. */
    fun fullSetup(
        port: Int,
        modelFile: String,
        contextSize: Int,
        threads: Int,
        jinja: Boolean = true
    ): List<Step> = listOf(
        Step(
            title = "1. Install the server",
            command = "pkg update && pkg install llama-cpp termux-api -y",
            note = "\"llama-cpp\" ships llama-server. termux-api is needed for wakelocks."
        ),
        Step(
            title = "2. Keep Termux alive",
            command = "termux-wake-lock",
            note = "Without this, realme/ColorOS will freeze Termux and every model call will fail."
        ),
        Step(
            title = "3. Start the server",
            command = startCommand(port, modelFile, contextSize, threads, jinja = jinja),
            note = "Runs in the foreground. Leave this Termux session open while PhoneAgent works."
        ),
        Step(
            title = "4. Verify from Termux",
            command = "curl -s http://127.0.0.1:$port/v1/models",
            note = "Should return JSON listing your model id."
        )
    )

    fun startCommand(
        port: Int,
        modelFile: String,
        contextSize: Int = 8192,
        threads: Int = 4,
        mmproj: String? = null,
        /**
         * --jinja enables the chat template but DISABLES llama.cpp's GBNF `grammar` field
         * on chat completions, so grammar-constrained runs must start without it.
         */
        jinja: Boolean = true
    ): String {
        val safeModel = shellQuote(modelFile)
        val base = buildString {
            append("llama-server -m ").append(safeModel)
                .append(" --host 127.0.0.1 --port ").append(port)
                .append(" -c ").append(contextSize.coerceIn(512, 32768))
                .append(" -t ").append(threads.coerceIn(1, 16))
            if (jinja) append(" --jinja")
        }
        return if (mmproj.isNullOrBlank()) {
            base
        } else {
            "$base --mmproj ${shellQuote(mmproj)}"
        }
    }

    /** A short command the user can run to see which model ids the server exposes. */
    fun listModelsCommand(port: Int): String = "curl -s http://127.0.0.1:$port/v1/models"

    /**
     * llama.cpp RPC worker. Bound to loopback. Not an inference API — ggml-rpc-server
     * is unauthenticated; do not pass `--host 0.0.0.0` on an open network.
     */
    fun rpcWorkerCommand(port: Int = 50052, cache: Boolean = true): String = buildString {
        append("llama-rpc-server --host 127.0.0.1 --port ").append(port.coerceIn(1024, 65535))
        if (cache) append(" -c")
    }

    /**
     * Coordinator llama-server talking to already-paired RPC workers.
     * [rpcEndpoints] must be explicit host:port pairs from the scheduler, never guessed.
     */
    fun rpcCoordinatorCommand(
        port: Int,
        modelFile: String,
        contextSize: Int,
        threads: Int,
        rpcEndpoints: List<String>,
        jinja: Boolean = true,
    ): String {
        require(rpcEndpoints.isNotEmpty()) { "rpcEndpoints must come from a viable scheduler plan" }
        val rpc = rpcEndpoints.joinToString(",")
        return buildString {
            append(startCommand(port, modelFile, contextSize, threads, jinja = jinja))
            append(" --rpc ").append(rpc)
        }
    }

    /**
     * Minimal POSIX single-quote escaping: wrap in quotes and escape embedded quotes.
     * Model file names routinely contain spaces, parentheses and dots.
     */
    fun shellQuote(raw: String): String {
        if (raw.isEmpty()) return "''"
        if (raw.matches(Regex("[A-Za-z0-9_./-]+"))) return raw
        return "'" + raw.replace("'", "'\\''") + "'"
    }

    /** Parses a port typed by the user, with a sane default. */
    fun parsePort(raw: String, default: Int = 8080): Int =
        raw.trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: default
}
