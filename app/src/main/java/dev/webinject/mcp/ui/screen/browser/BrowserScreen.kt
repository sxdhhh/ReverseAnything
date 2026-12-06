package dev.webinject.mcp.ui.screen.browser

import android.webkit.WebView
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.webinject.mcp.ui.component.BlurredBar
import dev.webinject.mcp.ui.navigation3.LocalNavigator
import dev.webinject.mcp.xposed.WebViewRegistry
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
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.utils.overScrollVertical
import androidx.compose.ui.input.nestedscroll.nestedScroll
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/**
 * 浏览器调试页（二级页）：列出进程内 WebView + 执行任意 JS。
 *
 * ## 为什么必须在宿主进程
 *
 * [WebViewRegistry] 是**进程内**注册表。只有在宿主进程内打开本页，
 * 才能看到该应用的 WebView。模块自己进程里永远是空列表。
 *
 * ## 执行 JS 的线程约束
 *
 * `evaluateJavascript` **必须在 UI 线程**调用。这里用 `Dispatchers.Main`。
 * 回调也回到主线程，所以结果用 state 接。
 */
@Composable
fun BrowserScreen(
    backdrop: LayerBackdrop?,
    barColor: Color,
) {
    val navigator = LocalNavigator.current
    val scope = rememberCoroutineScope()

    var webviews by remember { mutableStateOf<List<Pair<WebView, String>>>(emptyList()) }
    var js by remember { mutableStateOf("document.title") }
    var result by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<WebView?>(null) }

    fun refresh() {
        WebViewRegistry.prune()
        webviews = WebViewRegistry.alive()
        if (selected == null) selected = webviews.firstOrNull()?.first
    }

    LaunchedEffect(Unit) { refresh() }

    fun runJs() {
        val wv = selected ?: run {
            result = "先选一个 WebView"
            return
        }
        scope.launch {
            withContext(Dispatchers.Main) {
                runCatching {
                    wv.evaluateJavascript(js) { r ->
                        result = r
                    }
                }.onFailure {
                    result = "执行失败：${it.javaClass.simpleName}: ${it.message}"
                }
            }
        }
    }
    val scrollBehavior = MiuixScrollBehavior()

    
    top.yukonga.miuix.kmp.basic.Scaffold(
        scrollBehavior = scrollBehavior,
        topBar = {
            BlurredBar(backdrop = backdrop, barColor = barColor) {
                SmallTopAppBar(
                    title = "浏览器调试",
                    color = if (backdrop != null) Color.Transparent
                    else MiuixTheme.colorScheme.surface,
                    navigationIcon = {
                        IconButton(onClick = { navigator.pop() }) {
                            Icon(MiuixIcons.Regular.Back, "返回")
                        }
                    },
                    actions = {
                        IconButton(onClick = { refresh() }) {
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
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Text(
                    "进程内 WebView（${webviews.size}）",
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }

            if (webviews.isEmpty()) {
                item {
                    Card(
                        pressFeedbackType = PressFeedbackType.Tilt,
                    ) {
                        Text(
                            "当前进程没有活跃 WebView。本页需要在宿主进程内打开。" +
                                "如果确实有网页在跑，点右上角刷新。",
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            }

            items(webviews.size) { i ->
                val (wv, pkg) = webviews[i]
                val isSelected = selected === wv
                Card(
                    pressFeedbackType = PressFeedbackType.Tilt,
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable { selected = wv }
                            .padding(12.dp),
                    ) {
                        Text(
                            (if (isSelected) "● " else "○ ") + (wv.url ?: "(无 URL)"),
                            fontWeight = if (isSelected) FontWeight.Medium else null,
                            color = if (isSelected) MiuixTheme.colorScheme.primary
                            else MiuixTheme.colorScheme.onSurface,
                            maxLines = 2,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "包名 $pkg · 标题 ${wv.title ?: "-"}",
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                        )
                    }
                }
            }

            item {
                Card(
                    pressFeedbackType = PressFeedbackType.Tilt,
                ) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text("执行 JavaScript", fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(6.dp))
                        TextField(
                            value = js,
                            onValueChange = { js = it },
                            label = "JS 代码",
                            modifier = Modifier.fillMaxWidth()
                    .scrollEndHaptic()
                    .overScrollVertical()
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "执行",
                            color = MiuixTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.clickable { runJs() },
                        )
                    }
                }
            }

            result?.let { r ->
                item {
                    Card(
                        pressFeedbackType = PressFeedbackType.Tilt,
                    ) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text("结果", fontWeight = FontWeight.Medium)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                r.take(4000),
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
            }
        }
    }
}