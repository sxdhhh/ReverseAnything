package dev.webinject.mcp.ui.screen.memory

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
import dev.webinject.mcp.inspect.MemoryInspector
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
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.utils.overScrollVertical
import androidx.compose.ui.input.nestedscroll.nestedScroll
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/**
 * 内存浏览页（二级页）：maps 列表 + 地址段 dump。
 *
 * ## 为什么列表要能过滤
 *
 * `/proc/self/maps` 动辄几百上千行。不过滤的话找一段地址要翻很久。
 * 默认只显示 so（`/data/app` 下的 .so 文件），用户可以改过滤词。
 *
 * ## dump 的边界
 *
 * 只能读**本进程可读**的段。`r--` / `rw-` 可读，`--p`（仅执行）读不到，
 * 会返回空。这是内核权限，不是我们代码的问题。
 */
@Composable
fun MemoryScreen(
    backdrop: LayerBackdrop?,
    barColor: Color,
) {
    val navigator = LocalNavigator.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var maps by remember { mutableStateOf<List<MemoryInspector.MapEntry>>(emptyList()) }
    var filter by remember { mutableStateOf(".so") }
    var loading by remember { mutableStateOf(true) }
    var msg by remember { mutableStateOf<String?>(null) }
    var startAddr by remember { mutableStateOf("") }
    var endAddr by remember { mutableStateOf("") }

    suspend fun reload() {
        loading = true
        maps = withContext(Dispatchers.Default) {
            runCatching {
                val all = MemoryInspector.listMaps()
                if (filter.isBlank()) all
                else all.filter { it.pathname.contains(filter, ignoreCase = true) }
            }.getOrDefault(emptyList())
        }
        loading = false
    }

    LaunchedEffect(filter) { reload() }

    fun dump(start: String, end: String) {
        scope.launch {
            val s = MemoryInspector.parseAddr(start)
            val e = MemoryInspector.parseAddr(end)
            if (s == null || e == null) {
                msg = "地址格式非法（支持 0x... 或十进制）"
                return@launch
            }
            val out = File(context.filesDir, "inspect/maps").apply { mkdirs() }
                .resolve("dump_${s.toString(16)}_${e.toString(16)}.bin")
            val r = withContext(Dispatchers.IO) {
                runCatching { MemoryInspector.dumpRange(s, e, out) }
            }
            r.onSuccess {
                msg = if (it.ok) "已 dump ${it.bytes} 字节 → ${it.path}" else "失败：${it.error}"
            }.onFailure { msg = "失败：${it.message}" }
        }
    }
    val scrollBehavior = MiuixScrollBehavior()

    
    top.yukonga.miuix.kmp.basic.Scaffold(
        scrollBehavior = scrollBehavior,
        topBar = {
            BlurredBar(backdrop = backdrop, barColor = barColor) {
                SmallTopAppBar(
                    title = "内存浏览",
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
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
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
                    TextField(
                        value = filter,
                        onValueChange = { filter = it },
                        label = "路径过滤（如 .so / apk / dex）",
                        modifier = Modifier.fillMaxWidth()
                    .scrollEndHaptic()
                    .overScrollVertical()
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
                        singleLine = true,
                    )
                }
                item {
                    Card(
                        pressFeedbackType = PressFeedbackType.Tilt,
                    ) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text("手动 dump 地址段", fontWeight = FontWeight.Medium)
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextField(
                                    value = startAddr,
                                    onValueChange = { startAddr = it },
                                    label = "start",
                                    modifier = Modifier.weight(1f),
                                    singleLine = true,
                                )
                                TextField(
                                    value = endAddr,
                                    onValueChange = { endAddr = it },
                                    label = "end",
                                    modifier = Modifier.weight(1f),
                                    singleLine = true,
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "dump 这一段",
                                color = MiuixTheme.colorScheme.primary,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.clickable {
                                    dump(startAddr, endAddr)
                                },
                            )
                        }
                    }
                }
                item {
                    Text(
                        if (loading) "读取 maps…" else "共 ${maps.size} 段",
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                items(maps, key = { "${it.start}_${it.pathname}" }) { m ->
                    Card(
                        pressFeedbackType = PressFeedbackType.Tilt,
                    ) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    startAddr = "0x${m.start.toString(16)}"
                                    endAddr = "0x${m.end.toString(16)}"
                                }
                                .padding(10.dp),
                        ) {
                            Text(
                                "${m.permissions}  ${m.size} B",
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                m.pathname.ifBlank { "(匿名段)" },
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                maxLines = 1,
                            )
                            Text(
                                "${m.startHex} - ${m.endHex}",
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
            }

            msg?.let { m ->
                Box(
                    Modifier.fillMaxWidth().align(Alignment.BottomCenter).padding(16.dp),
                ) {
                    Card(
                        pressFeedbackType = PressFeedbackType.Tilt,
                    ) {
                        Row(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(m, modifier = Modifier.weight(1f))
                            Text(
                                "关闭",
                                color = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.clickable { msg = null },
                            )
                        }
                    }
                }
            }
        }
    }
}