package com.torch.mcserver

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.serializer
import java.net.InetSocketAddress

object BuildInfo {
    const val VERSION = "0.1.0"
}

/**
 * JVM 独立进程入口：
 *   java -Dtorch.server.home=/path -jar torch-server-all.jar [--port 8080]
 *
 * 内置轻量 HTTP 管理接口（基于 JDK HttpServer，零额外依赖），对标 MSLX Daemon 的角色。
 * 完整 Web 面板可由外部前端对接这些 API。
 */
fun main(args: Array<String>) {
    val port = args.indexOf("--port").let { if (it >= 0) args.getOrNull(it + 1)?.toIntOrNull() else null } ?: 8080
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val server = TorchServer(scope)
    server.startBackground()

    val http = HttpServer.create(InetSocketAddress("0.0.0.0", port), 0)
    http.createContext("/health") { ex ->
        respond(ex, 200, """{"status":"ok","version":"${BuildInfo.VERSION}"}""")
    }
    http.createContext("/api/instances") { ex ->
        when (ex.requestMethod) {
            "GET" -> respond(ex, 200, JsonCodec.encode(server.registry.snapshots()))
            else -> respond(ex, 405, """{"error":"method not allowed"}""")
        }
    }
    http.createContext("/api/instances/start") { ex ->
        val body = ex.requestBody.use { it.readBytes().toString(Charsets.UTF_8) }
        val id = JsonCodec.field(body, "id")
        try {
            server.registry.get(id).start()
            respond(ex, 200, """{"ok":true}""")
        } catch (e: ServerException) {
            respond(ex, 400, """{"error":"${e.message}","code":"${e.code}"}""")
        }
    }
    http.createContext("/api/instances/stop") { ex ->
        val body = ex.requestBody.use { it.readBytes().toString(Charsets.UTF_8) }
        val id = JsonCodec.field(body, "id")
        try {
            server.registry.get(id).stop()
            respond(ex, 200, """{"ok":true}""")
        } catch (e: ServerException) {
            respond(ex, 400, """{"error":"${e.message}","code":"${e.code}"}""")
        }
    }
    http.createContext("/api/instances/command") { ex ->
        val body = ex.requestBody.use { it.readBytes().toString(Charsets.UTF_8) }
        val id = JsonCodec.field(body, "id")
        val cmd = JsonCodec.field(body, "command")
        try {
            server.registry.get(id).command(cmd)
            respond(ex, 200, """{"ok":true}""")
        } catch (e: ServerException) {
            respond(ex, 400, """{"error":"${e.message}","code":"${e.code}"}""")
        }
    }
    http.createContext("/api/versions") { ex ->
        // HttpExchange 必须在 handler 内同步响应，不能跨协程
        try {
            val versions = kotlinx.coroutines.runBlocking { server.downloader.listVanillaVersions() }
            respond(ex, 200, JsonCodec.encode(versions))
        } catch (e: ServerException) {
            respond(ex, 502, """{"error":"${e.message}"}""")
        }
    }
    http.executor = java.util.concurrent.Executors.newFixedThreadPool(8)
    http.start()

    println("Torch Server ${BuildInfo.VERSION} 已启动")
    println("dataRoot = ${Platform.dataRoot}")
    println("管理接口 = http://0.0.0.0:$port  ( /health /api/instances /api/versions )")
    // 保持主线程存活
    Object().let { lock ->
        synchronized(lock) { lock.wait() }
    }
}

private fun respond(ex: com.sun.net.httpserver.HttpExchange, code: Int, body: String) {
    val bytes = body.toByteArray(Charsets.UTF_8)
    ex.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
    ex.sendResponseHeaders(code, bytes.size.toLong())
    ex.responseBody.use { it.write(bytes) }
}

/** 极简 JSON 工具（避免为 CLI 引入额外依赖）。 */
private object JsonCodec {
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    inline fun <reified T> encode(value: T): String = json.encodeToString(serializer<T>(), value)

    fun field(body: String, name: String): String {
        val regex = Regex("\"$name\"\\s*:\\s*\"([^\"]*)\"")
        return regex.find(body)?.groupValues?.get(1) ?: ""
    }
}
