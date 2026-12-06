package dev.webinject.mcp.ui.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import dev.webinject.mcp.settings.Settings
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurColors
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.ProgressiveBlur
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.progressiveTextureBlur
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 顶栏渐变蒙版 —— 高版本真模糊，低版本纯色蒙版降级。
 *
 * ## 两档实现（用户明确要求「低版本自动降级」）
 *
 * | 档位 | 条件 | 实现 |
 * |---|---|---|
 * | 高版本 | API 33+ 且用户开了模糊 | miuix `progressiveTextureBlur`，真渐变模糊 |
 * | 低版本 | API < 33（或用户关了模糊） | **纯色蒙版透明度渐变**，非模糊 |
 *
 * 低版本不做模糊（RenderEffect 要 API 31、RuntimeShader 要 API 33），
 * 改为画一层**纵向 alpha 渐变的纯色蒙版**：顶部 alpha 高、向下渐隐到 0。
 * 视觉上与渐变模糊的「上强下清」一致，只是没有真实模糊采样。
 *
 * ## 颜色来源（用户要求：跟随莫奈取色 + 可自定义）
 *
 * [resolveBarColor] 的取值顺序：
 *  1. 设置 → 外观里的自定义背景色（用户填的 `#RRGGBB` / `#AARRGGBB`）；
 *  2. 没填或格式非法 → 跟随主题 `MiuixTheme.colorScheme.surface`
 *     —— 莫奈模式下这就是系统动态取色的结果。
 *
 * ## 采样源纪律（踩过的坑，务必保持）
 *
 * 高版本采样源（backdrop）必须**只含内容、不含顶栏自身**：
 *  - 内容层挂 `Modifier.layerBackdrop(backdrop)`；
 *  - 顶栏自己不进采样源，否则「玻璃折射玻璃」重影。
 * 顶栏本体 `color = Color.Transparent`，让下层蒙版透出来。
 */

/** 蒙版顶部 alpha（不透明度，0..1）。 */
private const val MASK_TOP_ALPHA = 0.87f

/** 蒙版底部 alpha —— 完全透明，让内容自然穿出。 */
private const val MASK_BOTTOM_ALPHA = 0f

/**
 * 判断运行时渐变模糊是否可用。
 *
 * miuix 的 `progressiveTextureBlur` 依赖 RenderEffect（API 31）与
 * RuntimeShader（API 33）。低于 33 上调用会失败，所以先过判断。
 */
@Composable
fun isBlurSupported(): Boolean =
    android.os.Build.VERSION.SDK_INT >= 33 &&
        runCatching { top.yukonga.miuix.kmp.shader.isRenderEffectSupported() }
            .getOrDefault(false)

/**
 * 解析顶栏蒙版颜色。
 *
 * 顺序：用户自定义背景色 → 跟随主题（莫奈取色）。
 *
 * 用户输入必须是 `#RRGGBB` 或 `#AARRGGBB`。格式不合法（或空串）
 * 时回退到 `MiuixTheme.colorScheme.surface`，即跟随主题。
 */
@Composable
fun resolveBarColor(settings: Settings): Color {
    val raw = settings.backgroundColor.trim()
    if (raw.isNotEmpty()) {
        val parsed = runCatching { android.graphics.Color.parseColor(raw) }.getOrNull()
        if (parsed != null) return Color(parsed)
    }
    return MiuixTheme.colorScheme.surface
}

/**
 * 创建内容区的高版本采样源。
 *
 * 采样源 = `drawRect(surface色)` + `drawContent()`。
 * 打底色用当前蒙版色（[resolveBarColor]）：顶栏区域恰好只采到打底层时，
 * 顶栏底色 == 页面底色，视觉上只剩「磨砂过渡」，没有分块感。
 *
 * `enableBlur` 为 false 或设备不支持时返回 null，调用方走降级路径。
 */
@Composable
fun rememberContentBackdrop(enableBlur: Boolean, barColor: Color): LayerBackdrop? {
    if (!enableBlur || !isBlurSupported()) return null
    return rememberLayerBackdrop {
        drawRect(barColor)
        drawContent()
    }
}

/**
 * 统一的顶栏蒙版容器。
 *
 * 按档位分流：
 *  - 高版本（[backdrop] != null）→ 真渐变模糊（[progressiveTextureBlur]）；
 *  - 低版本（[backdrop] == null）→ 纯色蒙版 alpha 渐变（drawBehind 画 Brush）。
 *
 * `content` 只负责渲染顶栏本体（标题 / 返回键 / 动作），不关心蒙版类型。
 * 顶栏本体的 `color` 应设为 `Color.Transparent`，让蒙版透出来。
 */
@Composable
fun BlurredBar(
    backdrop: LayerBackdrop?,
    barColor: Color,
    blurActive: Boolean = true,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier.fillMaxWidth()) {
        if (blurActive && backdrop != null) {
            // 高版本 + 激活：真渐变模糊
            Box(
                Modifier
                    .fillMaxSize()
                    .progressiveTextureBlur(
                        backdrop = backdrop,
                        shape = RectangleShape,
                        blurRadius = 10f,
                        gradient = ProgressiveBlur.Top.copy(curve = 2.2f),
                        colors = BlurColors(
                            blendColors = listOf(
                                BlendColorEntry(color = barColor.copy(alpha = 0.30f)),
                            ),
                        ),
                    )
            )
        } else if (blurActive) {
            // 低版本（或未激活）：纯色蒙版 alpha 渐变（非模糊）
            val brush = Brush.verticalGradient(
                0.0f to barColor.copy(alpha = MASK_TOP_ALPHA),
                1.0f to barColor.copy(alpha = MASK_BOTTOM_ALPHA),
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .drawBehind { drawRect(brush = brush) }
            )
        }
        content()
    }
}

/**
 * 把内容层挂到高版本采样源上。
 *
 * 页面内容要「被顶栏渐变模糊采到」，必须挂这个。没有它，
 * 顶栏区域采到的只有打底色，模糊等于没有。
 *
 * 低版本（backdrop 为 null）时原样返回。
 */
fun Modifier.layered(backdrop: LayerBackdrop?): Modifier =
    if (backdrop != null) layerBackdrop(backdrop) else this