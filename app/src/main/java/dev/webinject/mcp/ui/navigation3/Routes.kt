package dev.webinject.mcp.ui.navigation3

import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import kotlinx.serialization.Serializable
import top.yukonga.miuix.kmp.nav.core.NavKey

/**
 * 二级页路由（NavDisplay 里 push 的目标）。
 *
 * 与模板一致：每个目标是 `NavKey`（data object/data class），
 * 可被 miuix-nav 保存/恢复 back stack。
 *
 * 一级页（主页 / 作用软件 / 功能 / 设置）不走这里，它们在 HorizontalPager 里。
 */
@Serializable
sealed interface Route : NavKey, Parcelable {

    /** 首页：初始路由，保证 back stack 非空。 */
    @Parcelize
    @Serializable
    data object Home : Route

    /** 布局检查：窗口选择 + View 树 + 详情。 */
    @Parcelize
    @Serializable
    data object Layout : Route

    /** 类浏览：Loader 列表 + 搜索 + 类结构。 */
    @Parcelize
    @Serializable
    data object ClassBrowse : Route

    /** Dex 工具：Loader 选择 + 方案 + dump 进度。 */
    @Parcelize
    @Serializable
    data object Dex : Route

    /** 内存浏览：Maps 列表 + 地址输入 + dump。 */
    @Parcelize
    @Serializable
    data object Memory : Route

    /** 资源工具：Assets 浏览 / 导出。 */
    @Parcelize
    @Serializable
    data object Resource : Route

    /** Dump Xml：把 APK 里的二进制 AXML 解成可读 XML。 */
    @Parcelize
    @Serializable
    data object DumpXml : Route

    /** 安全限制：FLAG_SECURE 窗口 + 清除。 */
    @Parcelize
    @Serializable
    data object Secure : Route

    /** 浏览器调试：WebView 列表 + JS 执行。 */
    @Parcelize
    @Serializable
    data object Browser : Route

    /** 抓包：请求列表 + 详情 + 筛选。 */
    @Parcelize
    @Serializable
    data object Capture : Route

    /** MCP 服务：开关 + 端点列表 + 连接指引。 */
    @Parcelize
    @Serializable
    data object Mcp : Route

    /** 关于：版本 + 作者 + 致谢。 */
    @Parcelize
    @Serializable
    data object About : Route
}