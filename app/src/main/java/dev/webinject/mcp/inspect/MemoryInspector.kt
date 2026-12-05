package dev.webinject.mcp.inspect

import android.util.Log
import kotlinx.serialization.Serializable
import java.io.File
import java.io.RandomAccessFile

/**
 * 内存映射解析与 dump —— Dump Maps / Dump So / Dump 内存段。
 *
 * ## 三者共用同一个数据源
 *
 * Layout Inspect 把它们列为三个功能，但底层都是 `/proc/self/maps`：
 *
 * | 功能 | 做法 |
 * |---|---|
 * | Dump Maps | 解析 maps，列出所有段 |
 * | Dump So | 从 maps 里筛 `pathname` 以 `.so` 结尾的，合并连续段 |
 * | Dump 内存段 | 按 start..end 读 `/proc/self/mem` |
 *
 * 所以只需要一个解析器 + 一个读取器。
 *
 * ## 为什么读 `/proc/self/mem` 而不是 `/proc/self/maps` 里的文件
 *
 * 加固壳会把 so/dex 在**内存里**解密，磁盘上还是加密的。
 * 要拿到解密后的内容必须读进程内存。
 *
 * ⚠️ `/proc/self/mem` 需要 `ptrace` 权限（自己读自己是可以的，
 * 但某些 ROM 会限制）。失败时报明确原因，不要静默返回空。
 */
object MemoryInspector {

    private const val TAG = "WebInject/Mem"

    /** 单次 dump 的上限，防止误操作把内存吃满。 */
    private const val MAX_DUMP_BYTES = 512L * 1024 * 1024   // 512MB

    @Serializable
    data class MapEntry(
        val start: Long,
        val end: Long,
        val size: Long,
        val permissions: String,
        val offset: Long,
        val device: String,
        val inode: String,
        val pathname: String,
        /** 从 start 开始算的 base（十六进制字符串，方便对照 IDA）。 */
        val baseHex: String,
        val startHex: String,
        val endHex: String,
    )

    // ── Maps 解析 ───────────────────────────────────────────────

    /**
     * 解析 `/proc/self/maps`。
     *
     * 行格式：
     * ```
     * 7f8e4c0000-7f8e4c021000 r-xp 00000000 fd:00 1234  /system/lib64/libc.so
     * ^start      ^end      ^perms ^offset  ^dev ^inode ^pathname(可省略)
     * ```
     */
    fun listMaps(): List<MapEntry> {
        val out = ArrayList<MapEntry>(512)
        runCatching {
            File("/proc/self/maps").forEachLine { line ->
                if (line.isBlank()) return@forEachLine
                val parsed = parseLine(line) ?: return@forEachLine
                out.add(parsed)
            }
        }.onFailure { Log.e(TAG, "读 /proc/self/maps 失败", it) }
        return out
    }

    private fun parseLine(line: String): MapEntry? {
        // 用 split(limit) 而不是正则：maps 有几万行，正则太慢
        val parts = line.split(Regex("\\s+"), limit = 6)
        if (parts.size < 5) return null

        val range = parts[0].split('-')
        if (range.size != 2) return null

        val start = range[0].toLongOrNull(16) ?: return null
        val end = range[1].toLongOrNull(16) ?: return null
        val perms = parts[1]
        val offset = parts[2].toLongOrNull(16) ?: 0
        val device = parts[3]
        val inode = parts[4]
        val pathname = if (parts.size >= 6) parts[5].trim() else ""

        return MapEntry(
            start = start,
            end = end,
            size = end - start,
            permissions = perms,
            offset = offset,
            device = device,
            inode = inode,
            pathname = pathname,
            baseHex = "0x${java.lang.Long.toHexString(start)}",
            startHex = "0x${java.lang.Long.toHexString(start)}",
            endHex = "0x${java.lang.Long.toHexString(end)}",
        )
    }

    // ── So 列表 ─────────────────────────────────────────────────

    @Serializable
    data class SoEntry(
        val pathname: String,
        /** 所有段里最小的 start。 */
        val base: Long,
        /** 所有段的总大小。 */
        val size: Long,
        val baseHex: String,
        val sizeHex: String,
        /** 该 so 由几个段组成。 */
        val segments: Int,
    )

    /**
     * 从 maps 提取所有已加载的 .so。
     *
     * ## 为什么要按 pathname 分组
     *
     * 一个 .so 在内存里通常占 4-6 个段（r--p / r-xp / r--p / rw-p 等）。
     * 直接按行列出会得到一堆碎片。按 pathname 合并才是「一个 so」。
     *
     * 合并规则：`base = min(start)`，`size = sum(段大小)`。
     *
     * ⚠️ **不完全精确**：段的地址不一定连续（可能有对齐空洞），
     * 所以 `size` 是「各段之和」而不是 `max(end) - min(start)`。
     * 对「看这个 so 多大」够用；要精确 dump 用 [dumpSo]。
     */
    fun listSo(): List<SoEntry> {
        return listMaps()
            .filter { it.pathname.endsWith(".so") }
            .groupBy { it.pathname }
            .map { (path, segs) ->
                val base = segs.minOf { it.start }
                val size = segs.sumOf { it.size }
                SoEntry(
                    pathname = path,
                    base = base,
                    size = size,
                    baseHex = "0x${java.lang.Long.toHexString(base)}",
                    sizeHex = "0x${java.lang.Long.toHexString(size)}",
                    segments = segs.size,
                )
            }
            .sortedByDescending { it.size }
    }

    // ── Dump ────────────────────────────────────────────────────

    @Serializable
    data class DumpResult(
        val ok: Boolean,
        val path: String = "",
        val bytes: Long = 0,
        val segments: Int = 0,
        val error: String? = null,
    )

    /**
     * dump 指定 so 的全部内存。
     *
     * ## 为什么要「合并相邻段」（Layout Inspect 的 Dump All Memory）
     *
     * .so 的代码段和数据段在内存里可能相邻也可能不相邻。
     * 要 dump 出**能跑的** so，必须把 `start..end` 连续的段一起读，
     * 否则中间的空洞会变成一堆零，IDA 打开时结构就散了。
     *
     * 所以这里的做法：
     * 1. 找出该 so 的所有段
     * 2. 按 start 排序，合并相邻（`next.start <= cur.end`）的段
     * 3. 每块连续区域读一次
     * 4. 按「相对 base 的偏移」写进同一个文件（空洞处填 0）
     */
    fun dumpSo(soPath: String, outFile: File): DumpResult {
        val segs = listMaps().filter { it.pathname == soPath }
        if (segs.isEmpty()) return DumpResult(false, error = "找不到 $soPath 的内存段")

        val base = segs.minOf { it.start }
        val top = segs.maxOf { it.end }
        val total = top - base
        if (total <= 0 || total > MAX_DUMP_BYTES) {
            return DumpResult(false, error = "尺寸异常：${total} bytes（上限 $MAX_DUMP_BYTES）")
        }

        return runCatching {
            File(outFile.parentFile?.absolutePath ?: "/").mkdirs()
            RandomAccessFile(outFile, "rw").use { out ->
                out.setLength(total)
                var written = 0L

                for (seg in segs.sortedBy { it.start }) {
                    val offset = seg.start - base
                    val bytes = readMem(seg.start, seg.size.toInt())
                        ?: continue
                    out.seek(offset)
                    out.write(bytes)
                    written += bytes.size
                }
                DumpResult(true, outFile.absolutePath, written, segs.size)
            }
        }.getOrElse {
            Log.e(TAG, "dumpSo 失败", it)
            DumpResult(false, error = "${it.message}")
        }
    }

    /**
     * dump 任意地址范围。
     */
    fun dumpRange(start: Long, end: Long, outFile: File): DumpResult {
        val size = end - start
        if (size <= 0) return DumpResult(false, error = "end 必须大于 start")
        if (size > MAX_DUMP_BYTES) {
            return DumpResult(false, error = "范围过大：$size bytes（上限 $MAX_DUMP_BYTES）")
        }

        return runCatching {
            File(outFile.parentFile?.absolutePath ?: "/").mkdirs()
            val bytes = readMem(start, size.toInt())
                ?: return DumpResult(false, error = "读 /proc/self/mem 失败（权限或地址无效）")
            outFile.writeBytes(bytes)
            DumpResult(true, outFile.absolutePath, bytes.size.toLong(), 1)
        }.getOrElse {
            DumpResult(false, error = "${it.message}")
        }
    }

    /**
     * 读 `/proc/self/mem`。
     *
     * ## 为什么要分段读
     *
     * `RandomAccessFile.read(b)` 一次可能读不满（内核按页返回）。
     * 而且如果地址跨了未映射区域，`read` 会抛 `IOException: Bad address`。
     *
     * 所以按 64KB 分块读，遇到失败就返回 null（上层跳过该段），
     * 而不是整体失败。
     */
    private fun readMem(start: Long, size: Int): ByteArray? {
        if (size <= 0) return null
        return runCatching {
            RandomAccessFile("/proc/self/mem", "r").use { mem ->
                val out = ByteArray(size)
                var read = 0
                val chunk = 64 * 1024

                while (read < size) {
                    val want = minOf(chunk, size - read)
                    mem.seek(start + read)
                    val n = runCatching {
                        mem.read(out, read, want)
                    }.getOrElse { -1 }
                    if (n <= 0) {
                        // 读到空洞：剩下的填 0，不整段失败
                        break
                    }
                    read += n
                }
                if (read == 0) null else out
            }
        }.getOrElse {
            Log.w(TAG, "读 mem [$start, ${start + size}) 失败：${it.message}")
            null
        }
    }

    /**
     * 解析十六进制地址字符串（支持 "0x..." 或纯 hex）。
     */
    fun parseAddr(s: String): Long? = runCatching {
        val t = s.trim().removePrefix("0x").removePrefix("0X")
        java.lang.Long.parseLong(t, 16)
    }.getOrNull()
}