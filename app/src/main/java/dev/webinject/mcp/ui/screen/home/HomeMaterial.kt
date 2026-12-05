package dev.webinject.mcp.ui.screen.home

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import dev.webinject.mcp.settings.Settings
import top.yukonga.miuix.kmp.blur.LayerBackdrop

/**
 * 主页的 Material 层（模板三层结构之一）。
 *
 * 用户要求「完全 Miuix」，所以这里**保留文件与函数入口**（模板要求三层齐全），
 * 实现直接委托给 [HomeScreenMiuix]，不另写一套 Material3 版 —— 既避免维护两套，
 * 也避免混入 Material3（用户明令禁止）。
 *
 * 若将来确需 Material 变体，改动面仅限本文件。
 */
@Composable
fun HomeScreenMaterial(
    settings: Settings,
    backdrop: LayerBackdrop?,
    barColor: Color,
    innerPadding: PaddingValues,
) = HomeScreenMiuix(backdrop, barColor, innerPadding)

/** 主页的 Miuix 实现入口（实际渲染）。 */
@Composable
fun HomeScreenMiuix(
    backdrop: LayerBackdrop?,
    barColor: Color,
    innerPadding: PaddingValues,
) {
    HomeScreen(backdrop, barColor, innerPadding)
}