package cn.infnetwork.easybuildai.storage

import org.jetbrains.exposed.dao.id.LongIdTable
import org.jetbrains.exposed.sql.Table

/** Typed Exposed tables; JSON contains the versioned immutable domain record. */
internal object BuildObjects : LongIdTable("ebai_objects") {
    val kind = varchar("kind", 32)
    val key = varchar("object_key", 200)
    val session = uuid("session_id")
    val payload = text("payload")
    init { uniqueIndex(kind, key); index(false, session, kind) }
}
internal object BuildMetadata : Table("ebai_metadata") {
    val key = varchar("meta_key", 64)
    val value = text("meta_value")
    override val primaryKey = PrimaryKey(key)
}
internal object BuildAudit : LongIdTable("ebai_audit") {
    val time = long("event_time")
    val session = uuid("session_id")
    val origin = varchar("source", 128)
}

internal object PairingKeys : Table("ebai_pairing_keys") {
    val player = uuid("player_id")
    val publicKey = text("public_key").nullable()
    val revision = long("revision")
    override val primaryKey = PrimaryKey(player)
}
