package dev.webinject.mcp.inspect

import android.app.Activity
import android.content.Context
import android.util.Log
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 宿主进程的运行时上下文 —— **所有逆向能力的数据源**。
 *
 * ## 为什么这是整个模块的地基
 *
 * 每一个能力都需要「当前进程的某些东西」：
 *
 * | 能力 | 需要什么 |
 * |---|---|
 * | 捕获布局 | `Activity` 的 `window.decorView` |
 * | 类加载器 | 宿主 `ClassLoader`（从 Application 拿） |
 * | Activity 记录 | 所有活跃 `Activity` 引用 |
 * | Asset / Xml | 宿主 `AssetManager` / `Resources` |
 * | 安全限制 | 所有 `Window` 实例 |
 *
 * 这些东西**全部**来自进程内。所以这个对象是唯一的数据入口。
 *
 * ## 为什么用 object + 弱引用
 *
 * 模块代码被注入宿主进程，`object` 是该进程内的单例 ——
 * 正好承载「这个进程的运行时状态」。
 *
 * 所有 Activity/View 引用必须 `WeakReference`：
 * 强引用会让 Activity 无法回收，用户切几个页面就 OOM。
 * 这不是「优化」，是**必须**。
 *
 * ## 与模块进程的关系
 *
 * 这个 object 在模块进程里**永远是空的**（没人调 [attach]）。
 * UI 层据此判断「我现在在哪」：
 * - `isAttached == true` → 在宿主进程，能看真实数据
 * - `isAttached == false` → 在模块进程，只能看注册表/快照文件
 */
object HostRuntime {

    private const val TAG = "WebInject/HostRuntime"

    /** 宿主 Application。注入时设置。 */
    @Volatile
    private var appRef: WeakReference<Context>? = null

    /** 宿主包名。 */
    @Volatile
    var packageName: String = ""
        private set

    /** 宿主进程名。 */
    @Volatile
    var processName: String = ""
        private set

    /** 宿主自己的 ClassLoader（不是模块的）。 */
    @Volatile
    var hostClassLoader: ClassLoader? = null
        private set

    /** 是否已附着（即在宿主进程里）。 */
    val isAttached: Boolean get() = appRef?.get() != null

    /**
     * 活跃的 Activity。
     *
     * CopyOnWriteArrayList：读远多于写（每次 onResume 写一次，
     * 每次操作读很多次），且写时不能阻塞读。
     */
    private val activities = CopyOnWriteArrayList<WeakReference<Activity>>()

    /** 当前前台 Activity（最近 onResume 的那个）。 */
    @Volatile
    private var foregroundRef: WeakReference<Activity>? = null

    /** 注入成功的时刻。 */
    @Volatile
    var attachedAt: Long = 0
        private set

    fun attach(context: Context, classLoader: ClassLoader) {
        appRef = WeakReference(context.applicationContext ?: context)
        packageName = context.packageName
        processName = context.applicationInfo?.processName ?: ""
        hostClassLoader = classLoader
        attachedAt = System.currentTimeMillis()
        Log.i(TAG, "附着 host=${packageName} process=$processName")
    }

    fun context(): Context? = appRef?.get()

    /** 记录一个 Activity（在 onResume hook 里调）。 */
    fun trackActivity(activity: Activity) {
        // 清掉已销毁的
        activities.removeAll { it.get()?.isDestroyed != false && it.get()?.isFinishing != false }

        if (activities.none { it.get() === activity }) {
            activities.add(WeakReference(activity))
        }
        foregroundRef = WeakReference(activity)
    }

    fun untrackActivity(activity: Activity) {
        activities.removeAll { it.get() === activity || it.get() == null }
        if (foregroundRef?.get() === activity) {
            foregroundRef = activities.lastOrNull { it.get() != null }
        }
    }

    /** 当前前台 Activity。 */
    fun foregroundActivity(): Activity? = foregroundRef?.get()

    /** 所有存活的 Activity。 */
    fun allActivities(): List<Activity> =
        activities.mapNotNull { it.get() }.filter { !it.isDestroyed }

    /**
     * 当前用于「取 View 树」的 Activity。
     *
     * 优先前台，退化到最后一个活着的。都空返回 null。
     */
    fun targetActivity(): Activity? =
        foregroundActivity()?.takeIf { !it.isDestroyed }
            ?: allActivities().lastOrNull()

    /**
     * 宿主 `Resources`。
     *
     * ⚠️ 用 `context.resources` 而不是 `Resources.getSystem()`：
     * 后者只有系统资源，查不到宿主的 `R.layout.xxx`、`R.string.xxx`。
     */
    fun resources() = context()?.resources

    /** 宿主 `AssetManager`（Dump Asset 用）。 */
    fun assets() = context()?.assets

    /** 宿主 `ApplicationInfo`。 */
    fun appInfo() = context()?.applicationInfo

    /** 宿主 APK 路径。 */
    fun apkPath(): String? = appInfo()?.sourceDir

    /** 宿主 native 库目录。 */
    fun nativeLibDir(): String? = appInfo()?.nativeLibraryDir
}