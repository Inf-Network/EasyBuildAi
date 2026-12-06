package cn.infnetwork.easybuildai.pairing

import io.undertow.Handlers
import io.undertow.Undertow
import io.undertow.UndertowOptions
import io.undertow.server.HttpHandler
import io.undertow.server.HttpServerExchange
import io.undertow.util.Headers
import io.undertow.websockets.WebSocketConnectionCallback
import org.xnio.Options
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext

internal class PairingHttp @JvmOverloads constructor(
    port: Int,
    private val service: PairingService,
    private val onPair: (PairingService.Confirmation) -> Unit,
    private val onConnect: (UUID) -> Unit,
    private val build: ((UUID, UUID, UUID, String, Pair<String, Long>) -> String)? = null,
    tls: SSLContext? = null,
    bindAddress: String = "127.0.0.1",
) : AutoCloseable {
    private val workers = ThreadPoolExecutor(
        4, 4, 0, TimeUnit.SECONDS, ArrayBlockingQueue(32), ThreadPoolExecutor.AbortPolicy(),
    )
    @Volatile private var preview: HttpHandler? = null
    private val server = Undertow.builder()
        .apply {
            if (tls == null) addHttpListener(port, "127.0.0.1")
            else addHttpsListener(port, bindAddress, tls)
        }
        .setIoThreads(1)
        .setWorkerThreads(2)
        .setSocketOption(Options.BACKLOG, 32)
        .setServerOption(UndertowOptions.DECODE_URL, false)
        .setServerOption(UndertowOptions.MAX_ENTITY_SIZE, 4194305L)
        .setServerOption(UndertowOptions.REQUEST_PARSE_TIMEOUT, 5000)
        .setServerOption(UndertowOptions.NO_REQUEST_TIMEOUT, 10000)
        .setHandler { exchange ->
            val path = exchange.requestURI
            when {
                !allow() -> exchange.reply(429, "rate_limited")
                exchange.queryString.isNotEmpty() -> exchange.reply(400, "invalid")
                path == "/v1/preview" -> preview?.handleRequest(exchange) ?: exchange.reply(404, "missing")
                !path.startsWith("/v1/") -> exchange.reply(404, "missing")
                else -> exchange.dispatch(workers, Runnable {
                    exchange.startBlocking()
                    try {
                        handle(exchange)
                    } finally {
                        exchange.endExchange()
                    }
                })
            }
        }.build()
    private var window = System.nanoTime()
    private var count = 0

    init {
        try {
            server.start()
        } catch (failure: RuntimeException) {
            workers.shutdownNow()
            throw java.io.IOException("Unable to start EasyBuildAi HTTP server", failure)
        }
    }

    fun enablePreview(callback: WebSocketConnectionCallback) {
        preview = Handlers.websocket(callback) { exchange -> exchange.reply(426, "upgrade_required") }
    }

    val listeningPort: Int get() = (server.listenerInfo.single().address as InetSocketAddress).port

    @Synchronized fun replaceTls(context: SSLContext) {
        server.listenerInfo?.singleOrNull()?.setSslContext(context)
    }

    private fun handle(exchange: HttpServerExchange) {
        val path = exchange.requestURI
        if (path == "/v1/info" && exchange.requestMethod.equalToString("GET")) {
            return exchange.reply(200, service.serverId.toString())
        }
        if (!exchange.requestMethod.equalToString("POST")) return exchange.reply(405, "unsupported")
        if (path == "/v1/build" && build != null) return handleBuild(exchange)
        val body = exchange.inputStream.readNBytes(2049)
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

    private fun handleBuild(exchange: HttpServerExchange) {
        val body = exchange.inputStream.readNBytes(4194305)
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

    private fun HttpServerExchange.reply(code: Int, value: String) {
        statusCode = code
        responseHeaders.put(Headers.CONTENT_TYPE, "text/plain; charset=utf-8")
        responseHeaders.put(Headers.CACHE_CONTROL, "no-store")
        responseSender.send(value, UTF_8)
    }

    @Synchronized override fun close() {
        workers.shutdownNow()
        server.stop()
    }
}
