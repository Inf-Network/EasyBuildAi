package cn.infnetwork.easybuildai.construction

import cn.infnetwork.easybuildai.api.BuildRegion
import cn.infnetwork.easybuildai.pairing.PairingService
import cn.infnetwork.easybuildai.session.BuildSession
import com.google.gson.Gson
import io.undertow.websockets.WebSocketConnectionCallback
import io.undertow.websockets.core.AbstractReceiveListener
import io.undertow.websockets.core.BufferedBinaryMessage
import io.undertow.websockets.core.BufferedTextMessage
import io.undertow.websockets.core.WebSocketChannel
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
import java.nio.ByteBuffer
import java.util.UUID
import java.util.BitSet
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap
import io.undertow.websockets.core.WebSocketCallback
import io.undertow.websockets.core.WebSockets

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
    private val subscriptions = linkedMapOf<WebSocketChannel, Subscription>()
    private val births = ConcurrentHashMap<WebSocketChannel, Long>()
    private val sending = ConcurrentHashMap.newKeySet<WebSocketChannel>()
    private val interval = plugin.config.getInt("world-preview.snapshot-interval-ticks", 4).coerceIn(2, 100)
    private val bytesPerSecond = plugin.config.getInt("world-preview.bytes-per-second", 131072).coerceIn(65536, 1048576)
    private val sendLock = Any()
    @Volatile private var nextSend = System.nanoTime()
    private var ticks = 0L
    private var lastTick = System.nanoTime()
    private var cursor = 0
    private val outbound = mutableMapOf<WebSocketChannel, CompletableFuture<Unit>>()
    @Volatile private var closed = false
    val connection = WebSocketConnectionCallback { _, channel ->
        val accepted = synchronized(births) {
            if (closed || births.size >= 16) false else {
                births[channel] = System.nanoTime()
                true
            }
        }
        if (accepted) {
            channel.addCloseTask {
                births.remove(channel)
                sending.remove(channel)
            }
            channel.receiveSetter.set(receiver)
            channel.resumeReceives()
        } else channel.close()
    }

    private val receiver = object : AbstractReceiveListener() {
        override fun getMaxTextBufferSize(): Long = 2048
        override fun getMaxBinaryBufferSize(): Long = 2048
        override fun onFullBinaryMessage(channel: WebSocketChannel, message: BufferedBinaryMessage) {
            message.data.close()
            channel.close()
        }

        override fun onFullTextMessage(channel: WebSocketChannel, message: BufferedTextMessage) {
            if (births.replace(channel, Long.MAX_VALUE)?.let { it != Long.MAX_VALUE } != true) return channel.close()
            val fields = message.data.split('\n')
            if (fields.size != 4) return channel.close()
            val sessionId = parseUuid(fields[2]) ?: return channel.close()
            val request = parseUuid(fields[3]) ?: return channel.close()
            runtime.onIo {
                requireNotNull(pairing.authenticateBuild(fields[0], fields[1], sessionId, request, "", "preview"))
            }.thenCompose { auth ->
                runtime.onMain {
                    require(!closed)
                    val session = requireNotNull(runtime.store.find(sessionId))
                    require(allowed(session, auth) && channel.isOpen)
                    subscriptions.entries.removeIf { (existing, sub) ->
                        if (existing.isOpen) false else {
                            sub.active = false
                            true
                        }
                    }
                    require(subscriptions.size < 8)
                    require(subscriptions.values.none { it.session.id == sessionId && it.auth.player == auth.player })
                    subscriptions[channel] = Subscription(session, auth)
                }
            }.exceptionally { channel.close(); null }
        }
    }
    private val timer = plugin.server.scheduler.runTaskTimer(plugin, Runnable { tick() }, 1, 1)

    init {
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
        births.forEach { (conn, opened) -> if (opened != Long.MAX_VALUE && now - opened > 5_000_000_000) conn.close() }
        subscriptions.entries.removeIf { (conn, sub) ->
            val current = runtime.store.find(sub.session.id)
            val invalid = !conn.isOpen || current == null || !allowed(current, sub.auth) ||
                !runCatching { sub.update(current) }.getOrDefault(false)
            if (invalid) {
                sub.active = false
                conn.close()
            }
            invalid
        }
        outbound.values.removeIf { it.isDone }
        if (subscriptions.isEmpty() || outbound.size >= sendConcurrency || now - nextSend < 0) return
        subscriptions.entries.firstOrNull { (conn, sub) ->
            sub.coveragePending && conn !in outbound && conn !in sending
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
                sendFrame(conn, sub, metadata.toByteArray(Charsets.UTF_8).size) { callback ->
                    WebSockets.sendText(metadata, conn, callback, 5000)
                }
            }
            return
        }
        if (ticks % interval != 0L || tickGap > 60_000_000 || !runtime.previewCanCapture()) return
        val entries = subscriptions.entries.filter { (conn, sub) ->
            !sub.coveragePending && conn !in outbound && conn !in sending &&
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
                    sendFrame(conn, sub, bytes.size) { callback ->
                        WebSockets.sendBinary(ByteBuffer.wrap(bytes), conn, callback, 5000)
                    }
                }
                return
            }
        }
    }

    // At most one job per socket, including jobs waiting for the shared bandwidth budget.
    private fun submit(conn: WebSocketChannel, sub: Subscription, job: () -> Unit) {
        outbound[conn] = CompletableFuture.supplyAsync({
            try {
                if (sub.active && conn.isOpen) job()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: Exception) {
                conn.close()
            }
        }, worker)
    }

    private fun sendFrame(conn: WebSocketChannel, sub: Subscription, bytes: Int, send: (WebSocketCallback<Void>) -> Unit) {
        synchronized(sendLock) {
            val wait = nextSend - System.nanoTime()
            if (wait > 0 && sub.active && conn.isOpen) TimeUnit.NANOSECONDS.sleep(wait)
            if (!sub.active || !conn.isOpen) return
            sending.add(conn)
            send(object : WebSocketCallback<Void> {
                override fun complete(channel: WebSocketChannel, context: Void?) { sending.remove(channel) }
                override fun onError(channel: WebSocketChannel, context: Void?, failure: Throwable) { channel.close() }
            })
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
        synchronized(births) { closed = true }
        HandlerList.unregisterAll(this)
        timer.cancel()
        subscriptions.values.forEach { it.active = false }
        subscriptions.clear()
        worker.shutdownNow()
        births.keys.forEach { it.close() }
    }

    private fun parseUuid(value: String): UUID? = runCatching { UUID.fromString(value) }.getOrNull()?.takeIf { it.toString() == value }
}
