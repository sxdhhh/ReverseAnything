package dev.webinject.mcp.settings

import android.content.Context
import android.content.SharedPreferences

/**
 * 模块配置的跨进程读写。
 *
 * ## 为什么不能用普通 SharedPreferences
 *
 * 这份配置有三处消费者，而且**不都在同一个进程**：
 *
 * | 消费者 | 进程 |
 * |---|---|
 * | 设置界面（`MainActivity`） | `dev.webinject.mcp`（模块自己） |
 * | WebView 注入钩子（Xposed） | 宿主应用进程（如 Chrome） |
 * | MCP 服务（`McpService`） | `dev.webinject.mcp`（模块自己） |
 *
 * Android 的普通 SharedPreferences **不支持跨进程**：每个进程各有一份
 * 内存缓存，A 进程写了 B 进程看不到，直到 B 重新读文件 —— 而它不会主动重读。
 *
 * LSPosed 模块必须用 `MODE_MULTI_PROCESS`。这个 flag 在 API 23 被标为
 * deprecated（官方说「不可靠，建议用 ContentProvider」），但对我们这个
 * 场景仍然是最优解：
 *
 * - 写频率极低（用户改设置才写一次）
 * - 数据量极小（几个布尔 + 几个字符串）
 * - 引入 ContentProvider 要多一个进程边界、多一份 AIDL，代价远大于收益
 *
 * 所以用 `MODE_MULTI_PROCESS`，并在读取侧显式调用 [Settings.reload]
 * 强制从磁盘重读 —— 这才是 deprecated 警告真正指向的问题。
 */
class Settings private constructor(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREF_NAME, Context.MODE_MULTI_PROCESS)

    // ── 注入 ──

    /** 是否给 WebView 注入 eruda。 */
    var injectEruda: Boolean
        get() = prefs.getBoolean(KEY_INJECT_ERUDA, true)
        set(v) = prefs.edit().putBoolean(KEY_INJECT_ERUDA, v).apply()

    /** 是否显示页面内的可拖动悬浮入口。 */
    var showFloatingButton: Boolean
        get() = prefs.getBoolean(KEY_FLOAT_BTN, true)
        set(v) = prefs.edit().putBoolean(KEY_FLOAT_BTN, v).apply()

    /** eruda 的 CDN。默认 jsdelivr。 */
    var erudaCdn: String
        get() = prefs.getString(KEY_ERUDA_CDN, DEFAULT_ERUDA_CDN) ?: DEFAULT_ERUDA_CDN
        set(v) = prefs.edit().putString(KEY_ERUDA_CDN, v).apply()

    /**
     * 注入脚本的「版本戳」。
     *
     * 用途：页面里已有旧版注入脚本时，据此判断要不要重装。
     * 用户改了 CDN 或我们升级了脚本，都应该让这个值变。
     */
    var injectRevision: Int
        get() = prefs.getInt(KEY_INJECT_REV, 0)
        set(v) = prefs.edit().putInt(KEY_INJECT_REV, v).apply()

    // ── 抓包 ──

    var captureEnabled: Boolean
        get() = prefs.getBoolean(KEY_CAPTURE, true)
        set(v) = prefs.edit().putBoolean(KEY_CAPTURE, v).apply()

    /** 保存目录。空串 = 不落盘。 */
    var saveDir: String
        get() = prefs.getString(KEY_SAVE_DIR, "") ?: ""
        set(v) = prefs.edit().putString(KEY_SAVE_DIR, v).apply()

    /** 内存保留条数。 */
    var maxRecords: Int
        get() = prefs.getInt(KEY_MAX_RECORDS, 2000)
        set(v) = prefs.edit().putInt(KEY_MAX_RECORDS, v).apply()

    // ── MCP ──

    var mcpPort: Int
        get() = prefs.getInt(KEY_MCP_PORT, DEFAULT_MCP_PORT)
        set(v) = prefs.edit().putInt(KEY_MCP_PORT, v).apply()

    var mcpAutoStart: Boolean
        get() = prefs.getBoolean(KEY_MCP_AUTOSTART, false)
        set(v) = prefs.edit().putBoolean(KEY_MCP_AUTOSTART, v).apply()

    // ── 外观 ──

    /**
     * 主题模式：Monet / System / Light / Dark。
     *
     * 存字符串而不是枚举序号 —— 枚举增删项时序号会漂移，
     * 老用户的选择会莫名其妙变成别的模式。
     */
    var themeMode: String
        get() = prefs.getString(KEY_THEME_MODE, "Monet") ?: "Monet"
        set(v) = prefs.edit().putString(KEY_THEME_MODE, v).apply()

    /** 是否启用模糊（顶栏渐变模糊 + 底栏玻璃）。低端机可关。 */
    var enableBlur: Boolean
        get() = prefs.getBoolean(KEY_ENABLE_BLUR, true)
        set(v) = prefs.edit().putBoolean(KEY_ENABLE_BLUR, v).apply()

    /** 底栏是否为浮层（true）还是贴底实心条（false）。 */
    var floatingBottomBar: Boolean
        get() = prefs.getBoolean(KEY_FLOATING_BAR, true)
        set(v) = prefs.edit().putBoolean(KEY_FLOATING_BAR, v).apply()

    /**
     * 软件背景色（设置 → 外观）。
     *
     * 空串 = 跟随主题（莫奈取色）：顶栏蒙版颜色取 `MiuixTheme.colorScheme.surface`，
     * 莫奈模式下这就是系统动态取色的结果。
     *
     * 非空时必须是 `#RRGGBB` 或 `#AARRGGBB`（带 alpha 用 8 位）。
     * 格式不合法时 [resolveBackgroundColor] 会回退到跟随主题。
     */
    var backgroundColor: String
        get() = prefs.getString(KEY_BACKGROUND_COLOR, "") ?: ""
        set(v) = prefs.edit().putString(KEY_BACKGROUND_COLOR, v).apply()

    /**
     * 强制从磁盘重读。
     *
     * ⚠️ 宿主进程**每次读取前都应该调它**。原因见类 KDoc：
     * MODE_MULTI_PROCESS 只在「首次加载」时读磁盘，之后一直用内存缓存。
     * 用户在模块设置页改了开关，宿主进程不 reload 就看不到。
     *
     * 代价是一次文件读（几 KB，页缓存内），相对于一次 WebView 页面加载
     * 可以忽略。所以这里的策略是「宁可多读，不要读到旧的」。
     */
    fun reload() {
        runCatching { prefs.reloadLikeMultiProcess() }
    }

    /**
     * SharedPreferences 没有公开的 `reload()`。
     *
     * 但 `MODE_MULTI_PROCESS` 时代的标准做法就是重新调 `getSharedPreferences`：
     * 系统内部会在 `getSharedPreferences` 时检查文件 mtime，变了就重读。
     * 这里通过反射拿到同一份实例的 `startReloadIfChangedUnexpectedly` ——
     * 找不到就退化为「什么都不做」，不会崩。
     */
    private fun SharedPreferences.reloadLikeMultiProcess() {
        val m = javaClass.getDeclaredMethod("startReloadIfChangedUnexpectedly")
        m.isAccessible = true
        m.invoke(this)
    }

    companion object {
        const val PREF_NAME = "webinject_settings"

        const val KEY_INJECT_ERUDA = "inject_eruda"
        const val KEY_FLOAT_BTN = "show_float"
        const val KEY_ERUDA_CDN = "eruda_cdn"
        const val KEY_INJECT_REV = "inject_rev"
        const val KEY_CAPTURE = "capture_enabled"
        const val KEY_SAVE_DIR = "save_dir"
        const val KEY_MAX_RECORDS = "max_records"
        const val KEY_MCP_PORT = "mcp_port"
        const val KEY_MCP_AUTOSTART = "mcp_autostart"
        const val KEY_THEME_MODE = "theme_mode"
        const val KEY_ENABLE_BLUR = "enable_blur"
        const val KEY_FLOATING_BAR = "floating_bottom_bar"
        const val KEY_BACKGROUND_COLOR = "background_color"

        const val DEFAULT_ERUDA_CDN =
            "https://cdn.jsdelivr.net/npm/eruda@3.4.1/eruda.min.js"

        /** 与 Praxis 的端口约定错开：8791 MT MCP / 8792 pk-node / 8793 preview。 */
        const val DEFAULT_MCP_PORT = 8794

        @Volatile
        private var instance: Settings? = null

        fun get(context: Context): Settings =
            instance ?: synchronized(this) {
                instance ?: Settings(context.applicationContext).also { instance = it }
            }
    }
}