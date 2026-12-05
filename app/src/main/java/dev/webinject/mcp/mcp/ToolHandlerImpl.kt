package dev.webinject.mcp.mcp

import android.content.Context
import android.util.Log
import dev.webinject.mcp.model.PageSnapshot
import dev.webinject.mcp.model.ScriptSource
import dev.webinject.mcp.store.CaptureStore
import dev.webinject.mcp.xposed.WebViewRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * MCP 工具执行器 —— 把 AI 的工具调用转成真实动作。
 *
 * ## 「获取网页全部信息」是怎么做到的
 *
 * 关键点：**这些能力都在宿主进程里执行**，MCP 服务只是发起方。
 *
 * ```
 * AI → MCP 服务（模块进程）
 *        │  写请求文件到 bridge/
 *        ▼
 *      宿主进程（有 WebView）
 *        │  读请求 → evaluateJavascript("__ewi.snapshot()")
 *        ▼
 *      页面 JS（inject.js 注入的 __ewi）
 *        │  返回 JSON
 *        ▼
 *      宿主写结果文件 → MCP 服务读到 → 回给 AI
 * ```
 *
 * 但当前版本的 MCP 跑在模块进程，无法直接操作宿主进程的 WebView。
 *
 * ## 所以当前的实际能力边界（诚实说明）
 *
 * | 工具 | 当前能否工作 |
 * |---|---|
 * | `capture_list` / `capture_detail` / `capture_stats` | ✅ 读本进程 CaptureStore |
 * | `page_snapshot` / `page_click` / `page_fill` / `page_scroll` | ⚠️ 需要宿主进程配合 |
 * | `page_script` | ⚠️ 同上 |
 * | `screen_capture` | ⚠️ 同上 |
 *
 * 这个类里 page_* 的实现走 [WebViewRegistry]，而它是**进程内**注册表。
 * 也就是说：如果用户在**宿主进程内**的面板里触发 MCP，就能工作；
 * 从模块进程的 MCP 端口触发，拿不到宿主的 WebView。
 *
 * 这是「跨进程桥」缺失导致的，不是 bug。要补齐需要 IPC，
 * 见 [WebViewRegistry] 的说明与 [RemoteBridge] 接口。
 *
 * 所以这里的实现策略是：**能做的做对，做不到的明确告诉 AI 原因**，
 * 而不是返回空数据让它以为「页面没有内容」。
 */
class ToolHandlerImpl(
    private val context: Context,
) : ToolHandler {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** 逆向工具执行器（24 个 li_ 工具）。懒加载，模块进程里也能安全构造。 */
    private val inspectHandler by lazy { InspectToolHandler(context) }

    override fun call(name: String, args: JsonObject): Pair<Boolean, JsonElement> {
        // ── 逆向工具（li_ 前缀）统一转发 ──
        //
        // 24 个逆向工具的执行放在 InspectToolHandler（485 行），
        // 这里只做前缀分派，避免本文件继续膨胀。
        if (name.startsWith("li_")) {
            return inspectHandler.call(name, args)
        }
        return when (name) {
            "capture_list" -> captureList(args)
            "capture_detail" -> captureDetail(args)
            "capture_stats" -> captureStats()
            "capture_clear" -> captureClear()
            "page_snapshot" -> pageSnapshot(args)
            "page_click" -> pageClick(args)
            "page_fill" -> pageFill(args)
            "page_scroll" -> pageScroll(args)
            "page_script" -> pageScript(args)
            "screen_capture" -> screenCapture(args)
            else -> false to err("未知工具：$name")
        }
    }

    // ── 抓包 ────────────────────────────────────────────────────

    private fun captureList(args: JsonObject): Pair<Boolean, JsonElement> {
        val limit = (args["limit"]?.jsonInt() ?: 50).coerceIn(1, 200)
        val afterId = args["afterId"]?.jsonLong() ?: 0L

        // 有 afterId 走增量，否则走过滤
        val list = if (afterId > 0) {
            CaptureStore.since(afterId, limit)
        } else {
            CaptureStore.search(
                urlContains = args["urlContains"]?.jsonStr(),
                method = args["method"]?.jsonStr(),
                packageName = args["packageName"]?.jsonStr(),
                onlyErrors = args["onlyErrors"]?.jsonBool() ?: false,
                limit = limit,
            )
        }

        val arr = buildJsonArray {
            list.forEach { r ->
                add(
                    buildJsonObject {
                        put("id", r.id)
                        put("method", r.method)
                        put("url", r.url)
                        put("status", (r.status?.let { JsonPrimitive(it) } ?: JsonNull) as JsonElement)
                        put("source", r.source.name.lowercase())
                        put("packageName", r.packageName)
                        put("pageUrl", r.pageUrl)
                        put("durationMs", (r.durationMs?.let { JsonPrimitive(it) } ?: JsonNull) as JsonElement)
                        put("bodyBytes", r.responseBodyBytes)
                        put("truncated", r.responseTruncated)
                        put("error", (r.error?.let { JsonPrimitive(it) } ?: JsonNull) as JsonElement)
                    },
                )
            }
        }
        return true to buildJsonObject {
            put("count", list.size)
            put("hasMore", list.size >= limit)
            put("nextAfterId", list.maxOfOrNull { it.id } ?: afterId)
            put("items", arr)
        }
    }

    private fun captureDetail(args: JsonObject): Pair<Boolean, JsonElement> {
        val id = args["id"]?.jsonLong() ?: return false to err("缺少 id")
        val includeBodies = args["includeBodies"]?.jsonBool() ?: true
        val r = CaptureStore.byId(id) ?: return false to err("找不到 id=$id 的记录")

        return true to buildJsonObject {
            put("id", r.id)
            put("timestamp", r.timestamp)
            put("source", r.source.name.lowercase())
            put("packageName", r.packageName)
            put("method", r.method)
            put("url", r.url)
            put("status", (r.status?.let { JsonPrimitive(it) } ?: JsonNull) as JsonElement)
            put("statusText", (r.statusText?.let { JsonPrimitive(it) } ?: JsonNull) as JsonElement)
            put("durationMs", (r.durationMs?.let { JsonPrimitive(it) } ?: JsonNull) as JsonElement)
            put("pageUrl", r.pageUrl)
            put("pageTitle", r.pageTitle)
            put("error", (r.error?.let { JsonPrimitive(it) } ?: JsonNull) as JsonElement)
            put("requestHeaders", toJsonObj(r.requestHeaders))
            put("responseHeaders", toJsonObj(r.responseHeaders))
            if (includeBodies) {
                put("requestBody", (r.requestBody?.let { JsonPrimitive(it) } ?: JsonNull) as JsonElement)
                put("responseBody", (r.responseBody?.let { JsonPrimitive(it) } ?: JsonNull) as JsonElement)
                put("responseTruncated", r.responseTruncated)
                put("responseBodyBytes", r.responseBodyBytes)
            }
        }
    }

    private fun captureStats(): Pair<Boolean, JsonElement> {
        val s = CaptureStore.stats()
        return true to buildJsonObject {
            put("total", s.total)
            put("bySource", toJsonObj(s.bySource))
            put("byMethod", toJsonObj(s.byMethod))
            put("byStatusClass", toJsonObj(s.byStatusClass))
            put("byPackage", toJsonObj(s.byPackage))
            put("oldestTimestamp", (s.oldestTimestamp?.let { JsonPrimitive(it) } ?: JsonNull) as JsonElement)
            put("newestTimestamp", (s.newestTimestamp?.let { JsonPrimitive(it) } ?: JsonNull) as JsonElement)
            put("totalBodyBytes", s.totalBodyBytes)
        }
    }

    private fun captureClear(): Pair<Boolean, JsonElement> {
        CaptureStore.clear()
        return true to buildJsonObject { put("ok", true); put("message", "内存记录已清空") }
    }

    // ── 页面 ────────────────────────────────────────────────────

    /**
     * 取页面快照。
     *
     * 两条路：
     * 1. 进程内有 WebView（模块进程内的面板）→ 直接 evaluateJavascript
     * 2. 没有 → 读 bridge 目录里最近的快照文件（宿主进程写的）
     */
    private fun pageSnapshot(args: JsonObject): Pair<Boolean, JsonElement> {
        val includeHtml = args["includeHtml"]?.jsonBool() ?: false
        val includeResources = args["includeResources"]?.jsonBool() ?: true
        val maxInteractive = (args["maxInteractive"]?.jsonInt() ?: 100).coerceIn(1, 400)

        val wv = WebViewRegistry.alive().firstOrNull()
        if (wv == null) {
            // 进程内没有 WebView —— 试读宿主写的快照文件
            val cached = PageStore.readLatestSnapshot(context)
                ?: return false to err(
                    "当前进程里没有活动 WebView，也没有宿主写来的快照。\n" +
                        "可能原因：\n" +
                        "1. 宿主应用未打开网页\n" +
                        "2. 模块未在 LSPosed 里勾选该应用\n" +
                        "3. 注入脚本未生效（看 LSPosed 日志）",
                )
            return true to snapshotToJson(cached, includeHtml, includeResources, maxInteractive, fromFile = true)
        }

        // 有 WebView：同步等待 JS 返回
        val result = evaluateSync(wv.first, "__ewi.snapshot()", timeoutMs = 8000)
            ?: return false to err("页面脚本无响应（超时 8s）。页面可能不支持注入，或正在跳转。")

        val snap = runCatching {
            json.decodeFromString(PageSnapshot.serializer(), result)
        }.getOrElse {
            return false to err("快照解析失败：${it.message}")
        }

        PageStore.cacheSnapshot(snap)
        return true to snapshotToJson(snap, includeHtml, includeResources, maxInteractive, fromFile = false)
    }

    private fun snapshotToJson(
        snap: PageSnapshot,
        includeHtml: Boolean,
        includeResources: Boolean,
        maxInteractive: Int,
        fromFile: Boolean,
    ): JsonElement = buildJsonObject {
        put("url", snap.url)
        put("title", snap.title)
        put("timestamp", snap.timestamp)
        put("packageName", snap.packageName)
        put("textarea", JsonNull)  // 占位，避免与 text 混淆
        put("text", snap.text)
        if (includeHtml) {
            put("html", snap.html)
            put("htmlTruncated", snap.htmlTruncated)
        } else {
            put("htmlOmitted", true)
            put("htmlHint", "设 includeHtml=true 获取完整 DOM（可能很大）")
        }
        put("viewportWidth", snap.viewportWidth)
        put("viewportHeight", snap.viewportHeight)
        put("scrollX", snap.scrollX)
        put("scrollY", snap.scrollY)
        put("scrollHeight", snap.scrollHeight)
        put("canScrollMore", snap.scrollY + snap.viewportHeight < snap.scrollHeight)

        if (includeResources) {
            putJsonArray("scripts") {
                snap.scripts.forEach { r ->
                    add(
                        buildJsonObject {
                            put("url", r.url)
                            put("size", r.size)
                            put("crossOrigin", r.crossOrigin)
                            put("failed", r.failed)
                        },
                    )
                }
            }
            putJsonArray("resources") {
                snap.resources.forEach { r ->
                    add(
                        buildJsonObject {
                            put("url", r.url)
                            put("kind", r.kind)
                            put("crossOrigin", r.crossOrigin)
                            put("failed", r.failed)
                        },
                    )
                }
            }
        }

        putJsonArray("interactive") {
            snap.interactive.take(maxInteractive).forEach { e ->
                add(
                    buildJsonObject {
                        put("selector", e.selector)
                        put("text", e.text)
                        put("tag", e.tag)
                        put("type", e.type)
                        put("visible", e.visible)
                        put("disabled", e.disabled)
                        put("value", (e.value?.let { JsonPrimitive(it) } ?: JsonNull) as JsonElement)
                        putJsonObject("rect") {
                            put("x", e.rect.x.toDouble())
                            put("y", e.rect.y.toDouble())
                            put("width", e.rect.width.toDouble())
                            put("height", e.rect.height.toDouble())
                            put("centerX", e.rect.centerX.toDouble())
                            put("centerY", e.rect.centerY.toDouble())
                        }
                    },
                )
            }
        }
        put("interactiveTotal", snap.interactive.size)
        put("source", if (fromFile) "bridge_file" else "live_webview")
        snap.screenshot?.let { put("screenshot", it) }
    }

    private fun pageClick(args: JsonObject): Pair<Boolean, JsonElement> {
        val selector = args["selector"]?.jsonStr() ?: return false to err("缺少 selector")
        val waitAfter = (args["waitAfter"]?.jsonInt() ?: 1500).coerceIn(0, 10_000)

        val wv = WebViewRegistry.alive().firstOrNull()
            ?: return false to err("当前进程里没有活动 WebView，无法点击")

        val script = """
            __ewi.click(${JsonPrimitive(selector).toString()}).then(r => r)
        """.trimIndent()

        val raw = evaluateSync(wv.first, script, timeoutMs = 8000)
            ?: return false to err("点击脚本无响应")

        val res = runCatching { json.parseToJsonElement(unquote(raw)).jsonObject }.getOrNull()
            ?: return false to err("点击结果解析失败：$raw")

        val ok = (res["ok"] as? JsonPrimitive)?.contentOrNull == "true"
        if (waitAfter > 0) {
            runCatching {
                evaluateSync(wv.first, "__ewi.waitStable($waitAfter)", waitAfter + 3000L)
            }
        }
        return ok to buildJsonObject {
            put("ok", ok)
            res["error"]?.let { put("error", it) }
            res["tag"]?.let { put("tag", it) }
            res["text"]?.let { put("text", it) }
            put("waitedMs", waitAfter)
        }
    }

    private fun pageFill(args: JsonObject): Pair<Boolean, JsonElement> {
        val selector = args["selector"]?.jsonStr() ?: return false to err("缺少 selector")
        val value = args["value"]?.jsonStr() ?: return false to err("缺少 value")

        val wv = WebViewRegistry.alive().firstOrNull()
            ?: return false to err("当前进程里没有活动 WebView，无法填值")

        val script = "__ewi.setValue(" +
            "${JsonPrimitive(selector).toString()}, " +
            "${JsonPrimitive(value).toString()})"
        val raw = evaluateSync(wv.first, script, timeoutMs = 5000)
            ?: return false to err("填值脚本无响应")

        val res = runCatching { json.parseToJsonElement(unquote(raw)).jsonObject }.getOrNull()
            ?: return false to err("结果解析失败：$raw")
        val ok = (res["ok"] as? JsonPrimitive)?.contentOrNull == "true"
        return ok to buildJsonObject {
            put("ok", ok)
            res["error"]?.let { put("error", it) }
            put("filledValue", value)
        }
    }

    private fun pageScroll(args: JsonObject): Pair<Boolean, JsonElement> {
        val x = args["x"]?.jsonInt() ?: 0
        val y = args["y"]?.jsonInt() ?: 0
        val toBottom = args["toBottom"]?.jsonBool() ?: false

        val wv = WebViewRegistry.alive().firstOrNull()
            ?: return false to err("当前进程里没有活动 WebView，无法滚动")

        val script = if (toBottom) {
            "__ewi.scroll(0, document.body.scrollHeight)"
        } else {
            "__ewi.scroll($x, $y)"
        }
        val raw = evaluateSync(wv.first, script, timeoutMs = 5000)
            ?: return false to err("滚动脚本无响应")

        val res = runCatching { json.parseToJsonElement(unquote(raw)).jsonObject }.getOrNull()
        return true to (res ?: buildJsonObject { put("ok", true) })
    }

    private fun pageScript(args: JsonObject): Pair<Boolean, JsonElement> {
        val url = args["url"]?.jsonStr() ?: return false to err("缺少 url")
        val maxChars = (args["maxChars"]?.jsonInt() ?: 200_000).coerceIn(1000, 2_000_000)

        val wv = WebViewRegistry.alive().firstOrNull()
            ?: return false to err("当前进程里没有活动 WebView，无法取 JS 源码")

        val script = "__ewi.scriptSource(${JsonPrimitive(url).toString()})"
        val raw = evaluateSync(wv.first, script, timeoutMs = 15_000)
            ?: return false to err("取源码超时（15s）。大文件或慢网络可能超时，可重试。")

        val src = runCatching {
            json.decodeFromString(ScriptSource.serializer(), unquote(raw))
        }.getOrNull() ?: return false to err("源码解析失败")

        return true to buildJsonObject {
            put("url", src.url)
            put("bytes", src.bytes)
            put("truncated", src.truncated || src.source.length > maxChars)
            put("source", src.source.take(maxChars))
        }
    }

    private fun screenCapture(args: JsonObject): Pair<Boolean, JsonElement> {
        val fullPage = args["fullPage"]?.jsonBool() ?: false
        val wv = WebViewRegistry.alive().firstOrNull()
            ?: return false to err("当前进程里没有活动 WebView，无法截图")

        // WebView 自带 draw() 到 Bitmap —— 不需要 MediaProjection 权限
        val result = AtomicReference<String?>()
        val latch = CountDownLatch(1)

        wv.first.post {
            runCatching {
                val webView = wv.first
                val width = webView.width
                val height = if (fullPage) {
                    // 整页高度：用 contentHeight（WebView 内部记录）
                    (webView.contentHeight * webView.scale).toInt().coerceAtMost(20000)
                } else {
                    webView.height
                }
                if (width <= 0 || height <= 0) {
                    result.set("__ERR__WebView 尺寸为 0（可能未显示）")
                    return@post
                }

                val bmp = android.graphics.Bitmap.createBitmap(
                    width, height, android.graphics.Bitmap.Config.ARGB_8888,
                )
                val canvas = android.graphics.Canvas(bmp)
                // 整页时先滚到顶再画
                if (fullPage) webView.scrollTo(0, 0)
                webView.draw(canvas)

                val bos = java.io.ByteArrayOutputStream()
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, bos)
                val bytes = bos.toByteArray()
                bmp.recycle()

                val shot = PageStore.writeScreenshot(
                    context, bytes, webView.url ?: "",
                )
                result.set(
                    if (shot != null) {
                        "{\"ok\":true,\"path\":\"${shot.path}\",\"width\":$width," +
                            "\"height\":$height,\"bytes\":${shot.bytes}}"
                    } else {
                        "__ERR__写文件失败"
                    },
                )
            }.onFailure {
                result.set("__ERR__${it.message}")
            }
            latch.countDown()
        }

        if (!latch.await(10, TimeUnit.SECONDS)) {
            return false to err("截图超时")
        }

        val r = result.get() ?: return false to err("截图失败（无结果）")
        if (r.startsWith("__ERR__")) return false to err(r.removePrefix("__ERR__"))

        return true to (runCatching { json.parseToJsonElement(r) }.getOrNull() ?: JsonNull)
    }

    // ── 同步执行 JS ─────────────────────────────────────────────

    /**
     * 同步执行 JS 并等结果。
     *
     * ## 为什么用 CountDownLatch 而不是协程
     *
     * `evaluateJavascript` 的回调在**主线程**。而 MCP 的调用发生在
     * HTTP 线程（已经有 8 个的线程池）。
     *
     * 如果用协程 + `suspendCancellableCoroutine`，需要把整个 ToolHandler
     * 改成 suspend，牵动面很大。用 latch 简单直接：
     *
     * - HTTP 线程阻塞等待（它有 8 个，不慌）
     * - 主线程回调里 countDown
     *
     * 超时保护必须有 —— 页面可能卡死（无限循环 JS），
     * 不设超时会让一个线程永久挂着。
     */
    private fun evaluateSync(
        wv: android.webkit.WebView,
        script: String,
        timeoutMs: Long,
    ): String? {
        val result = AtomicReference<String?>()
        val latch = CountDownLatch(1)

        wv.post {
            runCatching {
                wv.evaluateJavascript(script) { value ->
                    result.set(value)
                    latch.countDown()
                }
            }.onFailure {
                Log.w(TAG, "evaluateJavascript 失败", it)
                latch.countDown()
            }
        }

        return if (latch.await(timeoutMs, TimeUnit.MILLISECONDS)) result.get() else null
    }

    /**
     * 去掉 evaluateJavascript 返回值的 JSON 字符串引号与转义。
     *
     * `evaluateJavascript(script) { v -> }` 的 `v` 是**被 JSON 编码过的**：
     * 如果脚本返回 `{"a":1}`（字符串），回调拿到的是 `"{\"a\":1}"`（带引号的字符串）。
     *
     * 所以要先 JSON 解码一次，才能得到脚本真正返回的内容。
     */
    private fun unquote(raw: String): String = runCatching {
        json.parseToJsonElement(raw).let { el ->
            if (el is JsonPrimitive && el.isString) el.content else raw
        }
    }.getOrDefault(raw)

    // ── 小工具 ──────────────────────────────────────────────────

    private fun err(msg: String): JsonElement = buildJsonObject { put("error", msg) }

    /**
     * Map 转 JsonObject。
     *
     * ## 为什么用 `Map<String, *>` 而不是两个重载
     *
     * 我最初写了 `Map<String,String>` 和 `Map<String,Int>` 两个重载，
     * 编译直接失败（2026-12-06 CI 实测）：
     *
     * ```
     * Platform declaration clash: The following declarations have the same
     * JVM signature (toJsonObj(Ljava/util/Map;)Lkotlinx/serialization/json/JsonObject;)
     * ```
     *
     * 原因是 **JVM 泛型擦除**：两个重载擦除后都是 `toJsonObj(Map)`，
     * 签名完全相同。Kotlin 层面看着是两个函数，字节码层面是一个。
     *
     * 解法：用一个 `Map<String, *>` 版本，内部按运行时类型分派。
     * 这样既能处理 String 也能处理 Int/Long/Boolean。
     */
    private fun toJsonObj(map: Map<String, *>): JsonObject = JsonObject(
        map.mapValues { (_, v) ->
            when (v) {
                null -> JsonNull
                is JsonElement -> v
                is String -> JsonPrimitive(v)
                is Number -> JsonPrimitive(v)
                is Boolean -> JsonPrimitive(v)
                else -> JsonPrimitive(v.toString())
            }
        },
    )

    private fun JsonElement.jsonStr(): String? = (this as? JsonPrimitive)?.contentOrNull
    private fun JsonElement.jsonInt(): Int? = (this as? JsonPrimitive)?.intOrNull
    private fun JsonElement.jsonLong(): Long? = (this as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
    private fun JsonElement.jsonBool(): Boolean? =
        (this as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()

    companion object {
        private const val TAG = "WebInject/Tools"
    }
}