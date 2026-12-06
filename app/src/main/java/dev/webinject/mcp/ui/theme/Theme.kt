package dev.webinject.mcp.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.Stable
import dev.webinject.mcp.settings.Settings
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.ThemeColorSpec
import top.yukonga.miuix.kmp.theme.ThemePaletteStyle

/**
 * 颜色模式：用户在设置页选的「莫奈取色 / 固定亮色 / 固定暗色 / 跟随系统」。
 *
 * 映射到 miuix 的 [ColorSchemeMode]：
 *  - Monet（跟随壁纸）：`MonetSystem`，miuix 会用系统壁纸种子生成全套色阶；
 *  - 固定亮色：`Light`；固定暗色：`Dark`；
 *  - 跟随系统（不用莫奈）：`System`。
 *
 * miuix 的 [ThemeController] 原生支持 Monet，所以「支持跟随壁纸莫奈取色」
 * 就是直接把它用起来，不需要自己实现取色逻辑。
 */
@Stable
enum class ThemeMode(val miuixMode: ColorSchemeMode) {
    /** 跟随壁纸，莫奈取色（miuix 用系统动态取色）。 */
    Monet(ColorSchemeMode.MonetSystem),

    /** 跟随系统明暗，但用固定色阶（不取莫奈）。 */
    System(ColorSchemeMode.System),

    /** 固定亮色。 */
    Light(ColorSchemeMode.Light),

    /** 固定暗色。 */
    Dark(ColorSchemeMode.Dark),
    ;

    companion object {
        /** 从设置项字符串解析。未知值退回 [Monet]。 */
        fun of(raw: String): ThemeMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: Monet
    }
}

/**
 * 从模块设置构造 [ThemeController]。
 *
 * ## 为什么 keyColor 传 null（这里踩过一个坑）
 *
 * 我最初想传一个固定种子色作为「莫奈取色的兜底」，理由是怕某些设备
 * 拿不到壁纸颜色。**这个想法是错的**，而且有害：
 *
 * 看 miuix 的 `platformDynamicColors` 实现，它本身就有**三级降级**：
 *
 * ```
 * 1. 读 Settings.Secure 的 theme_customization_overlay_packages
 *    （Android 12+ 的壁纸取色，含用户的调色板风格偏好）
 * 2. 读不到 → systemMd3Roles()（系统 MD3 动态色）
 * 3. 再读不到 → monetSystemColors()（内置种子）
 * ```
 *
 * 而 `ThemeController` 里 `keyColor` 的语义是：**非 null 就完全绕过
 * platformDynamicColors，改用这个种子自己生成色阶**。
 *
 * 也就是说：传了 keyColor 就等于**关掉了真实的壁纸取色**，
 * 所有用户看到的都是同一个蓝色 —— 与「跟随壁纸莫奈取色」正好相反。
 *
 * 所以这里必须传 null，让 miuix 走它自己的三级降级链。
 */
@Composable
fun rememberAppThemeController(settings: Settings): ThemeController {
    val mode = ThemeMode.of(settings.themeMode)
    return ThemeController(
        colorSchemeMode = mode.miuixMode,
        // 必须 null：非 null 会绕过系统壁纸取色（见上面的说明）
        keyColor = null,
        colorSpec = ThemeColorSpec.Spec2021,
        paletteStyle = ThemePaletteStyle.TonalSpot,
    )
}

/**
 * 应用主题入口：套 [MiuixTheme]，用 [rememberAppThemeController] 驱动配色。
 *
 * 完全用 Miuix 的 [MiuixTheme]，不混 Material3 主题。
 */
@Composable
fun AppTheme(
    settings: Settings,
    content: @Composable () -> Unit,
) {
    // 把主题模式下放给 effect 层（BgEffectBackground 需要知道亮/暗）
    val colorMode = when (ThemeMode.of(settings.themeMode)) {
        ThemeMode.Light -> 1
        ThemeMode.Dark -> 2
        else -> 0
    }
    val blurEnabled = settings.enableBlur
    MiuixTheme(controller = rememberAppThemeController(settings)) {
        androidx.compose.runtime.CompositionLocalProvider(
            LocalColorMode provides colorMode,
            LocalEnableBlur provides blurEnabled,
        ) {
            content()
        }
    }
}

/**
 * 当前是否暗色主题 —— 供 effect 层（BgEffectBackground）选择配色预设。
 *
 * ## 为什么用 CompositionLocal 而不是直接读 Settings
 *
 * effect 层是纯绘制组件，不应该知道 Settings 的存在。
 * 由 [AppTheme] 把用户选择的主题模式下放成 [LocalColorMode]，
 * 这里再翻译成布尔值 —— 与模板（KernelSU-Style-UI-Kit）的约定一致。
 *
 * 取值约定（与模板对齐）：
 *  - 0 = 跟随系统
 *  - 1 = 强制亮色
 *  - 2 = 强制暗色
 */
@Composable
@ReadOnlyComposable
fun isInDarkTheme(): Boolean {
    return when (LocalColorMode.current) {
        1 -> false          // 强制亮色
        2 -> true           // 强制暗色
        else -> isSystemInDarkTheme()   // 跟随系统
    }
}

/**
 * 主题模式（0 跟随系统 / 1 亮 / 2 暗）。
 *
 * 由 [AppTheme] 根据用户设置注入；effect 层通过 [isInDarkTheme] 消费。
 */
val LocalColorMode = staticCompositionLocalOf { 0 }

/**
 * 是否启用模糊效果。
 *
 * effect 层与页面组件据此决定是否走真模糊路径（API 33+）还是降级路径。
 */
val LocalEnableBlur = staticCompositionLocalOf { false }
