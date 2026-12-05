package dev.webinject.mcp.inspect

import android.util.Log
import kotlinx.serialization.Serializable
import java.lang.reflect.Modifier
import java.util.WeakHashMap

/**
 * 类加载器枚举与类搜索。
 *
 * ## 为什么「枚举所有 ClassLoader」是关键能力
 *
 * 常规的「反射工具」只拿 `context.classLoader`（主 ClassLoader）。
 * 但真实 App 里通常有多个：
 *
 * - 主 `PathClassLoader` —— APK 里的 classes.dex
 * - `DexClassLoader` —— 插件化框架动态加载的模块
 * - `InMemoryDexClassLoader` —— 从内存字节流加载（加固壳常用）
 *
 * 只查主 ClassLoader 会**漏掉所有动态加载的类** —— 而那恰恰是
 * 逆向时最想找的（保护逻辑、风控、签名校验几乎都在动态 dex 里）。
 *
 * ## 怎么枚举到全部
 *
 * 双路：
 * 1. [recordLoader] 由 hook 调用（`BaseDexClassLoader.<init>`），记录每一个新建的
 * 2. [listLoaders] 从主 Loader 沿 `parent` 链反射补充
 */
object ClassInspector {

    private const val TAG = "WebInject/Class"

    /**
     * 已记录的 ClassLoader。
     *
     * WeakHashMap 而不是 List：有些 Loader 是临时的（加载完就丢），
     * 强引用会让它们永不回收，累积几百个把内存吃掉。
     */
    private val recorded = WeakHashMap<ClassLoader, LoaderMeta>()

    /** 类名缓存（按 Loader）。解析 dex 很慢，必须缓存。 */
    private val classCache = HashMap<String, List<String>>()

    data class LoaderMeta(
        val className: String,
        val firstSeenAt: Long = System.currentTimeMillis(),
        val paths: List<String> = emptyList(),
    )

    // ── 记录（hook 调用） ───────────────────────────────────────

    /** 由 hook 调用：记录一个新创建的 ClassLoader。 */
    fun recordLoader(loader: ClassLoader) {
        if (recorded.containsKey(loader)) return
        runCatching {
            recorded[loader] = LoaderMeta(
                className = loader.javaClass.name,
                paths = dexPathsOf(loader),
            )
        }.onFailure { Log.w(TAG, "记录 ClassLoader 失败", it) }
    }

    // ── 枚举 ────────────────────────────────────────────────────

    @Serializable
    data class LoaderInfo(
        val index: Int,
        val className: String,
        val identity: String,
        val parentClass: String,
        val paths: List<String> = emptyList(),
        val classCount: Int = 0,
    )

    fun listLoaders(includeSystem: Boolean = false): List<LoaderInfo> {
        val all = LinkedHashMap<ClassLoader, LoaderMeta>()
        all.putAll(recorded)

        // 从主 Loader 沿 parent 链补充
        runCatching {
            var cur: ClassLoader? = HostRuntime.hostClassLoader
            var depth = 0
            while (cur != null && depth < 10) {
                if (!all.containsKey(cur)) {
                    all[cur] = LoaderMeta(cur.javaClass.name, paths = dexPathsOf(cur))
                }
                cur = cur.parent
                depth++
            }
        }

        if (!includeSystem) {
            val boot = ClassLoader.getSystemClassLoader().parent
            all.keys.removeAll { it === boot }
        }

        return all.entries.mapIndexed { i, (loader, meta) ->
            LoaderInfo(
                index = i,
                className = meta.className,
                identity = System.identityHashCode(loader).toString(),
                parentClass = loader.parent?.javaClass?.name ?: "(none)",
                paths = meta.paths,
                classCount = classCache[loaderKey(loader)]?.size ?: 0,
            )
        }
    }

    fun loaderAt(index: Int): ClassLoader? =
        listLoaders(includeSystem = true).getOrNull(index)?.let { findLoaderByIdentity(it.identity) }

    private fun findLoaderByIdentity(identity: String): ClassLoader? {
        recorded.keys.firstOrNull {
            System.identityHashCode(it).toString() == identity
        }?.let { return it }

        var cur: ClassLoader? = HostRuntime.hostClassLoader
        while (cur != null) {
            if (System.identityHashCode(cur).toString() == identity) return cur
            cur = cur.parent
        }
        return null
    }

    private fun loaderKey(l: ClassLoader): String = System.identityHashCode(l).toString()

    // ── dex 路径 ────────────────────────────────────────────────

    /**
     * 取 BaseDexClassLoader 的 dex 文件路径。
     *
     * `pathList`（DexPathList）里 `dexElements: Element[]`，每个 Element 有 `path`。
     */
    fun dexPathsOf(loader: ClassLoader): List<String> = runCatching {
        val pathListField = Class.forName("dalvik.system.BaseDexClassLoader")
            .getDeclaredField("pathList").apply { isAccessible = true }
        val pathList = pathListField.get(loader) ?: return emptyList()

        val elementsField = pathList.javaClass.getDeclaredField("dexElements")
            .apply { isAccessible = true }
        val elements = elementsField.get(pathList) as? Array<*> ?: return emptyList()

        elements.mapNotNull { el ->
            el ?: return@mapNotNull null
            runCatching {
                val pathField = el.javaClass.getDeclaredField("path").apply { isAccessible = true }
                (pathField.get(el) as? java.io.File)?.absolutePath
            }.getOrNull()
        }
    }.getOrDefault(emptyList())

    // ── 类搜索 ──────────────────────────────────────────────────

    @Serializable
    data class ClassHit(
        val className: String,
        val loaderIndex: Int,
        val loaderClass: String,
    )

    fun search(query: String, limit: Int = 200): List<ClassHit> {
        if (query.isBlank()) return emptyList()
        val pattern = globToRegex(query)
        val hits = ArrayList<ClassHit>()

        listLoaders(includeSystem = true).forEachIndexed { li, info ->
            val loader = findLoaderByIdentity(info.identity) ?: return@forEachIndexed
            for (name in classNamesIn(loader)) {
                if (pattern.matches(name)) {
                    hits.add(ClassHit(name, li, info.className))
                    if (hits.size >= limit) return hits
                }
            }
        }
        return hits
    }

    private fun globToRegex(glob: String): Regex {
        val sb = StringBuilder()
        for (c in glob) {
            when (c) {
                '*' -> sb.append(".*")
                '?' -> sb.append('.')
                '.', '$' -> sb.append('\\').append(c)
                else -> sb.append(c)
            }
        }
        return Regex(sb.toString())
    }

    /**
     * 枚举一个 ClassLoader 里的类名。
     *
     * ## 为什么不用 DexFile.entries()
     *
     * 那是 hidden API，Android 8+ 被限制，且不稳定。
     *
     * 改为**直接解析 dex 字节**：读 `type_ids` → `string_ids` → MUTF-8，
     * 取出所有 `Lcom/x/Y;` 形式的描述符。纯文件操作，跨版本最稳。
     */
    private fun classNamesIn(loader: ClassLoader): List<String> {
        val key = loaderKey(loader)
        classCache[key]?.let { return it }

        val names = ArrayList<String>()
        for (path in dexPathsOf(loader)) {
            runCatching {
                val f = java.io.File(path)
                if (!f.isFile) return@runCatching
                when {
                    f.name.endsWith(".dex") ->
                        names.addAll(parseClassNamesFromDex(f.readBytes()))
                    f.name.endsWith(".apk") || f.name.endsWith(".jar") ->
                        java.util.zip.ZipFile(f).use { zip ->
                            zip.entries().asSequence()
                                .filter { it.name.matches(Regex("classes\\d*\\.dex")) }
                                .forEach { e ->
                                    runCatching {
                                        names.addAll(
                                            parseClassNamesFromDex(zip.getInputStream(e).readBytes()),
                                        )
                                    }
                                }
                        }
                }
            }.onFailure { Log.w(TAG, "解析 $path 失败", it) }
        }

        val result = names.distinct()
        classCache[key] = result
        return result
    }

    /**
     * 从 dex 字节流解析类名。
     *
     * ```
     * 0x38 type_ids_size  0x3C type_ids_off  0x40 string_ids_off
     * type_ids[i] → string_ids 索引 → string_data（uleb128 len + MUTF-8）
     * ```
     *
     * 只解 type_ids（够用）。代价：会把「引用的类型」也算进来，
     * 对搜索用途反而更有用（能看到引用关系）。
     */
    private fun parseClassNamesFromDex(dex: ByteArray): List<String> {
        if (dex.size < 112) return emptyList()
        if (dex[0] != 'd'.code.toByte() || dex[1] != 'e'.code.toByte() ||
            dex[2] != 'x'.code.toByte() || dex[3] != '\n'.code.toByte()
        ) {
            return emptyList()
        }

        val typeIdsSize = readU32(dex, 0x38)
        val typeIdsOff = readU32(dex, 0x3C)
        val stringIdsOff = readU32(dex, 0x40)

        if (typeIdsSize <= 0 || typeIdsOff <= 0 || stringIdsOff <= 0) return emptyList()
        if (typeIdsOff.toLong() + typeIdsSize.toLong() * 4 > dex.size) return emptyList()

        val out = ArrayList<String>(typeIdsSize.coerceAtMost(20000))
        for (i in 0 until typeIdsSize) {
            runCatching {
                val stringIdx = readU32(dex, typeIdsOff + i * 4)
                val strOff = readU32(dex, stringIdsOff + stringIdx * 4)
                if (strOff <= 0 || strOff >= dex.size) return@runCatching

                // 跳过 uleb128 utf16_size
                var p = strOff
                while (p < dex.size && (dex[p].toInt() and 0x80) != 0) p++
                p++

                val sb = StringBuilder()
                while (p < dex.size && dex[p].toInt() != 0) {
                    val b = dex[p].toInt() and 0xFF
                    when {
                        b < 0x80 -> { sb.append(b.toChar()); p++ }
                        b and 0xE0 == 0xC0 && p + 1 < dex.size -> {
                            val b2 = dex[p + 1].toInt() and 0x3F
                            sb.append((((b and 0x1F) shl 6) or b2).toChar()); p += 2
                        }
                        b and 0xF0 == 0xE0 && p + 2 < dex.size -> {
                            val b2 = dex[p + 1].toInt() and 0x3F
                            val b3 = dex[p + 2].toInt() and 0x3F
                            sb.append((((b and 0x0F) shl 12) or (b2 shl 6) or b3).toChar()); p += 3
                        }
                        else -> p++
                    }
                }

                val desc = sb.toString()
                if (desc.length > 2 && desc[0] == 'L' && desc[desc.length - 1] == ';') {
                    out.add(desc.substring(1, desc.length - 1).replace('/', '.'))
                }
            }
        }
        return out
    }

    private fun readU32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)

    // ── 类结构预览 ──────────────────────────────────────────────

    @Serializable
    data class ClassStructure(
        val className: String,
        val modifiers: String,
        val superclass: String,
        val interfaces: List<String>,
        val fields: List<MemberInfo>,
        val constructors: List<MemberInfo>,
        val methods: List<MemberInfo>,
        val innerClasses: List<String>,
        val loaderClass: String,
    )

    @Serializable
    data class MemberInfo(val signature: String, val modifiers: String)

    /**
     * 预览类结构。
     *
     * ## 关键：`initialize = false`
     *
     * `Class.forName(name, false, loader)` 第三个参数必须为 false。
     * 传 true 会触发静态初始化块 —— 某些 App 的静��块有副作用
     * （甚至主动检测调试），一初始化就可能崩或被风控。
     */
    fun previewClass(className: String): ClassStructure? = runCatching {
        var c: Class<*>? = null
        for (info in listLoaders(includeSystem = true)) {
            val l = findLoaderByIdentity(info.identity) ?: continue
            c = runCatching { Class.forName(className, false, l) }.getOrNull()
            if (c != null) break
        }
        val clazz = c ?: return null

        ClassStructure(
            className = clazz.name,
            modifiers = Modifier.toString(clazz.modifiers),
            superclass = clazz.superclass?.name ?: "(none)",
            interfaces = clazz.interfaces.map { it.name },
            fields = clazz.declaredFields.map {
                MemberInfo("${it.type.simpleName} ${it.name}", Modifier.toString(it.modifiers))
            }.take(200),
            constructors = clazz.declaredConstructors.map {
                MemberInfo(
                    it.parameterTypes.joinToString(", ") { p -> p.simpleName },
                    Modifier.toString(it.modifiers),
                )
            }.take(50),
            methods = clazz.declaredMethods.map {
                MemberInfo(
                    "${it.returnType.simpleName} ${it.name}(" +
                        it.parameterTypes.joinToString(", ") { p -> p.simpleName } + ")",
                    Modifier.toString(it.modifiers),
                )
            }.take(300),
            innerClasses = clazz.declaredClasses.map { it.name },
            loaderClass = clazz.classLoader?.javaClass?.name ?: "(bootstrap)",
        )
    }.getOrNull()
}