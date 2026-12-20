package com.torch.mcserver

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.serializer
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
    fun arg(name: String): String? {
        val i = args.indexOf(name)
        return if (i >= 0) args.getOrNull(i + 1) else null
    }
    val port = arg("--port")?.toIntOrNull() ?: 8080
    // 默认只监听本机；要对外暴露必须显式 --host 0.0.0.0 且配置 token。
    val host = arg("--host") ?: "127.0.0.1"
    val adminToken = arg("--token") ?: System.getenv("TORCH_ADMIN_TOKEN") ?: ""
    if (host != "127.0.0.1" && host != "localhost" && adminToken.isBlank()) {
        System.err.println("拒绝启动：对外监听($host)必须设置 --token 或 TORCH_ADMIN_TOKEN，否则管理接口无任何鉴权。")
        kotlin.system.exitProcess(2)
    }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val server = TorchServer(scope)
    server.startBackground()

    val http = HttpServer.create(InetSocketAddress(host, port), 0)
    // /health 公开，供探活；其余 /api/* 一律校验 token。
    http.createContext("/health") { ex ->
        respond(ex, 200, """{"status":"ok","version":"${BuildInfo.VERSION}"}""")
    }
    // 统一鉴权包装：/api/* 需要 Authorization: Bearer <token> 或 X-Auth-Token。
    fun guarded(path: String, handler: (com.sun.net.httpserver.HttpExchange) -> Unit) {
        http.createContext(path) { ex ->
            if (adminToken.isNotBlank()) {
                val supplied = ex.requestHeaders.getFirst("Authorization")
                    ?.removePrefix("Bearer ")?.trim()
                    ?: ex.requestHeaders.getFirst("X-Auth-Token")?.trim()
                if (!constTimeEquals(supplied, adminToken)) {
                    respond(ex, 401, """{"error":"unauthorized"}""")
                    return@createContext
                }
            }
            handler(ex)
        }
    }

    guarded("/api/instances") { ex ->
        when (ex.requestMethod) {
            "GET" -> respond(ex, 200, JsonCodec.encode(server.registry.snapshots()))
            else -> respond(ex, 405, """{"error":"method not allowed"}""")
        }
    }
    guarded("/api/instances/start") { ex ->
        val body = JsonCodec.readBody(ex)
        val id = JsonCodec.field(body, "id")
        try {
            server.registry.get(id).start()
            respond(ex, 200, """{"ok":true}""")
        } catch (e: ServerException) {
            respond(ex, 400, """{"error":"${e.message}","code":"${e.code}"}""")
        }
    }
    guarded("/api/instances/stop") { ex ->
        val body = JsonCodec.readBody(ex)
        val id = JsonCodec.field(body, "id")
        try {
            server.registry.get(id).stop()
            respond(ex, 200, """{"ok":true}""")
        } catch (e: ServerException) {
            respond(ex, 400, """{"error":"${e.message}","code":"${e.code}"}""")
        }
    }
    guarded("/api/instances/command") { ex ->
        val body = JsonCodec.readBody(ex)
        val id = JsonCodec.field(body, "id")
        val cmd = JsonCodec.field(body, "command")
        try {
            server.registry.get(id).command(cmd)
            respond(ex, 200, """{"ok":true}""")
        } catch (e: ServerException) {
            respond(ex, 400, """{"error":"${e.message}","code":"${e.code}"}""")
        }
    }
    guarded("/api/versions") { ex ->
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
    println("管理接口 = http://$host:$port  ( /health /api/instances /api/versions )")
    if (adminToken.isBlank()) println("警告：未设置 token，管理接口仅靠监听 $host 保护，请勿对外暴露。")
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

/** 定长比较，避免按 token 长度泄漏信息。 */
private fun constTimeEquals(a: String?, b: String): Boolean {
    if (a == null) return false
    val x = a.toByteArray(Charsets.UTF_8)
    val y = b.toByteArray(Charsets.UTF_8)
    if (x.size != y.size) return false
    var diff = 0
    for (i in x.indices) diff = diff or (x[i].toInt() xor y[i].toInt())
    return diff == 0
}

/** 极简 JSON 工具，用 kotlinx.serialization 解析，避免正则抠字段遇到转义就崩。 */
private object JsonCodec {
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; isLenient = true }
    inline fun <reified T> encode(value: T): String = json.encodeToString(serializer<T>(), value)

    fun readBody(ex: com.sun.net.httpserver.HttpExchange): String =
        ex.requestBody.use { it.readBytes().toString(Charsets.UTF_8) }

    fun field(body: String, name: String): String = try {
        json.parseToJsonElement(body).jsonObject[name]?.jsonPrimitive?.content ?: ""
    } catch (_: Throwable) {
        ""
    }
}
