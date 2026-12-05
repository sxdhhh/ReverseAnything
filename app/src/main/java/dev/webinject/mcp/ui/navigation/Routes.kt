package dev.webinject.mcp.ui.navigation

import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import kotlinx.serialization.Serializable
import top.yukonga.miuix.kmp.nav.core.NavKey

/**
 * 类型安全的路由。
 *
 * 每个目的地是一个 `NavKey`（data object / data class），可保存/恢复到
 * 返回栈里。对齐 KernelSU-Style-UI-Kit 的 `Routes.kt` 写法。
 *
 * ## 结构
 *
 * 一级页（底部 4 个 tab，在 Pager 内）：
 *  - [Main] 是容器；[Home] / [Scope] / [Tools] / [Settings] 是 Pager 的 4 页。
 *
 * 二级页（NavDisplay 推入，带返回键）：
 *  - 逆向能力页：[Layout] [ClassBrowse] [Dex] [Memory] [Resource] [Security]
 *  - 业务页：[Browser] [Capture] [Mcp]
 *  - [About]
 */
@Serializable
sealed interface Route : NavKey, Parcelable {

    /** 主容器（承载底部 tab 的 Pager）。 */
    @Parcelize
    @Serializable
    data object Main : Route

    // ── 一级页（tab） ──

    /** 主页：状态总览。 */
    @Parcelize
    @Serializable
    data object Home : Route

    /** 作用软件：应用列表 + 作用域开关。 */
    @Parcelize
    @Serializable
    data object Scope : Route

    /** 功能：18 项逆向能力入口。 */
    @Parcelize
    @Serializable
    data object Tools : Route

    /** 设置。 */
    @Parcelize
    @Serializable
    data object Settings : Route

    // ── 二级页 ──

    /** 布局检查：View 树 + 详情。 */
    @Parcelize
    @Serializable
    data object Layout : Route

    /** 类浏览：ClassLoader + 搜索 + 类结构。 */
    @Parcelize
    @Serializable
    data object ClassBrowse : Route

    /** Dex 工具：dump 方案与进度。 */
    @Parcelize
    @Serializable
    data object Dex : Route

    /** 内存浏览：Maps + dump。 */
    @Parcelize
    @Serializable
    data object Memory : Route

    /** 资源工具：Xml / Asset。 */
    @Parcelize
    @Serializable
    data object Resource : Route

    /** 安全限制：FLAG_SECURE 窗口。 */
    @Parcelize
    @Serializable
    data object Security : Route

    /** 浏览器调试：WebView 列表 + JS 执行。 */
    @Parcelize
    @Serializable
    data object Browser : Route

    /** 抓包：请求列表 + 详情。 */
    @Parcelize
    @Serializable
    data object Capture : Route

    /** MCP 服务：开关 + 端点。 */
    @Parcelize
    @Serializable
    data object Mcp : Route

    /** 关于。 */
    @Parcelize
    @Serializable
    data object About : Route
}