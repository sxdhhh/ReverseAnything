package dev.webinject.mcp.ui

import androidx.compose.runtime.Stable

/**
 * UI 实现模式。
 *
 * 对齐 KernelSU-Style-UI-Kit 模板的三层结构：
 *  - 每个页面有 `Screen.kt`（顶层，按此模式分发）、`Miuix.kt`、`Material.kt`。
 *
 * 用户要求「完全 Miuix」：默认 [Miuix]，实际渲染都走 Miuix 实现。
 * [Material] 层保留文件与接口（模板要求三层齐全），实现委托给 Miuix，
 * 这样以后若要加 Material 变体，改动面只限那两个文件。
 */
@Stable
enum class UiMode {
    /** Miuix（KernelSU 风格，默认）。 */
    Miuix,

    /** Material3 风格（模板三层结构保留，实现委托 Miuix）。 */
    Material,
}