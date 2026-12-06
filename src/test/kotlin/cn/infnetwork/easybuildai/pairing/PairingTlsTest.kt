package cn.infnetwork.easybuildai.pairing

import cn.infnetwork.easybuildai.construction.BuildDatabase
import io.undertow.websockets.core.WebSockets
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit.SECONDS
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.TrustManagerFactory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PairingTlsTest {
    @TempDir lateinit var directory: Path

    @Test fun `generated certificate is reused and serves HTTPS and WSS on the same port`() {
        val context = PairingTls.selfSigned(directory, "127.0.0.1")
        val generated = directory.resolve("self-signed")
        val certificate = generated.resolve("server.crt")
        val pem = Files.readAllBytes(certificate)
        PairingTls.selfSigned(directory, "127.0.0.1")
        assertContentEquals(pem, Files.readAllBytes(certificate))
        assertFailsWith<IllegalArgumentException> { PairingTls.selfSigned(directory, "localhost") }

        val id = UUID.randomUUID()
        BuildDatabase(directory.resolve("pairing.db")).use { database ->
            val service = PairingService(id, "https://127.0.0.1", PairingKeyStore(database, directory.resolve("legacy.properties")))
            PairingHttp(0, service, {}, {}, tls = context).use { server ->
                val before = Files.newInputStream(certificate).use {
                    CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
                }
                val replacement = requireNotNull(PairingTls.renewIfNeeded(directory, "127.0.0.1", before.notAfter.toInstant()))
                val after = Files.newInputStream(certificate).use {
                    CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
                }
                assertContentEquals(before.publicKey.encoded, after.publicKey.encoded)
                kotlin.test.assertFalse(before.encoded.contentEquals(after.encoded))
                after.checkValidity()
                val trusted = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                    load(null, null)
                    setCertificateEntry("easybuildai", after)
                }
                val managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trusted) }
                val clientContext = SSLContext.getInstance("TLS").apply { init(null, managers.trustManagers, null) }
                server.replaceTls(replacement)
                server.enablePreview { _, channel -> WebSockets.sendText("preview", channel, null) }
                val address = "127.0.0.1:${server.listeningPort}"
                val request = HttpRequest.newBuilder(URI("https://$address/v1/info")).timeout(Duration.ofSeconds(5)).build()
                HttpClient.newHttpClient().use { client ->
                    assertFailsWith<SSLHandshakeException> { client.send(request, HttpResponse.BodyHandlers.ofString()) }
                }
                HttpClient.newBuilder().sslContext(clientContext).build().use { client ->
                    assertEquals(id.toString(), client.send(request, HttpResponse.BodyHandlers.ofString()).body())
                    val received = CompletableFuture<String>()
                    val socket = client.newWebSocketBuilder().buildAsync(URI("wss://$address/v1/preview"),
                        object : WebSocket.Listener {
                            override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletableFuture<Void>? {
                                received.complete(data.toString())
                                return null
                            }
                        }).get(5, SECONDS)
                    try {
                        assertEquals("preview", received.get(5, SECONDS))
                    } finally {
                        socket.abort()
                    }
                }
            }
        }
    }
}
