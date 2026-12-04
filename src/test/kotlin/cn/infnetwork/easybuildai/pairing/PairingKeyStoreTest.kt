package cn.infnetwork.easybuildai.pairing

import cn.infnetwork.easybuildai.construction.BuildDatabase
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class PairingKeyStoreTest {
    @TempDir lateinit var root: Path

    @Test fun `legacy bindings import once and revoked keys stay revoked`() {
        val player = UUID.randomUUID()
        val legacy = root.resolve("player-keys.properties")
        val database = root.resolve("data.db")
        Files.writeString(legacy, "$player=old-key\ninvalid=bad-key\n")
        BuildDatabase(database).use { db ->
            assertFailsWith<IllegalArgumentException> { PairingKeyStore(db, legacy) }
            Files.writeString(legacy, "$player=old-key\n")
            val keys = PairingKeyStore(db, legacy)
            assertEquals("old-key" to 0L, keys.binding(player))
            keys.save(player, null)
        }
        BuildDatabase(database).use { db ->
            val keys = PairingKeyStore(db, legacy)
            assertNull(keys.binding(player))
            keys.save(player, "replacement-key")
            assertEquals("replacement-key" to 2L, keys.binding(player))
        }
        assertEquals("$player=old-key\n", Files.readString(legacy))
    }
}
