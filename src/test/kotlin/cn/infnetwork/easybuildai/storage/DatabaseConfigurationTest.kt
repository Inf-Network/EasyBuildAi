package cn.infnetwork.easybuildai.storage

import cn.infnetwork.easybuildai.construction.BuildDatabase
import org.bukkit.configuration.file.YamlConfiguration
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertTrue

class DatabaseConfigurationTest {
    @TempDir lateinit var root: Path

    @Test fun `shipped database configuration opens and persists SQLite via Exposed`() {
        val config = requireNotNull(javaClass.getResourceAsStream("/config.yml")).bufferedReader().use {
            YamlConfiguration.loadConfiguration(it)
        }
        val url = requireNotNull(config.getString("database.url")).replace("\${dataFolder}", root.toString())
        BuildDatabase(DatabaseHelper.connect(url, config.getString("database.username").orEmpty(),
            config.getString("database.password").orEmpty())).use { db -> db.transaction { db.markImported() } }
        assertTrue(Files.isRegularFile(root.resolve("easybuildai.db")))
        BuildDatabase(DatabaseHelper.connect(url)).use { assertTrue(it.imported()) }
    }
}
