package dev.webinject.mcp.xposed

import android.content.SharedPreferences
import android.util.Log

/**
 * 激活状态与环境检测（跨进程）。
 *
 * ## 为什么激活检测不能只看「模块进程里能不能加载 Xposed 类」
 *
 * 最常见的错误做法：在模块自己的 Activity 里 `Class.forName("de.robv...")`，
 * 能加载就认为「激活了」。**这是错的** —— 模块 APK 里可能通过 compileOnly
 * 之外的途径带进了 API 类，或者模块自己的进程恰好也能看到框架类，
 * 于是永远显示「已激活」，而实际上宿主根本没被 Hook。
 *
 * ## 正确做法：由**宿主进程**写标记，模块进程读
 *
 * 这就是 libxposed 102 的 `getRemotePreferences(name)` 的用途：
 *
 * ```
 * 宿主进程（被 Hook 的 App）            模块进程（设置页）
 * ─────────────────────────            ─────────────────────
 * onModuleLoaded() 触发
 *   → markLocalActive()
 *   → markEnv(api, framework)  ────────→  isActivated() 读
 *                                          → 卡片显示「已激活 · API 102 · LSPosed」
 * ```
 *
 * 关键点：`markLocalActive()` **只在宿主进程调**（见 ModuleEntry 里
 * 的 `isHostProcess` 判断）。模块自己进程调了会让卡片永远显绿。
 *
 * ## 三道防线
 *
 * 1. **RemotePreferences**（主）：框架提供的跨进程 prefs，最可靠。
 * 2. **本地 prefs 兜底**：RemotePreferences 在某些框架版本上不可用
 *    （`getRemotePreferences` 抛异常），此时宿主进程会写本地 prefs
 *    （同一 APK 的 SharedPreferences 跨进程共享）。
 * 3. **API 版本区间**：即使标记为 true，API 版本不在区间内也提示「可能不兼容」。
 */
object HookStatus {

    private const val TAG = "WebInject/HookStatus"

    const val KEY_HOOK_ACTIVE = "hook_active"
    const val KEY_MODULE_ENV = "module_env"
    const val KEY_API_VERSION = "api_version"
    const val KEY_FRAMEWORK = "framework_name"
    const val KEY_HOST_PACKAGE = "host_package"
    const val KEY_HOST_PROCESS = "host_process"
    const val KEY_LAST_HOOK_AT = "last_hook_at"

    /** 未写入时的哨兵值。 */
    const val API_UNKNOWN = -1

    // ── 写（宿主进程调用） ──────────────────────────────────────

    /**
     * 标记「本进程已被 Hook」。
     *
     * 同时写两份：
     * - `ProcessLocal.active`：本进程内存标记（最快，同进程内读取无需 IO）
     * - 本地 SharedPreferences：跨进程兜底（RemotePreferences 不可用时靠它）
     */
    fun markLocalActive() {
        ProcessLocal.active = true
        runCatching {
            appContext()?.getSharedPreferences(PREF_NAME, android.content.Context.MODE_MULTI_PROCESS)
                ?.edit()
                ?.putBoolean(KEY_HOOK_ACTIVE, true)
                ?.putLong(KEY_LAST_HOOK_AT, System.currentTimeMillis())
                ?.apply()
        }.onFailure { Log.w(TAG, "写本地激活标记失败", it) }
    }

    /** 记录框架环境（API 版本 + 框架名）。 */
    fun markEnv(remote: SharedPreferences?, api: Int, framework: String) {
        val line = "libxposed API $api · $framework"
        runCatching {
            remote?.edit()
                ?.putString(KEY_MODULE_ENV, line)
                ?.putInt(KEY_API_VERSION, api)
                ?.putString(KEY_FRAMEWORK, framework)
                ?.putBoolean(KEY_HOOK_ACTIVE, true)
                ?.apply()
        }.onFailure { Log.w(TAG, "写 RemotePreferences 环境失败", it) }

        // 本地兜底
        runCatching {
            appContext()?.getSharedPreferences(PREF_NAME, android.content.Context.MODE_MULTI_PROCESS)
                ?.edit()
                ?.putString(KEY_MODULE_ENV, line)
                ?.putInt(KEY_API_VERSION, api)
                ?.putString(KEY_FRAMEWORK, framework)
                ?.apply()
        }
    }

    /** 记录当前运行在哪个宿主 / 哪个进程（激活页显示用）。 */
    fun markHostRuntime(remote: SharedPreferences?, packageName: String, processName: String) {
        runCatching {
            remote?.edit()
                ?.putString(KEY_HOST_PACKAGE, packageName)
                ?.putString(KEY_HOST_PROCESS, processName)
                ?.apply()
        }
        runCatching {
            appContext()?.getSharedPreferences(PREF_NAME, android.content.Context.MODE_MULTI_PROCESS)
                ?.edit()
                ?.putString(KEY_HOST_PACKAGE, packageName)
                ?.putString(KEY_HOST_PROCESS, processName)
                ?.apply()
        }
    }

    // ── 读（模块 UI 调用） ──────────────────────────────────────

    data class Status(
        val active: Boolean,
        val apiVersion: Int,
        val framework: String?,
        val hostPackage: String?,
        val hostProcess: String?,
        val lastHookAt: Long,
        val compatible: Boolean,
        /** 给人看的一行说明。 */
        val summary: String,
    )

    /**
     * 读激活状态。
     *
     * @param remote 从模块进程调用时传 null（拿不到宿主的 RemotePreferences）；
     *   从宿主进程内调时传 `getRemotePreferences(name)`。
     */
    fun read(remote: SharedPreferences? = null): Status {
        val local = appContext()
            ?.getSharedPreferences(PREF_NAME, android.content.Context.MODE_MULTI_PROCESS)

        val active = remote?.getBoolean(KEY_HOOK_ACTIVE, false)
            ?: local?.getBoolean(KEY_HOOK_ACTIVE, false)
            ?: ProcessLocal.active

        val api = remote?.getInt(KEY_API_VERSION, API_UNKNOWN)
            ?: local?.getInt(KEY_API_VERSION, API_UNKNOWN)
            ?: API_UNKNOWN

        val fw = remote?.getString(KEY_FRAMEWORK, null)
            ?: local?.getString(KEY_FRAMEWORK, null)

        val pkg = remote?.getString(KEY_HOST_PACKAGE, null)
            ?: local?.getString(KEY_HOST_PACKAGE, null)

        val proc = remote?.getString(KEY_HOST_PROCESS, null)
            ?: local?.getString(KEY_HOST_PROCESS, null)

        val at = remote?.getLong(KEY_LAST_HOOK_AT, 0L)
            ?: local?.getLong(KEY_LAST_HOOK_AT, 0L)
            ?: 0L

        /**
         * 兼容判定：API 未知时**保守放行**。
         *
         * 理由：老版本框架 / 精简实现（npatch）可能不报 apiVersion，
         * 但它们常常能用。判成不兼容会让用户明明能用却看到红条。
         */
        val compatible = api == API_UNKNOWN ||
            (api >= ModuleEntry.MIN_API && api <= ModuleEntry.MAX_API)

        val summary = when {
            !active -> "未激活 — 请在 LSPosed 里启用模块并勾选目标应用"
            !compatible -> "已加载但 API 不兼容（$api，支持 ${ModuleEntry.MIN_API}..${ModuleEntry.MAX_API}）"
            pkg == null -> "已激活，尚未注入任何应用"
            else -> "已激活 · API ${if (api == API_UNKNOWN) "未知" else api} · " +
                "${fw ?: "未知框架"} · 当前 $pkg"
        }

        return Status(active, api, fw, pkg, proc, at, compatible, summary)
    }

    fun isActivated(remote: SharedPreferences? = null): Boolean = read(remote).active

    // ── 内部 ────────────────────────────────────────────────────

    /**
     * 拿「模块自己的」Context。
     *
     * ## 为什么这里必须用反射
     *
     * `HookStatus` 会被两类进程调用：
     * - 宿主进程（被 Hook 的 App）：此时 `ActivityThread.currentApplication()` 可用
     * - 模块进程（设置页）：有正常的 Context，由 Activity 传入
     *
     * 但我们不想让这个工具类依赖 Activity 引用（会泄漏）。
     * 所以走 `ActivityThread.currentApplication()` 反射 ——
     * **注意**：在借壳/双开进程里它可能返回 null，此时所有写入静默失败，
     * 不影响主流程（激活检测退化为「读内存标记」）。
     */
    private fun appContext(): android.content.Context? = runCatching {
        val at = Class.forName("android.app.ActivityThread")
        val m = at.getDeclaredMethod("currentApplication")
        m.isAccessible = true
        m.invoke(null) as? android.content.Context
    }.getOrNull()

    private const val PREF_NAME = "webinject_settings"

    /** 进程内标记：不依赖任何 IO，同进程内最快。 */
    private object ProcessLocal {
        @Volatile
        var active: Boolean = false
    }
}