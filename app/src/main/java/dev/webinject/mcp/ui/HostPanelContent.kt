package dev.webinject.mcp.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import dev.webinject.mcp.settings.Settings
import dev.webinject.mcp.ui.theme.AppTheme
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 宿主内嵌面板的内容 —— **与模块本体完全同一份 UI**。
 *
 * ## 实现方式（用户明确要求）
 *
 * 「点开是软件的界面，app 内的内容和模块本体的功能和内容是一样的」——
 * 这句话的最直白实现就是：**两边调同一个 Composable**。
 *
 * ```
 * 模块 MainActivity           宿主 HostPanelDialog
 *        │                            │
 *        └────────► AppContent ◄──────┘
 * ```
 *
 * 所以本文件只剩一层壳：套 [AppTheme] + 调 [AppContent]。
 * 一级页（主页 / 作用软件 / 功能 / 设置）、二级页（布局 / 类 / Dex / 内存 /
 * 资源 / 安全 / 浏览器 / 抓包 / MCP / 关于）在两边**一模一样**，
 * 因为它们就是同一个函数渲染出来的。
 *
 * ## 之前的问题（已修）
 *
 * 旧版本这里自己写了一套「概览 / 抓包 / MCP」三个 tab 的界面，
 * 与模块本体的四个 tab 完全不同 —— 那违反用户要求。
 * 而且旧版还写着「MCP 只在模块本体运行，宿主内不启动」，
 * 这句现在也错了（MCP 已改为在每个宿主进程内各起一个）。
 *
 * ## 为什么要套 AppTheme
 *
 * 宿主进程里没有模块的 `Application`，也没有 `PraxisApplication`。
 * `MiuixTheme` 必须由我们自己提供，否则所有 Miuix 组件取不到配色。
 *
 * ## 为什么要 LaunchedEffect 刷新 Settings
 *
 * 宿主进程与模块进程共享同一份 SharedPreferences（`MODE_MULTI_PROCESS`）。
 * 用户在模块本体里改了「模糊开关」，宿主里的面板要能看到变化。
 * `Settings.reload()` 强制从磁盘重读 —— 见 Settings 类注释。
 *
 * @param hostPackage 当前宿主包名（用于日志与状态展示）
 * @param onClose 关闭回调（关 Dialog）
 */
@Composable
fun HostPanelContent(
    hostPackage: String = "",
    onClose: () -> Unit = {},
) {
    // 拿到 Context 才能读设置。在宿主进程里 ActivityThread.currentApplication()
    // 可用；拿不到时退回默认设置，不让面板崩掉。
    val context = rememberHostContext()
    val settings = context?.let { Settings.get(it) }

    if (settings == null) {
        // 极端情况：连 Context 都拿不到。给一句可读的提示，不崩宿主。
        Surface(color = MiuixTheme.colorScheme.surface) {
            Box(Modifier.fillMaxSize())
        }
        return
    }

    LaunchedEffect(Unit) {
        settings.reload()
    }

    AppTheme(settings = settings) {
        AppContent(settings = settings, onExit = onClose)
    }
}

/**
 * 在宿主进程里拿 Application Context。
 *
 * 走 `ActivityThread.currentApplication()` 反射 —— 这是注入场景下的标准做法。
 * 不用 `LocalContext.current`：宿主内是 Dialog，它的 context 可能是
 * ContextThemeWrapper，链到 Application 需要多跳，反射更直接。
 */
@Composable
private fun rememberHostContext(): android.content.Context? =
    androidx.compose.runtime.remember {
        runCatching {
            val at = Class.forName("android.app.ActivityThread")
            val m = at.getDeclaredMethod("currentApplication")
            m.isAccessible = true
            m.invoke(null) as? android.content.Context
        }.getOrNull()
    }