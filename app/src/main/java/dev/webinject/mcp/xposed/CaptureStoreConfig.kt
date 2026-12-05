package dev.webinject.mcp.xposed

import android.util.Log
import dev.webinject.mcp.settings.Settings
import dev.webinject.mcp.store.CaptureStore

/**
 * 把 [Settings] 里的配置同步到 [CaptureStore] 的静态字段上。
 *
 * ## 为什么需要这一层
 *
 * `CaptureStore` 是跨进程单例，但它不能持有 `Context`（会泄漏，
 * 而且在宿主进程里拿到的 Context 与模块进程的不是同一个）。
 * 所以它的配置（落盘目录、条数上限）只能靠外部推。
 *
 * 推的时机：**每次 Application.attach 时**（宿主进程启动）
 * 以及**每次注入前**（配置可能被用户改过）。
 */
object CaptureStoreConfig {

    private const val TAG = "WebInject/StoreCfg"

    fun apply(settings: Settings) {
        runCatching {
            CaptureStore.maxRecords = settings.maxRecords.coerceIn(100, 50_000)

            val dir = settings.saveDir.trim()
            if (dir.isEmpty()) {
                CaptureStore.saveDir = null
            } else {
                // 目录不存在时先建。
                // 注意：这里 **不能** 假设有写权限 —— 用户可能填了
                // /sdcard/xxx 但没给 MANAGE_EXTERNAL_STORAGE。
                // 建失败就退化为「不落盘」，并在 lastSaveError 里留原因，
                // 让 UI 能显示出来，而不是静默失败。
                val f = java.io.File(dir)
                if (!f.exists() && !f.mkdirs()) {
                    CaptureStore.lastSaveError = "无法创建目录：$dir"
                    CaptureStore.saveDir = null
                    Log.w(TAG, "创建落盘目录失败：$dir")
                    return@runCatching
                }
                if (!f.canWrite()) {
                    CaptureStore.lastSaveError = "目录不可写：$dir"
                    CaptureStore.saveDir = null
                    Log.w(TAG, "落盘目录不可写：$dir")
                    return@runCatching
                }
                CaptureStore.saveDir = dir
                CaptureStore.lastSaveError = null
            }
        }.onFailure {
            Log.e(TAG, "同步 Store 配置失败", it)
        }
    }
}