package cn.infnetwork.easybuildai.pairing

import cn.infnetwork.easybuildai.construction.BuildDatabase
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import java.util.UUID
import kotlin.test.*

class BuildAuthenticationTest {
    @TempDir lateinit var directory: Path
    @Test fun `build signature binds original payload session request route and one-time challenge`() {
        val player = UUID.randomUUID(); val server = UUID.randomUUID(); val session = UUID.randomUUID(); val request = UUID.randomUUID()
        val audience = "https://build.example.net"
        BuildDatabase(directory.resolve("test.db")).use { db ->
            val keyStore = PairingKeyStore(db, directory.resolve("keys.properties"))
            val service = PairingService(server, audience, keyStore)
            val keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
            val encoder = Base64.getUrlEncoder().withoutPadding()
            val publicKey = encoder.encodeToString(keys.public.encoded)
            val keyId = SignedRequest.digest(publicKey)
            fun signFields(vararg fields: String): String = Signature.getInstance("Ed25519").run {
                initSign(keys.private); update(SignedRequest.input(*fields)); encoder.encodeToString(sign())
            }
            val code = assertNotNull(service.invite(player))
            val confirmation = assertNotNull(service.pair(code, publicKey, signFields(server.toString(), audience, "pair", "POST", "/v1/pair", code, keyId)))
            assertNull(service.challenge(player, keyId, "build"))
            assertTrue(service.confirm(player, confirmation.request))
            val nonce = assertNotNull(service.challenge(player, keyId, "build"))
            val raw = "{\"action\":\"finish\"}"
            val proof = signFields(server.toString(), audience, player.toString(), keyId, "build", "POST", "/v1/build", nonce,
                session.toString(), request.toString(), SignedRequest.digest(raw))
            assertNull(service.authenticateBuild(nonce, proof, UUID.randomUUID(), request, raw))
            assertNull(service.authenticateBuild(nonce, proof, session, UUID.randomUUID(), raw))
            assertNull(service.authenticateBuild(nonce, proof, session, request, "{\"action\":\"commit\"}"))
            val authenticated = assertNotNull(service.authenticateBuild(nonce, proof, session, request, raw))
            assertEquals(player, authenticated.player)
            assertEquals(service.binding(player), authenticated.binding)
            assertNull(service.authenticateBuild(nonce, proof, session, request, raw))
            val unused = assertNotNull(service.challenge(player, keyId, "build"))
            service.revoke(player)
            assertNull(service.authenticateBuild(unused, proof, session, request, raw))
        }
    }
}
