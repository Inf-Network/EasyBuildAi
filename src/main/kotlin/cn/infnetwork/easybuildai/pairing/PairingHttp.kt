package cn.infnetwork.easybuildai.pairing

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal class PairingHttp @JvmOverloads constructor(
    port: Int,
    private val service: PairingService,
    private val onPair: (PairingService.Confirmation) -> Unit,
    private val onConnect: (UUID) -> Unit,
    private val build: ((UUID, UUID, UUID, String, Pair<String, Long>) -> String)? = null,
) : AutoCloseable {
    private val workers = ThreadPoolExecutor(
        4, 4, 0, TimeUnit.SECONDS, ArrayBlockingQueue(32), ThreadPoolExecutor.AbortPolicy(),
    )
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 32)
    private var window = System.nanoTime()
    private var count = 0

    init {
        server.executor = workers
        server.createContext("/v1/") { exchange -> exchange.use { handle(it) } }
        server.start()
    }

    private fun handle(exchange: HttpExchange) {
        if (!allow()) return exchange.reply(429, "rate_limited")
        if (exchange.requestURI.rawQuery != null) return exchange.reply(400, "invalid")
        val path = exchange.requestURI.rawPath
        if (path == "/v1/info" && exchange.requestMethod == "GET") {
            return exchange.reply(200, service.serverId.toString())
        }
        if (exchange.requestMethod != "POST") return exchange.reply(405, "unsupported")
        if (path == "/v1/build" && build != null) return handleBuild(exchange)
        val body = exchange.requestBody.readNBytes(2049)
        if (body.size > 2048) return exchange.reply(413, "too_large")
        val fields = String(body, UTF_8).split('\n')
        if (fields.any { !it.matches(Regex("[A-Za-z0-9_-]{1,160}")) }) {
            return exchange.reply(400, "invalid")
        }
        when (path) {
            "/v1/pair" -> {
                if (fields.size != 3) return exchange.reply(400, "invalid")
                val result = service.pair(fields[0], fields[1], fields[2])
                    ?: return exchange.reply(403, "denied")
                onPair(result)
                exchange.reply(200, result.player.toString())
            }
            "/v1/challenge" -> {
                if (fields.size != 3 || fields[2] !in setOf("connect", "status", "build", "preview")) {
                    return exchange.reply(400, "invalid")
                }
                val player = uuid(fields[0]) ?: return exchange.reply(400, "invalid")
                val nonce = service.challenge(player, fields[1], fields[2])
                    ?: return exchange.reply(403, "denied")
                exchange.reply(200, nonce)
            }
            "/v1/status", "/v1/connect" -> {
                if (fields.size != 2) return exchange.reply(400, "invalid")
                val action = path.substringAfterLast('/')
                val result = service.authenticate(fields[0], fields[1], action)
                    ?: return exchange.reply(403, "denied")
                if (result.status == "connected") onConnect(result.player)
                exchange.reply(200, result.status)
            }
            else -> exchange.reply(404, "missing")
        }
    }

    private fun handleBuild(exchange: HttpExchange) {
        val body = exchange.requestBody.readNBytes(4194305)
        if (body.size > 4194304) return exchange.reply(413, "too_large")
        try {
            val fields = String(body, UTF_8).split('\n')
            require(fields.size == 5)
            val session = requireNotNull(uuid(fields[2]))
            val request = requireNotNull(uuid(fields[3]))
            val raw = String(java.util.Base64.getUrlDecoder().decode(fields[4]), UTF_8)
            val actor = service.authenticateBuild(fields[0], fields[1], session, request, raw)
                ?: return exchange.reply(403, "denied")
            exchange.reply(200, requireNotNull(build).invoke(actor.player, session, request, raw, actor.binding))
        } catch (failure: Exception) {
            val error = com.google.gson.JsonObject().apply {
                addProperty("error", (failure.cause?.message ?: failure.message ?: "请求失败").take(256))
            }
            exchange.reply(400, error.toString())
        }
    }

    @Synchronized
    private fun allow(): Boolean {
        val now = System.nanoTime()
        if (now - window >= TimeUnit.SECONDS.toNanos(10)) {
            window = now
            count = 0
        }
        return count++ < 120
    }

    private fun uuid(value: String): UUID? = try {
        UUID.fromString(value).takeIf { it.toString() == value }
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun HttpExchange.reply(code: Int, value: String) {
        val bytes = value.toByteArray(UTF_8)
        responseHeaders.set("Content-Type", "text/plain; charset=utf-8")
        responseHeaders.set("Cache-Control", "no-store")
        sendResponseHeaders(code, bytes.size.toLong())
        responseBody.write(bytes)
    }

    override fun close() {
        server.stop(0)
        workers.shutdownNow()
    }
}
