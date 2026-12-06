package cn.infnetwork.easybuildai.pairing

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

internal object PairingTls {
    fun load(file: Path, password: String): SSLContext {
        val secret = password.toCharArray()
        try {
            val store = KeyStore.getInstance("PKCS12")
            Files.newInputStream(file).use { store.load(it, secret) }
            require(store.aliases().asSequence().any(store::isKeyEntry)) { "PKCS#12 缺少服务端私钥" }
            val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            managers.init(store, secret)
            return SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
        } finally {
            secret.fill('\u0000')
        }
    }

    fun selfSigned(directory: Path, host: String): SSLContext {
        val generated = directory.resolve("self-signed")
        if (Files.notExists(generated)) generate(directory, generated, host.removeSurrounding("[", "]"), false)
        require(Files.readString(generated.resolve("host")) == host.removeSurrounding("[", "]")) {
            "自签名证书的主机名已变化，请移走 tls/self-signed 后重启并重新信任新证书"
        }
        return renewIfNeeded(directory, host) ?: load(generated.resolve("server.p12"), Files.readString(generated.resolve("password")))
    }

    fun renewIfNeeded(directory: Path, host: String, now: Instant = Instant.now()): SSLContext? {
        val generated = directory.resolve("self-signed")
        val file = generated.resolve("server.p12")
        val password = Files.readString(generated.resolve("password"))
        val store = KeyStore.getInstance("PKCS12")
        Files.newInputStream(file).use { store.load(it, password.toCharArray()) }
        val cert = store.getCertificate("easybuildai") as X509Certificate
        if (cert.notAfter.toInstant().isAfter(now.plus(7, ChronoUnit.DAYS))) return null
        generate(directory, generated, host.removeSurrounding("[", "]"), true)
        return load(file, password)
    }

    private fun generate(directory: Path, generated: Path, host: String, renew: Boolean) {
        require(host.matches(Regex("[A-Za-z0-9.:-]+"))) { "自签名证书需要 DNS 名称或 IP 地址" }
        Files.createDirectories(directory)
        val attributes = if (Files.getFileStore(directory).supportsFileAttributeView("posix")) {
            arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        } else emptyArray()
        val staging = Files.createTempDirectory(directory, ".certificate-", *attributes)
        try {
            val password = if (renew) Files.readString(generated.resolve("password"))
                else Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(SecureRandom()::nextBytes))
            val san = if (':' in host || host.matches(Regex("[0-9.]+"))) "ip:$host" else "dns:$host"
            val keytool = Path.of(System.getProperty("java.home"), "bin",
                if (System.getProperty("os.name").startsWith("Windows")) "keytool.exe" else "keytool")
            fun run(vararg args: String) {
                val process = ProcessBuilder(listOf(keytool.toString(), *args, "-keystore", "server.p12",
                    "-storetype", "PKCS12", "-storepass:env", "EBAI_GENERATED_CERT_PASSWORD"))
                    .directory(staging.toFile()).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).apply {
                        environment()["EBAI_GENERATED_CERT_PASSWORD"] = password
                    }.start()
                try {
                    if (!process.waitFor(15, TimeUnit.SECONDS) || process.exitValue() != 0) {
                        throw java.io.IOException("JDK keytool 生成证书失败")
                    }
                } finally {
                    if (process.isAlive) {
                        process.destroyForcibly()
                        process.waitFor(1, TimeUnit.SECONDS)
                    }
                }
            }
            val subject = arrayOf("-alias", "easybuildai", "-dname", "CN=$host", "-ext", "SAN=$san",
                "-ext", "EKU=serverAuth", "-validity", "365")
            if (renew) {
                Files.copy(generated.resolve("server.p12"), staging.resolve("server.p12"))
                run("-selfcert", *subject)
            } else run("-genkeypair", "-keyalg", "EC", "-groupname", "secp256r1", *subject)
            run("-exportcert", "-alias", "easybuildai", "-rfc", "-file", "server.crt")
            if (renew) {
                load(staging.resolve("server.p12"), password)
                for (name in listOf("server.p12", "server.crt")) {
                    Files.move(staging.resolve(name), generated.resolve(name), ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                }
                return
            }
            Files.writeString(staging.resolve("password"), password)
            Files.writeString(staging.resolve("host"), host)
            try {
                Files.move(staging, generated, ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(staging, generated)
            }
        } finally {
            listOf("server.p12", "server.crt", "password", "host").forEach { Files.deleteIfExists(staging.resolve(it)) }
            Files.deleteIfExists(staging)
        }
    }
}
