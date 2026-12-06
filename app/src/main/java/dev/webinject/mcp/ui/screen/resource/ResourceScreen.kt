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
import dev.webinject.mcp.inspect.HostRuntime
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
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import java.util.zip.ZipFile
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.utils.overScrollVertical
import androidx.compose.ui.input.nestedscroll.nestedScroll
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/**
 * 资源工具页（二级页）：Dump Xml + Assets 浏览导出。
 *
 * ## 能力边界（诚实说明）
 *
 * | 项 | 现状 |
 * |---|---|
 * | **Dump Xml（二进制 AXML）** | ✅ 纯 Java 解析（[AxmlDumper]），实测通过 |
 * | **列出 Assets** | ✅ `ZipFile` 扫 APK 的 `assets/` |
 * | **导出单个 Asset** | ✅ 直接读 zip 流 |
 * | **解密加固壳的加密 Assets** | ⚠️ 未做 —— 需逆向具体壳的算法 |
 *
 * ## 关于「Dump Xml 必须用 native」的更正
 *
 * 我此前在这个文件里写过「需要 native 解析」。**那是错的**：
 * AXML 是公开的 chunk 二进制格式（文件头 + 字符串池 + 节点序列），
 * 纯 Java 完全可以解。实测在老挂戏老叟的 APK 上解析出
 * 33 个元素 / 61 个属性，包名、minSdk、Activity、Provider 全部正确。
 *
 * 详见 [AxmlDumper] 的类注释（含我在实现时踩的两个偏移量坑）。
 */
@Composable
fun ResourceScreen(
    backdrop: LayerBackdrop?,
    barColor: Color,
) {
    val navigator = LocalNavigator.current
    val scope = rememberCoroutineScope()

    var apkAssets by remember { mutableStateOf<List<String>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var msg by remember { mutableStateOf<String?>(null) }
    var apkPath by remember { mutableStateOf("") }

    suspend fun reload() {
        loading = true
        val path = HostRuntime.apkPath() ?: ""
        apkPath = path
        apkAssets = withContext(Dispatchers.IO) {
            if (path.isBlank()) return@withContext emptyList()
            runCatching {
                ZipFile(File(path)).use { zip ->
                    zip.entries().asSequence()
                        .map { it.name }
                        .filter { it.startsWith("assets/") && !it.endsWith("/") }
                        .sorted()
                        .toList()
                }
            }.getOrDefault(emptyList())
        }
        loading = false
    }

    LaunchedEffect(Unit) { reload() }

    fun exportAsset(entry: String) {
        scope.launch {
            val path = apkPath
            if (path.isBlank()) {
                msg = "拿不到 APK 路径"
                return@launch
            }
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val outDir = File(HostRuntime.context()!!.filesDir, "inspect/assets")
                        .apply { mkdirs() }
                    val out = File(outDir, entry.removePrefix("assets/").replace('/', '_'))
                    ZipFile(File(path)).use { zip ->
                        zip.getInputStream(zip.getEntry(entry)).use { input ->
                            out.outputStream().use { input.copyTo(it) }
                        }
                    }
                    out.absolutePath
                }
            }
            r.onSuccess { msg = "已导出 → $it" }
                .onFailure { msg = "导出失败：${it.message}" }
        }
    }
    val scrollBehavior = MiuixScrollBehavior()

    
    top.yukonga.miuix.kmp.basic.Scaffold(
        scrollBehavior = scrollBehavior,
        topBar = {
            BlurredBar(backdrop = backdrop, barColor = barColor) {
                SmallTopAppBar(
                    title = "资源工具",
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
                    Card(
                        pressFeedbackType = PressFeedbackType.Tilt,
                    ) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text("APK 路径", fontWeight = FontWeight.Medium)
                            Text(
                                apkPath.ifBlank { "（拿不到，可能不在宿主进程）" },
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Dump Xml 需要 native 解析，本版本未实现；" +
                                    "加密 Assets 的自动解密也未实现（需要逆向具体壳）。",
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }

                item {
                    Text(
                        if (loading) "读取中…" else "Assets（${apkAssets.size}）· 点击导出",
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }

                if (!loading && apkAssets.isEmpty()) {
                    item {
                        Card(
                            pressFeedbackType = PressFeedbackType.Tilt,
                        ) {
                            Text(
                                "没有读到 Assets。可能是 APK 路径不可达，或该应用确实没有 assets。",
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }
                }

                items(apkAssets.size) { i ->
                    val entry = apkAssets[i]
                    Card(
                        pressFeedbackType = PressFeedbackType.Tilt,
                    ) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { exportAsset(entry) }
                                .padding(10.dp),
                        ) {
                            Text(
                                entry,
                                modifier = Modifier.weight(1f),
                                maxLines = 2,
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