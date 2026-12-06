package dev.webinject.mcp.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import dev.webinject.mcp.scope.ScopeManager
import dev.webinject.mcp.settings.Settings
import dev.webinject.mcp.ui.component.BottomNavigationBar
import dev.webinject.mcp.ui.component.BottomTab
import dev.webinject.mcp.ui.component.layered
import dev.webinject.mcp.ui.component.rememberContentBackdrop
import dev.webinject.mcp.ui.component.resolveBarColor
import dev.webinject.mcp.ui.navigation3.LocalNavigator
import dev.webinject.mcp.ui.navigation3.Route
import dev.webinject.mcp.ui.navigation3.rememberNavigator
import dev.webinject.mcp.ui.screen.about.AboutScreen
import dev.webinject.mcp.ui.screen.browser.BrowserScreen
import dev.webinject.mcp.ui.screen.capture.CaptureScreen
import dev.webinject.mcp.ui.screen.classbrowse.ClassBrowseScreen
import dev.webinject.mcp.ui.screen.dex.DexScreen
import dev.webinject.mcp.ui.screen.home.HomeScreen
import dev.webinject.mcp.ui.screen.layout.LayoutScreen
import dev.webinject.mcp.ui.screen.mcp.McpScreen
import dev.webinject.mcp.ui.screen.memory.MemoryScreen
import dev.webinject.mcp.ui.screen.resource.DumpXmlScreen
import dev.webinject.mcp.ui.screen.resource.ResourceScreen
import dev.webinject.mcp.ui.screen.scope.ScopeScreen
import dev.webinject.mcp.ui.screen.secure.SecureScreen
import dev.webinject.mcp.ui.screen.settings.SettingsScreen
import dev.webinject.mcp.ui.screen.tools.ToolsScreen
import dev.webinject.mcp.ui.theme.AppTheme
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.NavDisplayEffects
import top.yukonga.miuix.kmp.nav.core.rememberNavSystemCornerRadius

/**
 * 模块主界面（模块自己进程里的入口）。
 *
 * 只做两件事：套主题、调 [AppContent]。
 * 真正的 UI 在 [AppContent] 里 —— 因为宿主内嵌面板要复用**同一份**，
 * 这样才满足「app 内的内容和模块本体一致」。
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val settings = Settings.get(this)

        setContent {
            AppTheme(settings = settings) {
                AppContent(settings = settings, onExit = { finish() })
            }
        }
    }
}

/**
 * 全应用 UI 根 —— **模块本体与宿主内嵌面板共用的唯一入口**。
 *
 * ## 为什么必须共用
 *
 * 用户明确要求「宿主里点开的面板，内容和模块本体一样」。
 * 实现方式不是复制一份 UI（那必然走样），而是让两边调同一个 Composable：
 *
 * ```
 * 模块 MainActivity           宿主 HostPanelDialog
 *        │                            │
 *        └────────► AppContent ◄──────┘
 * ```
 *
 * ## 两种环境的差异，全部收在这一层
 *
 * | 差异 | 处理 |
 * |---|---|
 * | 模块进程有 Activity，宿主内是 Dialog | 不依赖 Activity，只用 Compose |
 * | 关闭行为不同 | 由 [onExit] 注入（finish / dialog.dismiss） |
 * | 宿主内没有 MCP Service | MCP 现在跑在宿主进程内，两边一致 |
 *
 * ## 状态归属（这里踩过一个坑）
 *
 * `backdrop`（渐变模糊采样源）与 `barColor` 必须**在这一层**创建，
 * 因为它们被一级页与二级页同时使用。之前把它们放在 `MainShell` 内部，
 * 而二级页在 `NavDisplay` 里 —— 那是个**不同作用域**，直接引用会编译失败。
 */
@Composable
fun AppContent(
    settings: Settings,
    onExit: () -> Unit = {},
) {
    val navigator = rememberNavigator(Route.Home)
    var settingsVersion by remember { mutableIntStateOf(0) }

    // 外观状态上提到这一层：一级页、二级页都要用
    val enableBlur = remember(settingsVersion) { settings.enableBlur }
    val floatingBar = remember(settingsVersion) { settings.floatingBottomBar }
    val barColor = resolveBarColor(settings)
    val backdrop = rememberContentBackdrop(enableBlur, barColor)

    // 初始栈只有 Home（size == 1）→ 显示一级页。
    // push 二级页后 size >= 2 → 走 NavDisplay。
    val showMain = navigator.backStackSize() <= 1

    CompositionLocalProvider(LocalNavigator provides navigator) {
        // 容器层挂采样源 —— 一级页(MainShell)与二级页(NavDisplay)都在其下，
        // 顶栏的渐变模糊采到的是真实内容，否则模糊恒为空。
        Box(Modifier.fillMaxSize().layered(backdrop)) {
            if (showMain) {
                MainShell(
                    settings = settings,
                    settingsVersion = settingsVersion,
                    onSettingsChanged = { settingsVersion++ },
                    backdrop = backdrop,
                    barColor = barColor,
                    floating = floatingBar,
                )
            } else {
                /**
                 * 二级页渲染。
                 *
                 * ## 为什么必须用 `entry<Route.X> { }` 而不是 `when (key)`
                 *
                 * miuix-nav 的 `NavDisplay` 签名是：
                 * ```kotlin
                 * fun NavDisplay(
                 *     backStack: NavBackStack,
                 *     ...
                 *     content: NavEntryBuilder.() -> Unit,   // ← DSL，不是 (NavKey) -> Unit
                 * )
                 * ```
                 *
                 * 它内部会 `entryProvider(content)` 把 DSL 转成
                 * `(NavKey) -> NavEntry` 映射表，再按 key 的**运行时类**查表。
                 *
                 * 我最初写成 `NavDisplay(...) { key -> when (key) { ... } }` ——
                 * 那是 `content: (NavKey) -> Unit` 的写法，**签名不匹配，编译不过**。
                 * 正确写法是每个路由一条 `entry<Route.X> { ... }`。
                 */
                NavDisplay(
                    backStack = navigator.backStack,
                    modifier = Modifier.fillMaxSize(),
                    onBack = { navigator.pop() },
                    effects = NavDisplayEffects(
                        cornerClipRadius = rememberNavSystemCornerRadius(),
                    ),
                ) {
                    // Home 是栈底，push 二级页后作为转场底层。
                    // 这里渲染一级页，让二级页从主界面之上滑入。
                    entry<Route.Home> {
                        MainShell(
                            settings = settings,
                            settingsVersion = settingsVersion,
                            onSettingsChanged = { settingsVersion++ },
                            backdrop = backdrop,
                            barColor = barColor,
                            floating = floatingBar,
                        )
                    }
                    entry<Route.Layout> { LayoutScreen(backdrop, barColor) }
                    entry<Route.ClassBrowse> { ClassBrowseScreen(backdrop, barColor) }
                    entry<Route.Dex> { DexScreen(backdrop, barColor) }
                    entry<Route.Memory> { MemoryScreen(backdrop, barColor) }
                    entry<Route.Resource> { ResourceScreen(backdrop, barColor) }
                    entry<Route.DumpXml> { DumpXmlScreen(backdrop, barColor) }
                    entry<Route.Secure> { SecureScreen(backdrop, barColor) }
                    entry<Route.Browser> { BrowserScreen(backdrop, barColor) }
                    entry<Route.Capture> { CaptureScreen(backdrop, barColor) }
                    entry<Route.Mcp> { McpScreen(backdrop, barColor) }
                    entry<Route.About> { AboutScreen(backdrop, barColor) }
                }
            }
        }
    }
}

/**
 * 一级页容器：Pager + 浮层底栏。
 *
 * @param settingsVersion 设置变更计数，用来强制重组（主题 / 模糊 / 底栏形态）
 */
@Composable
private fun MainShell(
    settings: Settings,
    settingsVersion: Int,
    onSettingsChanged: () -> Unit,
    backdrop: top.yukonga.miuix.kmp.blur.LayerBackdrop?,
    barColor: androidx.compose.ui.graphics.Color,
    floating: Boolean,
) {
    val tabs = BottomTab.entries
    val pagerState = rememberPagerState(pageCount = { tabs.size })
    val scope = rememberCoroutineScope()

    // 底栏高度 + 手势条：Pager 内容的底部限位
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottomInset = PaddingValues(bottom = navBottom + if (floating) 88.dp else 0.dp)

    // 系统返回键：不在首页时先回首页（对齐模板的 MainScreenBackHandler）
    val isPagerBackEnabled = pagerState.currentPage != 0
    val navEventState = rememberNavigationEventState(NavigationEventInfo.None)
    NavigationBackHandler(
        state = navEventState,
        isBackEnabled = isPagerBackEnabled,
        onBackCompleted = {
            scope.launch { pagerState.animateScrollToPage(0) }
        },
    )

    // 连上框架后拉一次作用域
    LaunchedEffect(Unit) {
        ScopeManager.refresh()
    }

    Box(Modifier.fillMaxSize()) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            when (tabs[page]) {
                BottomTab.Home -> HomeScreen(backdrop, barColor, bottomInset)
                BottomTab.Scope -> ScopeScreen(backdrop, barColor, bottomInset)
                BottomTab.Tools -> ToolsScreen(backdrop, barColor, bottomInset)
                BottomTab.Settings -> SettingsScreen(
                    settings = settings,
                    backdrop = backdrop,
                    barColor = barColor,
                    innerPadding = bottomInset,
                    onSettingsChanged = onSettingsChanged,
                )
            }
        }

        BottomNavigationBar(
            tabs = tabs,
            selectedIndex = pagerState.currentPage,
            onSelected = { index ->
                scope.launch { pagerState.animateScrollToPage(index) }
            },
            backdrop = backdrop,
            floating = floating,
            barColor = barColor,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}