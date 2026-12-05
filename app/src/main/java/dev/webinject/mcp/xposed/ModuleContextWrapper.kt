package dev.webinject.mcp.xposed

import android.content.Context
import android.view.ContextThemeWrapper

/**
 * 供宿主进程内运行模块 Compose UI 使用的 Context 包装器。
 *
 * ## 为什么需要它（两个独立的问题）
 *
 * ### 问题一：ClassLoader
 *
 * `Context.getClassLoader()` 返回的是**宿主应用**的 ClassLoader，
 * 里面没有模块打包的 Compose 运行库。
 *
 * `new ComposeView(hostContext)` 时，Compose 内部会 `context.getClassLoader()`
 * 去加载 `androidx.compose.runtime.*` 的实现类 → `NoClassDefFoundError`
 * → 宿主闪退。
 *
 * 解法：把 `getClassLoader()` 换成**模块的** ClassLoader
 * （即加载本类的那一个，它包含模块 APK 里打包的全部依赖）。
 *
 * ### 问题二：Resources
 *
 * 模块 Compose 组件查 `R.string.xxx` 时用的是这个 Context 的 Resources。
 * 宿主 Resources 里没有模块的资源表 → `NotFoundException`。
 *
 * 解法：用 [ModuleResources.injectInto] 把模块 APK 挂到 Resources 上。
 *
 * ## 为什么 WINDOW_SERVICE 要回退宿主
 *
 * 这个包装器改了 ClassLoader 和 Resources，但 **`WINDOW_SERVICE` 不能改** ——
 * 它必须返回宿主的 WindowManager。
 *
 * 原因：`ComponentDialog.show()` 需要 `window.getWindowManager()` 来
 * `addView` 到正确的 display。若拿到错误的 WindowManager，
 * Dialog 会加到错的 display 或直接抛 `BadTokenException`。
 */
class ModuleContextWrapper private constructor(
    base: Context,
    private val hostWindowContext: Context?,
) : ContextThemeWrapper(base, base.theme) {

    init {
        // 注入模块资源。失败不抛 —— Compose 查资源时会各自 try/catch，
        // 也就是走「降级为文字提示」那条路。
        runCatching {
            ModuleResources.injectInto(resources, ModuleEntry.modulePath)
        }
    }

    /** 关键：模块 ClassLoader。 */
    override fun getClassLoader(): ClassLoader = moduleClassLoader

    /** WINDOW_SERVICE 必须回退到宿主 —— 见类 KDoc。 */
    override fun getSystemService(name: String): Any? {
        if (name == Context.WINDOW_SERVICE) {
            hostWindowContext?.getSystemService(name)?.let { return it }
        }
        return super.getSystemService(name)
    }

    companion object {
        /**
         * 模块 ClassLoader。
         *
         * `ModuleContextWrapper::class.java.classLoader` 就是加载模块 APK 的
         * PathClassLoader —— 包含模块打包的 Compose 及全部依赖。
         *
         * 在宿主进程里，它与宿主自己的 PathClassLoader 是**两个独立的**
         * 实例。模块的类不会污染宿主的类空间，这正是我们要的。
         */
        private val moduleClassLoader: ClassLoader =
            ModuleContextWrapper::class.java.classLoader!!

        /** 包装宿主 Context。 */
        fun wrap(activity: Context): ModuleContextWrapper =
            ModuleContextWrapper(activity, findActivity(activity))

        /** 沿 ContextWrapper 链向上找 Activity。 */
        private fun findActivity(ctx: Context?): Context? {
            var cur: Context? = ctx
            var depth = 0
            while (cur != null && depth < 20) {
                if (cur is android.app.Activity) return cur
                cur = (cur as? android.content.ContextWrapper)?.baseContext
                depth++
            }
            return null
        }
    }
}