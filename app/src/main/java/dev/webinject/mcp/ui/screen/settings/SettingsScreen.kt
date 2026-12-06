package dev.webinject.mcp.ui.screen.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.webinject.mcp.BuildConfig
import dev.webinject.mcp.settings.Settings
import dev.webinject.mcp.ui.component.BlurredBar
import dev.webinject.mcp.ui.navigation3.LocalNavigator
import dev.webinject.mcp.ui.navigation3.Route
import dev.webinject.mcp.ui.theme.ThemeMode
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.utils.overScrollVertical
import androidx.compose.ui.input.nestedscroll.nestedScroll
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/**
 * 设置页（一级页 4/4）。
 *
 * ## 分组（对齐模板 SettingsMiuix 的组织方式）
 *
 * - 外观：主题模式（含莫奈）、模糊开关、底栏形态、**自定义背景色**
 * - 注入：eruda 开关、CDN、页面悬浮球
 * - 抓包：开关、保存目录、内存条数
 * - MCP：端口、自动启动
 * - 关于：跳转
 *
 * ## 自定义背景色（用户明确要求：设置 → 外观里改）
 *
 * 这一项直接控制顶栏 / 底栏蒙版的颜色：
 *  - 空 → 跟随主题（莫奈取色，`MiuixTheme.colorScheme.surface`）；
 *  - `#RRGGBB` / `#AARRGGBB` → 用用户指定的颜色。
 *
 * 取值在 `ui/component/BlurExt.kt` 的 `resolveBarColor()` 里，
 * 页面不自己解析，保证一处生效。
 */
@Composable
fun SettingsScreen(
    settings: Settings,
    backdrop: LayerBackdrop?,
    barColor: Color,
    innerPadding: PaddingValues,
    onSettingsChanged: () -> Unit,
) {
    val navigator = LocalNavigator.current
    // 这些是「改完要立刻重组」的项，用本地 state 镜像，写回 Settings
    var themeMode by remember { mutableStateOf(settings.themeMode) }
    var enableBlur by remember { mutableStateOf(settings.enableBlur) }
    var floatingBar by remember { mutableStateOf(settings.floatingBottomBar) }
    var bgColor by remember { mutableStateOf(settings.backgroundColor) }
    var injectEruda by remember { mutableStateOf(settings.injectEruda) }
    var showFloat by remember { mutableStateOf(settings.showFloatingButton) }
    var captureEnabled by remember { mutableStateOf(settings.captureEnabled) }
    val scrollBehavior = MiuixScrollBehavior()

    
    top.yukonga.miuix.kmp.basic.Scaffold(
        scrollBehavior = scrollBehavior,
        topBar = {
            BlurredBar(backdrop = backdrop, barColor = barColor) {
                SmallTopAppBar(
                    title = "设置",
                    color = if (backdrop != null) Color.Transparent
                    else MiuixTheme.colorScheme.surface,
                )
            }
        },
        containerColor = MiuixTheme.colorScheme.surface,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize()
                    .scrollEndHaptic()
                    .overScrollVertical()
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
            overscrollEffect = null,
            contentPadding = PaddingValues(
                start = 12.dp,
                end = 12.dp,
                top = padding.calculateTopPadding() + 12.dp,
                bottom = innerPadding.calculateBottomPadding() + 12.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // ── 外观 ──
            item {
                SettingsGroup("外观") {
                    SettingsRow("主题模式", themeMode) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ThemeMode.entries.forEach { mode ->
                                ModeChip(
                                    label = mode.displayName(),
                                    selected = themeMode == mode.name,
                                    onClick = {
                                        themeMode = mode.name
                                        settings.themeMode = mode.name
                                        onSettingsChanged()
                                    },
                                )
                            }
                        }
                    }
                    SettingsSwitchRow(
                        title = "渐变模糊",
                        desc = "顶栏渐变模糊；低版本自动降级为纯色蒙版",
                        checked = enableBlur,
                        onCheckedChange = {
                            enableBlur = it
                            settings.enableBlur = it
                            onSettingsChanged()
                        },
                    )
                    SettingsSwitchRow(
                        title = "浮层底栏",
                        desc = "关闭后底栏贴底显示（低端机更省电）",
                        checked = floatingBar,
                        onCheckedChange = {
                            floatingBar = it
                            settings.floatingBottomBar = it
                            onSettingsChanged()
                        },
                    )
                    // ── 自定义背景色 ──
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Text("背景颜色", fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "留空 = 跟随主题（莫奈取色）。填 #RRGGBB 或 #AARRGGBB 自定义",
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Spacer(Modifier.height(8.dp))
                        TextField(
                            value = bgColor,
                            onValueChange = {
                                bgColor = it
                                settings.backgroundColor = it
                                onSettingsChanged()
                            },
                            label = "例如 #2D7FE7 或留空",
                            modifier = Modifier.fillMaxWidth()
                    .scrollEndHaptic()
                    .overScrollVertical()
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
                            singleLine = true,
                        )
                        Spacer(Modifier.height(8.dp))
                        // 常用色快捷选择（同时给出「跟随主题」入口）
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ColorDot(null, "跟随主题") {
                                bgColor = ""
                                settings.backgroundColor = ""
                                onSettingsChanged()
                            }
                            listOf(
                                "#2D7FE7" to Color(0xFF2D7FE7),
                                "#2E7D32" to Color(0xFF2E7D32),
                                "#6A4BC4" to Color(0xFF6A4BC4),
                                "#B3261E" to Color(0xFFB3261E),
                                "#1B1B1F" to Color(0xFF1B1B1F),
                            ).forEach { (hex, c) ->
                                ColorDot(c, hex) {
                                    bgColor = hex
                                    settings.backgroundColor = hex
                                    onSettingsChanged()
                                }
                            }
                        }
                    }
                }
            }

            // ── 注入 ──
            item {
                SettingsGroup("注入") {
                    SettingsSwitchRow(
                        title = "注入 eruda",
                        desc = "给作用域内所有 WebView 注入 eruda 控制台",
                        checked = injectEruda,
                        onCheckedChange = {
                            injectEruda = it
                            settings.injectEruda = it
                            onSettingsChanged()
                        },
                    )
                    SettingsSwitchRow(
                        title = "页面悬浮球",
                        desc = "在网页右下角显示可拖动的 eruda 入口",
                        checked = showFloat,
                        onCheckedChange = {
                            showFloat = it
                            settings.showFloatingButton = it
                            onSettingsChanged()
                        },
                    )
                }
            }

            // ── 抓包 ──
            item {
                SettingsGroup("抓包") {
                    SettingsSwitchRow(
                        title = "启用抓包",
                        desc = "记录所有 WebView 的请求与响应",
                        checked = captureEnabled,
                        onCheckedChange = {
                            captureEnabled = it
                            settings.captureEnabled = it
                            onSettingsChanged()
                        },
                    )
                    SettingsRow("保存目录", settings.saveDir.ifBlank { "未设置（仅内存）" }) {}
                    SettingsRow("内存保留", "${settings.maxRecords} 条") {}
                }
            }

            // ── MCP ──
            item {
                SettingsGroup("MCP") {
                    SettingsRow("监听端口", settings.mcpPort.toString()) {}
                    SettingsRow("连接地址", "http://127.0.0.1:${settings.mcpPort}/mcp") {}
                }
            }

            // ── 关于 ──
            item {
                SettingsGroup("关于") {
                    SettingsRow("版本", BuildConfig.VERSION_NAME) {}
                    SettingsRow("作者", BuildConfig.AUTHOR) {}
                    SettingsRow("关于本模块", "查看详情") {
                        navigator.push(Route.About)
                    }
                }
            }
        }
    }
}

/** 主题模式的显示名。 */
private fun ThemeMode.displayName(): String = when (this) {
    ThemeMode.Monet -> "莫奈"
    ThemeMode.System -> "跟随系统"
    ThemeMode.Light -> "亮色"
    ThemeMode.Dark -> "暗色"
}

/** 一张设置卡，带标题。 */
@Composable
private fun SettingsGroup(title: String, content: @Composable () -> Unit) {
    Column {
        Text(
            text = title,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Card(
            pressFeedbackType = PressFeedbackType.Tilt,
        ) {
            Column(Modifier.fillMaxWidth()) { content() }
        }
    }
}

/** 一行设置：左标题 + 右值/动作。 */
@Composable
private fun SettingsRow(
    title: String,
    value: String,
    trailing: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title)
            if (value.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    value,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
        trailing()
    }
}

/** 一行带开关的设置。 */
@Composable
private fun SettingsSwitchRow(
    title: String,
    desc: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Spacer(Modifier.height(2.dp))
            Text(
                desc,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/** 主题模式的小胶囊按钮。 */
@Composable
private fun ModeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) MiuixTheme.colorScheme.primary
    else MiuixTheme.colorScheme.surfaceContainer
    val fg = if (selected) MiuixTheme.colorScheme.onPrimary
    else MiuixTheme.colorScheme.onSurfaceVariantSummary
    Box(
        modifier = Modifier
            .background(bg, CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(label, color = fg)
    }
}

/**
 * 颜色圆点。
 *
 * @param color null 表示「跟随主题」—— 画成描边空心圈。
 */
@Composable
private fun ColorDot(color: Color?, label: String, onClick: () -> Unit) {
    val border = MiuixTheme.colorScheme.outline
    Box(
        modifier = Modifier
            .size(28.dp)
            .then(
                if (color != null) {
                    Modifier.background(color, CircleShape)
                } else {
                    Modifier
                        .background(MiuixTheme.colorScheme.surface, CircleShape)
                        .border(1.dp, border, CircleShape)
                }
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (color == null) {
            Text("自动", color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
    }
}