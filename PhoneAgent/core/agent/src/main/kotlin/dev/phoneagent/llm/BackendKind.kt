package dev.phoneagent.llm

/**
 * Where inference actually happens.
 *
 * All three speak the same OpenAI-compatible protocol from the loop's point of view; the enum
 * exists so the UI can explain consequences (privacy, speed, whether a key is needed) instead of
 * showing one ambiguous "base URL" box.
 */
enum class BackendKind(val label: String, val needsApiKey: Boolean) {
    /** llama.cpp (or any compatible server) running in Termux on this phone, reached via loopback. */
    LLAMA_SERVER("llama.cpp in Termux (this phone)", needsApiKey = false),

    /** Any OpenAI-compatible provider. Only when the user turns local-only off. */
    HOSTED("Hosted provider", needsApiKey = true),

    /**
     * In-process inference via a native engine (llama.cpp JNI / MLC / MediaPipe LLM / LiteRT).
     *
     * Deliberately NOT shipped as a half-working stub: it needs a native build (NDK, per-ABI
     * .so files, model download/verification) which cannot be produced or tested in this
     * project's current pipeline. Selecting it shows exactly what is missing and falls back to
     * refusing to run rather than pretending.
     */
    ON_DEVICE("On-device engine (not in this build)", needsApiKey = false),

    /**
     * "Connect with ChatGPT": cloud inference through the OpenAI Responses API using the
     * signed-in user's ChatGPT plan token (no API key, no bundled developer key). Requires an
     * account connection; see the auth package. Counts as cloud, never as local.
     */
    CHATGPT_PLAN("ChatGPT plan (connected account)", needsApiKey = false);

    val isLocal: Boolean get() = this == LLAMA_SERVER || this == ON_DEVICE
}

/**
 * P6-1 (G1): run-path refusal for backends that are honestly not available.
 * Returns a user-facing reason when a run must NOT start, null when the backend is usable.
 * This makes the ON_DEVICE copy ("refusing to run rather than pretending") true.
 */
fun BackendKind.runRefusal(): String? = when (this) {
    BackendKind.ON_DEVICE ->
        "The on-device engine is not in this build: it needs native libraries " +
            "(NDK build, per-ABI .so) and a verified model file that this project does " +
            "not ship yet. Use llama.cpp in Termux for now (see Settings → Backend)."
    // Not-connected ChatGPT plan is handled by ModelRoute.NeedsConnection, not refused here.
    BackendKind.LLAMA_SERVER, BackendKind.HOSTED, BackendKind.CHATGPT_PLAN -> null
}

/** One line explaining the trade-off, shown in Settings. */
fun BackendKind.explain(): String = when (this) {
    BackendKind.LLAMA_SERVER ->
        "Runs in Termux on this phone. Nothing leaves the device. Needs llama-server started " +
            "before you press Start."
    BackendKind.HOSTED ->
        "Sends your screen text (and screenshots in vision mode) to a remote provider. " +
            "Turn off \"local-only models\" to use it."
    BackendKind.CHATGPT_PLAN ->
        "Sends your text to OpenAI using your ChatGPT plan after you connect your account. " +
            "Plan limits apply; no API key is needed and no developer key is used as a fallback."
    BackendKind.ON_DEVICE ->
        "In-process inference with no Termux or server at all. Not included in this build: it " +
            "requires native libraries (NDK build, per-ABI .so, model download and verification) " +
            "that this project does not ship yet. Use llama.cpp in Termux for now."
}
