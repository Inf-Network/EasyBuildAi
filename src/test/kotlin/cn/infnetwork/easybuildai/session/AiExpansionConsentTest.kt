package cn.infnetwork.easybuildai.session

import cn.infnetwork.easybuildai.api.BuildRegion
import cn.infnetwork.easybuildai.construction.BuildOperations
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AiExpansionConsentTest {
    @TempDir lateinit var root: Path
    private val player = UUID.randomUUID()
    private fun store() = SessionStore(root.resolve("sessions.properties"))

    @Test fun `default is disabled and toggles persist across restart per player`() {
        store().use { store ->
            val consent = AiExpansionConsent(store.db)
            assertFalse(consent.state(player).enabled)
            assertFailsWith<IllegalArgumentException> { consent.authorize(player) }
            assertTrue(consent.toggle(player).enabled)
            assertFalse(consent.state(UUID.randomUUID()).enabled)
        }
        store().use { store ->
            val consent = AiExpansionConsent(store.db)
            assertTrue(consent.authorize(player).enabled)
            assertFalse(consent.toggle(player).enabled)
        }
        store().use { assertFalse(AiExpansionConsent(it.db).state(player).enabled) }
    }

    @Test fun `off and on invalidates pending approval and rollback preserves published consent`() {
        store().use { store ->
            val consent = AiExpansionConsent(store.db)
            val approval = consent.toggle(player)
            consent.verify(player, approval)
            assertFailsWith<IllegalStateException> {
                store.db.transaction {
                    consent.toggle(player)
                    error("rollback")
                }
            }
            consent.verify(player, approval)
            consent.toggle(player)
            assertFailsWith<IllegalArgumentException> { consent.verify(player, approval) }
            consent.toggle(player)
            assertFailsWith<IllegalArgumentException> { consent.verify(player, approval) }
            consent.verify(player, consent.authorize(player))
        }
    }

    @Test fun `session deletion keeps player consent and status reflects the current setting`() {
        store().use { store ->
            val operations = BuildOperations(store)
            val session = assertNotNull(store.create(player, UUID.randomUUID(), UUID.randomUUID(), BuildRegion(0, 0, 0, 1, 1, 1)))
            assertFalse(operations.status(session.id).get("ai_expansion_enabled").asBoolean)
            operations.aiExpansion.toggle(player)
            assertTrue(operations.status(session.id).get("ai_expansion_enabled").asBoolean)
            store.db.deleteSession(session.id, "test")
            assertNull(store.find(session.id))
            assertTrue(operations.aiExpansion.state(player).enabled)
        }
    }

    @Test fun `concurrent toggles are serialized without losing updates`() {
        store().use { store ->
            val consent = AiExpansionConsent(store.db)
            val executor = Executors.newFixedThreadPool(4)
            try {
                val futures = (1..20).map { executor.submit<AiExpansionConsent.State> { consent.toggle(player) } }
                val states = futures.map { it.get(10, TimeUnit.SECONDS) }
                assertEquals(20, states.map { it.revision }.distinct().size)
                assertEquals(AiExpansionConsent.State(false, 20), consent.state(player))
            } finally { executor.shutdownNow() }
        }
    }
}
