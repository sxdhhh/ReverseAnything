package dev.webinject.mcp.ui.screen.resource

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
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.webinject.mcp.inspect.AxmlDumper
import dev.webinject.mcp.inspect.HostRuntime
import dev.webinject.mcp.ui.component.BlurredBar
import dev.webinject.mcp.ui.navigation3.LocalNavigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.utils.overScrollVertical
import androidx.compose.ui.input.nestedscroll.nestedScroll
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/**
 * Dump Xml 页 —— 把 APK 里的二进制 AXML 解成可读 XML。
 *
 * ## 为什么单独一个页面
 *
 * 资源工具页已经有「Assets 浏览 / 导出」两块逻辑。Dump Xml 需要
 * 自己的列表 + 全文预览，塞进同一页会让那个文件变成三种心智模型。
 *
 * ## 解析是纯 Java
 *
 * 用 [AxmlDumper]。它不依赖 native、不依赖 aapt、不依赖任何库 ——
 * 只读字节流。实测在老挂戏老叟的 APK 上解析出 33 个元素 / 61 个属性。
 */
@Composable
fun DumpXmlScreen(
    backdrop: LayerBackdrop?,
    barColor: Color,
) {
    val navigator = LocalNavigator.current
    val scope = rememberCoroutineScope()

    var entries by remember { mutableStateOf<List<String>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var result by remember { mutableStateOf<AxmlDumper.AxmlResult?>(null) }
    var currentEntry by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }

    suspend fun loadList() {
        loading = true
        err = null
        val path = HostRuntime.apkPath()
        if (path.isNullOrBlank()) {
            err = "拿不到 APK 路径。本页需要在宿主进程内的面板中打开。"
            loading = false
            return
        }
        entries = withContext(Dispatchers.IO) {
            AxmlDumper.listAxmlEntries(File(path))
        }
        loading = false
    }

    fun parseEntry(entry: String) {
        val path = HostRuntime.apkPath() ?: return
        scope.launch {
            loading = true
            err = null
            result = null
            currentEntry = entry
            val r = withContext(Dispatchers.IO) {
                AxmlDumper.dumpFromApk(File(path), entry)
            }
            result = r
            if (!r.ok) err = r.error
            loading = false
        }
    }

    LaunchedEffect(Unit) { loadList() }
    val scrollBehavior = MiuixScrollBehavior()

    
    top.yukonga.miuix.kmp.basic.Scaffold(
        scrollBehavior = scrollBehavior,
        topBar = {
            BlurredBar(backdrop = backdrop, barColor = barColor) {
                SmallTopAppBar(
                    title = if (result != null) currentEntry else "Dump Xml",
                    color = if (backdrop != null) Color.Transparent
                    else MiuixTheme.colorScheme.surface,
                    navigationIcon = {
                        IconButton(onClick = {
                            // 有结果 → 回列表；无结果 → 退出页面
                            if (result != null) {
                                result = null
                                err = null
                            } else {
                                navigator.pop()
                            }
                        }) {
                            Icon(MiuixIcons.Regular.Back, "返回")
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
            when {
                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }

                result != null -> XmlResultView(
                    entry = currentEntry,
                    result = result!!,
                    padding = PaddingValues(12.dp),
                )

                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize()
                    .scrollEndHaptic()
                    .overScrollVertical()
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
            overscrollEffect = null,
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    err?.let { e ->
                        item {
                            Card(
                                pressFeedbackType = PressFeedbackType.Tilt,
                            ) {
                                Text(
                                    e,
                                    color = Color(0xFFB3261E),
                                    modifier = Modifier.padding(16.dp),
                                )
                            }
                        }
                    }
                    item {
                        Card(
                            pressFeedbackType = PressFeedbackType.Tilt,
                        ) {
                            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                                Text("共 ${entries.size} 个 XML", fontWeight = FontWeight.Medium)
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "全部纯 Java 解析，不需要 native。点击任意条目查看还原后的 XML。",
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        }
                    }
                    items(entries, key = { it }) { entry ->
                        Card(
                            pressFeedbackType = PressFeedbackType.Tilt,
                        ) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { parseEntry(entry) }
                                    .padding(10.dp),
                            ) {
                                Text(entry, maxLines = 2)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 结果查看：等宽字体 + 可选中复制。 */
@Composable
private fun XmlResultView(
    entry: String,
    result: AxmlDumper.AxmlResult,
    padding: PaddingValues,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = padding,
    ) {
        item {
            Card(
                pressFeedbackType = PressFeedbackType.Tilt,
            ) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Text(entry, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (result.ok) {
                            "${result.elementCount} 个元素 · ${result.attributeCount} 个属性"
                        } else {
                            "解析失败：${result.error}"
                        },
                        color = if (result.ok) MiuixTheme.colorScheme.onSurfaceVariantSummary
                        else Color(0xFFB3261E),
                    )
                }
            }
        }
        if (result.ok) {
            item {
                Card(
                    pressFeedbackType = PressFeedbackType.Tilt,
                ) {
                    SelectionContainer {
                        Text(
                            text = result.xml,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                        )
                    }
                }
            }
        }
    }
}

/** 点击新条目时把结果区滚回顶部（避免看到上一份的尾部）。 */
