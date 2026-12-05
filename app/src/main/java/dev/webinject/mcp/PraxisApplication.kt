package dev.webinject.mcp

import android.app.Application
import android.util.Log
import dev.webinject.mcp.scope.ScopeManager
import dev.webinject.mcp.settings.Settings
import dev.webinject.mcp.store.CaptureStore
import dev.webinject.mcp.xposed.HookStatus

/**
 * 模块自己的 Application。
 *
 * ## 注意：这个类**只在模块自己的进程里**被实例化
 *
 * 被 Hook 的宿主应用用的是**它们自己的** Application，不是这一个。
 * 所以这里做的事都是「模块本体」需要的初始化，不是注入相关的。
 *
 * 注入相关的初始化在 [dev.webinject.mcp.xposed.ModuleEntry.onModuleLoaded]
 * 与 `Application.attach` 的 hook 里。
 *
 * ## 为什么要在这里初始化 CaptureStore 的配置
 *
 * 模块进程也要能读抓包（用于 UI 展示、MCP 服务）。
 * 而 CaptureStore 是纯 object，不知道 Context —— 所以由这里把
 * 落盘目录等配置推给它。
 */
class PraxisApplication : Application() {

    override fun onCreate() {
        super.onCreate()

        runCatching {
            val settings = Settings.get(this)

            // 同步配置到 CaptureStore
            CaptureStore.maxRecords = settings.maxRecords.coerceIn(100, 50_000)
            val dir = settings.saveDir.trim()
            if (dir.isNotEmpty()) {
                val f = java.io.File(dir)
                if ((f.exists() || f.mkdirs()) && f.canWrite()) {
                    CaptureStore.saveDir = dir
                    CaptureStore.lastSaveError = null
                } else {
                    CaptureStore.lastSaveError = "目录不可写：$dir"
                    CaptureStore.saveDir = null
                }
            }

            /**
             * 读一次激活状态，让「模块进程」也有环境信息。
             *
             * ⚠️ 这里**不能** markLocalActive() —— 模块进程没被 Hook，
             * 置位会让激活卡片永远显绿。只读不写。
             */
            val status = HookStatus.read()
            Log.i(
                TAG,
                "模块进程启动 | 激活=${status.active} api=${status.apiVersion} " +
                    "框架=${status.framework ?: "-"}",
            )

            /**
             * 连 LSPosed 的 service 通道 —— 「作用软件」页读写作用域的命脉。
             *
             * ## 为什么必须在这里 init
             *
             * `XposedServiceHelper.registerListener` 是**静态单例**：
             * 框架通过 XposedProvider 递 IBinder 进来时，如果 listener 还没
             * 注册，binder 会先被缓存（`mCache`），等注册时补发。
             * 但缓存只在同一个进程生命周期内有效 —— 越早注册越稳，
             * Application.onCreate 是最早能拿到 Context 的时机。
             *
             * ## 失败了不影响其它功能
             *
             * 没装 LSPosed / 没启用模块时，这条链路连不上，
             * ScopeManager 会把状态置为 connected=false 并给出提示文案。
             * 注入、抓包、MCP 都不依赖它。
             */
            ScopeManager.init(this)
        }.onFailure {
            Log.e(TAG, "Application 初始化失败", it)
        }
    }

    private companion object {
        const val TAG = "WebInject/App"
    }
}