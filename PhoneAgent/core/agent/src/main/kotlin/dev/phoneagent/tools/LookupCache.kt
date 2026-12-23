package dev.phoneagent.tools

import java.util.concurrent.atomic.AtomicLong

/**
 * In-memory snapshot of an expensive device lookup. [invalidate] marks it stale;
 * the next [get] (or a background warm-up) reloads, so stale data is never served.
 * A null load result (no permission, provider failure) is not cached.
 */
class LookupCache<T : Any>(private val load: () -> T?) {
    private val generation = AtomicLong()
    private var value: T? = null
    private var loadedAt = -1L

    @Synchronized
    fun get(): T? {
        val wanted = generation.get()
        value?.let { if (loadedAt == wanted) return it }
        val fresh = load()
        value = fresh
        loadedAt = wanted
        return fresh
    }

    fun invalidate() {
        generation.incrementAndGet()
    }
}
