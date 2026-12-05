package dev.webinject.mcp.ui.screen.scope

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import dev.webinject.mcp.settings.Settings
import top.yukonga.miuix.kmp.blur.LayerBackdrop

/**
 * 作用软件页的 Material 层（模板三层结构之一）。
 *
 * 与 [HomeScreenMaterial] 同样的取舍：保留入口、委托 Miuix 实现。
 */
@Composable
fun ScopeScreenMaterial(
    settings: Settings,
    backdrop: LayerBackdrop?,
    barColor: Color,
    innerPadding: PaddingValues,
) = ScopeScreenMiuix(backdrop, barColor, innerPadding)

/** 作用软件页的 Miuix 实现入口（实际渲染）。 */
@Composable
fun ScopeScreenMiuix(
    backdrop: LayerBackdrop?,
    barColor: Color,
    innerPadding: PaddingValues,
) {
    ScopeScreen(backdrop, barColor, innerPadding)
}