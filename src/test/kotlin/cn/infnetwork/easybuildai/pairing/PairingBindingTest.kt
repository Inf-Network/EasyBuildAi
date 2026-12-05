package cn.infnetwork.easybuildai.pairing

import cn.infnetwork.easybuildai.construction.BuildDatabase
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PairingBindingTest {
    @TempDir lateinit var directory: Path

    @Test fun `revoking then pairing the same key invalidates an in-flight approval binding`() {
        val server = UUID.randomUUID()
        val player = UUID.randomUUID()
        val audience = "https://build.example.net"
        BuildDatabase(directory.resolve("test.db")).use { db ->
            val keys = PairingKeyStore(db, directory.resolve("keys.properties"))
            val service = PairingService(server, audience, keys)
            val keyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
            val encoder = Base64.getUrlEncoder().withoutPadding()
            val publicKey = encoder.encodeToString(keyPair.public.encoded)
            fun pair() {
                val code = assertNotNull(service.invite(player))
                val proof = Signature.getInstance("Ed25519").run {
                    initSign(keyPair.private)
                    update(SignedRequest.input(server.toString(), audience, "pair", "POST", "/v1/pair", code,
                        SignedRequest.digest(publicKey)))
                    encoder.encodeToString(sign())
                }
                val confirmation = assertNotNull(service.pair(code, publicKey, proof))
                assertTrue(service.confirm(player, confirmation.request))
            }
            assertNull(service.binding(player))
            pair()
            val before = assertNotNull(service.binding(player))
            service.revoke(player)
            assertNull(service.binding(player))
            pair()
            assertNotEquals(before, service.binding(player))
        }
    }
}
