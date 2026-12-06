package dev.webinject.mcp.ui.screen.mcp

import android.content.Context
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
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.webinject.mcp.mcp.EndpointRegistry
import dev.webinject.mcp.mcp.InspectTools
import dev.webinject.mcp.mcp.McpRuntime
import dev.webinject.mcp.ui.component.BlurredBar
import dev.webinject.mcp.ui.navigation3.LocalNavigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.icon.extended.Copy
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.utils.overScrollVertical
import androidx.compose.ui.input.nestedscroll.nestedScroll
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/**
 * MCP 服务页（二级页）。
 *
 * ## 显示什么
 *
 * 1. 当前进程的 MCP 状态（是否运行 / 端口 / 是否宿主进程）；
 * 2. 已注册的端点列表（[EndpointRegistry]，多宿主各一条）；
 * 3. 连接指引（AI 客户端填什么）；
 * 4. 工具数量（34 个：10 网页 + 24 逆向）。
 *
 * ## 为什么端点要单独列
 *
 * MCP 是**每个宿主进程各起一个**（端口 = base + pid%200 + 1）。
 * 用户在 Chrome 里打开面板和在微信里打开面板，看到的是同一个页面，
 * 但对应两个不同的端口。列表把全部端点摊开，用户/AI 自己选。
 */
@Composable
fun McpScreen(
    backdrop: LayerBackdrop?,
    barColor: Color,
) {
    val navigator = LocalNavigator.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var endpoints by remember { mutableStateOf<List<EndpointRegistry.Endpoint>>(emptyList()) }
    var copied by remember { mutableStateOf<String?>(null) }

    suspend fun reload() {
        endpoints = withContext(Dispatchers.IO) {
            runCatching { EndpointRegistry.list(context) }.getOrDefault(emptyList())
        }
    }

    LaunchedEffect(Unit) { reload() }
    val scrollBehavior = MiuixScrollBehavior()

    
    top.yukonga.miuix.kmp.basic.Scaffold(
        scrollBehavior = scrollBehavior,
        topBar = {
            BlurredBar(backdrop = backdrop, barColor = barColor) {
                SmallTopAppBar(
                    title = "MCP 服务",
                    color = if (backdrop != null) Color.Transparent
                    else MiuixTheme.colorScheme.surface,
                    navigationIcon = {
                        IconButton(onClick = { navigator.pop() }) {
                            Icon(MiuixIcons.Regular.Back, "返回")
                        }
                    },
                    actions = {
                        IconButton(onClick = { scope.launch { reload() } }) {
                            Icon(MiuixIcons.Regular.Refresh, "刷新")
                        }
                    },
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
                bottom = padding.calculateBottomPadding() + 12.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // ── 当前进程状态 ──
            item {
                Card(
                    pressFeedbackType = PressFeedbackType.Tilt,
                ) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val on = McpRuntime.isRunning
                            Text(
                                if (on) "运行中" else "未运行",
                                fontWeight = FontWeight.Medium,
                                color = if (on) Color(0xFF2E7D32) else Color(0xFFE65100),
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        InfoLine("端口", if (McpRuntime.actualPort > 0) "${McpRuntime.actualPort}" else "-")
                        InfoLine("进程类型", if (McpRuntime.isHostProcess) "宿主进程（可直读数据）" else "模块进程")
                        InfoLine("工具数量", "${InspectTools.all().size + 10} 个")
                        McpRuntime.lastError?.let { InfoLine("错误", it) }
                    }
                }
            }

            // ── 连接指引 ──
            item {
                Card(
                    pressFeedbackType = PressFeedbackType.Tilt,
                ) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text("连接方式", fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "MCP 只监听 127.0.0.1，不对外网开放。AI 客户端（如 Claude Desktop）" +
                                "需要在同一台设备上，或用 adb forward 把端口转到电脑：",
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Spacer(Modifier.height(8.dp))
                        val port = if (McpRuntime.actualPort > 0) McpRuntime.actualPort else 8794
                        CopyRow(
                            label = "MCP 地址",
                            value = "http://127.0.0.1:$port/mcp",
                            onCopied = { copied = it },
                        )
                        CopyRow(
                            label = "adb 转发",
                            value = "adb forward tcp:$port tcp:$port",
                            onCopied = { copied = it },
                        )
                    }
                }
            }

            // ── 端点列表 ──
            item {
                Text(
                    "已注册端点（${endpoints.size}）",
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
            if (endpoints.isEmpty()) {
                item {
                    Card(
                        pressFeedbackType = PressFeedbackType.Tilt,
                    ) {
                        Text(
                            "还没有端点。在目标应用内打开面板后，该进程的 MCP 会注册到这里。",
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            } else {
                items(endpoints, key = { it.port }) { ep ->
                    Card(
                        pressFeedbackType = PressFeedbackType.Tilt,
                    ) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(
                                "${ep.packageName}  :${ep.port}",
                                fontWeight = FontWeight.Medium,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                "pid ${ep.pid} · ${if (ep.host) "宿主" else "模块"} · ${ep.processName}",
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                            Spacer(Modifier.height(6.dp))
                            CopyRow(
                                label = "地址",
                                value = "http://127.0.0.1:${ep.port}/mcp",
                                onCopied = { copied = it },
                            )
                        }
                    }
                }
            }
        }

        copied?.let { msg ->
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Card(
                    pressFeedbackType = PressFeedbackType.Tilt,
                ) {
                    Text(msg, modifier = Modifier.padding(12.dp))
                }
            }
        }
    }
}

/** 一行「标签 + 值 + 复制」。 */
@Composable
private fun CopyRow(label: String, value: String, onCopied: (String) -> Unit) {
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            Text(value)
        }
        Icon(
            imageVector = MiuixIcons.Regular.Copy,
            contentDescription = "复制",
            tint = MiuixTheme.colorScheme.primary,
            modifier = Modifier
                .size(20.dp)
                .clickable {
                    copyToClipboard(context, value)
                    onCopied("已复制：$value")
                },
        )
    }
}

private fun copyToClipboard(context: Context, text: String) {
    runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("mcp", text))
    }
}

@Composable
private fun InfoLine(key: String, value: String) {
    Row(Modifier.padding(vertical = 1.dp)) {
        Text("$key：", color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        Text(value)
    }
}