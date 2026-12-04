package cn.infnetwork.easybuildai.storage

import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.transactions.TransactionManager
import java.nio.file.Path
import java.nio.file.Files

/** Exposed helper; SQLite by default, optional PostgreSQL uses McGis connection fields. */
internal class DatabaseHelper private constructor(val database: Database) : AutoCloseable {
    companion object {
        fun configured(type: String, folder: Path, file: String, url: String, username: String, password: String): DatabaseHelper =
            when (type.lowercase(java.util.Locale.ROOT)) {
                "sqlite" -> {
                    require(file.isNotBlank()) { "database.file 不能为空" }
                    val base = folder.toAbsolutePath().normalize()
                    val path = base.resolve(file).normalize()
                    require(path.startsWith(base) && path != base) { "database.file 必须位于插件数据目录内" }
                    sqlite(path)
                }
                "postgresql" -> postgres(url, username, password)
                else -> throw IllegalArgumentException("database.type 必须为 sqlite 或 postgresql")
            }

        fun postgres(url: String, username: String, password: String): DatabaseHelper {
            require(url.isNotBlank() && !url.startsWith("jdbc:") && !url.contains('@')) { "database.url 应为 host:port/database" }
            val options = listOf("connectTimeout=5", "socketTimeout=10", "tcpKeepAlive=true").filter {
                !url.contains(Regex("[?&]" + it.substringBefore('=') + "="))
            }
            val address = url + if (options.isEmpty()) "" else (if ('?' in url) "&" else "?") + options.joinToString("&")
            return DatabaseHelper(Database.connect("jdbc:postgresql://$address", driver = "org.postgresql.Driver", user = username, password = password))
        }
        fun sqlite(path: Path): DatabaseHelper {
            Files.createDirectories(path.toAbsolutePath().parent)
            return DatabaseHelper(Database.connect("jdbc:sqlite:${path.toAbsolutePath()}", driver = "org.sqlite.JDBC"))
        }
    }
    override fun close() = TransactionManager.closeAndUnregister(database)
}
