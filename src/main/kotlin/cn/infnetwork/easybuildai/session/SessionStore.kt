package cn.infnetwork.easybuildai.session

import cn.infnetwork.easybuildai.api.BuildRegion
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.UUID

internal data class BuildSession(
    val id: UUID,
    val player: UUID,
    val server: UUID,
    val world: UUID,
    val region: BuildRegion,
) {
    fun prompt(publicUrl: String): String =
        "请用已注册的 EasyBuildAi Builder MCP 工具在 $publicUrl 的施工会话 $id 中建造。" +
            "本次选区使用相对坐标，施工范围从 (0, 0, 0) 到 " +
            "(${region.width() - 1}, ${region.height() - 1}, ${region.length() - 1})，包含两个端点。" +
            "请在这个范围内生成施工计划，提交后开始分批施工，告诉我进度。" +
            "整个建造需求完成后调用 finish 结束会话。我的建造需求是："
}

/** Save before publishing to memory; a failed write must not reserve the region. */
internal class SessionStore(private val path: Path) {
    private val sessions = linkedMapOf<UUID, BuildSession>()

    init {
        if (Files.exists(path)) {
            val properties = Properties().apply { Files.newInputStream(path).use { load(it) } }
            require(properties.getProperty("version") == "1") { "Unsupported session storage version" }
            properties.stringPropertyNames().filter { it != "version" }.forEach { id ->
                val parts = properties.getProperty(id).split(',')
                require(parts.size == 9) { "Invalid session record" }
                val region = BuildRegion(parts[3].toInt(), parts[4].toInt(), parts[5].toInt(),
                    parts[6].toInt(), parts[7].toInt(), parts[8].toInt())
                val session = BuildSession(UUID.fromString(id), UUID.fromString(parts[0]),
                    UUID.fromString(parts[1]), UUID.fromString(parts[2]), region)
                require(!conflicts(session.world, region)) { "Overlapping persisted sessions" }
                sessions[session.id] = session
            }
        }
    }

    @Synchronized
    fun find(id: UUID): BuildSession? = sessions[id]

    @Synchronized
    fun conflicts(world: UUID, region: BuildRegion): Boolean =
        sessions.values.any { it.world == world && it.region.overlaps(region) }

    @Synchronized
    fun create(player: UUID, server: UUID, world: UUID, region: BuildRegion): BuildSession? {
        if (conflicts(world, region)) return null
        val session = BuildSession(UUID.randomUUID(), player, server, world, region)
        val updated = sessions.values + session
        val properties = Properties().apply {
            setProperty("version", "1")
            updated.forEach {
                val r = it.region
                setProperty(it.id.toString(), listOf(it.player, it.server, it.world,
                    r.minX(), r.minY(), r.minZ(), r.maxX(), r.maxY(), r.maxZ()).joinToString(","))
            }
        }
        Files.createDirectories(path.parent)
        val temp = Files.createTempFile(path.parent, "sessions-", ".tmp")
        try {
            Files.newOutputStream(temp).use { properties.store(it, null) }
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            sessions[session.id] = session
        } finally {
            Files.deleteIfExists(temp)
        }
        return session
    }
}
