package dev.webinject.mcp.model

import kotlinx.serialization.Serializable

/**
 * 一个网页的完整快照 —— 让 AI「看见」页面。
 *
 * ## 为什么不能只给 URL
 *
 * AI 拿到 `https://example.com` 之后能做什么？最多自己去请求一遍。
 * 但那拿不到三样东西：
 *
 * 1. **渲染后的 DOM** —— 页面是 SPA，服务端返回的 HTML 是个空壳，
 *    真实内容由 JS 生成。只抓 HTTP 响应会得到 `<div id="app"></div>`。
 * 2. **运行时状态** —— 用户填了什么、点了哪个 tab、modal 是否打开。
 * 3. **同源约束** —— AI 从外部请求会缺 cookie、缺 referer，拿到登录页。
 *
 * 所以快照必须**从页面内部取**，取完通过 bridge 回传。
 *
 * @param id 快照编号，MCP 用它引用「刚刚看的那一页」。
 * @param url 当前地址（可能被 `history.pushState` 改过，所以不等于 sourceUrl）。
 * @param html 完整 DOM 序列化（`document.documentElement.outerHTML`）。
 * @param text 可见文本（`innerText`），比 HTML 省 token，AI 优先看这个。
 * @param scripts 页面加载的 JS 资源列表。只给 URL 与大小，不给源码 ——
 *   源码体积太大，需要时用 `page_script_source` 单独按 URL 取。
 * @param resources 图片/样式/字体等资源清单，供 AI 决定是否截图查看。
 * @param viewport 视口尺寸，用于把「点击坐标」换算成设备像素。
 */
@Serializable
data class PageSnapshot(
    val id: Long = 0,
    val timestamp: Long = 0,
    val packageName: String = "",
    /** 快照时的地址栏内容。 */
    val url: String = "",
    val title: String = "",
    /** 完整 DOM。可能很大，超过 [MAX_HTML_CHARS] 时截断并置 [htmlTruncated]。 */
    val html: String = "",
    val htmlTruncated: Boolean = false,
    /** 可见文本。AI 读页面内容优先用这个。 */
    val text: String = "",
    /** JS 资源。 */
    val scripts: List<PageResource> = emptyList(),
    /** 其它资源（图片、样式、字体）。 */
    val resources: List<PageResource> = emptyList(),
    val viewportWidth: Int = 0,
    val viewportHeight: Int = 0,
    /** 页面滚动位置。 */
    val scrollX: Int = 0,
    val scrollY: Int = 0,
    /** 文档总高度（用于判断能否继续滚动）。 */
    val scrollHeight: Int = 0,
    /** 页面里可交互元素的摘要，AI 据此决定点哪里。 */
    val interactive: List<InteractiveElement> = emptyList(),
    /** 截图文件名（在 PageStore 的截图目录里）。null = 没截。 */
    val screenshot: String? = null,
) {
    companion object {
        /**
         * HTML 保留上限。
         *
         * 现代页面动辄 1–5 MB。全量传给 AI 会直接撑爆上下文。
         * 3 MB 足够覆盖绝大多数页面，超出的通常是内联的 base64 图片 ——
         * 那些对理解结构毫无用处。
         */
        const val MAX_HTML_CHARS = 3 * 1024 * 1024

        /** 可见文本上限：文本更值钱，给到 512 KB。 */
        const val MAX_TEXT_CHARS = 512 * 1024
    }
}

/** 页面里的一个资源。 */
@Serializable
data class PageResource(
    val url: String = "",
    /** `script` / `img` / `link` / `font` / `iframe`。 */
    val kind: String = "",
    /** 传输大小（字节）。未知为 0。 */
    val size: Int = 0,
    /** 是否跨域。 */
    val crossOrigin: Boolean = false,
    /** 加载失败的资源也列出来 —— 404 的 JS 往往是页面故障的原因。 */
    val failed: Boolean = false,
)

/**
 * 页面里的可交互元素。
 *
 * ## 为什么要在快照里带这个
 *
 * 如果只给 AI 一份 HTML，它要自己解析出「哪些能点」—— 那要跑一遍
 * DOM 查询、算可见性、算盒子尺寸。让页面自己算好传过来，AI 直接
 * 选一个 [selector] 就能点。
 *
 * @param selector 唯一 CSS 选择器。注入脚本会为每个元素生成
 *   稳定的 `data-ewi-id` 属性，selector 形如 `[data-ewi-id="12"]`。
 * @param text 元素文本（按钮标题、链接文字），最多 100 字。
 * @param tag 标签名（小写）。
 * @param type `button` / `link` / `input` / `select` / `textarea` / `other`。
 * @param rect 元素在视口中的位置与尺寸（CSS 像素）。
 * @param visible 是否在视口内可见（不可见的点不到）。
 */
@Serializable
data class InteractiveElement(
    val selector: String = "",
    val text: String = "",
    val tag: String = "",
    val type: String = "other",
    val rect: ElementRect = ElementRect(),
    val visible: Boolean = true,
    /** 表单元素的当前值。 */
    val value: String? = null,
    /** 是否被禁用。 */
    val disabled: Boolean = false,
)

@Serializable
data class ElementRect(
    val x: Float = 0f,
    val y: Float = 0f,
    val width: Float = 0f,
    val height: Float = 0f,
) {
    /** 中心点 —— 点击就点这里。 */
    val centerX: Float get() = x + width / 2f
    val centerY: Float get() = y + height / 2f
}

/** 一段 JS 源码（按需单独取，不放进快照）。 */
@Serializable
data class ScriptSource(
    val url: String = "",
    val source: String = "",
    val truncated: Boolean = false,
    val bytes: Int = 0,
)

/** 一张网页截图。 */
@Serializable
data class PageScreenshot(
    /** 文件名，相对截图目录。 */
    val fileName: String = "",
    /** 图片的绝对路径，给用户/外部程序用。 */
    val path: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val bytes: Int = 0,
    val timestamp: Long = 0,
    val url: String = "",
    /** PNG / JPEG。 */
    val format: String = "png",
)