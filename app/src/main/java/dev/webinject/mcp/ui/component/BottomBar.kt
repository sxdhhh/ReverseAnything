package dev.webinject.mcp.ui.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.GridView
import top.yukonga.miuix.kmp.icon.extended.Home
import top.yukonga.miuix.kmp.icon.extended.ListView
import top.yukonga.miuix.kmp.icon.extended.Settings
import top.yukonga.miuix.kmp.theme.MiuixTheme
import dev.webinject.mcp.ui.component.miuix.animation.DampedDragAnimation
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.layout.onSizeChanged

/**
 * 底部导航栏的四个目标。
 *
 * 与用户指定的 tab 布局一致：主页 / 作用软件 / 功能 / 设置。
 */
enum class BottomTab(
    val label: String,
    val icon: ImageVector,
) {
    // 图标名已逐个核对 miuix-icons 0.9.4 的 extended/ 目录，全部存在。
    Home("主页", MiuixIcons.Regular.Home),
    Scope("作用软件", MiuixIcons.Regular.ListView),
    Tools("功能", MiuixIcons.Regular.GridView),
    Settings("设置", MiuixIcons.Regular.Settings),
}

/**
 * 底部导航栏：贴底 [NavigationBar] 形态（浮层形态见 [FloatingNavigationBar]）。
 *
 * 之所以提供两种形态（对齐模板的 `BottomBarMiuix`）：
 *  - 贴底：稳定、无需模糊，低版本机型友好；
 *  - 浮层：内容从玻璃下穿过，观感更好（用户要的「液态玻璃」）。
 *
 * 形态由设置里的 [dev.webinject.mcp.settings.Settings.floatingBottomBar] 决定。
 *
 * @param backdrop 高版本渐变模糊采样源；null 时走纯色蒙版降级
 * @param barColor 蒙版颜色（自定义背景色或跟随莫奈）
 */
@Composable
fun BottomNavigationBar(
    tabs: List<BottomTab>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    backdrop: LayerBackdrop?,
    floating: Boolean,
    barColor: Color,
    modifier: Modifier = Modifier,
) {
    if (floating) {
        FloatingNavigationBar(tabs, selectedIndex, onSelected, backdrop, barColor, modifier)
    } else {
        DockedNavigationBar(tabs, selectedIndex, onSelected, backdrop, barColor, modifier)
    }
}

/** 贴底形态：miuix 的 NavigationBar 铺满宽度，底缘吃 navigationBars inset。 */
@Composable
private fun DockedNavigationBar(
    tabs: List<BottomTab>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    backdrop: LayerBackdrop?,
    barColor: Color,
    modifier: Modifier = Modifier,
) {
    BlurredBar(
        backdrop = backdrop,
        barColor = barColor,
        modifier = modifier,
    ) {
        NavigationBar(
            modifier = Modifier.fillMaxWidth(),
            color = if (backdrop != null) Color.Transparent else MiuixTheme.colorScheme.surface,
        ) {
            tabs.forEachIndexed { index, tab ->
                NavigationBarItem(
                    // ⚠️ 不要传 Modifier.weight(1f)：NavigationBarItem 内部
                    // 已经对根 Column 施加了 .weight(1f)（见其源码第 158 行附近）。
                    // 再叠加一次会让父 Row 把权重算两次，导致 tab 宽度不均。
                    icon = tab.icon,
                    label = tab.label,
                    selected = selectedIndex == index,
                    onClick = { onSelected(index) },
                )
            }
        }
    }
}

/**
 * 浮层形态：底栏浮在内容之上，内容可以从它下面穿过（用户要的液态玻璃观感）。
 *
 * 关键点（对齐模板的 FloatingBottomBar 语义）：
 *  - 用 `Box` 悬浮，不占内容布局空间；
 *  - 底部留 `12dp + navigationBars` 的呼吸间距；
 *  - 自身圆角 + 阴影，配合渐变模糊 / 纯色蒙版。
 *
 * 与模板的差异：模板那套依赖它自己的 liquid 组件（lens / vibrancy /
 * InteractiveHighlight），那些不在 miuix 里。这里用 miuix 原生 + 我们的
 * [BlurredBar] 实现同等观感，依赖面更小、更稳。
 */
@Composable
private fun FloatingNavigationBar(
    tabs: List<BottomTab>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    backdrop: LayerBackdrop?,
    barColor: Color,
    modifier: Modifier = Modifier,
) {
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val shape = RoundedCornerShape(28.dp)
    val density = LocalDensity.current

    // ── 滑块拖拽动画（模板同款：DampedDragAnimation 驱动指示器位置）──
    val animationScope = rememberCoroutineScope()
    var totalWidthPx by remember { mutableStateOf(0f) }
    var lastIndex by remember { mutableIntStateOf(selectedIndex) }
    val tabCount = tabs.size
    val tabWidthPx = if (tabCount > 0) totalWidthPx / tabCount else 0f

    val holder = remember { arrayOfNulls<DampedDragAnimation>(1) }
    val dragAnim = remember(animationScope, tabCount) {
        DampedDragAnimation(
            animationScope = animationScope,
            initialValue = selectedIndex.toFloat(),
            valueRange = 0f..(tabCount - 1).coerceAtLeast(0).toFloat(),
            visibilityThreshold = 0.001f,
            initialScale = 1f,
            pressedScale = 1.08f,
            onDragStarted = { },
            onDragStopped = {
                val target = targetValue.roundToInt().coerceIn(0, tabCount - 1)
                if (target != lastIndex) {
                    lastIndex = target
                    onSelected(target)
                }
                animateToValue(target.toFloat())
            },
            onDrag = { _, dragAmount ->
                if (tabWidthPx > 0) {
                    updateValue(
                        (targetValue + dragAmount.x / tabWidthPx)
                            .coerceIn(0f, (tabCount - 1).toFloat())
                    )
                }
            },
        ).also { holder[0] = it }
    }

    // 外部选中项变化 → 滑块跟过去
    LaunchedEffect(selectedIndex) {
        if (selectedIndex != lastIndex) {
            lastIndex = selectedIndex
            dragAnim.animateToValue(selectedIndex.toFloat())
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = navBottom + 12.dp)
            .padding(horizontal = 16.dp)
            .shadow(12.dp, shape, clip = false)
            .clip(shape),
    ) {
        BlurredBar(
            backdrop = backdrop,
            barColor = barColor,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .onSizeChanged { totalWidthPx = it.width.toFloat() },
            ) {
                // 滑块指示器：位置由 dragAnim.value 驱动，可拖拽
                if (tabWidthPx > 0) {
                    Box(
                        modifier = Modifier
                            .offset {
                                IntOffset(
                                    x = (dragAnim.value * tabWidthPx).roundToInt(),
                                    y = 0,
                                )
                            }
                            .width(with(density) { tabWidthPx.toDp() })
                            .height(64.dp)
                            .padding(horizontal = 6.dp, vertical = 8.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.12f))
                            // 拖拽手势挂在滑块上 —— 可直接左右拖动切换 tab
                            .then(dragAnim.modifier),
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(64.dp)
                        .padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    tabs.forEachIndexed { index, tab ->
                        FloatingTabItem(
                            tab = tab,
                            selected = selectedIndex == index,
                            onClick = { onSelected(index) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 浮层底栏的单个 tab。
 *
 * 选中态：图标与文字用 `primary`，并加一层 pill 形状的浅色底。
 * 未选中：`onSurfaceVariant`。
 */
@Composable
private fun FloatingTabItem(
    tab: BottomTab,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val color = if (selected) MiuixTheme.colorScheme.primary
    else MiuixTheme.colorScheme.onSurfaceVariantSummary
    val pillColor = MiuixTheme.colorScheme.primary.copy(alpha = 0.12f)

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .then(
                if (selected) {
                    Modifier.clip(RoundedCornerShape(18.dp))
                } else {
                    Modifier
                }
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        Icon(
            imageVector = tab.icon,
            contentDescription = tab.label,
            tint = color,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = tab.label,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            color = color,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Visible,
        )
    }
}