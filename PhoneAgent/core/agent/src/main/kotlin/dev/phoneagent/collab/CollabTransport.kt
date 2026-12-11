package dev.phoneagent.collab

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel

/** Byte pipe between two agents. Implementations must not interpret envelopes. */
interface CollabTransport {
    suspend fun send(bytes: ByteArray)
    fun incoming(): ReceiveChannel<ByteArray>
    fun close()
    val isOpen: Boolean
}

/**
 * In-process duplex used by tests and as the model for a real socket.
 * Does not claim a network.
 */
class InMemoryTransport(
    private val outbound: Channel<ByteArray>,
    private val inbound: Channel<ByteArray>,
) : CollabTransport {
    private val open = AtomicBoolean(true)

    override val isOpen: Boolean get() = open.get()

    override suspend fun send(bytes: ByteArray) {
        if (!open.get()) error("transport closed")
        outbound.send(bytes)
    }

    override fun incoming(): ReceiveChannel<ByteArray> = inbound

    override fun close() {
        if (open.compareAndSet(true, false)) {
            outbound.close()
            inbound.close()
        }
    }

    companion object {
        fun connected(): Pair<InMemoryTransport, InMemoryTransport> {
            val ab = Channel<ByteArray>(Channel.UNLIMITED)
            val ba = Channel<ByteArray>(Channel.UNLIMITED)
            return InMemoryTransport(ab, ba) to InMemoryTransport(ba, ab)
        }
    }
}
