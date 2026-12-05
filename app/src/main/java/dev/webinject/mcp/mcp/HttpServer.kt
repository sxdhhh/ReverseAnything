package dev.webinject.mcp.mcp

import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 极简 HTTP 服务器 —— 零依赖，只实现 MCP 需要的那一点。
 *
 * ## 为什么不引入 Ktor / NanoHTTPD
 *
 * 我们的需求窄得离谱：
 *
 * - 路径只有 `/mcp` 和 `/health`
 * - 方法只有 `POST`（JSON-RPC）与 `GET`（SSE / 健康检查）
 * - 不需要静态文件、不需要 multipart、不需要 chunked 请求体
 * - 不需要 TLS（只监听 127.0.0.1）
 *
 * 为这点需求引入 Ktor 会带来 ~3MB 的依赖和一套协程调度；
 * NanoHTTPD 会把整个 multipart 解析器塞进来。而手写只要 200 行，
 * 且**每一个字节的行为都是可控的**。
 *
 * ## 实现要点
 *
 * - 每个连接一个线程（用线程池）。MCP 的并发是个位数，不需要 NIO。
 * - 请求体按 `Content-Length` 读，**不支持 chunked**（MCP 客户端不发 chunked）。
 * - 响应一律 `Connection: close` —— 简化实现，代价是每次请求一个 TCP 连接。
 *   本地回环的建连成本可忽略。
 */
class HttpServer(
    private val port: Int,
    private val handler: Handler,
) {

    interface Handler {
        /** 处理一个 HTTP 请求，返回响应。 */
        fun handle(request: Request): Response
    }

    data class Request(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String,
        val remoteAddress: String,
    )

    data class Response(
        val status: Int = 200,
        val headers: Map<String, String> = emptyMap(),
        val body: String = "",
        /** 若不为 null，则直接写原始字节（用于二进制响应）。 */
        val bodyBytes: ByteArray? = null,
    ) {
        companion object {
            fun json(body: String, status: Int = 200) = Response(
                status = status,
                headers = mapOf(
                    "Content-Type" to "application/json; charset=utf-8",
                    // MCP 的 Streamable HTTP 允许这样直接回 JSON
                    "Cache-Control" to "no-store",
                ),
                body = body,
            )

            fun text(body: String, status: Int = 200) = Response(
                status = status,
                headers = mapOf("Content-Type" to "text/plain; charset=utf-8"),
                body = body,
            )

            fun error(status: Int, message: String) = Response(
                status = status,
                headers = mapOf("Content-Type" to "application/json; charset=utf-8"),
                body = """{"error":"${message.replace("\"", "\\\"")}"}""",
            )
        }
    }

    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null

    /**
     * 8 个线程足够。
     *
     * MCP 客户端的请求是串行的（AI 一次调一个工具），并发上限通常 1-2。
     * 留 8 个是为了应对「多个 AI 客户端同时连」+ 健康检查并发。
     */
    private val pool = Executors.newFixedThreadPool(8) { r ->
        Thread(r, "webinject-http").apply { isDaemon = true }
    }

    /** 启动。绑定 **127.0.0.1**（不是 0.0.0.0）—— 见下方安全说明。 */
    @Throws(IOException::class)
    fun start() {
        if (running.getAndSet(true)) return
        val ss = ServerSocket(port, 16, InetAddress.getByName("127.0.0.1"))
        serverSocket = ss
        Log.i(TAG, "HTTP 服务已启动：http://127.0.0.1:$port/mcp")

        pool.execute {
            while (running.get() && !ss.isClosed) {
                try {
                    val client = ss.accept()
                    pool.execute { serve(client) }
                } catch (e: SocketException) {
                    // close() 会触发，正常退出
                    break
                } catch (t: Throwable) {
                    Log.w(TAG, "accept 异常", t)
                }
            }
        }
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        pool.shutdown()
        Log.i(TAG, "HTTP 服务已停止")
    }

    val isRunning: Boolean get() = running.get() && serverSocket?.isClosed == false

    // ── 单连接处理 ──────────────────────────────────────────────

    private fun serve(socket: Socket) {
        try {
            socket.soTimeout = 15_000
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())

            val req = readRequest(input) ?: run {
                writeResponse(output, Response.error(400, "bad request"))
                return
            }

            val resp = try {
                handler.handle(req)
            } catch (t: Throwable) {
                Log.e(TAG, "handler 异常", t)
                Response.error(500, t.message ?: "internal error")
            }

            writeResponse(output, resp)
        } catch (e: IOException) {
            // 客户端断开、超时都是正常的，不记 error
            Log.d(TAG, "连接异常：${e.message}")
        } catch (t: Throwable) {
            Log.e(TAG, "serve 异常", t)
        } finally {
            runCatching { socket.close() }
        }
    }

    /**
     * 读一个 HTTP 请求。
     *
     * ## 手动解析而不是用库的原因
     *
     * 需要的功能极少，但**每一处边界都要处理对**：
     * - 请求行可能用 `\r\n` 或 `\n`
     * - header 名大小写不敏感
     * - body 按 Content-Length 读，不是读「到 EOF」
     * - 大 body 要限流（防止本地恶意进程塞爆内存）
     */
    private fun readRequest(input: InputStream): Request? {
        val line = readLine(input) ?: return null
        val parts = line.split(' ')
        if (parts.size < 2) return null

        val method = parts[0].uppercase()
        val path = parts[1].substringBefore('?')

        val headers = mutableMapOf<String, String>()
        while (true) {
            val h = readLine(input) ?: break
            if (h.isEmpty()) break
            val idx = h.indexOf(':')
            if (idx > 0) {
                headers[h.substring(0, idx).trim().lowercase()] = h.substring(idx + 1).trim()
            }
        }

        val len = headers["content-length"]?.toIntOrNull() ?: 0
        // 上限 32MB：MCP 请求不会这么大，超了必然是异常输入
        if (len > 32 * 1024 * 1024) return null

        val body = if (len > 0) readExactly(input, len) else ""

        return Request(
            method = method,
            path = path,
            headers = headers,
            body = body,
            remoteAddress = "127.0.0.1",
        )
    }

    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream(128)
        var b = input.read()
        if (b == -1) return null
        while (b != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
            b = input.read()
        }
        return buf.toString("UTF-8")
    }

    private fun readExactly(input: InputStream, n: Int): String {
        val buf = ByteArray(n)
        var read = 0
        while (read < n) {
            val r = input.read(buf, read, n - read)
            if (r <= 0) break
            read += r
        }
        return String(buf, 0, read, Charsets.UTF_8)
    }

    private fun writeResponse(output: OutputStream, resp: Response) {
        val body: ByteArray = resp.bodyBytes ?: resp.body.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ${resp.status} ${reason(resp.status)}\r\n")
        resp.headers.forEach { (k, v) -> sb.append("$k: $v\r\n") }
        sb.append("Content-Length: ${body.size}\r\n")
        // 每次请求一个连接：实现简单，本地回环开销可忽略
        sb.append("Connection: close\r\n")
        sb.append("\r\n")

        output.write(sb.toString().toByteArray(Charsets.UTF_8))
        output.write(body)
        output.flush()
    }

    private fun reason(status: Int): String = when (status) {
        200 -> "OK"
        202 -> "Accepted"
        204 -> "No Content"
        400 -> "Bad Request"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        500 -> "Internal Server Error"
        else -> "Status"
    }

    companion object {
        private const val TAG = "WebInject/Http"
    }
}

/*
 * ════════════════════════════════════════════════════════════════
 *  安全说明：为什么只绑 127.0.0.1
 * ════════════════════════════════════════════════════════════════
 *
 * 这个 HTTP 服务能：
 *   - 读你所有抓到的网络流量（含 cookie、token、API 响应）
 *   - 操作你正在浏览的网页（点击、填表）
 *   - 截取屏幕内容
 *
 * 如果绑 0.0.0.0，同一 WiFi 下的任何设备都能访问这些能力 ——
 * 这是**不可接受**的。所以硬编码 127.0.0.1。
 *
 * 如果将来要支持「电脑上的 AI 连手机」，正确做法是：
 *   1. 用 adb reverse 把手机端口映射到电脑
 *      `adb reverse tcp:8794 tcp:8794`
 *   2. 这样仍然只走 USB / 本地，不进局域网
 *
 * 或者是：起一个带认证的隧道（如 frp + token），且默认关闭。
 * 绝不该是「直接绑 0.0.0.0」。
 */