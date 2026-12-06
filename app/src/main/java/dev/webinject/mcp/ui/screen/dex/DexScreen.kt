package dev.webinject.mcp.ui.screen.dex

import android.content.Context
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
import dev.webinject.mcp.inspect.ClassInspector
import dev.webinject.mcp.inspect.DexDumper
import dev.webinject.mcp.ui.component.BlurredBar
import dev.webinject.mcp.ui.navigation3.LocalNavigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.clickable
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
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
 * Dex 工具页（二级页）：选择 Loader → 挑方案 → dump。
 *
 * ## 三种方案（对齐 Layout Inspect 的能力边界）
 *
 * | 方案 | 做法 | 能对付 |
 * |---|---|---|
 * | `auto` | 路径直拷 → maps 扫 magic → 逐个试 | 大多数（含壳把 dex 落在磁盘） |
 * | `maps` | 扫 `/proc/self/maps` 找 `dex\n` magic | 内存里解密后的 dex |
 * | 主动加载 | 先按 pattern 遍历类触发加载，再 dump | 愛加蜜 / dpt-shell「解完就释放」 |
 *
 * ## 为什么 dump 结果要看到路径
 *
 * dump 出来的文件在 `<宿主 files>/inspect/dex/`。用户/AI 需要路径才能
 * 把它取走分析。所以结果卡片把每个文件的完整路径列出来。
 */
@Composable
fun DexScreen(
    backdrop: LayerBackdrop?,
    barColor: Color,
) {
    val navigator = LocalNavigator.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var loaders by remember { mutableStateOf<List<ClassInspector.LoaderInfo>>(emptyList()) }
    var selectedLoader by remember { mutableStateOf(-1) }
    var pattern by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<DexDumper.DumpReport?>(null) }
    var err by remember { mutableStateOf<String?>(null) }

    fun outDir(sub: String): File =
        File(context.filesDir, "inspect/$sub").apply { mkdirs() }

    LaunchedEffect(Unit) {
        loaders = withContext(Dispatchers.Default) {
            runCatching { ClassInspector.listLoaders(includeSystem = false) }
                .getOrDefault(emptyList())
        }
    }

    fun runDump(mode: String) {
        scope.launch {
            running = true
            err = null
            report = null
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    if (mode == "active") {
                        if (pattern.isBlank()) error("主动加载需要填类名 pattern")
                        DexDumper.dumpWithActiveLoad(
                            loaderIndex = selectedLoader,
                            pattern = pattern,
                            outDir = outDir("dex_active"),
                        )
                    } else {
                        DexDumper.dump(
                            loaderIndex = selectedLoader,
                            scheme = mode,
                            outDir = outDir("dex"),
                        )
                    }
                }
            }
            r.onSuccess { report = it }
                .onFailure { err = "${it.javaClass.simpleName}: ${it.message}" }
            running = false
        }
    }
    val scrollBehavior = MiuixScrollBehavior()

    
    top.yukonga.miuix.kmp.basic.Scaffold(
        scrollBehavior = scrollBehavior,
        topBar = {
            BlurredBar(backdrop = backdrop, barColor = barColor) {
                SmallTopAppBar(
                    title = "Dex 工具",
                    color = if (backdrop != null) Color.Transparent
                    else MiuixTheme.colorScheme.surface,
                    navigationIcon = {
                        IconButton(onClick = { navigator.pop() }) {
                            Icon(MiuixIcons.Regular.Back, "返回")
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
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Text(
                    "选择 ClassLoader（-1 = 全部）",
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            item {
                Card(
                    pressFeedbackType = PressFeedbackType.Tilt,
                ) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        LoaderChip(
                            label = "全部 Loader",
                            selected = selectedLoader == -1,
                            onClick = { selectedLoader = -1 },
                        )
                        loaders.forEach { l ->
                            Spacer(Modifier.height(6.dp))
                            LoaderChip(
                                label = "#${l.index} ${l.className} (${l.classCount} 类)",
                                selected = selectedLoader == l.index,
                                onClick = { selectedLoader = l.index },
                            )
                        }
                    }
                }
            }

            item {
                Card(
                    pressFeedbackType = PressFeedbackType.Tilt,
                ) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text("方案", fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ActionChip("自动") { runDump("auto") }
                            ActionChip("Maps 扫描") { runDump("maps") }
                        }
                        Spacer(Modifier.height(12.dp))
                        Text("主动加载脱壳", fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(6.dp))
                        TextField(
                            value = pattern,
                            onValueChange = { pattern = it },
                            label = "类名 pattern，如 com.app.*",
                            modifier = Modifier.fillMaxWidth()
                    .scrollEndHaptic()
                    .overScrollVertical()
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
                            singleLine = true,
                        )
                        Spacer(Modifier.height(8.dp))
                        ActionChip("主动加载并 dump") { runDump("active") }
                    }
                }
            }

            if (running) {
                item {
                    Row(
                        Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(8.dp))
                        Text("正在 dump…", color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                }
            }

            err?.let {
                item {
                    Card(
                        pressFeedbackType = PressFeedbackType.Tilt,
                    ) {
                        Text(
                            "失败：$it",
                            color = Color(0xFFB3261E),
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
            }

            report?.let { r ->
                item {
                    Card(
                        pressFeedbackType = PressFeedbackType.Tilt,
                    ) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(
                                if (r.ok) "完成：${r.files.size} 个 dex" else "未成功",
                                fontWeight = FontWeight.Medium,
                                color = if (r.ok) Color(0xFF2E7D32) else Color(0xFFE65100),
                            )
                            r.error?.let { Text(it, color = Color(0xFFB3261E)) }
                            if (r.schemes.isNotEmpty()) {
                                Text(
                                    "命中方案：${r.schemes.joinToString()}",
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        }
                    }
                }
                items(r.files, key = { it.path }) { f ->
                    Card(
                        pressFeedbackType = PressFeedbackType.Tilt,
                    ) {
                        Column(Modifier.fillMaxWidth().padding(10.dp)) {
                            Text(f.path, fontWeight = FontWeight.Medium)
                            Text(
                                "${f.size} 字节 · header ${if (f.validHeader) "有效" else "无效"}" +
                                    if (f.version.isNotBlank()) " · v${f.version}" else "",
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LoaderChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) MiuixTheme.colorScheme.primary
    else MiuixTheme.colorScheme.surfaceContainer
    val fg = if (selected) MiuixTheme.colorScheme.onPrimary
    else MiuixTheme.colorScheme.onSurface
    Box(
        Modifier
            .fillMaxWidth()
            .then(
                Modifier.padding(0.dp)
            )
            .clickable(onClick = onClick),
    ) {
        Card(
        pressFeedbackType = PressFeedbackType.Tilt,
            colors = top.yukonga.miuix.kmp.basic.CardDefaults.defaultColors(color = bg),
        ) {
            Text(
                label,
                color = fg,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
            )
        }
    }
}

@Composable
private fun ActionChip(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 4.dp),
    ) {
        Text(label, color = MiuixTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
    }
}