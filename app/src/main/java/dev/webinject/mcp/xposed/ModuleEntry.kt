package dev.webinject.mcp.xposed

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.util.Log
import android.webkit.WebView
import dev.webinject.mcp.BuildConfig
import dev.webinject.mcp.inspect.ClassInspector
import dev.webinject.mcp.inspect.HostRuntime
import dev.webinject.mcp.mcp.McpRuntime
import dev.webinject.mcp.mcp.ToolHandlerImpl
import dev.webinject.mcp.settings.Settings
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface

/**
 * libxposed API **102** 模块入口。
 *
 * ## 这个类和老挂戏老叟 (cn.nizou.sxd/XposedInit.kt) 的结构对齐
 *
 * ```
 * class XposedInit : XposedModule() {
 *     override fun onModuleLoaded(param)     // 每个被注入进程都调
 *     override fun onPackageReady(param)     // 包就绪（主进程）
 * }
 * ```
 *
 * 关键 API（102 才有）：
 *
 * | 成员 | 用途 |
 * |---|---|
 * | `apiVersion` | 框架实现的 API 版本，激活检测据此判断兼容性 |
 * | `frameworkName` | 框架名（LSPosed / 等），显示在环境卡片 |
 * | `hook(executable)` | 返回 `HookBuilder`，`.setId()` 支持热重载 |
 * | `getRemotePreferences(name)` | 跨进程 SharedPreferences —— 激活状态的载体 |
 * | `log(priority, tag, msg)` | 按框架日志规范输出（LSPosed 模块日志页可见） |
 * | `moduleApplicationInfo` | 模块自己的 APK 信息（sourceDir 用于资源注入） |
 *
 * ## 热注入（用户要求）
 *
 * 「热注入」在这里有明确含义：**用户改设置后，不需要重启宿主应用就生效**。
 *
 * 实现方式不是靠框架的热重载（那需要重启进程），而是：
 *
 * 1. 每次页面开始加载前，[Settings.reload] 强制从 `getRemotePreferences`
 *    重读 —— 配置即时生效。
 * 2. 注入脚本带 `REV` 版本戳；`reload()` 后发现配置变了就 bump REV，
 *    下次注入时旧实例被 `destroy()` 后重装，而不是被幂等检查挡住。
 *
 * 所以这里的「热」= **配置热更新 + 脚本可重装**，不需要重启 App。
 * 框架级的 hook 热重载（`.setId` 的另一个用途）只有升级模块 APK 时才用得上。
 */
class ModuleEntry : XposedModule() {

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        // 全局单例：其它类（Injector / HostPanel）要访问 apiVersion、hook() 等
        self = this
        modulePath = moduleApplicationInfo.sourceDir

        // 模块资源：宿主进程里加载 Compose 面板时需要解析模块的 R.string / R.dimen。
        // 失败就退回系统资源 —— 宁可面板显示得朴素，也不能让模块加载失败。
        moduleRes = runCatching { ModuleResources.create(modulePath) }
            .getOrNull()
            ?: run {
                Log.w(TAG, "加载模块资源失败，退回系统资源")
                Resources.getSystem()
            }

        // ── 激活标记 ──
        // 只在**宿主进程**置位。模块自己的进程不置位，否则激活卡片永远显绿。
        // 判断依据：processName 不等于模块自己的包名。
        val isHostProcess = !param.processName.startsWith(MODULE_PACKAGE)
        if (isHostProcess) {
            HookStatus.markLocalActive()
        }

        // ── 环境探针 ──
        // 把框架信息写进 RemotePreferences，模块 UI 直接读，不需要反射宿主。
        runCatching {
            val api = apiVersion
            val fw = frameworkName
            if (!fw.isNullOrEmpty()) {
                HookStatus.markEnv(getRemotePreferences(Settings.PREF_NAME), api, fw)
            }
            log(
                Log.INFO, TAG,
                "module_loaded process=${param.processName} api=$api framework=$fw " +
                    "abi=${Build.SUPPORTED_ABIS.firstOrNull()} sdk=${Build.VERSION.SDK_INT}",
            )
        }.onFailure { Log.w(TAG, "环境探针失败", it) }

        // ── 版本兼容检查 ──
        // 框架 API 低于 MIN_API 时，hook() 可能抛 HookFailedError。
        // 高于 MAX_API 时行为未经适配 —— 都记日志，让用户知道为什么可能不生效。
        val api = apiVersion
        if (api < MIN_API) {
            log(Log.WARN, TAG, "框架 API $api 低于最低要求 $MIN_API，模块可能无法工作")
        } else if (api > MAX_API) {
            log(Log.WARN, TAG, "框架 API $api 高于已适配版本 $MAX_API，行为可能异常")
        }
    }

    /**
     * 包就绪回调 —— 真正的 Hook 安装点。
     *
     * ## 为什么必须在 `Application.attach` 里装 Hook，而不是在这里
     *
     * 真机验证过（老挂戏老叟的记录）：`onPackageReady` 触发时，
     * 部分框架版本的宿主 classLoader **还没完全就绪**，此时
     * `findClass` 会静默失败。
     *
     * 而 `Application.attach` 在宿主 Application 实例化后、`onCreate` 前执行，
     * 此时 classLoader 一定完整，且能拿到 `Application`（我们要的 Context）。
     */
    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        // 跳过模块自己：给自己的 UI 注入 eruda 没意义。
        if (param.packageName.startsWith(MODULE_PACKAGE)) return

        // 只处理主包（多包应用里同一个进程可能加载多个包）。
        if (!param.isFirstPackage) return

        // 只处理有 WebView 的应用。
        if (!hasWebView(param.classLoader)) {
            log(Log.DEBUG, TAG, "跳过 ${param.packageName}（无 WebView）")
            return
        }

        log(Log.INFO, TAG, "package_ready ${param.packageName}")

        hookApplicationAttach(param)
    }

    /**
     * 装 `Application.attach` 的 hook。
     */
    private fun hookApplicationAttach(param: XposedModuleInterface.PackageReadyParam) {
        runCatching {
            val appClass = Class.forName("android.app.Application", false, param.classLoader)
            val attach = appClass.getDeclaredMethod("attach", Context::class.java)

            hookExecutable("webinject_app_attach", attach).intercept { chain ->
                val result = chain.proceed()
                try {
                    val app = chain.thisObject as? Application
                    if (app != null) {
                        installHooks(app, param)
                    }
                } catch (t: Throwable) {
                    // 绝不能抛 —— 这跑在宿主启动路径上，抛了就崩宿主。
                    Log.e(TAG, "installHooks 失败（${param.packageName}）", t)
                }
                result
            }
        }.onFailure {
            Log.e(TAG, "hook Application.attach 失败（${param.packageName}）", it)
        }
    }

    /**
     * 版本感知的 hook builder。
     *
     * `setId()` 是 API 102 才有的方法。module.prop 里 minApiVersion 可能是 30，
     * 低版本框架调它会在运行时 `NoSuchMethodError`。
     *
     * 所以：>= 102 时带 id（框架据此管理热重载），否则退化为不带 id。
     */
    private fun hookExecutable(
        id: String,
        executable: java.lang.reflect.Executable,
    ): XposedInterface.HookBuilder =
        if (apiVersion >= 102) hook(executable).setId(id) else hook(executable)

    /** 判断这个包能否加载 WebView 类。 */
    private fun hasWebView(cl: ClassLoader): Boolean = runCatching {
        Class.forName("android.webkit.WebView", false, cl)
        true
    }.getOrDefault(false)

    /**
     * 装全部 Hook。在宿主 Application 就绪后调用。
     */
    private fun installHooks(app: Application, param: XposedModuleInterface.PackageReadyParam) {
        val settings = Settings.get(app)
        settings.reload()

        // 同步配置到 CaptureStore（落盘目录、条数上限）
        CaptureStoreConfig.apply(settings)

        // 记录「当前运行在哪个宿主的哪个进程」—— 激活页要显示这个
        HookStatus.markHostRuntime(
            getRemotePreferences(Settings.PREF_NAME),
            packageName = param.packageName,
            // PackageReadyParam 没有 processName 字段；用进程名 API 取
            processName = runCatching {
                Class.forName("android.app.ActivityThread")
                    .getDeclaredMethod("currentProcessName")
                    .apply { isAccessible = true }
                    .invoke(null) as? String
            }.getOrNull() ?: param.packageName,
        )

        // 1) WebView 构造：装 JavascriptInterface + 打开调试
        hookWebViewInit(app, param, settings)

        // 2) 页面开始加载：注入脚本（主力）
        hookWebViewClientPageStarted(app, param, settings)

        // 3) loadUrl：兜底注入
        hookWebViewLoadUrl(app, param, settings)
        // 4) Activity.onResume：挂内置面板入口（无需悬浮窗权限）
        hookActivityResume(app, param)
        // 4b) Activity.onDestroy：解除活动记录（配合 onResume 的 track）
        hookActivityDestroy(app, param)
        // 4c) 类加载器构造：记录每个 ClassLoader（类浏览数据源）
        hookClassLoaderInit(app, param)
        // 4d) WebView 销毁：清理注入记录与注册表
        hookWebViewDestroy(app, param)

        /**
         * 5) 逆向能力的进程内运行时 + MCP 服务。
         *
         * ## 为什么必须在这里（宿主进程）做
         *
         * 逆向能力（View 树 / 类 / 内存 / Dex / 活动）全部依赖**当前进程的
         * 运行时状态**：`WindowManagerGlobal.mViews`、已加载的 ClassLoader、
         * `/proc/self/maps`。这些数据只有宿主进程里拿得到。
         *
         * 而 MCP 服务如果跑在模块进程，就只能通过 IPC 转发，链长且拿不到
         * 完整数据。所以 MCP 也在这里起 —— 一个进程内直读，零 IPC。
         *
         * 端口分配：`McpRuntime.start(..., hostProcess = true)` 会用
         * `basePort + pid % 200 + 1` 并逐个试探冲突，多宿主不打架。
         *
         * 失败只记日志：MCP 起不来不影响注入与面板。
         */
        runCatching {
            HostRuntime.attach(app, param.classLoader)
            McpRuntime.start(
                context = app,
                toolHandler = ToolHandlerImpl(app),
                hostProcess = true,
            )
            log(Log.INFO, TAG, "宿主 MCP 已启动，端口 ${McpRuntime.actualPort}")
        }.onFailure {
            Log.e(TAG, "启动宿主 MCP / HostRuntime 失败", it)
        }
    }

    private fun hookWebViewInit(
        app: Application,
        param: XposedModuleInterface.PackageReadyParam,
        settings: Settings,
    ) {
        runCatching {
            val wvClass = Class.forName("android.webkit.WebView", false, param.classLoader)
            // WebView 的初始化链路：public 构造器最终都会走 init(Context, AttributeSet, int, boolean, ...)
            // 这里 hook 最公共的那个 5 参版本（API 26+ 存在）。
            val initMethod = wvClass.getDeclaredMethod(
                "init",
                Context::class.java,
                android.util.AttributeSet::class.java,
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
            )

            hookExecutable("webinject_webview_init", initMethod).intercept { chain ->
                val r = chain.proceed()
                try {
                    (chain.thisObject as? WebView)?.let { wv ->
                        prepareWebView(wv, app, param.packageName, settings)
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "prepareWebView 失败", t)
                }
                r
            }
        }.onFailure {
            Log.w(TAG, "hook WebView.init 失败，退化到 onPageStarted 注入", it)
        }
    }

    private fun prepareWebView(
        wv: WebView,
        context: Context,
        packageName: String,
        settings: Settings,
    ) {
        runCatching {
            // 注入桥接对象。名字必须与 inject.js 的 CFG.bridgeName 一致。
            wv.addJavascriptInterface(CaptureBridge(packageName), BRIDGE_NAME)

            // 记录实例，供宿主内的面板查询「当前有哪些 WebView」
            WebViewRegistry.register(wv, packageName)
        }.onFailure { Log.e(TAG, "准备 WebView 失败（$packageName）", it) }
    }

    private fun hookWebViewClientPageStarted(
        app: Application,
        param: XposedModuleInterface.PackageReadyParam,
        settings: Settings,
    ) {
        runCatching {
            val clientClass = Class.forName("android.webkit.WebViewClient", false, param.classLoader)
            val m = clientClass.getDeclaredMethod(
                "onPageStarted",
                WebView::class.java,
                String::class.java,
                android.graphics.Bitmap::class.java,
            )

            hookExecutable("webinject_page_started", m).intercept { chain ->
                val r = chain.proceed()
                try {
                    val wv = chain.args.getOrNull(0) as? WebView
                    val url = chain.args.getOrNull(1) as? String ?: ""
                    if (wv != null) {
                        Injector.inject(wv, url, app, param.packageName, settings)
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "onPageStarted 注入失败", t)
                }
                r
            }
        }.onFailure { Log.w(TAG, "hook onPageStarted 失败", it) }
    }

    private fun hookWebViewLoadUrl(
        app: Application,
        param: XposedModuleInterface.PackageReadyParam,
        settings: Settings,
    ) {
        runCatching {
            val wvClass = Class.forName("android.webkit.WebView", false, param.classLoader)
            val m = wvClass.getDeclaredMethod("loadUrl", String::class.java)

            hookExecutable("webinject_load_url", m).intercept { chain ->
                val r = chain.proceed()
                try {
                    val wv = chain.thisObject as? WebView
                    val url = chain.args.getOrNull(0) as? String ?: ""
                    if (wv != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                        Injector.inject(wv, url, app, param.packageName, settings)
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "loadUrl 注入失败", t)
                }
                r
            }
        }.onFailure { Log.w(TAG, "hook loadUrl 失败", it) }
    }

    /**
     * Hook `Activity.onResume` —— 内置面板的挂载点。
     *
     * ## 为什么在 onResume 而不在 onCreate
     *
     * 有些宿主会在 `onCreate` 之后立刻 `recreate()`（主题切换、配置变更）。
     * 在 `onCreate` 挂面板，可能挂到一个马上被销毁的实例上。
     * `onResume` 是「这个 Activity 真的要显示了」的可靠信号。
     *
     * 面板本身用 `ComponentDialog`（独立 window），**不需要悬浮窗权限** ——
     * 见 [HostPanel] 的说明。
     */
    private fun hookActivityResume(
        app: Application,
        param: XposedModuleInterface.PackageReadyParam,
    ) {
        runCatching {
            val m = Activity::class.java.getDeclaredMethod("onResume")
            hookExecutable("webinject_activity_resume", m).intercept { chain ->
                val r = chain.proceed()
                try {
                    val act = chain.thisObject as? Activity
                    if (act != null && act.application?.packageName == param.packageName) {
                        // 记录活动实例 —— 布局检查/活动列表的数据源
                        HostRuntime.trackActivity(act)
                        HostPanel.onActivityResumed(act, param.packageName)
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "挂载面板失败", t)
                }
                r
            }
        }.onFailure { Log.w(TAG, "hook Activity.onResume 失败", it) }
    }

    /**
     * Hook `Activity.onDestroy` —— 解除活动记录。
     *
     * 与 [hookActivityResume] 的 trackActivity 配对：Activity 销毁后从
     * HostRuntime 的记录里移除，避免列表里残留已销毁实例。
     */
    private fun hookActivityDestroy(
        app: Application,
        param: XposedModuleInterface.PackageReadyParam,
    ) {
        runCatching {
            val m = Activity::class.java.getDeclaredMethod("onDestroy")
            hookExecutable("webinject_activity_destroy", m).intercept { chain ->
                val r = chain.proceed()
                try {
                    val act = chain.thisObject as? Activity
                    if (act != null && act.application?.packageName == param.packageName) {
                        HostRuntime.untrackActivity(act)
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "解除活动记录失败", t)
                }
                r
            }
        }.onFailure { Log.w(TAG, "hook Activity.onDestroy 失败", it) }
    }

    /**
     * Hook `BaseDexClassLoader.<init>` —— 类加载器记录的数据源。
     *
     * ## 为什么遍历所有构造器
     *
     * BaseDexClassLoader 在不同 Android 版本有不同构造器签名
     * （dexPath 单参数、加 optimizedDirectory、加 loaders 等）。
     * 用 getDeclaredConstructors() 全部 hook，避免漏掉某个变体。
     *
     * 每个新创建的 ClassLoader 都会调 [ClassInspector.recordLoader]，
     * 类浏览页据此列出宿主加载的所有 Loader。
     */
    private fun hookClassLoaderInit(
        app: Application,
        param: XposedModuleInterface.PackageReadyParam,
    ) {
        runCatching {
            val cls = Class.forName("dalvik.system.BaseDexClassLoader", false, param.classLoader)
            cls.declaredConstructors.forEach { ctor ->
                hookExecutable("webinject_dex_classloader_init", ctor).intercept { chain ->
                    val r = chain.proceed()
                    try {
                        val loader = chain.thisObject as? ClassLoader
                        if (loader != null) {
                            ClassInspector.recordLoader(loader)
                        }
                    } catch (t: Throwable) {
                        Log.w(TAG, "记录 ClassLoader 失败", t)
                    }
                    r
                }
            }
        }.onFailure { Log.w(TAG, "hook BaseDexClassLoader 失败", it) }
    }

    /**
     * Hook `WebView.destroy` —— 清理注入记录与注册表。
     *
     * [Injector.forget] 与 [WebViewRegistry.unregister] 都已实现，
     * 但缺少 destroy 触发点，两个注册表会随 WebView 销毁缓慢累积。
     */
    private fun hookWebViewDestroy(
        app: Application,
        param: XposedModuleInterface.PackageReadyParam,
    ) {
        runCatching {
            val wvClass = Class.forName("android.webkit.WebView", false, param.classLoader)
            val m = wvClass.getDeclaredMethod("destroy")
            hookExecutable("webinject_webview_destroy", m).intercept { chain ->
                val r = chain.proceed()
                try {
                    val wv = chain.thisObject as? WebView
                    if (wv != null) {
                        Injector.forget(wv)
                        WebViewRegistry.unregister(wv)
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "清理 WebView 记录失败", t)
                }
                r
            }
        }.onFailure { Log.w(TAG, "hook WebView.destroy 失败", it) }
    }

    companion object {
        private const val TAG = "WebInject/Module"

        /**
         * 模块自己的包名。
         *
         * ## 为什么不能硬编码
         *
         * debug 变体的 applicationId 带 `.debug` 后缀
         * （build.gradle.kts 的 `applicationIdSuffix = ".debug"`）。
         * 硬编码 `dev.webinject.mcp` 会导致：
         *  - `getApplicationIcon(MODULE_PACKAGE)` 抛 NameNotFoundException
         *    （debug 版包名是 `dev.webinject.mcp.debug`），
         *    悬浮球图标退回手绘；
         *  - 「跳过模块自己」的判断依赖字符串前缀，容易在变体上失效。
         *
         * `BuildConfig.APPLICATION_ID` 由 Gradle 按变体注入，永远正确。
         */
        val MODULE_PACKAGE: String = BuildConfig.APPLICATION_ID

        /** 与 inject.js 的 `CFG.bridgeName` 必须逐字一致。 */
        const val BRIDGE_NAME = "__WEBINJECT_BRIDGE__"

        /**
         * 已适配的框架 API 区间。
         *
         * 低于 30：`XposedModule` 基类的方法签名差异过大，`hook()` 行为不稳定。
         * 高于 102：未来版本可能在 HookBuilder 上加字段，行为未经实测。
         * 两端都**只警告不阻止** —— 阻止会让用户在一个可能可用的环境里用不了。
         */
        const val MIN_API = 30
        const val MAX_API = 102

        /** 全局入口（libxposed 的 HookBuilder / apiVersion 等都要从这里取）。 */
        @Volatile
        lateinit var self: ModuleEntry
            private set

        /** 模块 APK 路径（资源注入用）。 */
        @Volatile
        var modulePath: String = ""
            private set

        /** 模块资源（宿主进程内加载 Compose 时用）。 */
        @Volatile
        lateinit var moduleRes: Resources
            private set
    }
}