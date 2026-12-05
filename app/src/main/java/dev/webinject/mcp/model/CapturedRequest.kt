package dev.webinject.mcp.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 一条被捕获的网络请求。
 *
 * ## 为什么字段全部设计成「可空 + 默认值」
 *
 * 我们的数据来源有两处，质量差别很大：
 *
 * 1. **JS 层**（页面内 hook `fetch` / `XMLHttpRequest`）—— 能拿到完整的
 *    请求体、响应体、耗时。这是主力。
 * 2. **Native 层**（hook `WebResourceRequest`）—— 只能拿到 URL、方法、
 *    头，**拿不到响应体**。它存在的意义是「兜底」：有些请求由 WebView
 *    内核自己发出（预加载、prefetch、Service Worker），JS 完全看不见。
 *
 * 同一请求可能被两层各记一次。所以 [source] 字段区分来源，
 * 上层做去重时按 `url + timestamp 邻近` 合并。
 *
 * @param id 单调递增，仅用于稳定排序与 MCP 游标。
 * @param timestamp 毫秒。JS 层用 `Date.now()`，native 层用 `System.currentTimeMillis()`。
 * @param pageUrl 发起请求的页面地址 —— 这是把请求归因到「哪个页面」的关键。
 * @param method HTTP 方法，已大写。
 * @param url 完整 URL（含 query）。
 * @param requestHeaders 请求头。**可能含敏感凭证**，导出时按需脱敏。
 * @param requestBody 请求体。二进制体用 `[binary N bytes]` 占位，不存原文。
 */
@Serializable
data class CapturedRequest(
    val id: Long = 0,
    val timestamp: Long = 0,
    val source: CaptureSource = CaptureSource.Js,
    val pageUrl: String = "",
    val pageTitle: String = "",
    val method: String = "GET",
    val url: String = "",
    val requestHeaders: Map<String, String> = emptyMap(),
    val requestBody: String? = null,
    val status: Int? = null,
    val statusText: String? = null,
    val responseHeaders: Map<String, String> = emptyMap(),
    val responseBody: String? = null,
    val responseBodyBytes: Int = 0,
    val durationMs: Long? = null,
    /**
     * 记录时的包名。
     *
     * 为什么需要：MCP 服务跑在**模块自己的进程**里，但抓到的数据来自
     * 各个宿主应用。没有包名就无法回答「这条请求是微信发的还是浏览器发的」。
     */
    val packageName: String = "",
    /** 失败原因（网络错误、超时、CORS 等）。成功为 null。 */
    val error: String? = null,
    /**
     * 响应体的截断标记。
     *
     * 大响应（如图片、视频分片、几 MB 的 JSON）全量保存会迅速吃满内存。
     * 超过 [MAX_BODY_CHARS] 时保留头部并置为 true —— 显式标出来，
     * 这样 AI 读到时不会误以为数据完整。
     */
    val responseTruncated: Boolean = false,
) {
    /** 便于 MCP 里做一行摘要。 */
    fun summary(): String =
        "${method.padEnd(6)} ${status ?: "---"} ${url.take(120)}" +
            (error?.let { "  [$it]" } ?: "")

    companion object {
        /**
         * 响应体保留上限。
         *
         * 256 KB 是个折中：足够装下绝大多数接口 JSON（含较长的列表响应），
         * 又不至于让 1000 条记录吃掉几百 MB。
         */
        const val MAX_BODY_CHARS = 256 * 1024
    }
}

/** 请求来源。 */
@Serializable
enum class CaptureSource {
    /** JS 层 hook 到（信息最全）。 */
    @SerialName("js")
    Js,

    /** Native 层 hook 到（只有请求头，无响应体）。 */
    @SerialName("native")
    Native,

    /** 由 WebView 的 `shouldInterceptRequest` 旁路捕获。 */
    @SerialName("intercept")
    Intercept,
}

/** 抓包快照的统计信息，给 MCP 的 `capture_stats` 用。 */
@Serializable
data class CaptureStats(
    val total: Int = 0,
    val bySource: Map<String, Int> = emptyMap(),
    val byMethod: Map<String, Int> = emptyMap(),
    val byStatusClass: Map<String, Int> = emptyMap(),
    val byPackage: Map<String, Int> = emptyMap(),
    val oldestTimestamp: Long? = null,
    val newestTimestamp: Long? = null,
    val totalBodyBytes: Long = 0,
)