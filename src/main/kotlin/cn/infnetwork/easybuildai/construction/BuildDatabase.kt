package cn.infnetwork.easybuildai.construction

import cn.infnetwork.easybuildai.storage.BuildAudit
import cn.infnetwork.easybuildai.storage.BuildMetadata
import cn.infnetwork.easybuildai.storage.BuildObjects
import cn.infnetwork.easybuildai.storage.PairingKeys
import com.google.gson.Gson
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.transactions.TransactionManager
import org.jetbrains.exposed.sql.transactions.transaction
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/** Exposed transactions publish an immutable read snapshot only after commit.
 * Main-thread lookups never wait for a remote database query or a write transaction.
 */
internal class BuildDatabase(private val database: Database) : AutoCloseable {
    companion object { val json = Gson() }
    private data class Entry(val kind: String, val key: String, val session: UUID, val payload: String, @Volatile var decoded: Any? = null)
    private val lock = Any()
    @Volatile private var snapshot = linkedMapOf<String, Entry>()
    private val staged = ThreadLocal<LinkedHashMap<String, Entry>?>()
    @Volatile private var imported = false
    private var importing = false
    constructor(path: Path) : this(sqliteHelper(path))
    init {
        transaction(database) {
            SchemaUtils.create(BuildObjects, BuildMetadata, BuildAudit, PairingKeys)
            val version = BuildMetadata.selectAll().where { BuildMetadata.key eq "schema" }.singleOrNull()?.get(BuildMetadata.value)
            require(version == null || version == "1") { "Unsupported construction schema" }
            if (version == null) BuildMetadata.insert { it[key] = "schema"; it[value] = "1" }
            BuildObjects.selectAll().orderBy(BuildObjects.id).forEach {
                val entry = Entry(it[BuildObjects.kind], it[BuildObjects.key], it[BuildObjects.session], it[BuildObjects.payload])
                snapshot[entry.kind + ":" + entry.key] = entry
            }
            imported = BuildMetadata.selectAll().where { BuildMetadata.key eq "p2-import" }.any()
        }
    }
    fun <T> transaction(block: () -> T): T {
        if (staged.get() != null) return block()
        return synchronized(lock) {
            val next = LinkedHashMap(snapshot)
            staged.set(next)
            importing = false
            try {
                val result = transaction(database) { maxAttempts = 1; block() }
                snapshot = next
                if (importing) imported = true
                result
            } finally { staged.remove(); importing = false }
        }
    }
    fun <T> get(kind: String, id: UUID, type: Class<T>): T? = (staged.get() ?: snapshot)["$kind:$id"]?.let { decode(it, type) }
    private fun <T> decode(entry: Entry, type: Class<T>): T {
        if (entry.decoded == null) entry.decoded = json.fromJson(entry.payload, type)
        return type.cast(entry.decoded)
    }
    fun getText(kind: String, id: String): String? = (staged.get() ?: snapshot)["$kind:$id"]?.payload
    fun <T> list(kind: String, type: Class<T>, session: UUID? = null): List<T> =
        (staged.get() ?: snapshot).values.filter { it.kind == kind && (session == null || it.session == session) }.map { decode(it, type) }
    fun put(kind: String, id: UUID, session: UUID, value: Any) = transaction {
        putText(kind, id.toString(), session, json.toJson(value))
        requireNotNull(staged.get())["$kind:$id"]!!.decoded = value
    }
    fun putText(kind: String, id: String, session: UUID, value: String) = transaction {
        val entries = requireNotNull(staged.get())
        if (entries.containsKey("$kind:$id")) BuildObjects.update({ (BuildObjects.kind eq kind) and (BuildObjects.key eq id) }) { it[payload] = value }
        else BuildObjects.insert { it[BuildObjects.kind] = kind; it[key] = id; it[BuildObjects.session] = session; it[payload] = value }
        entries["$kind:$id"] = Entry(kind, id, session, value)
    }
    fun imported(): Boolean = imported || (staged.get() != null && importing)
    fun markImported() = transaction {
        BuildMetadata.insert { it[key] = "p2-import"; it[value] = "1" }
        importing = true
    }
    fun deleteSession(id: UUID, source: String) = transaction {
        BuildObjects.deleteWhere { session eq id }
        requireNotNull(staged.get()).entries.removeIf { it.value.session == id }
        BuildAudit.insert { it[time] = System.currentTimeMillis(); it[session] = id; it[BuildAudit.origin] = source }
    }
    override fun close() = TransactionManager.closeAndUnregister(database)
}

private fun sqliteHelper(path: Path): Database {
    Files.createDirectories(path.parent)
    return Database.connect("jdbc:sqlite:${path.toAbsolutePath()}")
}
