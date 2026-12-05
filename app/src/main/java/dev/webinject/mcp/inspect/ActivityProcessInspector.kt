package dev.webinject.mcp.inspect

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import kotlinx.serialization.Serializable

/**
 * Activity 探测与管理。
 *
 * ## 两种「Activity」的区别（这个容易搞混）
 *
 * | 功能 | 数据来源 | 说明 |
 * |---|---|---|
 * | **活动记录**（运行中） | [HostRuntime.allActivities] | 我们 hook 到的 Activity 实例 |
 * | **活动管理**（已声明） | `PackageManager.getPackageInfo` | manifest 里的全部 |
 *
 * 前者能看到当前跑着的（含运行状态），后者能看到「有哪些可以启动」
 * （含还没启动过的）。两个都需要。
 *
 * ## 为什么「运行中的 Activity」要靠我们 hook 记录
 *
 * Android 没有公开 API 能「枚举当前进程的所有 Activity 实例」。
 *
 * `ActivityThread.mActivities` 是个 `ArrayMap<IBinder, ActivityClientRecord>`，
 * 可以反射读 —— 但那是 hidden API，且结构随版本变。
 *
 * 我们已经在 `Activity.onResume` 上挂了 hook（为了挂面板），
 * 顺手把实例记进 [HostRuntime] 就够了。这比反射 `mActivities` 稳得多。
 */
object ActivityInspector {

    private const val TAG = "WebInject/Activity"

    // ── 运行中 ──────────────────────────────────────────────────

    @Serializable
    data class RunningActivity(
        val index: Int,
        val className: String,
        val packageName: String,
        val isFinishing: Boolean,
        val isDestroyed: Boolean,
        /** 是否是当前前台。 */
        val isForeground: Boolean,
        val intentAction: String = "",
        val intentData: String = "",
        val intentExtras: String = "",
        val taskId: Int = -1,
        val title: String = "",
    )

    fun runningActivities(): List<RunningActivity> {
        val fg = HostRuntime.foregroundActivity()
        return HostRuntime.allActivities().mapIndexed { i, a ->
            RunningActivity(
                index = i,
                className = a.javaClass.name,
                packageName = a.packageName,
                isFinishing = a.isFinishing,
                isDestroyed = a.isDestroyed,
                isForeground = a === fg,
                intentAction = a.intent?.action ?: "",
                intentData = a.intent?.dataString ?: "",
                intentExtras = describeExtras(a.intent),
                taskId = runCatching { a.taskId }.getOrDefault(-1),
                title = runCatching { a.title?.toString() ?: "" }.getOrDefault(""),
            )
        }
    }

    fun activityAt(index: Int): Activity? = HostRuntime.allActivities().getOrNull(index)

    /**
     * 描述 Intent 的 extras。
     *
     * ## 为什么要小心
     *
     * `intent.extras` 里的对象可能是任意 Parcelable。直接 `toString()`
     * 通常是安全的，但某些自定义对象会重写 `toString()` 并抛异常。
     *
     * 所以每个 value 都单独 try/catch，失败就跳过。
     */
    private fun describeExtras(intent: Intent?): String {
        val b = intent?.extras ?: return ""
        return runCatching {
            b.keySet().take(20).mapNotNull { k ->
                runCatching {
                    val v = b.get(k)
                    "$k=${v?.toString()?.take(80) ?: "null"}"
                }.getOrNull()
            }.joinToString("; ")
        }.getOrDefault("")
    }

    // ── 已声明 ──────────────────────────────────────────────────

    @Serializable
    data class DeclaredActivity(
        val className: String,
        val exported: Boolean,
        val enabled: Boolean,
        val launchMode: String,
        val hasIntentFilter: Boolean,
        val processName: String = "",
    )

    /**
     * 枚举 manifest 里声明的所有 Activity。
     *
     * `GET_ACTIVITIES` 是我们自己能拿到的（同包），不需要权限。
     */
    fun declaredActivities(): List<DeclaredActivity> {
        val ctx = HostRuntime.context() ?: return emptyList()
        return runCatching {
            val info = if (android.os.Build.VERSION.SDK_INT >= 33) {
                ctx.packageManager.getPackageInfo(
                    ctx.packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_ACTIVITIES.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_ACTIVITIES)
            }

            (info.activities ?: emptyArray()).map { a ->
                DeclaredActivity(
                    className = a.name,
                    exported = a.exported,
                    enabled = a.enabled,
                    launchMode = when (a.launchMode) {
                        0 -> "standard"
                        1 -> "singleTop"
                        2 -> "singleTask"
                        3 -> "singleInstance"
                        else -> a.launchMode.toString()
                    },
                    hasIntentFilter = runCatching {
                        ctx.packageManager.queryIntentActivities(
                            Intent().setClassName(ctx.packageName, a.name), 0,
                        ).isNotEmpty()
                    }.getOrDefault(false),
                    processName = a.processName ?: "",
                )
            }.sortedBy { it.className }
        }.getOrElse {
            Log.e(TAG, "枚举已声明 Activity 失败", it)
            emptyList()
        }
    }

    // ── 启动 ────────────────────────────────────────────────────

    /**
     * 启动一个 Activity。
     *
     * ⚠️ 必须在主线程调（`startActivity` 本身可以在子线程，
     * 但很多 Activity 的 `onCreate` 会碰 View，间接要求主线程环境）。
     */
    fun launch(className: String): Pair<Boolean, String> {
        val ctx = HostRuntime.context() ?: return false to "没有 Context"
        return runCatching {
            val intent = Intent().apply {
                setClassName(ctx.packageName, className)
                // 不带 FLAG_ACTIVITY_NEW_TASK 会在非 Activity 环境下崩，
                // 但我们通常从 Activity 里调，加上更稳
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(intent)
            true to "已启动 $className"
        }.getOrElse {
            false to "启动失败：${it.message}"
        }
    }
}

/**
 * 进程探测。
 *
 * ## 为什么能列出「所有进程」而不是只有自己
 *
 * `/proc` 目录下每个数字子目录就是一个 pid。读它的
 * `/proc/<pid>/cmdline` 能拿到进程名。
 *
 * ## 但普通应用受限
 *
 * Android 7+ 之后，普通应用读不到**别的应用**的 `/proc/<pid>` 内容
 * （SELinux 限制）。所以只能看到：
 * - 自己的进程（完整）
 * - 同 UID 的进程
 * - 极少量的系统进程（仅名字）
 *
 * 所以这个功能的实际价值是：**列出当前 App 自己的所有进程**
 * （主进程 + 各 `android:process` 子进程），用于确认「多进程架构」。
 *
 * 要枚举全部系统进程需要 `ActivityManager.getRunningAppProcesses()`，
 * 但那个从 Android 5.1 起只返回自己的。
 */
object ProcessInspector {

    private const val TAG = "WebInject/Process"

    @Serializable
    data class ProcessInfo(
        val pid: Int,
        val name: String,
        val isSelf: Boolean,
        val uid: Int = -1,
        /** 内存信息（仅自己能读到的）。 */
        val rssKb: Long = 0,
        val state: String = "",
    )

    fun listProcesses(): List<ProcessInfo> {
        val selfPid = android.os.Process.myPid()
        val myUid = android.os.Process.myUid()
        val result = ArrayList<ProcessInfo>()

        runCatching {
            java.io.File("/proc").listFiles()
                ?.filter { it.isDirectory && it.name.all { c -> c.isDigit() } }
                ?.forEach { dir ->
                    val pid = dir.name.toIntOrNull() ?: return@forEach
                    val name = readCmdline(pid) ?: return@forEach
                    val uid = readUid(pid)
                    // 只保留「自己」和「同 UID」——别的读不到有意义的信息
                    if (pid != selfPid && uid != myUid) return@forEach

                    result.add(
                        ProcessInfo(
                            pid = pid,
                            name = name,
                            isSelf = pid == selfPid,
                            uid = uid,
                            rssKb = readRss(pid),
                            state = readState(pid),
                        ),
                    )
                }
        }.onFailure { Log.w(TAG, "枚举 /proc 失败", it) }

        return result.sortedWith(compareByDescending<ProcessInfo> { it.isSelf }.thenBy { it.pid })
    }

    private fun readCmdline(pid: Int): String? = runCatching {
        val txt = java.io.File("/proc/$pid/cmdline").readText().trim('\u0000', '\n', ' ')
        txt.ifEmpty { null }
    }.getOrNull()

    private fun readUid(pid: Int): Int = runCatching {
        java.io.File("/proc/$pid/status").useLines { lines ->
            lines.firstOrNull { it.startsWith("Uid:") }
                ?.removePrefix("Uid:")?.trim()?.split(Regex("\\s+"))
                ?.firstOrNull()?.toIntOrNull()
        } ?: -1
    }.getOrDefault(-1)

    private fun readRss(pid: Int): Long = runCatching {
        java.io.File("/proc/$pid/status").useLines { lines ->
            lines.firstOrNull { it.startsWith("VmRSS:") }
                ?.replace(Regex("[^0-9]"), "")?.toLongOrNull()
        } ?: 0L
    }.getOrDefault(0L)

    private fun readState(pid: Int): String = runCatching {
        java.io.File("/proc/$pid/stat").readText().split(' ').getOrNull(2) ?: ""
    }.getOrDefault("")

    /**
     * 杀死进程。
     *
     * ⚠️ 只能杀自己（或同 UID 且同包）。
     * 杀自己被系统视为「正常退出」。
     */
    fun kill(pid: Int): Pair<Boolean, String> {
        val selfPid = android.os.Process.myPid()
        return runCatching {
            android.os.Process.killProcess(pid)
            // killProcess 对自己是立即生效的，走到这里说明杀的是别人
            if (pid != selfPid) true to "已发送 SIGKILL 给 $pid"
            else true to "正在自杀"
        }.getOrElse {
            false to "失败：${it.message}"
        }
    }
}

/**
 * 移除截屏限制（FLAG_SECURE）。
 *
 * ## 与其他模块的原理差异（Layout Inspect 的卖点）
 *
 * 大部分模块用 **Hook 拦截**：hook `Window.setFlags` 或
 * `SurfaceView` 的创建，把 `FLAG_SECURE` 过滤掉。
 * 缺点：只能拦截**之后**的调用，已经设置的标志改不掉；
 * 而且会影响所有窗口，副作用大。
 *
 * 本模块用 **主动调用**：
 * 1. 枚举所有窗口（`WindowManagerGlobal.mViews` → 每个 root 的 `layoutParams`）
 * 2. 找到设了 `FLAG_SECURE` 的
 * 3. 直接 `window.clearFlags(FLAG_SECURE)` 或改 `layoutParams.flags`
 *
 * 优点：
 * - 精确作用到具体窗口
 * - 能列出「凶手」（哪个窗口设的）
 * - 不改全局行为，不影响其它功能
 *
 * ⚠️ 需要 `FLAG_SECURE` 所在的 `Window` 实例。从 `DecorView` 拿
 * 不到 `Window`，但可以从 `layoutParams.flags` 读，改时用
 * `WindowManager.updateViewLayout`。
 */
object SecureFlagRemover {

    private const val TAG = "WebInject/Secure"

    @Serializable
    data class SecureWindow(
        val index: Int,
        val title: String,
        val flags: Int,
        val hasSecure: Boolean,
        val flagsHex: String,
    )

    /**
     * 列出所有窗口的 FLAG_SECURE 状态。
     *
     * 「凶手」就是 `hasSecure == true` 的那些。
     */
    fun listSecureWindows(): List<SecureWindow> {
        return runCatching {
            val roots = getRootViews()
            roots.mapIndexedNotNull { i, root ->
                val lp = root?.layoutParams as? android.view.WindowManager.LayoutParams
                    ?: return@mapIndexedNotNull null
                SecureWindow(
                    index = i,
                    title = root.javaClass.simpleName +
                        " " + root.width + "x" + root.height,
                    flags = lp.flags,
                    hasSecure = (lp.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE) != 0,
                    flagsHex = "0x${Integer.toHexString(lp.flags)}",
                )
            }
        }.getOrDefault(emptyList())
    }

    /**
     * 移除指定窗口（或全部窗口）的 FLAG_SECURE。
     *
     * @param index -1 表示处理全部。
     */
    fun removeSecure(index: Int = -1): Pair<Boolean, String> {
        return runCatching {
            val roots = getRootViews()
            var cleared = 0

            roots.forEachIndexed { i, root ->
                if (root == null) return@forEachIndexed
                if (index >= 0 && i != index) return@forEachIndexed

                val lp = root.layoutParams as? android.view.WindowManager.LayoutParams
                    ?: return@forEachIndexed
                if ((lp.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE) == 0) {
                    return@forEachIndexed
                }

                // 改 layoutParams 的 flags 位
                lp.flags = lp.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE.inv()

                // 通知 WindowManager 更新
                runCatching {
                    val wm = HostRuntime.context()
                        ?.getSystemService(android.content.Context.WINDOW_SERVICE)
                            as? android.view.WindowManager
                    wm?.updateViewLayout(root, lp)
                }

                // 同时尝试直接对 Window 操作（如果能拿到 Activity）
                runCatching {
                    val act = HostRuntime.allActivities()
                        .firstOrNull { it.window?.decorView === root }
                    act?.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                }

                cleared++
            }

            if (cleared == 0) {
                true to "没有找到设置了 FLAG_SECURE 的窗口"
            } else {
                true to "已清除 $cleared 个窗口的 FLAG_SECURE"
            }
        }.getOrElse {
            Log.e(TAG, "清除 FLAG_SECURE 失败", it)
            false to "失败：${it.message}"
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun getRootViews(): List<android.view.View?> = runCatching {
        val clazz = Class.forName("android.view.WindowManagerGlobal")
        val instance = clazz.getMethod("getInstance").invoke(null)
        val f = clazz.getDeclaredField("mViews").apply { isAccessible = true }
        (f.get(instance) as? List<android.view.View>) ?: emptyList()
    }.getOrDefault(emptyList())
}