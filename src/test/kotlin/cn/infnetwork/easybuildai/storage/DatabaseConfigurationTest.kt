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
        DatabaseHelper.initialize(config, root.toFile())
        BuildDatabase(DatabaseHelper.database).use { db -> db.transaction { db.markImported() } }
        assertTrue(Files.isRegularFile(root.resolve("easybuildai.db")))
        DatabaseHelper.initialize(config, root.toFile())
        BuildDatabase(DatabaseHelper.database).use { assertTrue(it.imported()) }
    }
}
