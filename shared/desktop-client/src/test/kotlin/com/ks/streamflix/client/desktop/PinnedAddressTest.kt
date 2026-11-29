package com.ks.streamflix.client.desktop

import com.ks.streamflix.client.net.ApiException
import com.ks.streamflix.client.net.StreamflixClient
import com.ks.streamflix.client.pinnedTransport
import com.ks.streamflix.server.domain.ServerIdentity
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * The apps' real pinned connection, as the search for a server uses it (phase 2, train D): another
 * key at an address ends the handshake, so the credential never leaves the device.
 */
class PinnedAddressTest {
    @Test fun anotherKeyAtAnAddressIsToldNothing() {
        val paired = ServerIdentity.loadOrCreate(Files.createTempDirectory("sf-id"))
        val other = ServerIdentity.loadOrCreate(Files.createTempDirectory("sf-id"))
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(other.keyStore, other.keyStorePassword) }
        val context = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
        val heard = CopyOnWriteArrayList<String>()
        (context.serverSocketFactory.createServerSocket(0, 4, InetAddress.getByName("127.0.0.1")) as SSLServerSocket).use { socket ->
            val answering = thread(isDaemon = true) {
                runCatching {
                    socket.accept().use { connection ->
                        connection.soTimeout = 5_000
                        val buffer = ByteArray(4096)
                        val read = connection.getInputStream().read(buffer)
                        if (read > 0) heard += String(buffer, 0, read)
                    }
                }
            }
            val client = StreamflixClient(pinnedTransport(paired.id, 500, 2_000), "https://127.0.0.1:${socket.localPort}", "sfd_the-credential")
            runBlocking { assertFailsWith<ApiException> { client.info() } }
            answering.join(10_000)
        }
        assertEquals(emptyList(), heard.toList())
    }
}
