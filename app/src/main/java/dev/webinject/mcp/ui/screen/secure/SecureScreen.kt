package dev.webinject.mcp.ui.screen.secure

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
import dev.webinject.mcp.inspect.SecureFlagRemover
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
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.utils.overScrollVertical
import androidx.compose.ui.input.nestedscroll.nestedScroll
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/**
 * 安全限制页（二级页）：列出带 FLAG_SECURE 的窗口，一键清除。
 *
 * ## 这是干什么的
 *
 * 很多 App（银行、DRM 视频、部分游戏）会给窗口加 `FLAG_SECURE`，
 * 让系统截图 / 录屏变成黑屏。本页把带这个 flag 的窗口列出来，
 * 用户点一下就能清掉 —— 之后截图就正常了。
 *
 * ## 清除方式
 *
 * 改 `WindowManager.LayoutParams.flags` 后 `updateViewLayout`，
 * 同时尝试 `Activity.window.clearFlags`。见 [SecureFlagRemover]。
 *
 * ⚠️ 有些 App 会周期性重新设置 flag，清了过几秒又回来。这不是 bug。
 */
@Composable
fun SecureScreen(
    backdrop: LayerBackdrop?,
    barColor: Color,
) {
    val navigator = LocalNavigator.current
    val scope = rememberCoroutineScope()

    var windows by remember { mutableStateOf<List<SecureFlagRemover.SecureWindow>>(emptyList()) }
    var msg by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }

    suspend fun reload() {
        loading = true
        windows = withContext(Dispatchers.Default) {
            runCatching { SecureFlagRemover.listSecureWindows() }.getOrDefault(emptyList())
        }
        loading = false
    }

    LaunchedEffect(Unit) { reload() }
    val scrollBehavior = MiuixScrollBehavior()

    
    top.yukonga.miuix.kmp.basic.Scaffold(
        scrollBehavior = scrollBehavior,
        topBar = {
            BlurredBar(backdrop = backdrop, barColor = barColor) {
                SmallTopAppBar(
                    title = "安全限制",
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
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    Card(
                        pressFeedbackType = PressFeedbackType.Tilt,
                    ) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(
                                "全部清除",
                                fontWeight = FontWeight.Medium,
                                color = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.clickable {
                                    scope.launch {
                                        val (ok, m) = withContext(Dispatchers.Default) {
                                            SecureFlagRemover.removeSecure(-1)
                                        }
                                        msg = if (ok) "已清除全部：$m" else "失败：$m"
                                        reload()
                                    }
                                },
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "清除后截图 / 录屏不再黑屏。部分 App 会重新设置，需重复操作。",
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }

                item {
                    Text(
                        if (loading) "扫描中…" else "带 FLAG_SECURE 的窗口（${windows.size}）",
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }

                if (!loading && windows.isEmpty()) {
                    item {
                        Card(
                            pressFeedbackType = PressFeedbackType.Tilt,
                        ) {
                            Text(
                                "当前没有窗口设置 FLAG_SECURE。",
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }
                }

                items(windows, key = { it.index }) { w ->
                    Card(
                        pressFeedbackType = PressFeedbackType.Tilt,
                    ) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    scope.launch {
                                        val (ok, m) = withContext(Dispatchers.Default) {
                                            SecureFlagRemover.removeSecure(w.index)
                                        }
                                        msg = if (ok) "已清除：$m" else "失败：$m"
                                        reload()
                                    }
                                }
                                .padding(12.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(w.title, fontWeight = FontWeight.Medium)
                                Text(
                                    "flags=${w.flagsHex} · secure=${w.hasSecure}",
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                            Text("清除", color = MiuixTheme.colorScheme.primary)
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