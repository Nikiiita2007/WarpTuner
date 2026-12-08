package com.example.warptuner

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean

internal const val TELEGRAM_PROXY_HOST = "127.0.0.1"
internal const val TELEGRAM_PROXY_PORT = 1080
internal const val TELEGRAM_PROXY_USER = "warptuner"

internal interface SocksRoute {
    fun resolve(host: String): List<InetAddress>
    fun createSocket(): Socket
}

internal fun InetAddress.isPublicProxyDestination(): Boolean =
    !isAnyLocalAddress && !isLoopbackAddress && !isLinkLocalAddress && !isSiteLocalAddress &&
        !isMulticastAddress && (this !is Inet6Address || (address[0].toInt() and 0xfe) != 0xfc)

/** Loopback-only SOCKS5 with RFC 1929 authentication and TCP CONNECT. */
internal class LocalSocksProxy(
    password: String,
    private val route: SocksRoute,
    port: Int = TELEGRAM_PROXY_PORT,
    private val onListenerFailure: () -> Unit = {}
) : Closeable {
    private val expectedPassword = password.toByteArray(Charsets.UTF_8)
    private val expectedUser = TELEGRAM_PROXY_USER.toByteArray(Charsets.UTF_8)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val closed = AtomicBoolean(false)
    private val slots = Semaphore(16)
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    private val listener = ServerSocket().apply {
        try {
            reuseAddress = true
            bind(InetSocketAddress(TELEGRAM_PROXY_HOST, port), 16)
        } catch (e: Exception) {
            runCatching { close() }
            throw e
        }
    }

    val localPort: Int get() = listener.localPort

    fun start() {
        scope.launch {
            try {
                while (!closed.get()) {
                    val client = listener.accept()
                    if (!slots.tryAcquire()) {
                        runCatching { client.close() }
                        continue
                    }
                    if (!track(client)) {
                        slots.release()
                        break
                    }
                    launch {
                        try {
                            serve(client)
                        } catch (_: IOException) {
                            // Disconnects and malformed handshakes are local to this connection.
                        } finally {
                            release(client)
                            slots.release()
                        }
                    }
                }
            } catch (_: IOException) {
                if (!closed.get()) onListenerFailure()
            }
        }
    }

    private suspend fun serve(client: Socket) {
        client.soTimeout = 8_000
        val input = DataInputStream(client.getInputStream().buffered())
        val output = DataOutputStream(client.getOutputStream())
        if (!authenticate(input, output)) return

        if (input.readUnsignedByte() != 5) return
        val command = input.readUnsignedByte()
        val reserved = input.readUnsignedByte()
        if (command != 1 || reserved != 0) {
            output.reply(7)
            return
        }
        val host = when (input.readUnsignedByte()) {
            1 -> InetAddress.getByAddress(input.readBytesExactly(4)).hostAddress
            3 -> input.readBytesExactly(input.readUnsignedByte()).toString(Charsets.US_ASCII)
                .takeIf { it.isNotEmpty() && it.all { c -> (c.isLetterOrDigit() && c.code < 128) || c == '-' || c == '.' } }
            4 -> InetAddress.getByAddress(input.readBytesExactly(16)).hostAddress
            else -> null
        }
        if (host == null) {
            output.reply(8)
            return
        }
        val port = input.readUnsignedShort()
        if (port == 0) {
            output.reply(2)
            return
        }
        val upstream = try {
            connect(host, port)
        } catch (_: IOException) {
            output.reply(4)
            return
        }
        try {
            output.reply(0)
            client.soTimeout = 0
            relay(client, input, upstream)
        } finally {
            release(upstream)
        }
    }

    private fun authenticate(input: DataInputStream, output: DataOutputStream): Boolean {
        if (input.readUnsignedByte() != 5) return false
        val methods = input.readBytesExactly(input.readUnsignedByte())
        if (2.toByte() !in methods) {
            output.write(byteArrayOf(5, 0xff.toByte()))
            return false
        }
        output.write(byteArrayOf(5, 2))
        if (input.readUnsignedByte() != 1) return false
        val user = input.readBytesExactly(input.readUnsignedByte())
        val password = input.readBytesExactly(input.readUnsignedByte())
        val accepted = MessageDigest.isEqual(user, expectedUser) and MessageDigest.isEqual(password, expectedPassword)
        output.write(byteArrayOf(1, if (accepted) 0 else 1))
        return accepted
    }

    private fun connect(host: String, port: Int): Socket {
        for (address in route.resolve(host).take(4)) {
            val socket = route.createSocket()
            if (!track(socket)) throw IOException("Proxy stopped")
            try {
                socket.connect(InetSocketAddress(address, port), 5_000)
                return socket
            } catch (_: IOException) {
                release(socket)
            }
        }
        throw IOException("SOCKS destination unavailable")
    }

    private suspend fun relay(client: Socket, clientInput: DataInputStream, upstream: Socket) = coroutineScope {
        launch { copyStream(client, clientInput, upstream) }
        copyStream(upstream, DataInputStream(upstream.getInputStream()), client)
    }

    private fun copyStream(source: Socket, input: DataInputStream, destination: Socket) {
        try {
            input.copyTo(destination.getOutputStream(), 16_384)
            destination.shutdownOutput()
        } catch (_: IOException) {
            runCatching { source.close() }
            runCatching { destination.close() }
        }
    }

    private fun track(socket: Socket): Boolean {
        sockets.add(socket)
        if (!closed.get()) return true
        release(socket)
        return false
    }

    private fun release(socket: Socket) {
        sockets.remove(socket)
        runCatching { socket.close() }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { listener.close() }
        sockets.forEach(::release)
        scope.cancel()
    }
}

private fun DataInputStream.readBytesExactly(size: Int): ByteArray = ByteArray(size).also { readFully(it) }

private fun DataOutputStream.reply(code: Int) {
    write(byteArrayOf(5, code.toByte(), 0, 1, 0, 0, 0, 0, 0, 0))
}
