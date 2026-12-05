package dev.webinject.mcp.xposed

import android.content.Context
import android.webkit.JavascriptInterface
import dev.webinject.mcp.model.CaptureSource
import dev.webinject.mcp.model.CapturedRequest
import dev.webinject.mcp.store.CaptureStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 注入到 WebView 的 Java 对象 —— JS → Android 的数据入口。
 *
 * ## 安全约束（必须理解）
 *
 * `@JavascriptInterface` 暴露的方法是**页面 JS 可任意调用**的。
 * 也就是说：**任何**被注入页面的脚本（包括攻击者的 XSS）都能调 `post()`，
 * 往我们的抓包库里塞伪造记录。
 *
 * 这在本模块的语境下是可接受的 —— 模块本身就是「我在调试这个页面」的工具，
 * 页面能污染自己的抓包记录不构成新风险。但**绝不能**在这里暴露
 * 文件读写、命令执行之类的能力。
 *
 * 所以这个类只做一件事：接收字符串 → 解析 → 存入 [CaptureStore]。
 * 没有任何带副作用的方法。
 */
class CaptureBridge(
    private val packageName: String,
) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /**
     * JS 侧调用 `window.__WEBINJECT_BRIDGE__.post(jsonString)`。
     *
     * ⚠️ 方法名 `post` 必须与注入脚本里的 `CFG.bridgeName` 对应的一致，
     * 且**不能改名** —— JS 是按名字调用的，混淆了就断。
     */
    @JavascriptInterface
    fun post(message: String) {
        runCatching { handle(message) }
    }

    private fun handle(message: String) {
        val root = json.parseToJsonElement(message).jsonObject
        val type = root["t"]?.jsonPrimitive?.contentOrNull ?: return
        val data = root["d"]?.jsonObject ?: JsonObject(emptyMap())

        when (type) {
            "capture" -> storeCapture(data)
            "log" -> handleLog(data)
            // snapshot / click 等是同步调用（evaluateJavascript 回调），不走这里
            else -> Unit
        }
    }

    private fun storeCapture(d: JsonObject) {
        val req = CapturedRequest(
            timestamp = System.currentTimeMillis(),
            source = CaptureSource.Js,
            packageName = packageName,
            pageUrl = d.str("pageUrl"),
            pageTitle = d.str("pageTitle"),
            method = d.str("method").ifEmpty { "GET" }.uppercase(),
            url = d.str("url"),
            requestHeaders = d.strMap("requestHeaders"),
            requestBody = d.strOrNull("requestBody"),
            status = d.intOrNull("status"),
            statusText = d.strOrNull("statusText"),
            responseHeaders = d.strMap("responseHeaders"),
            responseBody = d.strOrNull("responseBody"),
            responseBodyBytes = d.intOrNull("responseBodyBytes") ?: 0,
            durationMs = d.longOrNull("durationMs"),
            error = d.strOrNull("error"),
            responseTruncated = d.boolOrNull("responseTruncated") ?: false,
        )
        if (req.url.isEmpty()) return
        CaptureStore.add(req)
    }

    private fun handleLog(d: JsonObject) {
        val level = d.str("level").ifEmpty { "info" }
        val msg = d.str("msg")
        if (msg.isEmpty()) return
        when (level) {
            "error" -> android.util.Log.e(TAG, msg)
            "warn" -> android.util.Log.w(TAG, msg)
            else -> android.util.Log.i(TAG, msg)
        }
    }

    private companion object {
        const val TAG = "WebInject/Bridge"
    }
}

// ── JsonObject 取值小工具 ────────────────────────────────────────
// 手写这些而不是引入更多依赖：只有几个方法，且要处理「字段存在但类型不对」的情况。

internal fun JsonObject.prim(key: String): kotlinx.serialization.json.JsonPrimitive? =
    (this[key] as? JsonPrimitive)

internal fun JsonObject.str(key: String): String =
    prim(key)?.contentOrNull ?: ""

internal fun JsonObject.strOrNull(key: String): String? =
    prim(key)?.contentOrNull

internal fun JsonObject.intOrNull(key: String): Int? =
    prim(key)?.contentOrNull?.toIntOrNull()

internal fun JsonObject.longOrNull(key: String): Long? =
    prim(key)?.contentOrNull?.toLongOrNull()

internal fun JsonObject.boolOrNull(key: String): Boolean? =
    prim(key)?.contentOrNull?.toBooleanStrictOrNull()

internal fun JsonObject.strMap(key: String): Map<String, String> {
    val o = this[key] as? JsonObject ?: return emptyMap()
    return o.entries.mapNotNull { (k, v) ->
        (v as? JsonPrimitive)?.contentOrNull?.let { k to it }
    }.toMap()
}

/** 构造回传给 JS 的 JSON（供 evaluateJavascript 使用）。 */
internal fun jsonString(vararg pairs: Pair<String, Any?>): String =
    buildJsonObject {
        pairs.forEach { (k, v) ->
            when (v) {
                null -> put(k, JsonPrimitive(""))
                is Boolean -> put(k, JsonPrimitive(v))
                is Number -> put(k, JsonPrimitive(v))
                else -> put(k, JsonPrimitive(v.toString()))
            }
        }
    }.toString()