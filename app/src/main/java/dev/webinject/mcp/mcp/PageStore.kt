package dev.webinject.mcp.mcp

import android.content.Context
import dev.webinject.mcp.model.PageSnapshot
import dev.webinject.mcp.model.PageScreenshot
import dev.webinject.mcp.store.CaptureStore
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 页面快照 + 截图的存储，以及**跨进程文件通道**。
 *
 * ## 这是整个模块解决「跨进程」问题的地方
 *
 * 问题回顾：MCP 服务在模块进程，WebView 在宿主进程。宿主进程拿到页面
 * 快照后，怎么让模块进程读到？
 *
 * 答案：**通过文件 + 一个约定目录**。
 *
 * ```
 * <filesDir>/bridge/
 *   ├── snapshot-<pkg>-<ts>.json    宿主写，模块读
 *   ├── request-<uuid>.json         模块写，宿主读（请求快照）
 *   ├── result-<uuid>.json          宿主写，模块读（响应）
 *   └── shots/
 *       └── shot-<ts>.png           宿主写，模块读
 * ```
 *
 * ## 为什么用文件而不是 IPC
 *
 * 文件通道有三个决定性优点，正好对上我们的约束：
 *
 * 1. **不需要宿主进程常驻服务**。宿主可能随时被杀，IPC 端口会失效；
 *    文件写了就在那，模块进程稍后读到都能用。
 * 2. **天然跨进程同步**。用文件锁 + rename 原子性就能保证不读到半截。
 * 3. **可调试**。出问题时可以直接 `cat` 文件看内容 —— IPC 做不到。
 *
 * 代价是延迟（几十毫秒）。对「AI 读页面」这个场景完全够 ——
 * AI 本来就不是实时操作。
 */
object PageStore {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    /** 桥接目录名。宿主与模块共用同一路径（同一 app 的 filesDir）。 */
    private const val BRIDGE_DIR = "bridge"
    private const val SHOT_DIR = "shots"

    /** 最近一次快照（模块进程内缓存，避免每次读盘）。 */
    @Volatile
    private var lastSnapshot: PageSnapshot? = null

    @Volatile
    private var lastScreenshot: PageScreenshot? = null

    fun bridgeDir(context: Context): File =
        File(context.filesDir, BRIDGE_DIR).apply { mkdirs() }

    fun shotDir(context: Context): File =
        File(bridgeDir(context), SHOT_DIR).apply { mkdirs() }

    // ── 快照读写 ────────────────────────────────────────────────

    /**
     * 宿主进程调用：把快照写到桥接目录。
     *
     * ## 为什么先写临时文件再 rename
     *
     * 直接写目标文件的话，模块进程可能在写到一半时读到 → JSON 解析失败。
     * `rename` 在同一文件系统上是原子的，模块进程要么看到旧文件、
     * 要么看到完整的新文件，不会看到半截。
     */
    fun writeSnapshot(context: Context, snap: PageSnapshot): File? = runCatching {
        val dir = bridgeDir(context)
        val name = "snapshot-${snap.packageName.ifEmpty { "unknown" }}-${snap.timestamp}.json"
        val target = File(dir, name)
        val tmp = File(dir, "$name.tmp")

        tmp.writeText(json.encodeToString(PageSnapshot.serializer(), snap), Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            // rename 失败（跨文件系统等），退化为直接写
            target.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
            tmp.delete()
        }
        pruneOld(dir, keep = 20)
        target
    }.getOrNull()

    /** 模块进程调用：读最近一次快照。 */
    fun readLatestSnapshot(context: Context): PageSnapshot? {
        lastSnapshot?.let { return it }
        return runCatching {
            val dir = bridgeDir(context)
            val f = dir.listFiles { x -> x.isFile && x.name.startsWith("snapshot-") }
                ?.maxByOrNull { it.lastModified() }
                ?: return null
            val snap = json.decodeFromString(PageSnapshot.serializer(), f.readText(Charsets.UTF_8))
            lastSnapshot = snap
            snap
        }.getOrNull()
    }

    /** 更新缓存（宿主进程自己调完快照后直接放进内存，省一次读盘）。 */
    fun cacheSnapshot(snap: PageSnapshot) {
        lastSnapshot = snap
    }

    // ── 截图 ────────────────────────────────────────────────────

    fun writeScreenshot(context: Context, bytes: ByteArray, url: String): PageScreenshot? = runCatching {
        val dir = shotDir(context)
        val ts = System.currentTimeMillis()
        val name = "shot-$ts.png"
        val f = File(dir, name)
        f.writeBytes(bytes)

        val shot = PageScreenshot(
            fileName = name,
            path = f.absolutePath,
            bytes = bytes.size,
            timestamp = ts,
            url = url,
            format = "png",
        )
        lastScreenshot = shot
        pruneOld(dir, keep = 30)
        shot
    }.getOrNull()

    fun latestScreenshot(): PageScreenshot? = lastScreenshot

    // ── MCP resources 用的 JSON ─────────────────────────────────

    /** `webinject://capture/recent` 的内容。 */
    fun recentCapturesJson(): String = runCatching {
        val list = CaptureStore.recent(200).map { r ->
            mapOf(
                "id" to r.id,
                "method" to r.method,
                "url" to r.url,
                "status" to r.status,
                "source" to r.source.name,
                "packageName" to r.packageName,
                "durationMs" to r.durationMs,
                "error" to r.error,
            )
        }
        json.encodeToString(
            kotlinx.serialization.json.JsonArray.serializer(
                kotlinx.serialization.json.JsonObject.serializer(),
            ),
            kotlinx.serialization.json.JsonArray(
                list.map { m ->
                    kotlinx.serialization.json.JsonObject(
                        m.entries.associate { (k, v) ->
                            k to when (v) {
                                null -> kotlinx.serialization.json.JsonNull
                                is Int -> kotlinx.serialization.json.JsonPrimitive(v)
                                is Long -> kotlinx.serialization.json.JsonPrimitive(v)
                                else -> kotlinx.serialization.json.JsonPrimitive(v.toString())
                            }
                        },
                    )
                },
            ),
        )
    }.getOrElse { "[]" }

    /** `webinject://page/current` 的内容。 */
    fun currentSnapshotJson(): String {
        val snap = lastSnapshot ?: return """{"error":"还没有快照，先调用 page_snapshot"}"""
        return runCatching {
            json.encodeToString(PageSnapshot.serializer(), snap)
        }.getOrElse { """{"error":"序列化失败"}""" }
    }

    /**
     * 清理旧文件。
     *
     * 为什么要清理：桥接目录会随每次页面加载增长。不清理的话，
     * 用一天可能积累上万个文件 —— 不仅是存储问题，`listFiles` 本身
     * 也会变慢（每次读快照要遍历全部文件名）。
     */
    private fun pruneOld(dir: File, keep: Int) {
        runCatching {
            val files = dir.listFiles { f -> f.isFile && !f.name.endsWith(".tmp") }
                ?.sortedByDescending { it.lastModified() }
                ?: return
            files.drop(keep).forEach { it.delete() }
        }
    }
}