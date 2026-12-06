package cn.infnetwork.easybuildai.construction

import cn.infnetwork.easybuildai.api.BuildRegion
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
import java.util.concurrent.TimeUnit

internal class WorldPreview(
    private val plugin: JavaPlugin,
    private val runtime: BuildRuntime,
    private val pairing: PairingService,
) : Listener, AutoCloseable {
    private class Subscription(var session: BuildSession, val auth: PairingService.BuildAuthentication) {
        var areas = session.areas
            private set
        private val sections = hashSetOf<PreviewSection>()
        val pending = linkedSetOf<PreviewSection>()
        val dirty = linkedMapOf<PreviewSection, BitSet>()
        var sequence = 0
        var coveragePending = true
        @Volatile var active = true
        val sectionCount get() = sections.size

        init { enqueue(areas) }

        fun update(current: BuildSession): Boolean {
            if (current === session) return true
            val updated = current.areas
            if (current.world != session.world || updated.take(areas.size) != areas) return false
            val additions = updated.drop(areas.size)
            if (additions.isNotEmpty()) {
                enqueue(additions)
                areas = updated
                coveragePending = true
            }
            session = current
            return true
        }

        private fun enqueue(areas: List<BuildRegion>) {
            for (area in areas) {
                for (x in (area.minX() shr 4)..(area.maxX() shr 4)) {
                    for (z in (area.minZ() shr 4)..(area.maxZ() shr 4)) {
                        for (y in (area.minY() shr 4)..(area.maxY() shr 4)) {
                            val section = PreviewSection(x shl 4, y shl 4, z shl 4)
                            sections.add(section)
                            require(sections.size <= 8192) { "Preview area has too many sections" }
                            pending.add(section)
                        }
                    }
                }
            }
        }
    }

    private val sendConcurrency = plugin.config.getInt("world-preview.send-concurrency", 1).coerceIn(1, 8)
    private val worker = Executors.newFixedThreadPool(sendConcurrency) { Thread(it, "EasyBuildAi-preview-stream") }
    private val json = Gson()
    private val subscriptions = linkedMapOf<WebSocket, Subscription>()
    private val births = java.util.concurrent.ConcurrentHashMap<WebSocket, Long>()
    private val interval = plugin.config.getInt("world-preview.snapshot-interval-ticks", 4).coerceIn(2, 100)
    private val bytesPerSecond = plugin.config.getInt("world-preview.bytes-per-second", 131072).coerceIn(65536, 1048576)
    private val sendLock = Any()
    @Volatile private var nextSend = System.nanoTime()
    private var ticks = 0L
    private var lastTick = System.nanoTime()
    private var cursor = 0
    private val outbound = mutableMapOf<WebSocket, CompletableFuture<Unit>>()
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
                require(allowed(session, auth) && conn.isOpen)
                subscriptions.entries.removeIf { (existing, sub) ->
                    if (existing.isOpen) false else {
                        sub.active = false
                        true
                    }
                }
                require(subscriptions.size < 8)
                require(subscriptions.values.none { it.session.id == sessionId && it.auth.player == auth.player })
                subscriptions[conn] = Subscription(session, auth)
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
            val invalid = !conn.isOpen || current == null || !allowed(current, sub.auth) ||
                !runCatching { sub.update(current) }.getOrDefault(false)
            if (invalid) {
                sub.active = false
                conn.close(1008)
            }
            invalid
        }
        outbound.values.removeIf { it.isDone }
        if (subscriptions.isEmpty() || outbound.size >= sendConcurrency || now - nextSend < 0) return
        subscriptions.entries.firstOrNull { (conn, sub) ->
            sub.coveragePending && conn !in outbound && !conn.hasBufferedData()
        }?.let { (conn, sub) ->
            sub.coveragePending = false
            val origin = sub.session.region
            val areas = sub.areas
            val count = sub.sectionCount
            submit(conn, sub) {
                val metadata = json.toJson(mapOf(
                    "sections" to count,
                    "origin" to listOf(origin.minX(), origin.minY(), origin.minZ()),
                    "regions" to areas.map { listOf(it.minX(), it.minY(), it.minZ(), it.maxX(), it.maxY(), it.maxZ()) },
                ))
                sendFrame(conn, sub, metadata.length) { conn.send(metadata) }
            }
            return
        }
        if (ticks % interval != 0L || tickGap > 60_000_000 || !runtime.previewCanCapture()) return
        val entries = subscriptions.entries.filter { (conn, sub) ->
            !sub.coveragePending && conn !in outbound && !conn.hasBufferedData() &&
                (sub.pending.isNotEmpty() || sub.dirty.isNotEmpty())
        }
        if (entries.isEmpty()) return
        val (conn, sub) = entries[Math.floorMod(cursor++, entries.size)]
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
                val bounds = section.bounds()
                val areas = sub.areas.filter { it.overlaps(bounds) }
                val sequence = ++sub.sequence
                submit(conn, sub) {
                    val bytes = PreviewFrame.encode(sequence, section, areas, !initial) { x, y, z ->
                        if (initial || changes?.get(section.index(x, y, z)) == true) {
                            snapshot.getBlockData(x and 15, y, z and 15).asString
                        } else null
                    }
                    sendFrame(conn, sub, bytes.size) { conn.send(bytes) }
                }
                return
            }
        }
    }

    // At most one job per socket, including jobs waiting for the shared bandwidth budget.
    private fun submit(conn: WebSocket, sub: Subscription, job: () -> Unit) {
        outbound[conn] = CompletableFuture.supplyAsync({
            try {
                if (sub.active && conn.isOpen) job()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: Exception) {
                conn.close(1011)
            }
        }, worker)
    }

    private fun sendFrame(conn: WebSocket, sub: Subscription, bytes: Int, send: () -> Unit) {
        synchronized(sendLock) {
            val wait = nextSend - System.nanoTime()
            if (wait > 0 && sub.active && conn.isOpen) TimeUnit.NANOSECONDS.sleep(wait)
            if (!sub.active || !conn.isOpen) return
            send()
            nextSend = System.nanoTime() + (bytes + 10L) * 1_000_000_000 / bytesPerSecond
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
        subscriptions.values.forEach { it.active = false }
        subscriptions.clear()
        worker.shutdownNow()
        socket.stop(500)
    }

    private fun parseUuid(value: String): UUID? = runCatching { UUID.fromString(value) }.getOrNull()?.takeIf { it.toString() == value }
}
