package cn.infnetwork.easybuildai.pairing

import java.security.SecureRandom
import java.time.Clock
import java.util.Base64
import java.util.UUID

internal class PairingService(
    val serverId: UUID,
    private val audience: String,
    private val keys: PairingKeyStore,
    private val clock: Clock = Clock.systemUTC(),
) {
    private data class Invitation(val player: UUID, val expires: Long)
    private data class Pending(val player: UUID, val key: String, val expires: Long)
    private data class Challenge(val player: UUID, val keyId: String, val action: String, val expires: Long)

    data class Authentication(val player: UUID, val status: String)
    data class BuildAuthentication(val player: UUID, val binding: Pair<String, Long>)
    data class Confirmation(val player: UUID, val request: String)
    private val invitations = mutableMapOf<String, Invitation>()
    private val pending = mutableMapOf<String, Pending>()
    private val challenges = mutableMapOf<String, Challenge>()
    private val random = SecureRandom()

    fun binding(player: UUID): Pair<String, Long>? = keys.binding(player)

    fun registered(player: UUID): Boolean = binding(player) != null

    @Synchronized
    fun invite(player: UUID): String? {
        prune()
        if (registered(player)) return null
        invitations.entries.removeIf { it.value.player == player }
        pending.entries.removeIf { it.value.player == player }
        if (invitations.size >= 1024) return null
        val code = token()
        invitations[code] = Invitation(player, clock.millis() + 180_000)
        return code
    }

    @Synchronized
    fun pair(code: String, key: String, proof: String): Confirmation? {
        prune()
        val invitation = invitations[code] ?: return null
        if (pending.size >= 1024 || registered(invitation.player) || !SignedRequest.verify(
                key, proof, serverId.toString(), audience, "pair", "POST", "/v1/pair", code, SignedRequest.digest(key),
            )
        ) return null
        invitations.remove(code)
        val request = token()
        pending[request] = Pending(invitation.player, key, clock.millis() + 120_000)
        return Confirmation(invitation.player, request)
    }

    @Synchronized
    fun confirm(player: UUID, request: String): Boolean {
        prune()
        val binding = pending[request] ?: return false
        if (binding.player != player || registered(player)) return false
        keys.save(player, binding.key)
        pending.remove(request)
        return true
    }

    @Synchronized
    fun revoke(player: UUID) {
        keys.save(player, null)
        invitations.entries.removeIf { it.value.player == player }
        pending.entries.removeIf { it.value.player == player }
        challenges.entries.removeIf { it.value.player == player }
    }

    @Synchronized
    fun challenge(player: UUID, keyId: String, action: String): String? {
        prune()
        if (challenges.size >= 2048 || keyFor(player, keyId, action) == null) return null
        val nonce = token()
        challenges[nonce] = Challenge(player, keyId, action, clock.millis() + 30_000)
        return nonce
    }

    @Synchronized
    fun authenticate(nonce: String, proof: String, action: String): Authentication? {
        prune()
        val challenge = challenges[nonce] ?: return null
        if (challenge.action != action) return null
        val player = challenge.player
        val key = keyFor(player, challenge.keyId, action) ?: return null
        if (!SignedRequest.verify(
                key, proof, serverId.toString(), audience, player.toString(), challenge.keyId,
                action, "POST", "/v1/$action", nonce,
            )
        ) return null
        challenges.remove(nonce)
        return Authentication(player, if (binding(player)?.first == key) "connected" else "pending")
    }

    @Synchronized
    @JvmOverloads
    fun authenticateBuild(nonce: String, proof: String, session: UUID, request: UUID, raw: String, action: String = "build"): BuildAuthentication? {
        prune()
        val challenge = challenges[nonce] ?: return null
        if (challenge.action != action) return null
        val key = keyFor(challenge.player, challenge.keyId, action) ?: return null
        if (!SignedRequest.verify(key, proof, serverId.toString(), audience, challenge.player.toString(),
                challenge.keyId, if (action == "build") "build" else "preview", if (action == "build") "POST" else "GET",
                "/v1/$action", nonce, session.toString(), request.toString(), SignedRequest.digest(raw))) return null
        challenges.remove(nonce)
        return BuildAuthentication(challenge.player, requireNotNull(binding(challenge.player)))
    }

    private fun keyFor(player: UUID, keyId: String, action: String): String? {
        val key = binding(player)?.first
            ?: if (action == "status") pending.values.firstOrNull { it.player == player }?.key else null
        return key?.takeIf { SignedRequest.digest(it) == keyId }
    }

    private fun prune() {
        val now = clock.millis()
        invitations.values.removeIf { it.expires <= now }
        pending.values.removeIf { it.expires <= now }
        challenges.values.removeIf { it.expires <= now }
    }

    private fun token() = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(ByteArray(24).also(random::nextBytes))
}
