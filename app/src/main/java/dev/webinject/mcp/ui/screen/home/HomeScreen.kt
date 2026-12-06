package dev.webinject.mcp.ui.screen.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.webinject.mcp.store.CaptureStore
import dev.webinject.mcp.ui.component.BlurredBar
import dev.webinject.mcp.ui.navigation3.LocalNavigator
import dev.webinject.mcp.ui.navigation3.Route
import dev.webinject.mcp.xposed.HookStatus
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.GridView
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.icon.extended.ListView
import top.yukonga.miuix.kmp.icon.extended.ScreenCapture
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.ui.graphics.Color
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.utils.overScrollVertical
import androidx.compose.ui.input.nestedscroll.nestedScroll
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/**
 * 主页（一级页 1/4）。
 *
 * ## 布局（对齐模板 HomeMiuix 的骨架，不自己发明）
 *
 * ```
 * Scaffold(topBar = 渐变模糊顶栏)
 *   LazyColumn(padding(horizontal = 12.dp)) {
 *     Column(spacedBy(12.dp)) {
 *       状态卡        ← 激活状态 / 框架 / API
 *       统计卡        ← 抓包条数 / MCP 端口
 *       快捷入口卡    ← 布局检查 / 类浏览 / 抓包 / MCP
 *       说明卡        ← 使用流程
 *     }
 *   }
 * ```
 *
 * 模板里**没有功能网格**（那是上一轮我凭想象写的），
 * 真实做法是 `Card` 一列到底 + `ArrowPreference` 列表。
 * 这里沿用该结构。
 */
@Composable
fun HomeScreen(
    backdrop: LayerBackdrop?,
    barColor: Color,
    innerPadding: PaddingValues,
) {
    val navigator = LocalNavigator.current
    val hook = HookStatus.read()
    val stats = CaptureStore.stats()
    val scrollBehavior = MiuixScrollBehavior()

    
    top.yukonga.miuix.kmp.basic.Scaffold(
        scrollBehavior = scrollBehavior,
        topBar = {
            BlurredBar(backdrop = backdrop, barColor = barColor) {
                SmallTopAppBar(
                    title = "Reverse Anything",
                    color = if (backdrop != null) Color.Transparent
                    else MiuixTheme.colorScheme.surface,
                )
            }
        },
        containerColor = MiuixTheme.colorScheme.surface,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxWidth()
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
            item { StatusCard(hook) }
            item { StatsCard(total = stats.total) }
            item {
                QuickActionsCard(
                    onLayout = { navigator.push(Route.Layout) },
                    onClass = { navigator.push(Route.ClassBrowse) },
                    onCapture = { navigator.push(Route.Capture) },
                    onMcp = { navigator.push(Route.Mcp) },
                )
            }
            item { GuideCard() }
        }
    }
}

/** 激活状态卡。绿色 = 已激活，橙色 = 未激活 / 不兼容。 */
@Composable
private fun StatusCard(status: HookStatus.Status) {
    val accent = if (status.active && status.compatible) {
        Color(0xFF2E7D32)
    } else {
        Color(0xFFE65100)
    }
    Card(
        pressFeedbackType = PressFeedbackType.Tilt,
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = MiuixIcons.Regular.Info,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.size(8.dp))
                Text(
                    text = if (status.active && status.compatible) "已激活" else "未激活",
                    fontWeight = FontWeight.Medium,
                    color = accent,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = status.summary,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            if (status.apiVersion > 0) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "框架 ${status.framework ?: "未知"} · API ${status.apiVersion}",
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }
}

/** 抓包统计卡。 */
@Composable
private fun StatsCard(total: Int) {
    Card(
        pressFeedbackType = PressFeedbackType.Tilt,
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text("抓包记录", fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(6.dp))
            Text(
                text = "当前 $total 条（内存）",
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

/** 快捷入口卡：一行四个图标 + 文字。 */
@Composable
private fun QuickActionsCard(
    onLayout: () -> Unit,
    onClass: () -> Unit,
    onCapture: () -> Unit,
    onMcp: () -> Unit,
) {
    Card(
        pressFeedbackType = PressFeedbackType.Tilt,
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text("快捷入口", fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                QuickAction("布局检查", MiuixIcons.Regular.GridView, onLayout)
                QuickAction("类浏览", MiuixIcons.Regular.ListView, onClass)
                QuickAction("抓包", MiuixIcons.Regular.ScreenCapture, onCapture)
                QuickAction("MCP", MiuixIcons.Regular.Info, onMcp)
            }
        }
    }
}

@Composable
private fun QuickAction(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .padding(4.dp)
            .then(
                Modifier.clickableNoRipple(onClick)
            ),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = MiuixTheme.colorScheme.primary,
            modifier = Modifier.size(26.dp),
        )
        Spacer(Modifier.height(4.dp))
        Text(label, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
    }
}

/** 无涟漪点击（Miuix 的交互反馈由组件自带，这里只要可点）。 */
private fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier =
    this.clickable(
        interactionSource = null,
        indication = null,
        onClick = onClick,
    )

/** 使用说明卡。 */
@Composable
private fun GuideCard() {
    Card(
        pressFeedbackType = PressFeedbackType.Tilt,
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text("使用流程", fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(8.dp))
            listOf(
                "1. 在 LSPosed 里启用本模块",
                "2. 到「作用软件」页勾选目标应用",
                "3. 打开目标应用，网页会自动注入 eruda",
                "4. 到「功能」页使用逆向工具，或连 MCP 让 AI 操作",
            ).forEach {
                Text(
                    text = it,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(vertical = 2.dp),
                )
            }
        }
    }
}