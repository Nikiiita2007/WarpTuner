package com.example.warptuner

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

class LocalSocksProxyTest {
    private val loopback = InetAddress.getByName(TELEGRAM_PROXY_HOST)
    private val password = "test-password"

    @Test fun authenticatedConnectRelaysBothWaysAndStopClosesTheSockets() {
        ServerSocket(0, 1, loopback).use { server ->
            server.soTimeout = 2_000
            LocalSocksProxy(password, testRoute(), port = 0).use { proxy ->
                proxy.start()
                openClient(proxy).use { client ->
                    val input = DataInputStream(client.getInputStream())
                    val output = DataOutputStream(client.getOutputStream())
                    authenticate(input, output)
                    assertEquals(0, input.authStatus())
                    output.write(byteArrayOf(5, 1, 0, 3))
                    output.field("telegram.example")
                    output.writeShort(server.localPort)
                    assertArrayEquals(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0), input.bytes(10))

                    server.accept().use { upstream ->
                        upstream.soTimeout = 2_000
                        val payload = "message".toByteArray()
                        output.write(payload)
                        assertArrayEquals(payload, DataInputStream(upstream.getInputStream()).bytes(payload.size))
                        upstream.getOutputStream().write(payload.reversedArray())
                        assertArrayEquals(payload.reversedArray(), input.bytes(payload.size))

                        proxy.close()
                        assertEquals(-1, input.read())
                        assertEquals(-1, upstream.getInputStream().read())
                    }
                }
            }
        }
    }

    @Test fun incorrectPasswordIsRejectedBeforeResolvingAnyDestination() {
        val route = object : SocksRoute {
            override fun resolve(host: String): List<InetAddress> = error("Unexpected DNS lookup")
            override fun createSocket(): Socket = error("Unexpected outbound socket")
        }
        LocalSocksProxy(password, route, port = 0).use { proxy ->
            proxy.start()
            openClient(proxy).use { client ->
                val input = DataInputStream(client.getInputStream())
                authenticate(input, DataOutputStream(client.getOutputStream()), "wrong")
                assertEquals(1, input.authStatus())
                assertEquals(-1, input.read())
            }
        }
    }

    @Test fun udpAssociateIsRejected() {
        LocalSocksProxy(password, testRoute(), port = 0).use { proxy ->
            proxy.start()
            openClient(proxy).use { client ->
                val input = DataInputStream(client.getInputStream())
                val output = DataOutputStream(client.getOutputStream())
                authenticate(input, output)
                assertEquals(0, input.authStatus())
                output.write(byteArrayOf(5, 3, 0, 1, 0, 0, 0, 0, 0, 0))
                assertEquals(7, input.bytes(10)[1].toInt())
            }
        }
    }

    @Test fun localAndPrivateDestinationsAreExcludedInTheWarpRoute() {
        for (host in listOf("127.0.0.1", "10.0.0.1", "169.254.1.1", "::1", "fe80::1", "fd00::1")) {
            assertFalse(host, InetAddress.getByName(host).isPublicProxyDestination())
        }
        assertTrue(InetAddress.getByName("1.1.1.1").isPublicProxyDestination())
    }

    private fun testRoute() = object : SocksRoute {
        override fun resolve(host: String): List<InetAddress> = listOf(loopback)
        override fun createSocket() = Socket()
    }

    private fun openClient(proxy: LocalSocksProxy): Socket =
        Socket(loopback, proxy.localPort).apply { soTimeout = 2_000 }

    private fun authenticate(input: DataInputStream, output: DataOutputStream, secret: String = password) {
        output.write(byteArrayOf(5, 1, 2))
        assertArrayEquals(byteArrayOf(5, 2), input.bytes(2))
        output.writeByte(1)
        output.field(TELEGRAM_PROXY_USER)
        output.field(secret)
    }

    private fun DataInputStream.authStatus(): Int {
        assertEquals(1, readUnsignedByte())
        return readUnsignedByte()
    }

    private fun DataInputStream.bytes(size: Int): ByteArray = ByteArray(size).also { readFully(it) }

    private fun DataOutputStream.field(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeByte(bytes.size)
        write(bytes)
    }
}
