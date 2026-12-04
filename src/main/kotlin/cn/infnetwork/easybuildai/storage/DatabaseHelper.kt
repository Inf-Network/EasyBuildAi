package cn.infnetwork.easybuildai.storage

import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.transactions.TransactionManager
import java.nio.file.Path

/** Matches McGis: database.url is host:port/database; username and password are separate. */
internal class DatabaseHelper private constructor(val database: Database) : AutoCloseable {
    companion object {
        fun postgres(url: String, username: String, password: String): DatabaseHelper {
            require(url.isNotBlank() && !url.startsWith("jdbc:") && !url.contains('@')) { "database.url 应为 host:port/database" }
            val options = listOf("connectTimeout=5", "socketTimeout=10", "tcpKeepAlive=true").filter {
                !url.contains(Regex("[?&]" + it.substringBefore('=') + "="))
            }
            val address = url + if (options.isEmpty()) "" else (if ('?' in url) "&" else "?") + options.joinToString("&")
            return DatabaseHelper(Database.connect("jdbc:postgresql://$address", driver = "org.postgresql.Driver", user = username, password = password))
        }
        /** File-backed SQLite is only a hermetic test backend, never the production default. */
        fun sqlite(path: Path): DatabaseHelper = DatabaseHelper(Database.connect("jdbc:sqlite:${path.toAbsolutePath()}", driver = "org.sqlite.JDBC"))
    }
    override fun close() = TransactionManager.closeAndUnregister(database)
}
