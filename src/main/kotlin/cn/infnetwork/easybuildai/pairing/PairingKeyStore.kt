package cn.infnetwork.easybuildai.pairing

import cn.infnetwork.easybuildai.construction.BuildDatabase
import cn.infnetwork.easybuildai.storage.BuildMetadata
import cn.infnetwork.easybuildai.storage.PairingKeys
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.upsert
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.UUID

internal class PairingKeyStore(private val db: BuildDatabase, legacy: Path) {
    private data class Entry(val key: String?, val revision: Long)

    @Volatile private var entries = db.transaction {
        val marker = "legacy-player-keys-import"
        if (BuildMetadata.selectAll().where { BuildMetadata.key eq marker }.empty()) {
            if (Files.exists(legacy)) {
                val properties = Properties().apply { Files.newInputStream(legacy).use { load(it) } }
                properties.stringPropertyNames().forEach { id ->
                    val player = UUID.fromString(id)
                    val key = properties.getProperty(id)
                    require(player.toString() == id && key.isNotBlank()) { "Invalid legacy pairing record" }
                    if (PairingKeys.selectAll().where { PairingKeys.player eq player }.empty()) {
                        PairingKeys.insert { it[PairingKeys.player] = player; it[publicKey] = key; it[revision] = 0L }
                    }
                }
            }
            BuildMetadata.insert { it[key] = marker; it[value] = "1" }
        }
        PairingKeys.selectAll().associate { it[PairingKeys.player] to Entry(it[PairingKeys.publicKey], it[PairingKeys.revision]) }
    }

    fun binding(player: UUID): Pair<String, Long>? = entries[player]?.let { entry ->
        entry.key?.let { it to entry.revision }
    }

    @Synchronized
    fun save(player: UUID, key: String?) {
        val entry = Entry(key, (entries[player]?.revision ?: 0L) + 1)
        db.transaction {
            PairingKeys.upsert(PairingKeys.player) {
                it[PairingKeys.player] = player
                it[publicKey] = entry.key
                it[revision] = entry.revision
            }
        }
        entries = entries + (player to entry)
    }
}
