package dev.webinject.mcp.xposed

import android.annotation.SuppressLint
import android.content.res.AssetManager
import android.content.res.Resources
import android.os.Build
import android.util.Log
import java.lang.reflect.Method

/**
 * 把**模块 APK 的资源**注入到宿主进程的 Resources 里。
 *
 * ## 为什么必须做这件事
 *
 * 我们要在宿主（Chrome / 微信…）进程里跑模块自己的 Compose 界面。
 * 那个界面的每一个 `R.string.app_name` / `R.dimen.xxx` / `R.style.xxx`
 * 都指向**模块 APK 的资源表**（包 ID 0x7f 或 resopt 后的 0x23）。
 *
 * 但宿主进程的 `Resources` 只认识宿主自己的资源表。直接 `ComposeView(hostContext)`
 * 会在第一次查资源时抛：
 *
 * ```
 * android.content.res.Resources$NotFoundException:
 *   Resource ID #0x7f0b0012
 * ```
 *
 * 然后宿主崩溃。这**不是**「显示不正常」，是整个 App 闪退 ——
 * 用户会认为模块把他们的微信搞坏了。
 *
 * ## 两种注入方式
 *
 * | API | 方式 | 说明 |
 * |---|---|---|
 * | >= 30 (R) | `ResourcesLoader` + `ResourcesProvider.loadFromApk` | 官方 API，干净 |
 * | < 30 | 反射 `AssetManager.addAssetPath` | 隐藏 API，可用但受限 |
 *
 * ## 为什么两套都要
 *
 * minSdk 是 26。`ResourcesLoader` 是 API 30 才有的。
 * 26-29 上只能用反射 —— 而反射 `addAssetPath` 在 Android 9 之后
 * 受 hidden API 限制，某些 ROM 上会抛 `NoSuchMethodException`。
 *
 * 所以：**两套都实现，先试新版，失败退回旧版，都失败就返回 null
 * 让调用方放弃显示面板**（而不是崩宿主）。
 */
object ModuleResources {

    private const val TAG = "WebInject/Res"

    /**
     * 创建只包含模块资源的 Resources。
     *
     * 这个对象给两处用：
     *  1. 注入面板的 Context（让 Compose 能解析模块资源）
     *  2. 模块自身的字符串（如面板标题）
     *
     * @return 成功返回 Resources；全部失败返回 null。
     */
    fun create(moduleApkPath: String): Resources? {
        if (moduleApkPath.isEmpty()) return null

        // 新版：ResourcesLoader（API 30+）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            createViaLoader(moduleApkPath)?.let { return it }
        }

        // 旧版：反射 addAssetPath
        return createViaAssetManager(moduleApkPath)
    }

    // ── API 30+ ─────────────────────────────────────────────────

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    private fun createViaLoader(path: String): Resources? = runCatching {
        // 用一个「空」Resources 作基底：crateFromSystemResources 拿到系统资源表，
        // 再把模块 APK 作为额外 loader 挂上去。
        val sysRes = Resources.getSystem()
        val res = Resources::class.java
            .getDeclaredConstructor(
                AssetManager::class.java,
                android.util.DisplayMetrics::class.java,
                android.content.res.Configuration::class.java,
            )
            .apply { isAccessible = true }
            .newInstance(
                AssetManager::class.java.getDeclaredConstructor().apply { isAccessible = true }.newInstance(),
                sysRes.displayMetrics,
                sysRes.configuration,
            )

        val pfd = android.os.ParcelFileDescriptor.open(
            java.io.File(path),
            android.os.ParcelFileDescriptor.MODE_READ_ONLY,
        )
        pfd.use {
            val provider = android.content.res.loader.ResourcesProvider.loadFromApk(it)
            val loader = android.content.res.loader.ResourcesLoader().apply { addProvider(provider) }
            res.addLoaders(loader)
        }
        res
    }.onFailure {
        Log.w(TAG, "ResourcesLoader 方式失败，尝试反射", it)
    }.getOrNull()

    // ── API 26-29 ───────────────────────────────────────────────

    @SuppressLint("DiscouragedPrivateApi", "PrivateApi")
    @Suppress("DEPRECATION")
    private fun createViaAssetManager(path: String): Resources? = runCatching {
        val sysRes = Resources.getSystem()

        val am = AssetManager::class.java.getDeclaredConstructor().apply { isAccessible = true }
            .newInstance()

        // addAssetPath 是隐藏方法。Android 9+ 上可能被 hidden API 拦截。
        val addAssetPath: Method = AssetManager::class.java.getDeclaredMethod(
            "addAssetPath",
            String::class.java,
        ).apply { isAccessible = true }

        val cookie = addAssetPath.invoke(am, path) as? Int ?: 0
        if (cookie == 0) {
            Log.w(TAG, "addAssetPath 返回 0（APK 不可作为资源加载）")
            return null
        }

        Resources(am, sysRes.displayMetrics, sysRes.configuration)
    }.onFailure {
        Log.e(TAG, "反射 addAssetPath 也失败", it)
    }.getOrNull()

    /**
     * 把模块资源**追加**到一个已存在的 Resources 上（就地注入）。
     *
     * 用途：宿主给我们的 Context 自带 Resources，我们不想换掉它
     * （换掉会丢宿主主题），只想让它在查不到资源时能落到模块资源上。
     *
     * @return 是否成功。
     */
    @SuppressLint("DiscouragedPrivateApi", "PrivateApi")
    fun injectInto(resources: Resources, moduleApkPath: String): Boolean {
        if (moduleApkPath.isEmpty()) return false

        // 已经能查到模块资源？说明注入过了。
        if (canResolveModuleResource(resources)) return true

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val ok = runCatching {
                val pfd = android.os.ParcelFileDescriptor.open(
                    java.io.File(moduleApkPath),
                    android.os.ParcelFileDescriptor.MODE_READ_ONLY,
                )
                pfd.use {
                    val provider = android.content.res.loader.ResourcesProvider.loadFromApk(it)
                    val loader = android.content.res.loader.ResourcesLoader().apply {
                        addProvider(provider)
                    }
                    resources.addLoaders(loader)
                }
                true
            }.getOrElse {
                Log.w(TAG, "addLoaders 失败", it)
                false
            }
            if (ok) return true
        }

        // 退回反射
        return runCatching {
            val amField = Resources::class.java.getDeclaredField("mAssets").apply {
                isAccessible = true
            }
            val am = amField.get(resources) as? AssetManager ?: return false
            val addAssetPath = AssetManager::class.java.getDeclaredMethod(
                "addAssetPath", String::class.java,
            ).apply { isAccessible = true }
            (addAssetPath.invoke(am, moduleApkPath) as? Int ?: 0) != 0
        }.getOrElse {
            Log.e(TAG, "反射注入 Resources 失败", it)
            false
        }
    }

    /**
     * 检测给定的 Resources 能否解析模块资源。
     *
     * 判断方式：拿一个**只有模块有**的资源 ID 去查。
     * 用 `R.string.app_name` 的 ID —— 宿主不会有同 ID 的字符串
     * （包 ID 不同），所以查不到就说明没注入。
     */
    private fun canResolveModuleResource(resources: Resources): Boolean = runCatching {
        resources.getText(dev.webinject.mcp.R.string.app_name)
        true
    }.getOrDefault(false)
}