package dev.webinject.mcp.xposed

import android.content.Context
import android.util.Log
import android.webkit.WebView
import dev.webinject.mcp.settings.Settings
import dev.webinject.mcp.store.CaptureStore
import java.io.BufferedReader
import java.io.InputStreamReader
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

/**
 * 注入执行器。
 *
 * ## 注入时机的真实约束
 *
 * 我们想把脚本「尽量早」注入，因为要 hook `fetch`/`XHR` —— 晚了就抓不到
 * 页面早期的请求。但「早」到什么程度是安全的？
 *
 * | 时机 | 能不能拿到 document | 会不会漏 early requests |
 * |---|---|---|
 * | `WebView` 构造完 | ❌ document 是 null | — |
 * | `onPageStarted` | ⚠️ 可能还在导航中 | 会漏一点 |
 * | `DOMContentLoaded` | ✅ | 会漏（页面自己的 JS 已跑） |
 * | `onPageFinished` | ✅ | 会漏很多 |
 *
 * 实测结论：`onPageStarted` + `evaluateJavascript` 是**唯一可行的折中**。
 * WebView 的 `evaluateJavascript` 是异步排队到 renderer，
 * 实际执行时 document 通常已就绪；而它又足够早，能赶在页面主 bundle 之前。
 *
 * ## 为什么每次导航都要重新注入
 *
 * `evaluateJavascript` 的内容**不会跨导航保留**。页面 A → 页面 B，
 * B 的 window 是全新的，必须重新注入。所以这是「每次 onPageStarted 都做」，
 * 而不是「每个 WebView 只做一次」。
 */
object Injector {

    private const val TAG = "WebInject/Injector"

    /**
     * 每个 WebView 最后一次注入的 URL。
     *
     * 用途：避免同一个 URL 被重复注入（`onPageStarted` 与 `loadUrl`
     * 两个 hook 可能对同一次导航各触发一次）。重复注入本身有幂等保护，
     * 但会白跑一次 evaluateJavascript，还多打一条日志。
     *
     * 用 WeakReference 是为了不阻止 WebView 被回收 —— 这是必须的，
     * 否则会泄漏整个 Activity。
     */
    private val lastInjected = ConcurrentHashMap<Int, Pair<WeakReference<WebView>, String>>()

    /** 缓存脚本内容，避免每次注入都读 assets。 */
    @Volatile
    private var scriptCache: String? = null

    /**
     * 注入脚本到指定 WebView。
     *
     * @param wv 目标 WebView。
     * @param url 当前导航的 URL（用于去重）。
     * @param packageName 宿主包名。
     * @param settings 配置读取器。
     */
    fun inject(
        wv: WebView,
        url: String,
        context: Context,
        packageName: String,
        settings: Settings,
    ) {
        try {
            // ⚠️ 每次注入前 reload 配置。
            // 宿主进程可能已经跑了几小时，用户在设置页改了开关，
            // 不 reload 就永远用旧值。
            settings.reload()

            if (!settings.injectEruda && !settings.captureEnabled) {
                return   // 两个功能都关了，什么都不做
            }

            // 去重：同一 WebView + 同一 URL 跳过
            val key = System.identityHashCode(wv)
            val prev = lastInjected[key]
            if (prev != null && prev.first.get() === wv && prev.second == url) {
                return
            }

            val script = buildScript(context, settings)
            if (script.isEmpty()) {
                return
            }

            wv.post {
                try {
                    // 用 evaluateJavascript 而不是 loadUrl("javascript:...")：
                    // 后者会返回 undefined 且无法拿到返回值，还会污染历史栈。
                    wv.evaluateJavascript(script, null)
                    lastInjected[key] = WeakReference(wv) to url
                    Log.d(TAG, "已注入 ($packageName) $url")
                } catch (t: Throwable) {
                    Log.w(TAG, "注入失败 ($packageName)", t)
                }
            }
        } catch (t: Throwable) {
            // 这里绝不能抛 —— 跑在宿主 UI 线程，抛了就崩宿主。
            Log.e(TAG, "inject 异常 ($packageName)", t)
        }
    }

    /**
     * 把配置替换进脚本模板。
     *
     * ## 为什么用字符串替换而不是 JSON.parse
     *
     * 脚本在 document_start 执行，此时可能还没有 `JSON`（极少数极端精简的
     * WebView 实现）。用字面量替换最稳，且不依赖运行时。
     */
    private fun buildScript(context: Context, settings: Settings): String {
        val tpl = scriptCache ?: loadTemplate(context).also { scriptCache = it }
        if (tpl.isEmpty()) return ""

        val cdn = settings.erudaCdn.replace("\\", "\\\\").replace("'", "\\'")
        return tpl
            .replace("__REV__", settings.injectRevision.toString())
            .replace("__ERUDA_CDN__", "'$cdn'")
            .replace("__INJECT_ERUDA__", settings.injectEruda.toString())
            .replace("__SHOW_FLOAT__", settings.showFloatingButton.toString())
            .replace("__CAPTURE_ENABLED__", settings.captureEnabled.toString())
    }

    private fun loadTemplate(context: Context): String = runCatching {
        context.assets.open("inject.js").use { input ->
            BufferedReader(InputStreamReader(input, Charsets.UTF_8)).readText()
        }
    }.getOrElse {
        Log.e(TAG, "读取 inject.js 失败", it)
        ""
    }

    /** 清掉某个 WebView 的注入记录（WebView 销毁时调）。 */
    fun forget(wv: WebView) {
        lastInjected.remove(System.identityHashCode(wv))
    }
}

/**
 * WebView 注册表 —— 让 MCP 侧能找到「当前活动的那个 WebView」。
 *
 * ## 这是整个模块最关键也最脆弱的一环
 *
 * MCP 服务跑在**模块自己的进程**里，而 WebView 活在**宿主进程**里。
 * 两个进程不共享内存，我们无法直接拿到宿主的 WebView 引用。
 *
 * 当前实现（[register]）只在**进程内**登记。这意味着：
 *
 * - 「模块 UI 里看不到宿主进程的 WebView 列表」—— 这是**已知限制**。
 * - MCP 的工具要真正操作页面，必须有一个跨进程通道。
 *
 * 跨进程方案有两条路，都不便宜：
 *
 * 1. **ContentProvider**：宿主进程把 WebView 包装成 Provider 的 call() 方法，
 *    模块进程通过 ContentResolver 调。要处理「WebView 只能在其创建线程操作」
 *    的约束 —— 意味着所有操作要 post 回主线程，再同步等结果。
 *
 * 2. **本地 Socket**：宿主进程起一个 LocalServerSocket，模块进程连。
 *    比 Provider 轻，但生命周期管理更麻烦（宿主要什么时候起服务？）。
 *
 * 当前版本先做**进程内**部分（模块自己的 UI 能看到自己进程的 WebView），
 * 跨进程桥留作 [RemoteBridge] 的接口，实现见后续迭代。
 */
object WebViewRegistry {

    private const val TAG = "WebInject/Registry"

    /** 当前进程内活跃的 WebView。 */
    private val entries = ConcurrentHashMap<Int, Entry>()

    data class Entry(
        val ref: WeakReference<WebView>,
        val packageName: String,
        val registeredAt: Long = System.currentTimeMillis(),
    )

    fun register(wv: WebView, packageName: String) {
        entries[System.identityHashCode(wv)] = Entry(WeakReference(wv), packageName)
        Log.d(TAG, "注册 WebView: $packageName (${entries.size} 个活跃)")
    }

    fun unregister(wv: WebView) {
        entries.remove(System.identityHashCode(wv))
    }

    /** 当前进程内活着的 WebView（已回收的被过滤掉）。 */
    fun alive(): List<Pair<WebView, String>> =
        entries.values.mapNotNull { e ->
            e.ref.get()?.let { it to e.packageName }
        }

    /** 清理已回收的条目。 */
    fun prune() {
        entries.entries.removeIf { it.value.ref.get() == null }
    }
}

/**
 * 跨进程桥的**接口占位**。
 *
 * ## 为什么现在只放接口
 *
 * 「让模块进程操作宿主进程的 WebView」需要一整套 IPC：
 * 消息序列化、WebView 线程亲和性处理、超时、宿主被杀后的清理。
 * 这不是几十行能写对的东西 —— 写一半的 IPC 比没有更危险
 * （表现为「偶尔能用，偶尔卡死」）。
 *
 * 所以这里明确留下接口与文档，而不是塞一段不可靠的实现。
 * 当前的 AI 能力边界是：**通过抓包数据 + 快照文件工作**，
 * 这两样都是落盘/内存可读的，不需要 IPC。
 */
interface RemoteBridge {
    /** 列出宿主进程里的 WebView。 */
    fun listWebViews(): List<RemoteWebViewInfo>

    /** 在宿主进程里对某个 WebView 执行快照。 */
    fun snapshot(handle: String): String?

    /** 在宿主进程里点击。 */
    fun click(handle: String, selector: String): Boolean
}

data class RemoteWebViewInfo(
    val handle: String,
    val packageName: String,
    val url: String,
    val title: String,
)