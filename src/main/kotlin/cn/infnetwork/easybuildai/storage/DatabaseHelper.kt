package cn.infnetwork.easybuildai.storage

import java.io.File
import org.bukkit.configuration.file.FileConfiguration
import org.jetbrains.exposed.sql.Database

// Adapted from McGis data/DatabaseHelper.kt.
internal object DatabaseHelper {
    lateinit var database: Database
        private set

    fun initialize(config: FileConfiguration, dataFolder: File) {
        val url = requireNotNull(config.getString("database.url"))
        val username = config.getString("database.username")
        val password = config.getString("database.password")

        val uri = url.replace("\${dataFolder}", dataFolder.absolutePath)

        database = Database.connect(uri, user = username.orEmpty(), password = password.orEmpty())
    }
}
