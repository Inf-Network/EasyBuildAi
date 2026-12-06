package cn.infnetwork.easybuildai.session

import cn.infnetwork.easybuildai.api.BuildRegion
import cn.infnetwork.easybuildai.construction.BuildDatabase
import cn.infnetwork.easybuildai.construction.BuildTask
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.UUID

internal data class BuildSession(
    val id: UUID, val player: UUID, val server: UUID, val world: UUID, val region: BuildRegion,
    val name: String = "未命名建筑", val state: String = "ACTIVE",
    val requirement: String? = null,
    val created: Long = System.currentTimeMillis(), val activity: Long = created,
    // Absent in existing rows; the original region always defines the fixed world origin.
    val extraRegions: List<BuildRegion>? = null,
) {
    val areas: List<BuildRegion> get() = listOf(region) + extraRegions.orEmpty()
    fun containsRelative(x: Int, y: Int, z: Int): Boolean {
        val wx = region.minX().toLong() + x
        val wy = region.minY().toLong() + y
        val wz = region.minZ().toLong() + z
        fun inside(r: BuildRegion) = wx >= r.minX() && wx <= r.maxX() &&
            wy >= r.minY() && wy <= r.maxY() && wz >= r.minZ() && wz <= r.maxZ()
        return inside(region) || extraRegions.orEmpty().any(::inside)
    }

    fun resumePrompt(publicUrl: String, progress: String): String =
        "请用 @infnetwork/easybuildai-mcp 的 use_session（mode=resume）恢复 $publicUrl 上的施工会话 $id。" +
            "请用 MCP 的 status 工具查询当前获批施工范围。" +
            "任务状态：$progress。请先恢复并检查原计划与任务状态，避免重复施工。"

    fun prompt(publicUrl: String): String =
        "请用已注册的 @infnetwork/easybuildai-mcp 工具在 $publicUrl 的施工会话 $id 中建造。" +
            "请先用 use_session 绑定工程，再用 MCP 的 status 工具查询当前获批施工范围。工程使用固定原点的相对坐标。" +
            "请在这个范围内生成施工计划，提交后开始分批施工，告诉我进度。" +
            "施工完成后请告知我。我的建造需求是："
}

/** P2 properties are imported once and retained as a backup. Production state is managed by Exposed. */
internal class SessionStore(path: Path, val db: BuildDatabase = BuildDatabase(path.resolveSibling(path.fileName.toString() + ".db"))) : AutoCloseable {
    init {
        try {
            db.transaction {
                if (!db.imported()) {
                    if (Files.exists(path)) {
                        val properties = Properties().apply { Files.newInputStream(path).use { load(it) } }
                        require(properties.getProperty("version") == "1") { "Unsupported session storage version" }
                        properties.stringPropertyNames().filter { it != "version" }.forEach { id ->
                            val p = properties.getProperty(id).split(',')
                            require(p.size == 9) { "Invalid session record" }
                            val region = BuildRegion(p[3].toInt(), p[4].toInt(), p[5].toInt(), p[6].toInt(), p[7].toInt(), p[8].toInt())
                            val session = BuildSession(UUID.fromString(id), UUID.fromString(p[0]), UUID.fromString(p[1]), UUID.fromString(p[2]), region)
                            require(!conflicts(session.world, region)) { "Overlapping persisted sessions" }
                            save(session)
                        }
                    }
                    db.markImported()
                }
                // Sessions written by the interim trash implementation use the same lifecycle as finish.
                all().filter { it.state == "DELETED" }.forEach { save(it.copy(state = "CLOSED")) }
            }
        } catch (failure: Throwable) { db.close(); throw failure }
    }
    fun find(id: UUID): BuildSession? = db.get("session", id, BuildSession::class.java)
    fun all(): List<BuildSession> = db.list("session", BuildSession::class.java)
    fun save(session: BuildSession) = db.put("session", session.id, session.id, session)
    fun busy(id: UUID): Boolean = db.list("task", BuildTask::class.java, id).any { it.busy() }
    fun conflicts(world: UUID, region: BuildRegion, except: UUID? = null): Boolean =
        conflicts(world, listOf(region), except)

    fun conflicts(world: UUID, areas: List<BuildRegion>, except: UUID? = null): Boolean = all().any { other ->
        other.id != except && other.world == world && (other.state != "CLOSED" || busy(other.id)) &&
            other.areas.any { occupied -> areas.any(occupied::overlaps) }
    }
    fun create(player: UUID, server: UUID, world: UUID, region: BuildRegion): BuildSession? = db.transaction {
        if (conflicts(world, region)) null else BuildSession(UUID.randomUUID(), player, server, world, region).also(::save)
    }
    override fun close() = db.close()
}
