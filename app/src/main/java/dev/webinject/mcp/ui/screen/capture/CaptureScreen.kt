package dev.webinject.mcp.ui.screen.capture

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.webinject.mcp.model.CapturedRequest
import dev.webinject.mcp.store.CaptureStore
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
import top.yukonga.miuix.kmp.icon.extended.Delete
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.utils.overScrollVertical
import androidx.compose.ui.input.nestedscroll.nestedScroll
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/**
 * 抓包页（二级页）：请求列表 + 详情。
 *
 * ## 数据来源
 *
 * [CaptureStore] 是进程内单例环形缓冲。本页读的是**当前进程**的抓包。
 * 宿主进程内打开 = 该应用的抓包；模块进程打开 = 模块自己的（通常为空）。
 *
 * ## 为什么列表不带响应体
 *
 * 响应体可能有几 MB（图片、分片），列表里带上会让 LazyColumn 卡死。
 * 列表只显示 method / status / url / 大小，点开才取完整记录。
 */
@Composable
fun CaptureScreen(
    backdrop: LayerBackdrop?,
    barColor: Color,
) {
    val navigator = LocalNavigator.current
    val scope = rememberCoroutineScope()

    var records by remember { mutableStateOf<List<CapturedRequest>>(emptyList()) }
    var selected by remember { mutableStateOf<CapturedRequest?>(null) }
    var total by remember { mutableStateOf(0) }

    suspend fun reload() {
        val (list, count) = withContext(Dispatchers.Default) {
            CaptureStore.recent(300) to CaptureStore.stats().total
        }
        records = list
        total = count
    }

    LaunchedEffect(Unit) { reload() }
    val scrollBehavior = MiuixScrollBehavior()

    
    top.yukonga.miuix.kmp.basic.Scaffold(
        scrollBehavior = scrollBehavior,
        topBar = {
            BlurredBar(backdrop = backdrop, barColor = barColor) {
                SmallTopAppBar(
                    title = "抓包",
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
                        IconButton(onClick = {
                            CaptureStore.clear()
                            scope.launch { reload() }
                        }) {
                            Icon(MiuixIcons.Regular.Delete, "清空")
                        }
                    },
                )
            }
        },
        containerColor = MiuixTheme.colorScheme.surface,
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (records.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("还没有抓到请求", fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "打开作用域内的浏览器访问任意网页，或确认「抓包」开关已开启。",
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize()
                    .scrollEndHaptic()
                    .overScrollVertical()
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
            overscrollEffect = null,
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    item {
                        Text(
                            "共 $total 条（显示最近 ${records.size} 条）",
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }
                    items(records, key = { it.id }) { r ->
                        RecordRow(r) { selected = r }
                    }
                }
            }

            selected?.let { r ->
                RecordDetail(r) { selected = null }
            }
        }
    }
}

/** 列表里的一行。 */
@Composable
private fun RecordRow(r: CapturedRequest, onClick: () -> Unit) {
    val statusColor = when {
        r.error != null -> Color(0xFFB3261E)
        (r.status ?: 0) >= 400 -> Color(0xFFE65100)
        (r.status ?: 0) >= 200 -> Color(0xFF2E7D32)
        else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    }
    Card(
        pressFeedbackType = PressFeedbackType.Tilt,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                r.method,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.primary,
            )
            Spacer(Modifier.size(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    r.url,
                    maxLines = 1,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    buildString {
                        append(r.source.name)
                        append(" · ")
                        append(r.status ?: "ERR")
                        if (r.responseBodyBytes > 0) {
                            append(" · ")
                            append(r.responseBodyBytes)
                            append("B")
                        }
                        if (r.durationMs != null) {
                            append(" · ")
                            append(r.durationMs)
                            append("ms")
                        }
                    },
                    color = statusColor,
                )
            }
        }
    }
}

/** 详情浮层：请求 / 响应头与体。 */
@Composable
private fun RecordDetail(r: CapturedRequest, onDismiss: () -> Unit) {
    val scroll = rememberScrollState()
    Box(
        Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = null,
                indication = null,
                onClick = onDismiss,
            ),
    ) {
        Card(
        pressFeedbackType = PressFeedbackType.Tilt,
            Modifier
                .fillMaxWidth()
                .padding(12.dp)
                .align(Alignment.BottomCenter),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
                    .verticalScroll(scroll),
            ) {
                Text("${r.method} ${r.url}", fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                InfoLine("状态", "${r.status ?: "-"} ${r.statusText ?: ""}")
                InfoLine("来源", r.source.name)
                InfoLine("页面", r.pageUrl)
                InfoLine("包名", r.packageName.ifBlank { "-" })
                InfoLine("耗时", r.durationMs?.let { "${it}ms" } ?: "-")
                r.error?.let { InfoLine("错误", it) }

                if (r.requestHeaders.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text("请求头", fontWeight = FontWeight.Medium)
                    r.requestHeaders.forEach { (k, v) -> InfoLine(k, v) }
                }
                r.requestBody?.let {
                    Spacer(Modifier.height(8.dp))
                    Text("请求体", fontWeight = FontWeight.Medium)
                    Text(it.take(4000), color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
                if (r.responseHeaders.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text("响应头", fontWeight = FontWeight.Medium)
                    r.responseHeaders.forEach { (k, v) -> InfoLine(k, v) }
                }
                r.responseBody?.let {
                    Spacer(Modifier.height(8.dp))
                    Text("响应体", fontWeight = FontWeight.Medium)
                    Text(
                        it.take(8000) + if (it.length > 8000) "\n…（已截断，完整内容用 capture_detail）" else "",
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    "关闭",
                    color = MiuixTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.clickable(onClick = onDismiss),
                )
            }
        }
    }
}

@Composable
private fun InfoLine(key: String, value: String) {
    Row(Modifier.padding(vertical = 1.dp)) {
        Text("$key：", color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        Text(value)
    }
}