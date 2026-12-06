package dev.webinject.mcp.ui.screen.tools

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.webinject.mcp.ui.component.BlurredBar
import dev.webinject.mcp.ui.navigation3.LocalNavigator
import dev.webinject.mcp.ui.navigation3.Route
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.GridView
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.icon.extended.ListView
import top.yukonga.miuix.kmp.icon.extended.Lock
import top.yukonga.miuix.kmp.icon.extended.Recording
import top.yukonga.miuix.kmp.icon.extended.ScreenCapture
import top.yukonga.miuix.kmp.icon.extended.Search
import top.yukonga.miuix.kmp.icon.extended.Settings
import top.yukonga.miuix.kmp.icon.extended.Th1
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.utils.overScrollVertical
import androidx.compose.ui.input.nestedscroll.nestedScroll
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/**
 * 功能页（一级页 3/4）：逆向能力入口。
 *
 * ## 为什么用分组列表而不是网格
 *
 * 上一轮我凭想象写成了「2×N 功能网格」，模板里没有这种东西。
 * 模板的真实做法是 `Card` + 单列列表（`ArrowPreference` 风格）。
 * 这里沿用：每张卡是一个分组，卡内是行，一行一个功能。
 *
 * ## 分组与 18 项能力的对应
 *
 * - 视图：布局检查
 * - 运行环境：应用进程、活动记录
 * - 代码：类浏览、Dex、内存、资源
 * - 安全与网页：安全限制、浏览器调试、抓包
 * - 服务：MCP、关于
 */
@Composable
fun ToolsScreen(
    backdrop: LayerBackdrop?,
    barColor: Color,
    innerPadding: PaddingValues,
) {
    val navigator = LocalNavigator.current
    val scrollBehavior = MiuixScrollBehavior()

    
    top.yukonga.miuix.kmp.basic.Scaffold(
        scrollBehavior = scrollBehavior,
        topBar = {
            BlurredBar(backdrop = backdrop, barColor = barColor) {
                SmallTopAppBar(
                    title = "功能",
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
            items(ToolGroup.entries.toList(), key = { it.name }) { group ->
                ToolGroupCard(group) { entry ->
                    navigator.push(entry.route)
                }
            }
        }
    }
}

/** 一个功能项。 */
data class ToolEntry(
    val title: String,
    val desc: String,
    val icon: ImageVector,
    val route: Route,
)

/** 功能分组。 */
enum class ToolGroup(val title: String, val entries: List<ToolEntry>) {

    View("视图", listOf(
        ToolEntry("布局检查", "窗口选择 · View 树 · 控件详情", MiuixIcons.Regular.GridView, Route.Layout),
    )),

    Runtime("运行环境", listOf(
        ToolEntry("应用进程", "进程列表 · 预览 · 结束进程", MiuixIcons.Regular.Recording, Route.Layout),
        ToolEntry("活动记录", "已启动 / 已声明活动 · 启动活动", MiuixIcons.Regular.ListView, Route.Layout),
    )),

    Code("代码", listOf(
        ToolEntry("类浏览", "类加载器 · 搜索类名 · 类结构", MiuixIcons.Regular.Search, Route.ClassBrowse),
        ToolEntry("Dex 工具", "多方案 dump · 主动加载脱壳", MiuixIcons.Regular.Th1, Route.Dex),
        ToolEntry("内存浏览", "maps 列表 · 地址 dump", MiuixIcons.Regular.Search, Route.Memory),
        ToolEntry("资源工具", "Assets 浏览 / 导出", MiuixIcons.Regular.ListView, Route.Resource),
        ToolEntry("Dump Xml", "二进制 AXML 还原成可读 XML", MiuixIcons.Regular.ListView, Route.DumpXml),
    )),

    Security("安全与网页", listOf(
        ToolEntry("安全限制", "FLAG_SECURE 窗口 · 一键清除", MiuixIcons.Regular.Lock, Route.Secure),
        ToolEntry("浏览器调试", "WebView 列表 · 执行 JS", MiuixIcons.Regular.ScreenCapture, Route.Browser),
        ToolEntry("抓包", "请求列表 · 详情 · 筛选", MiuixIcons.Regular.Recording, Route.Capture),
    )),

    Service("服务", listOf(
        ToolEntry("MCP 服务", "端口 · 端点 · 连接指引", MiuixIcons.Regular.Settings, Route.Mcp),
        ToolEntry("关于", "版本 · 作者 · 致谢", MiuixIcons.Regular.Info, Route.About),
    )),
}

@Composable
private fun ToolGroupCard(group: ToolGroup, onOpen: (ToolEntry) -> Unit) {
    Card(
        pressFeedbackType = PressFeedbackType.Tilt,
    ) {
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Text(
                text = group.title,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            group.entries.forEach { entry ->
                ToolRow(entry) { onOpen(entry) }
            }
        }
    }
}

@Composable
private fun ToolRow(entry: ToolEntry, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = entry.icon,
            contentDescription = null,
            tint = MiuixTheme.colorScheme.primary,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.size(12.dp))
        Column(Modifier.weight(1f)) {
            Text(entry.title, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(2.dp))
            Text(
                entry.desc,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}