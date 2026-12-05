package dev.webinject.mcp.ui.screen.settings

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import dev.webinject.mcp.settings.Settings
import top.yukonga.miuix.kmp.blur.LayerBackdrop

/**
 * 设置页的 Material 层（模板三层结构之一）。
 *
 * 保留入口、委托 Miuix 实现，理由同 [HomeScreenMaterial]。
 */
@Composable
fun SettingsScreenMaterial(
    settings: Settings,
    backdrop: LayerBackdrop?,
    barColor: Color,
    innerPadding: PaddingValues,
    onSettingsChanged: () -> Unit,
) = SettingsScreenMiuix(settings, backdrop, barColor, innerPadding, onSettingsChanged)

/** 设置页的 Miuix 实现入口（实际渲染）。 */
@Composable
fun SettingsScreenMiuix(
    settings: Settings,
    backdrop: LayerBackdrop?,
    barColor: Color,
    innerPadding: PaddingValues,
    onSettingsChanged: () -> Unit,
) {
    SettingsScreen(settings, backdrop, barColor, innerPadding, onSettingsChanged)
}