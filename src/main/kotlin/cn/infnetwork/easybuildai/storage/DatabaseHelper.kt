package cn.infnetwork.easybuildai.storage

import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.transactions.TransactionManager

internal class DatabaseHelper private constructor(val database: Database) : AutoCloseable {
    companion object {
        fun connect(url: String, username: String = "", password: String = ""): DatabaseHelper =
            DatabaseHelper(Database.connect(url, user = username, password = password))
    }

    override fun close() = TransactionManager.closeAndUnregister(database)
}
