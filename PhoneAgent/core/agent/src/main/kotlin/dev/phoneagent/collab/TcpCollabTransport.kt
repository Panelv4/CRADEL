package dev.phoneagent.collab

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel

/**
 * Length-prefixed TCP pipe (4-byte big-endian length + payload).
 * Cap matches [MessageCodec.MAX_RAW_BYTES]. No TLS: confidentiality is
 * the AES-GCM session from [EncryptedLink] after pairing.
 */
class TcpCollabTransport(
    private val socket: Socket,
) : CollabTransport {
    private val inbound = Channel<ByteArray>(Channel.UNLIMITED)
    private val open = AtomicBoolean(true)
    private val writeLock = Any()

    init {
        socket.tcpNoDelay = true
        Thread(
            {
                try {
                    val ins = DataInputStream(socket.getInputStream())
                    while (open.get() && !socket.isClosed) {
                        val len = try {
                            ins.readInt()
                        } catch (_: EOFException) {
                            break
                        }
                        if (len < 0 || len > MessageCodec.MAX_RAW_BYTES) break
                        val buf = ByteArray(len)
                        ins.readFully(buf)
                        inbound.trySend(buf)
                    }
                } catch (_: Exception) {
                    // Closed or reset — surface as channel close.
                } finally {
                    close()
                }
            },
            "collab-tcp-read",
        ).apply {
            isDaemon = true
            start()
        }
    }

    override val isOpen: Boolean get() = open.get() && !socket.isClosed

    override suspend fun send(bytes: ByteArray) {
        if (!open.get()) error("transport closed")
        require(bytes.size <= MessageCodec.MAX_RAW_BYTES) { "frame too large" }
        synchronized(writeLock) {
            val out = DataOutputStream(socket.getOutputStream())
            out.writeInt(bytes.size)
            out.write(bytes)
            out.flush()
        }
    }

    override fun incoming(): ReceiveChannel<ByteArray> = inbound

    override fun close() {
        if (!open.compareAndSet(true, false)) return
        inbound.close()
        try {
            socket.close()
        } catch (_: Exception) {
        }
    }

    companion object {
        fun connect(host: String, port: Int, timeoutMs: Int = 8_000): TcpCollabTransport {
            val socket = Socket()
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            return TcpCollabTransport(socket)
        }
    }
}

/** Bind 0.0.0.0 so a phone on another interface (hotspot, Tailscale) can reach us. */
class CollabServerSocket(port: Int) {
    private val server = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress("0.0.0.0", port))
    }

    val localPort: Int get() = server.localPort

    fun accept(): TcpCollabTransport = TcpCollabTransport(server.accept())

    fun close() {
        try {
            server.close()
        } catch (_: Exception) {
        }
    }

    fun isClosed(): Boolean = server.isClosed
}
