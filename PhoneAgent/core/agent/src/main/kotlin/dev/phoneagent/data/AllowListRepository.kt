package dev.phoneagent.data

/**
 * Helpers for editing the allow/deny lists without a package-manager dependency, so the
 * merge rules are unit testable. The UI supplies the resolvable app names.
 */
object AllowListRepository {

    /** Adds a package to one list and removes it from the other: membership is exclusive. */
    fun allow(current: AppSettings, pkg: String): AppSettings {
        val id = normalize(pkg) ?: return current
        return current.copy(
            allowlist = current.allowlist + id,
            denylist = current.denylist - id
        )
    }

    fun deny(current: AppSettings, pkg: String): AppSettings {
        val id = normalize(pkg) ?: return current
        return current.copy(
            denylist = current.denylist + id,
            allowlist = current.allowlist - id
        )
    }

    fun clear(current: AppSettings, pkg: String): AppSettings {
        val id = normalize(pkg) ?: return current
        return current.copy(allowlist = current.allowlist - id, denylist = current.denylist - id)
    }

    fun normalize(pkg: String): String? {
        val trimmed = pkg.trim()
        if (trimmed.isEmpty()) return null
        // A package id has no spaces; anything else is a typo we should not store.
        if (trimmed.any { it.isWhitespace() }) return null
        if (!trimmed.contains('.')) return null
        return trimmed.lowercase()
    }

    /** True when the list contains this package (case-insensitive). */
    fun contains(list: Set<String>, pkg: String): Boolean =
        list.any { it.equals(pkg, ignoreCase = true) }
}
