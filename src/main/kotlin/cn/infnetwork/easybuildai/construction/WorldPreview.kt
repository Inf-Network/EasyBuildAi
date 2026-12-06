package cn.infnetwork.easybuildai.construction

import cn.infnetwork.easybuildai.pairing.PairingService
import cn.infnetwork.easybuildai.session.BuildSession
import com.google.gson.Gson
import org.bukkit.Bukkit
import org.bukkit.block.Block
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.block.BlockMultiPlaceEvent
import org.bukkit.plugin.java.JavaPlugin
import org.java_websocket.WebSocket
import org.java_websocket.drafts.Draft_6455
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.UUID
import java.util.BitSet
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors

internal class WorldPreview(
    private val plugin: JavaPlugin,
    private val runtime: BuildRuntime,
    private val pairing: PairingService,
) : Listener, AutoCloseable {
    private class Subscription(val session: BuildSession, val auth: PairingService.BuildAuthentication) {
        val pending = linkedSetOf<PreviewSection>()
        val dirty = linkedMapOf<PreviewSection, BitSet>()
        var sequence = 0

        init {
            for (area in session.areas) {
                for (x in (area.minX() shr 4)..(area.maxX() shr 4)) {
                    for (z in (area.minZ() shr 4)..(area.maxZ() shr 4)) {
                        for (y in (area.minY() shr 4)..(area.maxY() shr 4)) {
                            pending.add(PreviewSection(x shl 4, y shl 4, z shl 4))
                            require(pending.size <= 8192) { "Preview area has too many sections" }
                        }
                    }
                }
            }
        }
    }

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "EasyBuildAi-preview-encode") }
    private val subscriptions = linkedMapOf<WebSocket, Subscription>()
    private val births = java.util.concurrent.ConcurrentHashMap<WebSocket, Long>()
    private val interval = plugin.config.getInt("world-preview.snapshot-interval-ticks", 4).coerceIn(2, 100)
    private val bytesPerSecond = plugin.config.getInt("world-preview.bytes-per-second", 131072).coerceIn(65536, 1048576)
    private var nextSend = 0L
    private var ticks = 0L
    private var lastTick = System.nanoTime()
    private var cursor = 0
    private var capture: Triple<WebSocket, Subscription, CompletableFuture<ByteArray>>? = null
    private val socket = object : WebSocketServer(
        InetSocketAddress("127.0.0.1", plugin.config.getInt("world-preview.port", 20383)), 1,
        listOf(Draft_6455(emptyList(), 2048)),
    ) {
        override fun onConnect(key: java.nio.channels.SelectionKey): Boolean = births.size < 16
        override fun onStart() = Unit
        override fun onOpen(conn: WebSocket, handshake: ClientHandshake) {
            if (handshake.resourceDescriptor != "/v1/preview" || births.size >= 16) return conn.close(1008)
            births[conn] = System.nanoTime()
        }
        override fun onClose(conn: WebSocket, code: Int, reason: String, remote: Boolean) { births.remove(conn) }
        override fun onError(conn: WebSocket?, ex: Exception) {
            if (conn == null) plugin.logger.warning("P7 WebSocket: ${ex.javaClass.simpleName}")
            else conn.close(1011)
        }
        override fun onMessage(conn: WebSocket, message: ByteBuffer) { conn.close(1008) }
        override fun onMessage(conn: WebSocket, message: String) {
            // Only the first message is accepted. Flow control uses the socket's bounded send buffer.
            if (births.replace(conn, Long.MAX_VALUE)?.let { it != Long.MAX_VALUE } != true) return conn.close(1008)
            val fields = message.split('\n')
            if (fields.size != 4) return conn.close(1008)
            val sessionId = parseUuid(fields[2]) ?: return conn.close(1008)
            val request = parseUuid(fields[3]) ?: return conn.close(1008)
            val auth = pairing.authenticateBuild(fields[0], fields[1], sessionId, request, "", "preview")
                ?: return conn.close(1008)
            runtime.onMain {
                val session = requireNotNull(runtime.store.find(sessionId))
                require(allowed(session, auth) && conn.isOpen && subscriptions.size < 8)
                require(subscriptions.values.none { it.session.id == sessionId && it.auth.player == auth.player })
                val subscription = Subscription(session, auth)
                subscriptions[conn] = subscription
                conn.send(Gson().toJson(mapOf(
                    "sections" to subscription.pending.size,
                    "origin" to listOf(session.region.minX(), session.region.minY(), session.region.minZ()),
                    "regions" to session.areas.map { listOf(it.minX(), it.minY(), it.minZ(), it.maxX(), it.maxY(), it.maxZ()) },
                )))
            }.exceptionally { conn.close(1008); null }
        }
    }
    private val timer = plugin.server.scheduler.runTaskTimer(plugin, Runnable { tick() }, 1, 1)

    init {
        socket.isDaemon = true
        socket.connectionLostTimeout = 20
        socket.start()
        plugin.server.pluginManager.registerEvents(this, plugin)
    }

    private fun allowed(session: BuildSession, auth: PairingService.BuildAuthentication) =
        session.player == auth.player && session.server == pairing.serverId && session.state == "ACTIVE" &&
            pairing.binding(auth.player) == auth.binding && Bukkit.getPlayer(auth.player)?.hasPermission("easybuildai.preview") == true

    private fun tick() {
        val now = System.nanoTime()
        val tickGap = now - lastTick
        lastTick = now
        ticks++
        births.forEach { (conn, opened) -> if (opened != Long.MAX_VALUE && now - opened > 5_000_000_000) conn.close(1008) }
        subscriptions.entries.removeIf { (conn, sub) ->
            val current = runtime.store.find(sub.session.id)
            val invalid = !conn.isOpen || current == null || current.areas != sub.session.areas || !allowed(current, sub.auth)
            if (invalid) conn.close(1008)
            invalid
        }
        capture?.let { (conn, sub, result) ->
            if (!result.isDone) return
            if (subscriptions[conn] == sub) {
                if (now < nextSend) return
                try {
                    val bytes = result.join()
                    conn.send(bytes)
                    nextSend = now + (bytes.size + 10L) * 1_000_000_000 / bytesPerSecond
                } catch (_: Exception) { conn.close(1011) }
            }
            capture = null
        }
        if (ticks % interval != 0L || tickGap > 60_000_000 || !runtime.previewCanCapture() || subscriptions.isEmpty()) return
        val entries = subscriptions.entries.toList()
        val (conn, sub) = entries[Math.floorMod(cursor++, entries.size)]
        if (conn.hasBufferedData() || now < nextSend) return
        val world = Bukkit.getWorld(sub.session.world) ?: return
        repeat(minOf(16, sub.pending.size + sub.dirty.size)) {
            val queue = if (it == 0 && sub.dirty.isNotEmpty() && ticks % (interval * 4) != 0L) sub.dirty.keys else
                sub.pending.ifEmpty { sub.dirty.keys }
            val section = queue.firstOrNull() ?: return
            val cx = section.x shr 4
            val cz = section.z shr 4
            if (!world.isChunkLoaded(cx, cz)) {
                if (queue === sub.pending) {
                    sub.pending.remove(section)
                    sub.pending.add(section)
                } else {
                    val changed = requireNotNull(sub.dirty.remove(section))
                    sub.dirty[section] = changed
                }
            } else {
                val initial = sub.pending.remove(section)
                val changes = sub.dirty.remove(section)
                val snapshot = world.getChunkAt(cx, cz).getChunkSnapshot(false, false, false)
                val areas = sub.session.areas.filter { it.overlaps(section.bounds()) }
                val sequence = ++sub.sequence
                capture = Triple(conn, sub, CompletableFuture.supplyAsync({
                    PreviewFrame.encode(sequence, section, areas, !initial) { x, y, z ->
                        if (initial || changes?.get(section.index(x, y, z)) == true) {
                            snapshot.getBlockData(x and 15, y, z and 15).asString
                        } else null
                    }
                }, worker))
                return
            }
        }
    }

    private fun dirty(block: Block) {
        val section = PreviewSection((block.x shr 4) shl 4, (block.y shr 4) shl 4, (block.z shr 4) shl 4)
        for (sub in subscriptions.values) {
            val session = sub.session
            if (session.world == block.world.uid && session.containsRelative(
                    block.x - session.region.minX(), block.y - session.region.minY(), block.z - session.region.minZ(),
                )) sub.dirty.getOrPut(section) { BitSet(4096) }.set(section.index(block.x, block.y, block.z))
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onBreak(event: BlockBreakEvent) = dirty(event.block)

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPlace(event: BlockPlaceEvent) {
        dirty(event.block)
        if (event is BlockMultiPlaceEvent) event.replacedBlockStates.forEach { dirty(it.block) }
    }

    override fun close() {
        HandlerList.unregisterAll(this)
        timer.cancel()
        subscriptions.clear()
        worker.shutdownNow()
        socket.stop(500)
    }

    private fun parseUuid(value: String): UUID? = runCatching { UUID.fromString(value) }.getOrNull()?.takeIf { it.toString() == value }
}
