package dev.webinject.mcp.mcp

import android.content.Context
import android.os.Process
import android.util.Log
import dev.webinject.mcp.settings.Settings

/**
 * MCP 服务的运行时状态。
 *
 * ## 架构修正：MCP 跑在**宿主进程**里，不是模块进程
 *
 * 之前的实现把 MCP 放在模块进程，然后试图用 IPC 去拿宿主的数据 ——
 * 那是错的，绕了一大圈还拿不全。正确的做法很直接：
 *
 * **所有逆向能力都在宿主进程里，那就让 MCP 也在宿主进程里跑。**
 *
 * ```
 * 宿主进程（Chrome）              宿主进程（微信）
 * ├─ View 树                       ├─ View 树
 * ├─ ClassLoader 列表              ├─ ClassLoader 列表
 * ├─ Dex / So / Maps               ├─ Dex / So / Maps
 * └─ MCP :8801  ← AI 连这里        └─ MCP :8802  ← AI 连这里
 * ```
 *
 * 零 IPC。取数据就是普通方法调用。
 *
 * ## 多宿主 = 多端口
 *
 * 每个被注入的宿主进程都会启动自己的 MCP。端口不能都一样，
 * 否则第二个起的会 `EADDRINUSE`。
 *
 * 分配规则：`basePort + (pid % span) + 1`。用 pid 而不是包名 hash：
 * pid 在进程存活期间稳定，且天然不冲突。
 *
 * 副作用：**同一宿主重启后端口会变**。所以端口会记录到
 * [EndpointRegistry]，AI 可以先读注册表拿到当前所有可用端口。
 */
object McpRuntime {

    private const val TAG = "WebInject/McpRuntime"

    @Volatile
    private var server: HttpServer? = null

    @Volatile
    var isRunning: Boolean = false
        private set

    /** 当前实际监听端口。 */
    @Volatile
    var actualPort: Int = 0
        private set

    @Volatile
    var lastError: String? = null
        private set

    /** 当前运行在哪种进程里。 */
    @Volatile
    var isHostProcess: Boolean = false
        private set

    /**
     * 启动 MCP。
     *
     * @param hostProcess true = 宿主进程（能看 View/ClassLoader 等）
     *   false = 模块进程（只能做聚合转发）
     */
    fun start(
        context: Context,
        toolHandler: ToolHandler,
        hostProcess: Boolean,
    ): String? {
        if (isRunning) return null

        val basePort = Settings.get(context).mcpPort
        val port = if (hostProcess) pickHostPort(basePort) else basePort
        val pkg = context.packageName
        val pid = Process.myPid()

        val server = HttpServer(port, object : HttpServer.Handler {
            override fun handle(request: HttpServer.Request): HttpServer.Response {
                return when {
                    request.path == "/mcp" && request.method == "POST" -> {
                        val body = McpServer.handle(request.body, toolHandler)
                        if (body == null) HttpServer.Response(status = 202)
                        else HttpServer.Response.json(body)
                    }

                    request.path == "/mcp" && request.method == "GET" ->
                        HttpServer.Response.text(
                            "SSE not implemented; use POST /mcp (JSON-RPC 2.0).",
                            status = 405,
                        )

                    request.path == "/health" -> HttpServer.Response.text(
                        """{"status":"ok","pid":$pid,"port":$port,"host":$hostProcess,"package":"$pkg"}""",
                    )

                    // 根路径给人看：用户用浏览器打开就知道这是什么
                    request.path == "/" -> HttpServer.Response.text(
                        buildString {
                            appendLine("WebInject MCP")
                            appendLine("  process : $pkg")
                            appendLine("  pid     : $pid")
                            appendLine("  port    : $port")
                            appendLine("  host    : $hostProcess")
                            appendLine()
                            appendLine("MCP    : POST http://127.0.0.1:$port/mcp")
                            appendLine("Health : GET  http://127.0.0.1:$port/health")
                        },
                    )

                    else -> HttpServer.Response.error(404, "not found: ${request.path}")
                }
            }
        })

        return runCatching {
            server.start()
            this.server = server
            isRunning = true
            actualPort = port
            this.isHostProcess = hostProcess
            lastError = null

            EndpointRegistry.register(context, port, hostProcess)

            Log.i(TAG, "MCP 启动 port=$port host=$hostProcess pkg=$pkg pid=$pid")
            null
        }.getOrElse { e ->
            val msg = when {
                e.message?.contains("EADDRINUSE") == true -> "端口 $port 已被占用"
                e.message?.contains("Permission denied") == true -> "端口 $port 无权限（需 >=1024）"
                else -> "启动失败：${e.message ?: e::class.java.simpleName}"
            }
            lastError = msg
            isRunning = false
            this.server = null
            Log.e(TAG, "MCP 启动失败：$msg", e)
            msg
        }
    }

    fun stop() {
        runCatching { server?.stop() }
        if (actualPort > 0) EndpointRegistry.unregister(actualPort)
        server = null
        isRunning = false
        actualPort = 0
    }

    fun endpoint(context: Context? = null): String {
        val p = if (actualPort > 0) actualPort
        else context?.let { Settings.get(it).mcpPort } ?: Settings.DEFAULT_MCP_PORT
        return "http://127.0.0.1:$p/mcp"
    }

    /**
     * 为宿主进程挑端口。
     *
     * 规则：`base + (pid % 200) + 1`，冲突则逐个 +1 试探。
     *
     * 为什么不用随机端口：用户/AI 需要知道连哪。端口可预测 + 写进注册表，
     * 比随机端口可发现性强得多。
     */
    private fun pickHostPort(base: Int): Int {
        val span = 200
        val offset = (Process.myPid() % span) + 1
        var candidate = base + offset

        repeat(20) {
            if (isPortFree(candidate)) return candidate
            candidate++
            if (candidate > 65535) candidate = base + 1
        }
        return base + offset   // 全失败：让 start() 报 EADDRINUSE
    }

    private fun isPortFree(port: Int): Boolean = runCatching {
        java.net.ServerSocket().use { s ->
            s.reuseAddress = false
            s.bind(java.net.InetSocketAddress("127.0.0.1", port))
            true
        }
    }.getOrDefault(false)
}