package dev.webinject.mcp.ui.screen.tools

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import dev.webinject.mcp.settings.Settings
import top.yukonga.miuix.kmp.blur.LayerBackdrop

/**
 * 功能页的 Material 层（模板三层结构之一）。
 *
 * 保留入口、委托 Miuix 实现，理由同 [HomeScreenMaterial]。
 */
@Composable
fun ToolsScreenMaterial(
    settings: Settings,
    backdrop: LayerBackdrop?,
    barColor: Color,
    innerPadding: PaddingValues,
) = ToolsScreenMiuix(backdrop, barColor, innerPadding)

/** 功能页的 Miuix 实现入口（实际渲染）。 */
@Composable
fun ToolsScreenMiuix(
    backdrop: LayerBackdrop?,
    barColor: Color,
    innerPadding: PaddingValues,
) {
    ToolsScreen(backdrop, barColor, innerPadding)
}