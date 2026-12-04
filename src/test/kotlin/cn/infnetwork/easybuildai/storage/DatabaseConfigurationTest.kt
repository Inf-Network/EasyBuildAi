package cn.infnetwork.easybuildai.storage

import cn.infnetwork.easybuildai.construction.BuildDatabase
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*

class DatabaseConfigurationTest {
    @TempDir lateinit var root: Path
    @Test fun `sqlite configuration ignores unavailable postgres and creates persistent local file`() {
        val helper = DatabaseHelper.configured("sqlite", root, "nested/easybuildai.db", "unavailable:1/no", "missing", "")
        BuildDatabase(helper).use { db -> db.transaction { db.markImported() } }
        assertTrue(Files.isRegularFile(root.resolve("nested/easybuildai.db")))
        BuildDatabase(DatabaseHelper.sqlite(root.resolve("nested/easybuildai.db"))).use { assertTrue(it.imported()) }
    }
    @Test fun `unknown types and escaping file paths are rejected`() {
        for (file in listOf("../outside.db", "", "/tmp/outside.db")) assertFailsWith<IllegalArgumentException> {
            DatabaseHelper.configured("sqlite", root, file, "", "", "")
        }
        assertFailsWith<IllegalArgumentException> { DatabaseHelper.configured("other", root, "test.db", "", "", "") }
    }
}
