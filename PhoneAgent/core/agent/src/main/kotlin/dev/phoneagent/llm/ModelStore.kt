package dev.phoneagent.llm

import java.io.File
import java.security.MessageDigest

/**
 * P6-2 — GGUF artifact management for any future in-process engine (G1).
 *
 * Pure file logic (directory injected) so every rule is unit-tested on the JVM.
 * The store never downloads anything (distribution is a licensing decision, not
 * code) — it only answers: where SHOULD a model live, and can we trust the bytes
 * that are there? [State.OK] without an expected hash is labeled "unverified"
 * rather than pretended to be verified (R5).
 */
object ModelStore {

    enum class State { MISSING, CORRUPT, OK }

    data class Report(
        val state: State,
        val file: File,
        val sizeBytes: Long,
        /** Human-readable evidence: which hash matched, why it is corrupt, … */
        val detail: String,
    ) {
        val isUsable: Boolean get() = state == State.OK
    }

    /**
     * Filesystem-safe name for a model id: only [A-Za-z0-9._-], path separators and
     * traversal sequences are stripped (never escapes the models directory), and an
     * id that sanitizes to nothing gets a deterministic fallback.
     */
    fun sanitizeFileName(modelId: String): String {
        val cleaned = modelId
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('.')
            .ifBlank { "model" }
        // A name that is only dots would still be traversal-adjacent; normalize it.
        return if (cleaned.all { it == '.' }) "model" else cleaned
    }

    /** Resolved location for [modelId] inside [modelsDir] — always a direct child. */
    fun fileFor(modelsDir: File, modelId: String): File =
        File(modelsDir, sanitizeFileName(modelId))

    /**
     * Trust decision for the bytes on disk:
     *  - file absent → MISSING
     *  - empty file, or hash mismatch vs [expectedSha256] → CORRUPT
     *  - hash matches → OK (verified)
     *  - no expected hash supplied → OK only if non-empty, labeled "unverified"
     */
    fun verify(
        file: File,
        expectedSha256: String? = null,
    ): Report {
        if (!file.isFile) {
            return Report(State.MISSING, file, 0, "not present: ${file.name}")
        }
        val size = file.length()
        if (size == 0L) {
            return Report(State.CORRUPT, file, 0, "empty file: ${file.name}")
        }
        if (expectedSha256.isNullOrBlank()) {
            return Report(
                State.OK, file, size,
                "unverified — no expected sha256 supplied (size=$size bytes)",
            )
        }
        val actual = sha256Of(file)
        return if (actual.equals(expectedSha256.trim(), ignoreCase = true)) {
            Report(State.OK, file, size, "sha256 verified: $actual")
        } else {
            Report(
                State.CORRUPT, file, size,
                "sha256 mismatch for ${file.name}: expected=$expectedSha256 actual=$actual",
            )
        }
    }

    /** Streaming digest — models are hundreds of MB; never load them into memory. */
    fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
