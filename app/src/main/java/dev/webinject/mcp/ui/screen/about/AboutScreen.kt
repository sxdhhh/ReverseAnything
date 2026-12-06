package dev.webinject.mcp.ui.screen.about

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.BlendMode as ComposeBlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.webinject.mcp.BuildConfig
import dev.webinject.mcp.R
import dev.webinject.mcp.ui.component.BlurredBar
import dev.webinject.mcp.ui.component.miuix.effect.BgEffectBackground
import dev.webinject.mcp.ui.component.miuix.effect.ColorBlendToken
import dev.webinject.mcp.ui.navigation3.LocalNavigator
import dev.webinject.mcp.ui.theme.LocalEnableBlur
import dev.webinject.mcp.ui.theme.isInDarkTheme
import kotlinx.coroutines.flow.onEach
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurBlendMode
import top.yukonga.miuix.kmp.blur.BlurColors
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/**
 * 关于页（二级页）。
 *
 * ## 结构严格对齐模板 AboutMiuix.kt
 *
 * ```
 * BgEffectBackground（动态流体背景，alpha 随滚动衰减）
 *   ├─ Logo 区（固定不滚动，靠 alpha/scale 淡出）
 *   │    ├─ 图标      ← iconProgress
 *   │    ├─ 应用名    ← projectNameProgress
 *   │    └─ 版本号    ← versionCodeProgress
 *   └─ LazyColumn
 *        ├─ logoSpacer（透明占位，建立滚动锚点）
 *        └─ 卡片区（ArrowPreference 列表 + 玻璃质感卡片）
 * ```
 *
 * ## 三段视差的计算
 *
 * 按滚动距离分段触发，每段长度由元素在窗口中的实际 Y 坐标算出，
 * 不写死像素值，适配任意屏幕尺寸与字体缩放。
 *
 * ## 顶栏模糊激活
 *
 * 只有滚动超出 Logo 区时顶栏才模糊（blurActive），初始全透明让 Logo 露出。
 */
@Composable
fun AboutScreen(
    backdrop: LayerBackdrop?,
    barColor: Color,
) {
    val navigator = LocalNavigator.current
    val scrollBehavior = MiuixScrollBehavior()
    val lazyListState = rememberLazyListState()
    val density = LocalDensity.current
    val enableBlur = LocalEnableBlur.current
    val isInDark = isInDarkTheme()

    val blendColors = remember(isInDark) {
        if (isInDark) ColorBlendToken.Overlay_Thin_Light
        else ColorBlendToken.Pured_Regular_Light
    }
    val logoBlend = remember(isInDark) {
        if (isInDark) {
            listOf(
                BlendColorEntry(Color(0xe6a1a1a1), BlurBlendMode.ColorDodge),
                BlendColorEntry(Color(0x4de6e6e6), BlurBlendMode.LinearLight),
                BlendColorEntry(Color(0xff1af500), BlurBlendMode.Lab),
            )
        } else {
            listOf(
                BlendColorEntry(Color(0xcc4a4a4a), BlurBlendMode.ColorBurn),
                BlendColorEntry(Color(0xff4f4f4f), BlurBlendMode.LinearLight),
                BlendColorEntry(Color(0xff1af200), BlurBlendMode.Lab),
            )
        }
    }

    var logoHeightDp by remember { mutableStateOf(300.dp) }
    var logoAreaY by remember { mutableFloatStateOf(0f) }
    var iconY by remember { mutableFloatStateOf(0f) }
    var projectNameY by remember { mutableFloatStateOf(0f) }
    var versionCodeY by remember { mutableFloatStateOf(0f) }
    var iconProgress by remember { mutableFloatStateOf(0f) }
    var projectNameProgress by remember { mutableFloatStateOf(0f) }
    var versionCodeProgress by remember { mutableFloatStateOf(0f) }
    var initialLogoAreaY by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(lazyListState) {
        snapshotFlow { lazyListState.firstVisibleItemScrollOffset }
            .onEach { offset ->
                if (lazyListState.firstVisibleItemIndex > 0) {
                    if (iconProgress != 1f) iconProgress = 1f
                    if (projectNameProgress != 1f) projectNameProgress = 1f
                    if (versionCodeProgress != 1f) versionCodeProgress = 1f
                    return@onEach
                }
                if (initialLogoAreaY == 0f && logoAreaY > 0f) initialLogoAreaY = logoAreaY
                val refLogoAreaY = if (initialLogoAreaY > 0f) initialLogoAreaY else logoAreaY
                val stage1TotalLength = refLogoAreaY - versionCodeY
                val stage2TotalLength = versionCodeY - projectNameY
                val stage3TotalLength = projectNameY - iconY
                val versionCodeDelay = stage1TotalLength * 0.5f

                versionCodeProgress =
                    ((offset.toFloat() - versionCodeDelay) / (stage1TotalLength - versionCodeDelay).coerceAtLeast(1f)).coerceIn(0f, 1f)
                projectNameProgress =
                    ((offset.toFloat() - stage1TotalLength) / stage2TotalLength.coerceAtLeast(1f)).coerceIn(0f, 1f)
                iconProgress =
                    ((offset.toFloat() - stage1TotalLength - stage2TotalLength) / stage3TotalLength.coerceAtLeast(1f)).coerceIn(0f, 1f)
            }
            .collect { }
    }

    val scrollProgress by remember {
        derivedStateOf {
            if (lazyListState.firstVisibleItemIndex > 0) 1f else 0f
        }
    }
    val blurActive = backdrop != null && scrollProgress > 0f

    BgEffectBackground(
        dynamicBackground = true,
        modifier = Modifier.fillMaxSize(),
        isFullSize = true,
        effectBackground = true,
        alpha = { 1f - scrollProgress },
    ) {
        Box(Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 52.dp)
                    .onSizeChanged { size -> with(density) { logoHeightDp = size.height.toDp() } },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(100.dp)
                        .clipToBounds()
                        .graphicsLayer {
                            alpha = 1 - iconProgress
                            scaleX = 1 - (iconProgress * 0.05f)
                            scaleY = 1 - (iconProgress * 0.05f)
                        }
                        .onGloballyPositioned { coordinates ->
                            if (iconY != 0f) return@onGloballyPositioned
                            val y = coordinates.positionInWindow().y
                            val size = coordinates.size
                            iconY = y + size.height
                        },
                ) {
                    Image(
                        modifier = Modifier
                            .requiredSize(245.dp)
                            .then(
                                if (enableBlur && backdrop != null) {
                                    Modifier.textureBlur(
                                        backdrop = backdrop,
                                        shape = RoundedCornerShape(0.dp),
                                        blurRadius = 150f,
                                        colors = BlurColors(blendColors = logoBlend),
                                        contentBlendMode = ComposeBlendMode.DstIn,
                                        enabled = true,
                                    )
                                } else Modifier
                            ),
                        painter = painterResource(id = R.drawable.ic_launcher_foreground),
                        colorFilter = ColorFilter.tint(colorScheme.onBackground),
                        contentDescription = null,
                    )
                }

                Text(
                    modifier = Modifier
                        .padding(top = 12.dp, bottom = 5.dp)
                        .onGloballyPositioned { coordinates ->
                            if (projectNameY != 0f) return@onGloballyPositioned
                            val y = coordinates.positionInWindow().y
                            val size = coordinates.size
                            projectNameY = y + size.height
                        }
                        .graphicsLayer {
                            alpha = 1 - projectNameProgress
                            scaleX = 1 - (projectNameProgress * 0.05f)
                            scaleY = 1 - (projectNameProgress * 0.05f)
                        }
                        .then(
                            if (enableBlur && backdrop != null) {
                                Modifier.textureBlur(
                                    backdrop = backdrop,
                                    shape = RoundedCornerShape(0.dp),
                                    blurRadius = 150f,
                                    colors = BlurColors(blendColors = logoBlend),
                                    contentBlendMode = ComposeBlendMode.DstIn,
                                    enabled = true,
                                )
                            } else Modifier
                        ),
                    text = BuildConfig.MODULE_NAME,
                    color = colorScheme.onBackground,
                    fontWeight = FontWeight.Bold,
                    fontSize = 35.sp,
                )

                Text(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            alpha = 1 - versionCodeProgress
                            scaleX = 1 - (versionCodeProgress * 0.05f)
                            scaleY = 1 - (versionCodeProgress * 0.05f)
                        }
                        .onGloballyPositioned { coordinates ->
                            if (versionCodeY != 0f) return@onGloballyPositioned
                            val y = coordinates.positionInWindow().y
                            val size = coordinates.size
                            versionCodeY = y + size.height
                        },
                    color = colorScheme.onSurfaceVariantSummary,
                    text = "版本 ${BuildConfig.VERSION_NAME} · 作者 ${BuildConfig.AUTHOR}",
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                )
            }

            LazyColumn(
                state = lazyListState,
                modifier = Modifier
                    .fillMaxSize()
                    .scrollEndHaptic()
                    .overScrollVertical()
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
                contentPadding = PaddingValues(0.dp),
                overscrollEffect = null,
            ) {
                item(key = "logoSpacer") {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(logoHeightDp + 126.dp)
                            .onGloballyPositioned { coordinates ->
                                val y = coordinates.positionInWindow().y
                                val size = coordinates.size
                                logoAreaY = y + size.height
                            },
                        contentAlignment = Alignment.TopCenter,
                    ) { }
                }

                item(key = "about") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        GlassCard(enableBlur && backdrop != null, backdrop, blendColors) {
                            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                                Text("功能", fontWeight = FontWeight.Medium)
                                Spacer(Modifier.height(8.dp))
                                listOf(
                                    "给所有 WebView 注入 eruda 控制台",
                                    "抓包并落盘到本地",
                                    "起 MCP 服务供 AI 调用",
                                    "暴露 LSPosed 作用域管理",
                                    "布局 / 类 / Dex / 内存 / 资源等逆向工具",
                                ).forEach {
                                    Text(
                                        text = "· $it",
                                        color = colorScheme.onSurfaceVariantSummary,
                                        modifier = Modifier.padding(vertical = 2.dp),
                                    )
                                }
                            }
                        }

                        GlassCard(enableBlur && backdrop != null, backdrop, blendColors) {
                            Column(Modifier.fillMaxWidth()) {
                                Text("致谢", fontWeight = FontWeight.Medium, modifier = Modifier.padding(16.dp))
                                listOf(
                                    "miuix —— KernelSU 风格 Compose 组件库",
                                    "libxposed —— modern Xposed API 与 service 接口",
                                    "KernelSU-Style-UI-Kit —— UI 骨架参考",
                                    "eruda —— 移动端前端调试面板",
                                ).forEach { line ->
                                    ArrowPreference(title = line, onClick = { })
                                }
                            }
                        }

                        Spacer(Modifier.height(24.dp))
                    }
                }
            }

            BlurredBar(
                backdrop = backdrop,
                barColor = barColor,
                blurActive = blurActive,
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                SmallTopAppBar(
                    title = "关于",
                    color = Color.Transparent,
                    navigationIcon = {
                        IconButton(onClick = { navigator.pop() }) {
                            Icon(
                                imageVector = MiuixIcons.Regular.Back,
                                contentDescription = "返回",
                            )
                        }
                    },
                )
            }
        }
    }
}

/**
 * 玻璃质感卡片 —— 模板 About 页的卡片样式。
 *
 * 卡片自身挂 textureBlur，浮在流体背景上呈现真实折射。
 * 用户关闭模糊时退回普通 surface 卡片。
 */
@Composable
private fun GlassCard(
    enableBlur: Boolean,
    backdrop: LayerBackdrop?,
    blendColors: List<BlendColorEntry>,
    content: @Composable () -> Unit,
) {
    Card(
        pressFeedbackType = PressFeedbackType.Tilt,
        modifier = Modifier
            .padding(horizontal = 12.dp)
            .fillMaxWidth()
            .then(
                if (enableBlur && backdrop != null) {
                    Modifier.textureBlur(
                        backdrop = backdrop,
                        shape = RoundedCornerShape(16.dp),
                        blurRadius = 60f,
                        colors = BlurColors(blendColors = blendColors),
                        enabled = true,
                    )
                } else Modifier
            ),
        colors = CardDefaults.defaultColors(
            if (enableBlur) Color.Transparent else colorScheme.surfaceContainer,
            Color.Transparent,
        ),
    ) {
        content()
    }
}
