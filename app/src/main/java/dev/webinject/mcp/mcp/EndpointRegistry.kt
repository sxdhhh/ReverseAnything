package dev.webinject.mcp.mcp

import android.content.Context
import android.os.Process
import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 端口注册表 —— 记录「哪个宿主进程在哪个端口上开了 MCP」。
 *
 * ## 为什么需要它
 *
 * MCP 现在跑在每个宿主进程里，端口按 pid 分配。于是产生一个可发现性问题：
 *
 * **AI（和用户）怎么知道当前哪个端口可用？**
 *
 * 答案是注册表。每个宿主进程启动 MCP 时，往一个共享目录写一个小文件：
 *
 * ```
 * <filesDir>/endpoints/
 *   ├── ep-<pid>.json     {pid, port, package, process, host, ts}
 *   └── ...
 * ```
 *
 * 模块进程的 MCP 提供 `endpoint_list` 工具读这个目录，AI 先查列表、
 * 再选一个端口连。用户界面也读同一份数据来显示「当前可用端点」。
 *
 * ## 为什么用文件而不是 ContentProvider / 内存
 *
 * 跨进程共享 + 无需生命周期管理。宿主随手写、随手消失（进程死了文件留着，
 * 用 `ts` 和 ping 判断是否过期）。这比维护一个常驻的 Provider 简单可靠得多。
 *
 * ## 过期清理
 *
 * 进程被杀不会通知我们。所以：
 * - 读的时候按 `ts` 过滤（超过 10 分钟视为过期）
 * - 写入时顺手清理自己的旧记录 + 过期记录
 */
object EndpointRegistry {

    private const val TAG = "WebInject/Endpoint"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    /** 超过这个年龄的记录视为过期。 */
    private const val STALE_MS = 10 * 60 * 1000L

    @Serializable
    data class Endpoint(
        val pid: Int = 0,
        val port: Int = 0,
        val packageName: String = "",
        val processName: String = "",
        /** true = 宿主进程（能看 View 等），false = 模块进程（只能聚合）。 */
        val host: Boolean = false,
        val timestamp: Long = 0,
        /** 供 AI 快速理解这个端点能做什么。 */
        val capabilities: String = "",
    ) {
        fun url(): String = "http://127.0.0.1:$port/mcp"

        /** 过期判断：时间太久，或该 pid 已经不存在。 */
        fun isStale(now: Long = System.currentTimeMillis()): Boolean {
            if (now - timestamp > STALE_MS) return true
            // pid 存活检查：只对**本机当前进程**有意义。
            // 其它进程的 pid 我们无法可靠探测（/proc 可能不可读），
            // 所以只靠时间戳。
            return false
        }
    }

    fun dir(context: Context): File =
        File(context.filesDir, "endpoints").apply { mkdirs() }

    fun register(context: Context, port: Int, host: Boolean) {
        runCatching {
            val pid = Process.myPid()
            val ep = Endpoint(
                pid = pid,
                port = port,
                packageName = context.packageName,
                processName = context.applicationInfo?.processName ?: "",
                host = host,
                timestamp = System.currentTimeMillis(),
                capabilities = if (host) {
                    "view,classloader,dex,so,maps,activity,asset,security,browser"
                } else {
                    "aggregate"
                },
            )
            val f = File(dir(context), "ep-$pid.json")
            f.writeText(json.encodeToString(Endpoint.serializer(), ep), Charsets.UTF_8)
            prune(context)
            Log.d(TAG, "注册端点 pid=$pid port=$port host=$host")
        }.onFailure { Log.w(TAG, "注册端点失败", it) }
    }

    fun unregister(port: Int) {
        // 拿不到 Context 时靠 prune 兜底清理。
        // 这里不做实际删除 —— stop() 时进程可能还在，文件留给 prune 处理。
    }

    /** 读所有当前有效的端点。 */
    fun list(context: Context): List<Endpoint> {
        val now = System.currentTimeMillis()
        return runCatching {
            val d = dir(context)
            d.listFiles { f -> f.isFile && f.name.startsWith("ep-") }
                ?.mapNotNull { f ->
                    runCatching {
                        json.decodeFromString(Endpoint.serializer(), f.readText(Charsets.UTF_8))
                    }.getOrNull()
                }
                ?.filter { !it.isStale(now) }
                ?.sortedBy { it.port }
                ?: emptyList()
        }.getOrElse {
            Log.w(TAG, "读端点列表失败", it)
            emptyList()
        }
    }

    /** 清理过期与自己的旧记录。 */
    private fun prune(context: Context) {
        runCatching {
            val now = System.currentTimeMillis()
            val me = Process.myPid()
            dir(context).listFiles { f -> f.isFile && f.name.startsWith("ep-") }
                ?.forEach { f ->
                    val pid = f.name.removePrefix("ep-").removeSuffix(".json").toIntOrNull()
                    val ep = runCatching {
                        json.decodeFromString(Endpoint.serializer(), f.readText(Charsets.UTF_8))
                    }.getOrNull()
                    if (ep == null || ep.isStale(now) || (pid != null && pid != me && !pidAlive(pid))) {
                        f.delete()
                    }
                }
        }
    }

    private fun pidAlive(pid: Int): Boolean = runCatching {
        File("/proc/$pid").exists()
    }.getOrDefault(true)   // 读不到就当作活着，避免误删
}