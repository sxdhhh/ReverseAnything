package dev.webinject.mcp.ui.screen.layout

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.webinject.mcp.inspect.ViewCapture
import dev.webinject.mcp.inspect.ViewInspector
import dev.webinject.mcp.inspect.ViewNode
import dev.webinject.mcp.inspect.ViewOps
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
import top.yukonga.miuix.kmp.icon.extended.ChevronForward
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.utils.overScrollVertical
import androidx.compose.ui.input.nestedscroll.nestedScroll
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/**
 * 布局检查页（二级页）：完整 View 树。
 *
 * ## 为什么在宿主进程里才有效
 *
 * `ViewInspector.capture()` 反射 `WindowManagerGlobal.mViews`，拿的是
 * **当前进程**的所有窗口。所以本页只有在宿主进程内嵌面板里打开才有数据；
 * 在模块自己进程里打开会得到空树（面板会提示）。
 *
 * ## 交互
 *
 * - 顶部「刷新」重新采集；
 * - 树节点可展开 / 收起（`animateFloatAsState` 转箭头）；
 * - 点节点看详情（宽高 / padding / 文本 / 是否可点）；
 * - 详情里可执行 hide / show / remove。
 *
 * ⚠️ index 只在一轮采集内有效，刷新后旧 index 全部失效。
 */
@Composable
fun LayoutScreen(
    backdrop: LayerBackdrop?,
    barColor: Color,
) {
    val navigator = LocalNavigator.current
    val scope = rememberCoroutineScope()

    var capture by remember { mutableStateOf<ViewCapture?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var detailIndex by remember { mutableStateOf<Int?>(null) }
    var actionMsg by remember { mutableStateOf<String?>(null) }
    // 展开的节点 index 集合
    val expanded = remember { mutableStateListOf<Int>() }

    suspend fun reload() {
        loading = true
        error = null
        val r = withContext(Dispatchers.Default) {
            runCatching { ViewInspector.capture() }
        }
        r.onSuccess {
            capture = it
            expanded.clear()
        }.onFailure {
            error = "${it.javaClass.simpleName}: ${it.message}"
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
                    title = "布局检查",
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
            when {
                loading -> CenterHint { CircularProgressIndicator() }

                error != null -> CenterHint {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("采集失败", fontWeight = FontWeight.Medium, color = Color(0xFFB3261E))
                        Spacer(Modifier.height(6.dp))
                        Text(error!!, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "提示：本页需要在宿主进程内的面板中打开才有 View 树。" +
                                "在模块自己进程里打开会是空的。",
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }

                capture == null || capture!!.windows.isEmpty() -> CenterHint {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("没有可采集的窗口", fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "当前进程里没有 Activity / Dialog 窗口。" +
                                "请确认模块已注入目标应用，并在该应用内打开面板。",
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }

                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize()
                    .scrollEndHaptic()
                    .overScrollVertical()
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
            overscrollEffect = null,
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        Text(
                            "共 ${capture!!.windows.size} 个窗口 / " +
                                "${capture!!.totalNodes} 个节点",
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }
                    items(capture!!.windows, key = { it.index }) { w ->
                        WindowCard(
                            window = w,
                            expanded = expanded,
                            onToggleExpand = { idx ->
                                if (idx in expanded) expanded.remove(idx) else expanded.add(idx)
                            },
                            onDetail = { detailIndex = it },
                        )
                    }
                }
            }

            // 详情浮层
            detailIndex?.let { idx ->
                ViewDetailSheet(
                    index = idx,
                    onDismiss = { detailIndex = null },
                    onAction = { msg ->
                        actionMsg = msg
                        scope.launch { reload() }
                    },
                )
            }

            actionMsg?.let { msg ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .padding(16.dp),
                ) {
                    Card(
                        pressFeedbackType = PressFeedbackType.Tilt,
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(msg, modifier = Modifier.weight(1f))
                            Text(
                                "关闭",
                                color = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.clickable { actionMsg = null },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CenterHint(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) { content() }
    }
}

/** 一个窗口的卡片：标题 + 根节点树。 */
@Composable
private fun WindowCard(
    window: dev.webinject.mcp.inspect.WindowNode,
    expanded: MutableList<Int>,
    onToggleExpand: (Int) -> Unit,
    onDetail: (Int) -> Unit,
) {
    Card(
        pressFeedbackType = PressFeedbackType.Tilt,
    ) {
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Text(
                "${window.title}  ${window.width}×${window.height}",
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            NodeRow(window.view, expanded, onToggleExpand, onDetail)
        }
    }
}

/** 递归渲染一个节点。 */
@Composable
private fun NodeRow(
    node: ViewNode,
    expanded: MutableList<Int>,
    onToggleExpand: (Int) -> Unit,
    onDetail: (Int) -> Unit,
) {
    val hasChildren = node.children.isNotEmpty()
    val isExpanded = node.index in expanded
    val rotation by animateFloatAsState(
        targetValue = if (isExpanded) 90f else 0f,
        label = "chevron",
    )

    Column(
        Modifier
            .fillMaxWidth()
            .animateContentSize(),   // 展开/收起时高度平滑过渡
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onDetail(node.index) }
                .padding(
                    start = 16.dp + (node.depth * 14).dp,
                    end = 16.dp,
                    top = 6.dp,
                    bottom = 6.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (hasChildren) {
                Icon(
                    imageVector = MiuixIcons.Regular.ChevronForward,
                    contentDescription = if (isExpanded) "收起" else "展开",
                    modifier = Modifier
                        .size(16.dp)
                        .graphicsLayer { rotationZ = rotation }
                        .clickable { onToggleExpand(node.index) },
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            } else {
                Spacer(Modifier.size(16.dp))
            }
            Spacer(Modifier.size(6.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = node.simpleName + if (node.id.isNotBlank()) " #${node.id}" else "",
                    fontWeight = if (node.clickable) FontWeight.Medium else null,
                    color = if (node.clickable) MiuixTheme.colorScheme.primary
                    else MiuixTheme.colorScheme.onSurface,
                )
                val label = node.text ?: node.contentDescription
                if (!label.isNullOrBlank()) {
                    Text(
                        text = label.take(60),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
            Text(
                "${node.width}×${node.height}",
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }

        AnimatedVisibility(
            visible = isExpanded,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            Column {
                node.children.forEach { child ->
                    NodeRow(child, expanded, onToggleExpand, onDetail)
                }
            }
        }
    }
}

/** 节点详情浮层（底部卡片）。 */
@Composable
private fun ViewDetailSheet(
    index: Int,
    onDismiss: () -> Unit,
    onAction: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val detail = remember(index) { ViewInspector.detail(index) }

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
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .padding(12.dp),
        ) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text(
                    detail?.className ?: "节点 $index 已失效（请刷新）",
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(8.dp))
                detail?.let { d ->
                    listOf(
                        "尺寸" to "${d.width}×${d.height}",
                        "位置" to "(${d.x.toInt()}, ${d.y.toInt()})",
                        "padding" to d.padding,
                        "margin" to d.margin,
                        "可见" to d.visibility.toString(),
                        "可点击" to "${d.clickable}（监听器 ${d.hasClickListener}）",
                        "背景" to d.background,
                        "文本" to (d.text?.text ?: "-"),
                        "字号" to (d.text?.let { "${it.textSize}sp" } ?: "-"),
                    ).forEach { (k, v) ->
                        Row(Modifier.padding(vertical = 2.dp)) {
                            Text(
                                "$k：",
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                            Text(v)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        SheetAction("隐藏") {
                            val r = ViewOps.setVisibility(index, false)
                            onAction(r.message)
                        }
                        SheetAction("显示") {
                            val r = ViewOps.setVisibility(index, true)
                            onAction(r.message)
                        }
                        SheetAction("移除") {
                            val r = ViewOps.remove(index)
                            onAction(r.message)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetAction(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
    ) {
        Text(label, color = MiuixTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
    }
}