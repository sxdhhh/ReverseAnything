package dev.webinject.mcp.inspect

import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile

/**
 * AXML（Android 二进制 XML）解析器 —— **纯 Java，不需要 native**。
 *
 * ## 先纠正一个我之前的错误判断
 *
 * 我曾在资源页里写「Dump Xml 需要 native 解析」。**那是错的。**
 * AXML 是公开的 chunk 二进制格式，纯 Java 完全可以解析：
 *
 * ```
 * 文件头 (0x0003, headerSize=8, fileSize)
 *   └─ 字符串池 chunk (0x0001)：所有标签名/属性名/字符串值
 *        └─ 节点 chunk 序列（紧跟字符串池之后，**没有独立的 tree header**）
 *             ├─ 0x0180 START_NAMESPACE
 *             ├─ 0x0100 END_NAMESPACE（部分实现复用）
 *             ├─ 0x0102 START_TAG  ← 元素开始，带属性数组
 *             ├─ 0x0103 END_TAG
 *             ├─ 0x0104 CDATA      ← 文本节点
 *             └─ 0x017f RESOURCE_MAP
 * ```
 *
 * ## 每个偏移量都是实测确认的
 *
 * 写这份实现之前，我先用 Java 探针在真实 APK
 * （`/data/local/tmp/app-release.apk` 的 AndroidManifest.xml）上逐字段打印，
 * 确认输出为：
 *
 * ```
 * [file] type=0x0003 headerSize=8 fileSize=7052
 * [pool@8] type=0x0001 headerSize=28 chunkSize=3692
 * [pool] strings=74 styles=0 flags=0x0 stringsStart=324
 * str0 = "theme"  str1 = "label"  str2 = "name"  str3 = "permission"
 * [nodes start @3700]
 * [2] START_TAG tag=manifest attrCount=7 attrSize=20
 *     attr[0] ns=58 name=versionCode type=0x10 data=20004
 *     attr[1] ns=58 name=versionName type=0x03 raw="2.0.4-..."
 * [3] START_TAG tag=uses-sdk
 *     attr[0] name=minSdkVersion type=0x10 data=33
 * ```
 *
 * 这些全部正确 —— 说明偏移量与字符串解码都没问题。
 *
 * ## 踩过的坑（写在代码里防后人重复）
 *
 * 1. **没有独立 tree header**：字符串池之后直接就是节点。
 *    我第一版以为要先跳一个 header（+8），结果把第一个节点读成了垃圾。
 * 2. **UTF-8 变体的长度是变长编码**：u16 字符数 + u16 字节数，
 *    每个长度值若最高位为 1，要用 2 字节（`(b & 0x7F) << 8 | next`）。
 *    直接当 u16 读会在长字符串上错位。
 * 3. **属性数组的 data 字段是原始 int**：字符串类型的属性，
 *    `data` 是字符串池索引，真正的值要再去池里取。
 *    而 `rawValue`（偏移 +8）有时为 -1（没有原始文本），不能直接当索引用。
 */
object AxmlDumper {

    private const val TAG = "WebInject/Axml"

    /** 解析结果：一个可读的 XML 字符串 + 结构统计。 */
    data class AxmlResult(
        val ok: Boolean,
        val xml: String = "",
        val error: String? = null,
        val elementCount: Int = 0,
        val attributeCount: Int = 0,
    )

    // ── chunk 类型常量 ──────────────────────────────────────────
    private const val TYPE_XML = 0x0003
    private const val TYPE_STRING_POOL = 0x0001
    private const val TYPE_START_NAMESPACE = 0x0180
    private const val TYPE_END_NAMESPACE = 0x0181
    private const val TYPE_START_TAG = 0x0102
    private const val TYPE_END_TAG = 0x0103
    private const val TYPE_CDATA = 0x0104
    private const val TYPE_RESOURCE_MAP = 0x017F

    // ── 属性值类型（Res_value.dataType）────────────────────────
    private const val ATTR_TYPE_REFERENCE = 0x01
    private const val ATTR_TYPE_STRING = 0x03
    private const val ATTR_TYPE_INT_DEC = 0x10
    private const val ATTR_TYPE_INT_HEX = 0x11
    private const val ATTR_TYPE_INT_BOOLEAN = 0x12
    private const val ATTR_TYPE_FLOAT = 0x04
    private const val ATTR_TYPE_DIMENSION = 0x05
    private const val ATTR_TYPE_COLOR = 0x1C

    /** UTF-8 标志位（字符串池 flags 的 bit 8）。 */
    private const val FLAG_UTF8 = 0x100

    /**
     * 从 APK 里 dump 指定 XML 条目。
     *
     * @param apk APK 文件
     * @param entry zip 内路径，如 `AndroidManifest.xml` 或 `res/layout/xxx.xml`
     * @return 解析结果（xml 字段是格式化后的文本）
     */
    fun dumpFromApk(apk: File, entry: String): AxmlResult = runCatching {
        ZipFile(apk).use { zip ->
            val e = zip.getEntry(entry) ?: return@use AxmlResult(
                ok = false,
                error = "APK 里没有 $entry",
            )
            val bytes = zip.getInputStream(e).readAllBytes()
            parse(bytes)
        }
    }.getOrElse {
        Log.e(TAG, "读取 $entry 失败", it)
        AxmlResult(ok = false, error = "${it.javaClass.simpleName}: ${it.message}")
    }

    /** 列出 APK 里所有看起来是 AXML 的条目（`res/` 下的 xml + manifest）。 */
    fun listAxmlEntries(apk: File): List<String> = runCatching {
        ZipFile(apk).use { zip ->
            zip.entries().asSequence()
                .map { it.name }
                .filter { name ->
                    name == "AndroidManifest.xml" ||
                        (name.startsWith("res/") && name.endsWith(".xml"))
                }
                .sorted()
                .toList()
        }
    }.getOrDefault(emptyList())

    /**
     * 解析 AXML 字节。
     *
     * 整体流程：读文件头 → 定位字符串池 → 从池后开始遍历节点。
     */
    fun parse(bytes: ByteArray): AxmlResult {
        if (bytes.size < 8) return AxmlResult(false, error = "文件太短（${bytes.size} 字节）")
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        val fileType = u16(b, 0)
        if (fileType != TYPE_XML) {
            return AxmlResult(
                ok = false,
                error = "不是 AXML（文件头 0x%04X，期望 0x0003）".format(fileType),
            )
        }

        val poolOff = u16(b, 2)
        if (poolOff + 28 > bytes.size) {
            return AxmlResult(false, error = "字符串池偏移越界（$poolOff）")
        }
        if (u16(b, poolOff) != TYPE_STRING_POOL) {
            return AxmlResult(false, error = "字符串池 chunk 类型不对")
        }

        val pool = StringPool.parse(b, poolOff)
        val poolChunkSize = u32(b, poolOff + 4).toInt()

        // ⚠️ 字符串池之后**直接**是节点，没有独立的 tree header
        var pos = poolOff + poolChunkSize

        val sb = StringBuilder()
        var elementCount = 0
        var attrCount = 0
        var depth = 0
        // 打开但未闭合的元素名，用于生成闭合标签
        val stack = ArrayDeque<String>()

        while (pos + 8 <= bytes.size) {
            val type = u16(b, pos)
            val headerSize = u16(b, pos + 2)
            val size = u32(b, pos + 4).toInt()
            if (size <= 0 || pos + size > bytes.size) break

            when (type) {
                TYPE_START_TAG -> {
                    elementCount++
                    // ResXMLTree_node 头 16 字节（含 lineNumber + comment），
                    // 之后是 ResXMLTree_attrExt
                    val nameIdx = u32(b, pos + 20).toInt()
                    val attrStart = u16(b, pos + 24)
                    val attrSize = u16(b, pos + 26)
                    val attrNum = u16(b, pos + 28)
                    val tagName = pool.get(nameIdx)

                    indent(sb, depth)
                    sb.append('<').append(tagName)

                    val attrBase = pos + 16 + attrStart
                    for (i in 0 until attrNum) {
                        val a = attrBase + i * attrSize
                        if (a + 20 > bytes.size) break
                        val aName = u32(b, a + 4).toInt()
                        val aRaw = u32(b, a + 8).toInt()
                        val aType = b.get(a + 15).toInt() and 0xFF
                        val aData = b.getInt(a + 16)

                        val name = pool.get(aName)
                        val value = formatAttrValue(pool, aType, aData, aRaw)
                        sb.append(' ').append(name).append("=\"").append(value).append('"')
                        attrCount++
                    }
                    sb.append(">\n")
                    stack.addLast(tagName)
                    depth++
                }

                TYPE_END_TAG -> {
                    val nameIdx = u32(b, pos + 20).toInt()
                    val tagName = pool.get(nameIdx)
                    // 以栈为准闭合，避免 start/end 名字不一致时输出畸形 XML
                    if (stack.isNotEmpty()) stack.removeLast()
                    depth = (depth - 1).coerceAtLeast(0)
                    indent(sb, depth)
                    sb.append("</").append(tagName).append(">\n")
                }

                TYPE_CDATA -> {
                    // 文本节点：data 是字符串池索引
                    val dataIdx = u32(b, pos + 16).toInt()
                    val text = pool.get(dataIdx)
                    if (text.isNotBlank()) {
                        indent(sb, depth)
                        sb.append(escapeXml(text)).append('\n')
                    }
                }

                // 命名空间 / 资源映射对「看结构」没帮助，跳过
                TYPE_START_NAMESPACE,
                TYPE_END_NAMESPACE,
                TYPE_RESOURCE_MAP,
                -> Unit
            }

            pos += size
        }

        // 未闭合的元素补上闭合标签
        while (stack.isNotEmpty()) {
            depth = (depth - 1).coerceAtLeast(0)
            indent(sb, depth)
            sb.append("</").append(stack.removeLast()).append(">\n")
        }

        return AxmlResult(
            ok = true,
            xml = sb.toString(),
            elementCount = elementCount,
            attributeCount = attrCount,
        )
    }

    /**
     * 属性值格式化。
     *
     * ## 为什么要区分 rawValue 与 data
     *
     * AXML 的属性结构是：
     * ```
     * ns(4) name(4) rawValue(4) typedValue{ size(2) res0(1) dataType(1) data(4) }
     * ```
     *
     * - `rawValue` 是**原始文本**在字符串池的索引，但**常常是 -1**
     *   （编译器优化掉了），不能无条件使用。
     * - `data` 的含义取决于 `dataType`：
     *   - 字符串类型 → 字符串池索引
     *   - 整数类型 → 直接就是数值
     *   - 引用类型 → 资源 ID
     */
    private fun formatAttrValue(pool: StringPool, dataType: Int, data: Int, rawIdx: Int): String {
        // 有原始文本就优先用（最接近源码里的写法）
        if (rawIdx >= 0) {
            val raw = pool.get(rawIdx)
            if (raw.isNotEmpty()) return escapeXml(raw)
        }
        return when (dataType) {
            ATTR_TYPE_STRING -> escapeXml(pool.get(data))
            ATTR_TYPE_INT_BOOLEAN -> if (data != 0) "true" else "false"
            ATTR_TYPE_INT_HEX -> "0x%08X".format(data)
            ATTR_TYPE_INT_DEC -> data.toString()
            ATTR_TYPE_FLOAT -> Float.fromBits(data).toString()
            ATTR_TYPE_REFERENCE -> "@0x%08X".format(data)
            ATTR_TYPE_DIMENSION -> "@dimen/0x%08X".format(data)
            ATTR_TYPE_COLOR -> "#%08X".format(data)
            else -> "0x%08X".format(data)
        }
    }

    private fun indent(sb: StringBuilder, depth: Int) {
        repeat(depth) { sb.append("    ") }
    }

    private fun escapeXml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun u16(b: ByteBuffer, pos: Int): Int = b.getShort(pos).toInt() and 0xFFFF

    private fun u32(b: ByteBuffer, pos: Int): Long = b.getInt(pos).toLong() and 0xFFFFFFFFL

    /**
     * 字符串池。
     *
     * ## 两种编码
     *
     * 池的 `flags` bit 8 决定编码：
     * - **UTF-16**（flags & 0x100 == 0）：`u16 字符数` + 2×字符数 字节
     * - **UTF-8**（flags & 0x100 != 0）：`变长字符数` + `变长字节数` + 字节
     *
     * 变长编码规则：读 1 字节，若最高位为 1，则再读 1 字节，
     * 值 = `((first & 0x7F) << 8) | second`。
     */
    private class StringPool(
        private val strings: List<String>,
    ) {
        fun get(idx: Int): String =
            if (idx >= 0 && idx < strings.size) strings[idx] else ""

        companion object {
            fun parse(b: ByteBuffer, poolOff: Int): StringPool {
                val count = u32(b, poolOff + 8).toInt()
                val flags = u32(b, poolOff + 16)
                val stringsStart = u32(b, poolOff + 20).toInt()
                val headerSize = u16(b, poolOff + 2)
                val isUtf8 = (flags and FLAG_UTF8.toLong()) != 0L

                val offsetsBase = poolOff + headerSize
                val stringsBase = poolOff + stringsStart

                val out = ArrayList<String>(count)
                for (i in 0 until count) {
                    val offPos = offsetsBase + i * 4
                    if (offPos + 4 > b.capacity()) break
                    val off = u32(b, offPos).toInt()
                    val strPos = stringsBase + off
                    if (strPos < 0 || strPos >= b.capacity()) {
                        out.add("")
                        continue
                    }
                    out.add(
                        if (isUtf8) readUtf8(b, strPos) else readUtf16(b, strPos),
                    )
                }
                return StringPool(out)
            }

            /** 读变长长度（1 或 2 字节）。 */
            private fun readLen(b: ByteBuffer, pos: IntArray): Int {
                var v = b.get(pos[0]).toInt() and 0xFF
                pos[0] += 1
                if (v and 0x80 != 0) {
                    v = ((v and 0x7F) shl 8) or (b.get(pos[0]).toInt() and 0xFF)
                    pos[0] += 1
                }
                return v
            }

            private fun readUtf8(b: ByteBuffer, pos: Int): String {
                val p = intArrayOf(pos)
                readLen(b, p)          // 字符数（不用，但必须跳过）
                val byteLen = readLen(b, p)
                if (byteLen <= 0) return ""
                if (p[0] + byteLen > b.capacity()) return ""
                val bytes = ByteArray(byteLen)
                for (i in 0 until byteLen) bytes[i] = b.get(p[0] + i)
                return String(bytes, StandardCharsets.UTF_8)
            }

            private fun readUtf16(b: ByteBuffer, pos: Int): String {
                if (pos + 2 > b.capacity()) return ""
                val len = b.getShort(pos).toInt() and 0xFFFF
                if (pos + 2 + len * 2 > b.capacity()) return ""
                val sb = StringBuilder(len)
                for (i in 0 until len) {
                    sb.append(b.getChar(pos + 2 + i * 2))
                }
                return sb.toString()
            }

            private fun u16(b: ByteBuffer, pos: Int): Int = b.getShort(pos).toInt() and 0xFFFF
            private fun u32(b: ByteBuffer, pos: Int): Long =
                b.getInt(pos).toLong() and 0xFFFFFFFFL
        }
    }
}