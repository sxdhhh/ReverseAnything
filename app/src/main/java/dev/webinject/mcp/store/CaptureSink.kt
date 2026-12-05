package dev.webinject.mcp.store

import android.util.Log
import dev.webinject.mcp.model.CapturedRequest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 抓包落盘（append-only JSONL）。
 *
 * ## 为什么是 JSONL 而不是一个 JSON 数组
 *
 * JSON 数组要「读到末尾、删掉 `]`、追加、补 `]`」才能写一条，
 * 中途崩溃就得到半截非法文件。JSONL 每行独立，崩溃最多丢最后一行，
 * 且可以 `grep` / `jq -c` 逐行处理。
 *
 * ## 为什么写入串行化
 *
 * 同一进程内多线程会并发追加。用单线程池排队，保证不交错。
 * **跨进程**的情况（模块 UI 进程 vs 宿主进程）各自写各自的文件 ——
 * 见 [fileForToday] 的命名，文件名里带 pid，避免两个进程抢同一个文件。
 */
object CaptureSink {

    private const val TAG = "WebInject/CaptureSink"

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    /**
     * 单线程执行器。
     *
     * 为什么 dedicated 而不是 Dispatchers.IO：落盘必须**严格 FIFO**，
     * IO 池是多线程的，两条记录并行写会交错成半行。
     */
    private val writer = Executors.newSingleThreadExecutor { r ->
        Thread(r, "webinject-capture-writer").apply { isDaemon = true }
    }

    /** 把一条记录追加到今天的文件。不抛异常 —— 落盘失败不能影响抓包主流程。 */
    fun append(req: CapturedRequest) {
        val dir = CaptureStore.saveDir ?: return
        writer.execute {
            runCatching {
                val f = fileForToday(dir)
                f.parentFile?.mkdirs()
                // 一行 = 一条记录 + 换行。用 8KB 缓冲的 append 模式。
                f.appendText(json.encodeToString(req) + "\n", Charsets.UTF_8)
            }.onFailure {
                CaptureStore.lastSaveError = it.message ?: it::class.java.simpleName
                Log.w(TAG, "落盘失败", it)
            }
        }
    }

    /** 等队列写完（导出 / 退出前调用）。 */
    fun flush(timeoutMs: Long = 2000) {
        val f = writer.submit { }
        runCatching { f.get(timeoutMs, TimeUnit.MILLISECONDS) }
    }

    /**
     * 今天的落盘文件。
     *
     * 文件名带 **pid**：模块 UI 进程和宿主进程是两个独立的进程，
     * 各自持有自己的 [CaptureStore]。若共用 `capture-2026-12-05.jsonl`，
     * 两个进程会同时 append 同一个文件 —— Linux 的 O_APPEND 保证单次
     * write 原子，但我们用的是带缓冲的 `appendText`，实际可能分多次 write，
     * 于是行与行会交错成乱码。带 pid 是成本最低的正确解。
     */
    fun fileForToday(dir: String): File {
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            .format(java.util.Date())
        val pid = android.os.Process.myPid()
        return File(dir, "capture-$day-$pid.jsonl")
    }

    /** 列出目录下所有落盘文件，新的在前。给导出功能用。 */
    fun listFiles(dir: String): List<File> {
        val d = File(dir)
        if (!d.isDirectory) return emptyList()
        return d.listFiles { f -> f.isFile && f.name.startsWith("capture-") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }
}