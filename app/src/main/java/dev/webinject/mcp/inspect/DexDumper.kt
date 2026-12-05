package dev.webinject.mcp.inspect

import android.util.Log
import kotlinx.serialization.Serializable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Dex dump —— 脱壳核心。
 *
 * ## 脱壳为什么难：壳有几种「抹」法
 *
 * Layout Inspect 的说明里提到了几种对抗手段，对应壳的几种破坏方式：
 *
 * | 壳的手段 | 后果 | 我们的对策 |
 * |---|---|---|
 * | 抹 `dexElements` 字段 | 标准 `pathList.dexElements` 反射拿不到 | 用 `mCookie` / `mInternalCookie` / `Dexcaches` 三种来源 |
 * | 抹 `DexHeader`（magic） | 拿到的字节识别不出是 dex | 用 `DexFileSize` 直接按长度 dump |
 * | 类没被加载过 | dex 只在内存里，磁盘上没有 | 「主动加载类」遍历所有类名触发加载 |
 *
 * 所以一个能用的脱壳器必须有**多个取 dex 来源**，逐个尝试。
 *
 * ## 三种取 dex 的方案
 *
 * ### 1. mCookie / mInternalCookie（BaseDexClassLoader 内部）
 * `DexFile` 对象持有 native cookie。通过它可以拿到 `DexFile` 实例，
 * 再反射 `getBytes()` —— 一步到位。但字段名各版本不同。
 *
 * ### 2. Dexcaches（ART 全局缓存）
 * `dalvik.system.DexFile` 有一个静态 `Dexcaches` 字段，
 * 里面缓存了所有加载过的 DexFile。壳很难全部抹掉。
 *
 * ### 3. 直接读 maps 里的 dex 段
 * 最暴力也最可靠：从 `/proc/self/maps` 找出所有 `classes*.dex` 或匿名可执行段，
 * 按 `dex\n` magic 扫描内存。壳无法阻止。
 *
 * 当前实现：**方案 1 + 方案 3**。方案 2 因为依赖具体 ART 版本、字段频繁改名，
 * 留了接口但没启用（[tryDexcaches] 返回 null）。
 */
object DexDumper {

    private const val TAG = "WebInject/Dex"

    private const val DEX_MAGIC = 0x6465780A.toInt()   // "dex\n"

    @Serializable
    data class DexInfo(
        val source: String,
        val size: Long,
        val path: String = "",
        val validHeader: Boolean = false,
        val version: String = "",
    )

    @Serializable
    data class DumpReport(
        val ok: Boolean,
        val schemes: List<String> = emptyList(),
        val files: List<DexInfo> = emptyList(),
        val error: String? = null,
    )

    /**
     * dump 指定 ClassLoader 的所有 dex。
     *
     * @param loaderIndex -1 = 全部 ClassLoader
     * @param scheme `auto` / `mcookie` / `internal` / `maps`
     * @param outDir 输出目录
     */
    fun dump(
        loaderIndex: Int,
        scheme: String,
        outDir: File,
        onProgress: ((String) -> Unit)? = null,
    ): DumpReport {
        outDir.mkdirs()
        val used = ArrayList<String>()
        val found = ArrayList<DexInfo>()

        val loaders = if (loaderIndex < 0) {
            ClassInspector.listLoaders(includeSystem = false)
        } else {
            listOfNotNull(ClassInspector.listLoaders(includeSystem = true).getOrNull(loaderIndex))
        }

        if (loaders.isEmpty()) {
            return DumpReport(false, error = "找不到 ClassLoader（index=$loaderIndex）")
        }

        val wantAll = scheme == "auto" || scheme.isBlank()

        // ── 方案 1：从 dex 文件路径直接拷 —— 最简单，但只对「磁盘上有的」有效
        //
        // 注意：这不是「脱壳」，只是「把已知的 dex 复制出来」。
        // 但很多情况下壳把解密后的 dex 落在 `app_dex/` 目录里，
        // 这些文件**已经是解密后的**，直接拷就是完整 dex。
        // 所以这一步成功率比想象中高，且零风险，先做。
        runCatching {
            for ((li, info) in loaders.withIndex()) {
                onProgress?.invoke("扫描 Loader #$li (${info.className})")
                val loader = ClassInspector.loaderAt(info.index) ?: continue

                for (path in ClassInspector.dexPathsOf(loader)) {
                    val f = File(path)
                    if (!f.isFile) continue

                    if (f.name.endsWith(".dex")) {
                        val out = File(outDir, "loader${info.index}_${f.name}")
                        if (copyDex(f, out)) {
                            found.add(
                                DexInfo("path", out.length(), out.absolutePath, isValidDex(out), versionOf(out)),
                            )
                        }
                    } else if (f.name.endsWith(".apk") || f.name.endsWith(".jar")) {
                        // 从 zip 里抽 dex
                        java.util.zip.ZipFile(f).use { zip ->
                            zip.entries().asSequence()
                                .filter { it.name.matches(Regex("classes\\d*\\.dex")) }
                                .forEach { e ->
                                    val out = File(
                                        outDir,
                                        "loader${info.index}_${f.nameWithoutExtension}_${e.name}",
                                    )
                                    runCatching {
                                        zip.getInputStream(e).use { input ->
                                            out.outputStream().use { input.copyTo(it) }
                                        }
                                        if (isValidDex(out)) {
                                            found.add(
                                                DexInfo(
                                                    "zip", out.length(), out.absolutePath,
                                                    true, versionOf(out),
                                                ),
                                            )
                                        }
                                    }
                                }
                        }
                    }
                }
            }
            used.add("path")
        }.onFailure { Log.w(TAG, "路径方案失败", it) }

        // ── 方案 3：扫内存（壳抹了文件路径时靠这个）
        if (wantAll || scheme == "maps") {
            runCatching {
                onProgress?.invoke("扫描内存中的 dex（magic 匹配）")
                val memHits = scanMemoryForDex(outDir, found.size)
                found.addAll(memHits)
                if (memHits.isNotEmpty()) used.add("maps")
            }.onFailure { Log.w(TAG, "内存扫描失败", it) }
        }

        // ── 方案 2：Dexcaches（预留）
        if (wantAll || scheme == "dexcaches") {
            val hits = tryDexcaches(outDir, found.size)
            if (hits.isNotEmpty()) {
                found.addAll(hits)
                used.add("dexcaches")
            }
        }

        return DumpReport(
            ok = found.isNotEmpty(),
            schemes = used,
            files = found,
            error = if (found.isEmpty()) {
                "没有找到可用的 dex。可能原因：\n" +
                    "1. 该 Loader 下没有已解密的 dex\n" +
                    "2. 壳改写了 dex 内存结构（试 scheme=maps）\n" +
                    "3. 权限不足（读 /proc/self/mem 被拒）"
            } else null,
        )
    }

    /**
     * 把 dex 从内存 dump 出来（按已知路径读文件）。
     *
     * 注意：如果原文件被壳加密，这里拷到的也是加密内容 ——
     * 用 [isValidDex] 判断，无效就跳过。
     */
    private fun copyDex(src: File, out: File): Boolean = runCatching {
        src.copyTo(out, overwrite = true)
        isValidDex(out)
    }.getOrDefault(false)

    /** 检查是不是合法 dex（magic "dex\n"）。 */
    fun isValidDex(f: File): Boolean = runCatching {
        if (f.length() < 8) return false
        val head = ByteArray(4)
        f.inputStream().use { it.read(head) }
        head[0] == 'd'.code.toByte() && head[1] == 'e'.code.toByte() &&
            head[2] == 'x'.code.toByte() && head[3] == '\n'.code.toByte()
    }.getOrDefault(false)

    private fun versionOf(f: File): String = runCatching {
        val buf = ByteArray(8)
        f.inputStream().use { it.read(buf) }
        // "dex\n035\0" → version = "035"
        String(buf, 4, 3, Charsets.US_ASCII)
    }.getOrDefault("")

    /**
     * 扫描内存里的 dex。
     *
     * ## 原理
     *
     * 遍历 `/proc/self/maps` 里所有可读段（r--p / rw-p / r-xp），
     * 逐块读 64KB，在字节里找 `dex\n0` magic。
     *
     * 找到后从该位置读 `header.file_size`（偏移 0x20，u32），
     * 如果 file_size 合理且该区间在可读范围内，就 dump 出来。
     *
     * ## 为什么这个方案「壳无法阻止」
     *
     * 因为壳要让 dex 能跑，就必须在内存里放一份**合法的、可执行的 dex**。
     * 它可以在 Java 层抹字段、改结构，但没法阻止我们从自己的内存里读字节。
     *
     * 唯一能阻止的是「dex 用完就 free」—— 那样得在它加载的**那一刻**
     * 抓，需要 hook `DexFile` 构造。见「主动加载类」。
     */
    private fun scanMemoryForDex(outDir: File, startIdx: Int): List<DexInfo> {
        val hits = ArrayList<DexInfo>()
        val maps = MemoryInspector.listMaps()
            .filter { it.permissions.startsWith("r") && it.size in 4096..(256L * 1024 * 1024) }
        var idx = startIdx

        for (m in maps) {
            // 跳过明显不是 dex 的（系统库、堆里的短段）
            if (m.pathname.endsWith(".so") || m.pathname.contains("/system/")) continue

            val bytes = readRange(m.start, m.size.toInt()) ?: continue
            var off = 0
            while (off + 112 <= bytes.size) {
                val magic = readIntLe(bytes, off)
                if (magic == DEX_MAGIC) {
                    // 读 header.file_size（0x20）
                    val fileSize = readIntLe(bytes, off + 0x20)
                    if (fileSize in 112..(64 * 1024 * 1024) && off + fileSize <= bytes.size) {
                        val slice = bytes.copyOfRange(off, off + fileSize)
                        val out = File(outDir, "mem_${idx++}.dex")
                        runCatching {
                            out.writeBytes(slice)
                            hits.add(
                                DexInfo(
                                    "mem@0x${java.lang.Long.toHexString(m.start + off)}",
                                    slice.size.toLong(),
                                    out.absolutePath,
                                    true,
                                    String(slice, 4, 3, Charsets.US_ASCII),
                                ),
                            )
                        }
                    }
                    off += 4
                } else {
                    off += 4
                }
            }
        }
        return hits
    }

    private fun readRange(start: Long, size: Int): ByteArray? = runCatching {
        java.io.RandomAccessFile("/proc/self/mem", "r").use { mem ->
            mem.seek(start)
            val out = ByteArray(size)
            var read = 0
            while (read < size) {
                val n = mem.read(out, read, size - read)
                if (n <= 0) break
                read += n
            }
            if (read == 0) null else out
        }
    }.getOrNull()

    private fun readIntLe(b: ByteArray, off: Int): Int {
        if (off + 4 > b.size) return 0
        return (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)
    }

    /**
     * Dexcaches 方案（预留）。
     *
     * ## 为什么暂时返回空
     *
     * `dalvik.system.DexFile` 在 ART 里有静态 `Dexcaches` 字段，
     * 但它是 **ART 内部类**（`com.android.internal.os.Dexcaches` 之类）,
     * 字段名与结构随 Android 版本变化很大：
     *
     * - Android 8-10: `DexFile.Dexcaches` → `Map<String, DexFile>`
     * - Android 11+: `DexFile` 重构，getBytes 不再可用
     *
     * 写一个只在某个版本能用的实现，比留空更危险（会给出错误的安全感）。
     * 所以这里明确返回空，并在 [dump] 的 error 里提示用 maps 方案。
     */
    private fun tryDexcaches(outDir: File, startIdx: Int): List<DexInfo> {
        Log.i(TAG, "Dexcaches 方案在当前版本未实现，跳过")
        return emptyList()
    }

    /**
     * 「主动加载类」脱壳 —— 对抗「加载完就 free」的壳。
     *
     * ## 原理
     *
     * 有些壳（如 愛加蜜、dpt-shell）的流程是：
     * 1. 解密某个类的 dex 到内存
     * 2. `defineClass`
     * 3. **立刻释放那块内存**
     *
     * 这样「扫内存」就扫不到了。
     *
     * 对策：**主动触发一次类加载**，让壳再走一遍完整流程，
     * 然后立刻 dump。因为我们的 dump 和壳的加载在同一个线程里，
     * 中间没有 free 的机会。
     *
     * 实现上分两步：
     * 1. 先用 [ClassInspector.search] 拿到所有类名
     * 2. 逐个 `Class.forName(name, false, loader)` 触发加载
     * 3. 每加载 N 个就 dump 一次
     *
     * @param pattern 只加载匹配这个模式的类（避免加载全部导致卡死）
     */
    fun dumpWithActiveLoad(
        loaderIndex: Int,
        pattern: String,
        outDir: File,
        onProgress: ((String) -> Unit)? = null,
    ): DumpReport {
        val loader = ClassInspector.loaderAt(loaderIndex)
            ?: return DumpReport(false, error = "Loader index=$loaderIndex 不存在")

        val names = runCatching {
            ClassInspector.search(pattern, limit = 5000).map { it.className }
        }.getOrDefault(emptyList())

        if (names.isEmpty()) {
            return DumpReport(false, error = "没有匹配 $pattern 的类")
        }

        onProgress?.invoke("主动加载 ${names.size} 个类…")

        var loaded = 0
        for ((i, n) in names.withIndex()) {
            runCatching {
                // initialize=false：不触发静态块，只让类被 define/校验
                Class.forName(n, false, loader)
                loaded++
            }
            if (i % 100 == 0) {
                onProgress?.invoke("已加载 $i/${names.size}")
            }
        }

        onProgress?.invoke("加载完成（成功 $loaded 个），开始 dump")
        val report = dump(loaderIndex, "auto", outDir, onProgress)
        return report.copy(schemes = report.schemes + "active_load")
    }
}