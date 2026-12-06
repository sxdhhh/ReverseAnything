package dev.webinject.mcp.ui.screen.scope

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.webinject.mcp.scope.ScopeManager
import dev.webinject.mcp.ui.component.BlurredBar
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.utils.overScrollVertical
import androidx.compose.ui.input.nestedscroll.nestedScroll
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/**
 * 作用软件页（一级页 2/4）—— 用户新要求的核心页。
 *
 * ## 数据来源（真实 API，不是猜测）
 *
 * 页面做两件事：
 *  1. **读**当前模块作用域：`XposedService.getScope()`；
 *  2. **写**作用域：开关直接调 `requestScope()` / `removeScope()`。
 *
 * 作用域读写全在 `io.github.libxposed:service` 包里（api 包没有），
 * 详见 [ScopeManager] 的类注释。开关状态 = 包名是否在 `getScope()` 里。
 *
 * ## 为什么开关不是「立即生效」
 *
 * `requestScope` 是**提交请求**，框架侧可能要求用户在 LSPosed 管理器
 * 里确认。所以加了 `pending` 状态：请求中显示进度条，避免用户以为没反应。
 * `removeScope` 是同步的，直接生效。
 *
 * ## 三种状态
 *
 * | 状态 | 表现 |
 * |---|---|
 * | 未连上框架 | 顶部红条提示「未连接 LSPosed」+ 重试按钮 |
 * | 已连上 | 应用列表 + 开关 |
 * | 请求中 | 顶部细进度条 |
 */
@Composable
fun ScopeScreen(
    backdrop: LayerBackdrop?,
    barColor: Color,
    innerPadding: PaddingValues,
) {
    val state by ScopeManager.state.collectAsState()
    val scrollBehavior = MiuixScrollBehavior()

    
    top.yukonga.miuix.kmp.basic.Scaffold(
        scrollBehavior = scrollBehavior,
        topBar = {
            BlurredBar(backdrop = backdrop, barColor = barColor) {
                SmallTopAppBar(
                    title = "作用软件",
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
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // ── 连接状态 ──
            item { ConnectionCard(state) }

            if (state.pending) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(8.dp))
                        Text(
                            "正在提交作用域请求，可能需要在 LSPosed 中确认…",
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }

            // ── 错误提示 ──
            state.lastError?.let { err ->
                item {
                    Card(
                        pressFeedbackType = PressFeedbackType.Tilt,
                    ) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(
                                err,
                                color = Color(0xFFB3261E),
                            )
                        }
                    }
                }
            }

            // ── 应用列表 ──
            if (state.installedApps.isEmpty()) {
                item {
                    Card(
                        pressFeedbackType = PressFeedbackType.Tilt,
                    ) {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            Text(
                                if (state.connected) "正在读取应用列表…"
                                else "连接 LSPosed 后即可在此勾选作用域",
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
            } else {
                item {
                    Text(
                        "已勾选 ${state.scope.size} 个应用",
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
                items(state.installedApps, key = { it.packageName }) { app ->
                    AppRow(
                        label = app.label,
                        packageName = app.packageName,
                        isSystem = app.isSystem,
                        checked = app.packageName in state.scope,
                        enabled = state.connected && !state.pending,
                        onToggle = { ScopeManager.toggle(app.packageName) },
                    )
                }
            }
        }
    }
}

/** 连接状态卡：框架名 / API / 是否连上。 */
@Composable
private fun ConnectionCard(state: ScopeManager.State) {
    val color = if (state.connected) Color(0xFF2E7D32) else Color(0xFFE65100)
    Card(
        pressFeedbackType = PressFeedbackType.Tilt,
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 状态圆点：连上 = 绿，未连 = 橙
                Box(
                    Modifier
                        .size(8.dp)
                        .background(color, androidx.compose.foundation.shape.CircleShape)
                )
                Spacer(Modifier.size(8.dp))
                Text(
                    text = if (state.connected) "已连接 LSPosed" else "未连接 LSPosed",
                    fontWeight = FontWeight.Medium,
                    color = color,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (state.connected) {
                    "框架 ${state.frameworkName ?: "未知"} · API ${state.apiVersion}"
                } else {
                    "请确认：① 模块已在 LSPosed 中启用 ② 已勾选至少一个应用 " +
                        "③ 重启过目标应用。连不上时本页只能显示，无法修改作用域。"
                },
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

/**
 * 单个应用行：名称 + 包名 + 开关。
 *
 * 开关的 `checked` 直接反映「是否在 getScope() 里」，
 * 所以它是**服务端状态的镜像**，不是本地状态 —— 这样不会出现
 * 「开关打开了但其实没生效」的错觉。
 */
@Composable
private fun AppRow(
    label: String,
    packageName: String,
    isSystem: Boolean,
    checked: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
) {
    Card(
        pressFeedbackType = PressFeedbackType.Tilt,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(label, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(2.dp))
                Text(
                    text = packageName + if (isSystem) " · 系统应用" else "",
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Switch(
                checked = checked,
                onCheckedChange = { if (enabled) onToggle() },
                enabled = enabled,
            )
        }
    }
}