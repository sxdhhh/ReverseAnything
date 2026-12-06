package dev.webinject.mcp.ui.screen.classbrowse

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
import dev.webinject.mcp.inspect.ClassInspector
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
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.utils.overScrollVertical
import androidx.compose.ui.input.nestedscroll.nestedScroll
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/**
 * 类浏览页（二级页）：类加载器列表 + 类名搜索 + 类结构预览。
 *
 * ## 搜索用的是自己写的 dex 解析
 *
 * [ClassInspector.search] 直接读 dex 的 `type_ids` → `string_ids`，
 * 不依赖 DexKit（那个库还没引入）。 全部在宿主进程内做，
 * 所以只能搜到**已经加载进这个进程**的类。
 *
 * ## 预览为什么要 initialize = false
 *
 * `Class.forName(name, false, loader)` 不触发静态初始化块。
 * 这一点很关键：加固壳常在 `<clinit>` 里做风控检测，
 * 一初始化就可能被踢出。见 [ClassInspector.previewClass] 的实现注释。
 */
@Composable
fun ClassBrowseScreen(
    backdrop: LayerBackdrop?,
    barColor: Color,
) {
    val navigator = LocalNavigator.current
    val scope = rememberCoroutineScope()

    var query by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<ClassInspector.ClassHit>>(emptyList()) }
    var loaders by remember { mutableStateOf<List<ClassInspector.LoaderInfo>>(emptyList()) }
    var preview by remember { mutableStateOf<ClassInspector.ClassStructure?>(null) }
    var searching by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }

    suspend fun reloadLoaders() {
        loaders = withContext(Dispatchers.Default) {
            runCatching { ClassInspector.listLoaders(includeSystem = false) }
                .getOrDefault(emptyList())
        }
    }

    fun doSearch() {
        if (query.isBlank()) {
            hits = emptyList()
            return
        }
        scope.launch {
            searching = true
            hits = withContext(Dispatchers.Default) {
                runCatching { ClassInspector.search(query, 300) }.getOrDefault(emptyList())
            }
            searching = false
        }
    }

    LaunchedEffect(Unit) { reloadLoaders() }
    val scrollBehavior = MiuixScrollBehavior()

    
    top.yukonga.miuix.kmp.basic.Scaffold(
        scrollBehavior = scrollBehavior,
        topBar = {
            BlurredBar(backdrop = backdrop, barColor = barColor) {
                SmallTopAppBar(
                    title = "类浏览",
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
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    TextField(
                        value = query,
                        onValueChange = {
                            query = it
                            doSearch()
                        },
                        label = "类名（支持 * 通配，如 com.app.*Activity）",
                        modifier = Modifier.fillMaxWidth()
                    .scrollEndHaptic()
                    .overScrollVertical()
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
                        singleLine = true,
                    )
                }

                item {
                    Text(
                        "已加载的 ClassLoader（${loaders.size}）",
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                items(loaders, key = { it.index }) { l ->
                    Card(
                        pressFeedbackType = PressFeedbackType.Tilt,
                    ) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text("#${l.index} ${l.className}", fontWeight = FontWeight.Medium)
                            Text(
                                "${l.classCount} 个类 · ${l.paths.size} 个 dex",
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }

                if (query.isNotBlank()) {
                    item {
                        Text(
                            if (searching) "搜索中…" else "搜索结果（${hits.size}）",
                            fontWeight = FontWeight.Medium,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    if (hits.isEmpty() && !searching) {
                        item {
                            Card(
                                pressFeedbackType = PressFeedbackType.Tilt,
                            ) {
                                Text(
                                    "没有匹配的类。注意只能搜到已加载进当前进程的类。",
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier.padding(16.dp),
                                )
                            }
                        }
                    }
                    items(hits, key = { "${it.loaderIndex}_${it.className}" }) { h ->
                        Card(
                            pressFeedbackType = PressFeedbackType.Tilt,
                        ) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        scope.launch {
                                            val r = withContext(Dispatchers.Default) {
                                                runCatching { ClassInspector.previewClass(h.className) }
                                            }
                                            preview = r.getOrNull()
                                            if (preview == null) {
                                                msg = "无法预览：${h.className}"
                                            }
                                        }
                                    }
                                    .padding(12.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(h.className, fontWeight = FontWeight.Medium)
                                    Text(
                                        "Loader #${h.loaderIndex} · ${h.loaderClass}",
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            preview?.let { p ->
                ClassPreviewSheet(p) { preview = null }
            }

            msg?.let { m ->
                Box(
                    Modifier.fillMaxWidth().align(Alignment.BottomCenter).padding(16.dp),
                ) {
                    Card(
                        pressFeedbackType = PressFeedbackType.Tilt,
                    ) {
                        Text(m, modifier = Modifier.padding(12.dp))
                    }
                }
            }
        }
    }
}

/** 类结构浮层：字段 + 方法。 */
@Composable
private fun ClassPreviewSheet(p: ClassInspector.ClassStructure, onDismiss: () -> Unit) {
    val scroll = rememberScrollState()
    Box(
        Modifier
            .fillMaxSize()
            .clickable(interactionSource = null, indication = null, onClick = onDismiss),
    ) {
        Card(
        pressFeedbackType = PressFeedbackType.Tilt,
            Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .padding(12.dp),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
                    .verticalScroll(scroll),
            ) {
                Text(p.className, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                Text(
                    "父类 ${p.superclass}",
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                if (p.interfaces.isNotEmpty()) {
                    Text(
                        "接口 ${p.interfaces.joinToString()}",
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text("字段（${p.fields.size}）", fontWeight = FontWeight.Medium)
                p.fields.take(80).forEach { f ->
                    Text(
                        f.signature,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text("方法（${p.methods.size}）", fontWeight = FontWeight.Medium)
                p.methods.take(120).forEach { m ->
                    Text(
                        m.signature,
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