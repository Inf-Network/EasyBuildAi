package cn.infnetwork.easybuildai.pairing

import java.nio.charset.StandardCharsets.UTF_8
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.HexFormat

internal object SignedRequest {
    private val decoder = Base64.getUrlDecoder()
    private val encoder = Base64.getUrlEncoder().withoutPadding()

    fun input(vararg fields: String): ByteArray =
        fields.joinToString(".", prefix = "ebai-v1.") { encoder.encodeToString(it.toByteArray(UTF_8)) }
            .toByteArray(UTF_8)

    fun digest(value: String): String = HexFormat.of().formatHex(
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(UTF_8)),
    )

    fun verify(publicKey: String, signature: String, vararg fields: String): Boolean = try {
        val key = KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(decoder.decode(publicKey)))
        val proof = decoder.decode(signature)
        proof.size == 64 && Signature.getInstance("Ed25519").run {
            initVerify(key)
            update(input(*fields))
            verify(proof)
        }
    } catch (_: java.security.GeneralSecurityException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }
}
