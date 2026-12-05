package dev.webinject.mcp.mcp

import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * 逆向能力工具定义（MCP tools/list 用）。
 *
 * ## 为什么单独一个文件
 *
 * `McpServer.kt` 已有 10 个工具（抓包 + 网页操控）。再加 15 个逆向工具
 * 会让那个文件冲到 1000 行以上，改一处要滚很久。
 *
 * 拆出来之后：
 * - `McpServer` 只管协议与调度
 * - `InspectTools` 只管「逆向能力的 schema 定义」
 * - `ToolHandlerImpl` 只管「怎么执行」
 *
 * 三者一一对应，加新能力时三处各改一处，不会漏。
 *
 * ## 命名前缀
 *
 * 逆向工具统一用 `li_` 前缀（layout inspect），与抓包/网页工具区分开。
 * AI 看到名字就知道归类，不用翻描述。
 */
object InspectTools {

    /** 全部逆向工具的 JSON schema。 */
    fun all(): List<kotlinx.serialization.json.JsonObject> = listOf(
        viewTree(), viewDetail(), viewAction(), viewGodMode(), viewShot(), viewStacktrace(),
        activityRunning(), activityDeclared(), activityLaunch(),
        processList(), processKill(),
        loaderList(), classSearch(), classPreview(),
        soList(), soDump(),
        dexList(), dexDump(), dexActiveLoad(),
        mapsList(), mapsDump(),
        secureList(), secureRemove(),
        ping(),
    )

    // ── 健康检查 ────────────────────────────────────────────────

    private fun ping() = tool(
        name = "li_ping",
        description = "检查当前连接的宿主进程是否可用。返回包名、进程名、pid、可用的能力列表。" +
            "AI 在开始逆向前应该先调这个，确认连对了进程。",
    ) { }

    // ── 布局 ────────────────────────────────────────────────────

    private fun viewTree() = tool(
        name = "li_view_tree",
        description = """
            捕获当前进程**所有窗口**的 View 树（含 Activity / Dialog / PopupWindow / 悬浮窗）。

            返回每个窗口的根节点与完整子树，每个节点带 index —— 后续所有
            view_detail / view_action / view_god_mode 都靠这个 index 定位。

            ⚠️ index 只在一轮采集内有效。页面变化后要重新采集。
        """.trimIndent(),
    ) { }

    private fun viewDetail() = tool(
        name = "li_view_detail",
        description = "取单个 View 的完整信息：尺寸、padding/margin、背景、监听器状态、" +
            "TextView 文本/字号/颜色、ImageView 缩放类型、AdapterView 适配器、" +
            "WebView 的 URL/UA/jsInterface 数量。",
        required = listOf("index"),
    ) {
        intParam("index", "节点索引（来自 li_view_tree）", required = true)
    }

    private fun viewAction() = tool(
        name = "li_view_action",
        description = "对 View 执行操作：remove（从父容器移除）/ hide（设为 GONE）/ " +
            "show（设为 VISIBLE）/ screenshot（渲染成 PNG 存盘，返回路径）。",
        required = listOf("index", "action"),
    ) {
        intParam("index", "节点索引", required = true)
        enumParam("action", "操作类型", listOf("remove", "hide", "show", "screenshot"), required = true)
    }

    private fun viewGodMode() = tool(
        name = "li_view_god_mode",
        description = """
            临时修改 View 属性（不落盘，重启失效）。支持：
            width/height（px 整数）、padding/margin（"l,t,r,b"）、
            background（#RRGGBB 或 #AARRGGBB）、alpha（0..1）、
            visibility（visible/invisible/gone）、
            text/textSize/textColor（仅 TextView）。
        """.trimIndent(),
        required = listOf("index", "property", "value"),
    ) {
        intParam("index", "节点索引", required = true)
        stringParam("property", "属性名", required = true)
        stringParam("value", "新值", required = true)
    }

    private fun viewShot() = tool(
        name = "li_view_screenshot",
        description = "把一个 View 渲染成 PNG 并保存。不需要任何权限，" +
            "不受 FLAG_SECURE 限制（直接 draw 到 Bitmap）。返回文件绝对路径。",
        required = listOf("index"),
    ) {
        intParam("index", "节点索引", required = true)
        intParam("maxWidth", "最大宽度（px），默认 2048", required = false)
    }

    private fun viewStacktrace() = tool(
        name = "li_view_stacktrace",
        description = "取当前调用栈。注意：这不是 View 的创建栈（那个在创建时就丢了），" +
            "而是当前时刻的调用栈，用于判断这段代码在哪个调用链里。",
        required = listOf("index"),
    ) {
        intParam("index", "节点索引", required = true)
    }

    // ── 活动 ────────────────────────────────────────────────────

    private fun activityRunning() = tool(
        name = "li_activity_running",
        description = "列出当前**运行中**的 Activity 实例（class / 前台标记 / intent action / extras / taskId）。",
    ) { }

    private fun activityDeclared() = tool(
        name = "li_activity_declared",
        description = "列出 manifest 里**声明**的全部 Activity（含未启动的），带 exported / launchMode。",
    ) { }

    private fun activityLaunch() = tool(
        name = "li_activity_launch",
        description = "直接启动指定 Activity（可用于跳到隐藏页面）。",
        required = listOf("className"),
        dangerous = true,
    ) {
        stringParam("className", "Activity 全限定类名", required = true)
    }

    // ── 进程 ────────────────────────────────────────────────────

    private fun processList() = tool(
        name = "li_process_list",
        description = "列出当前应用的所有进程（含 android:process 子进程）。" +
            "受 SELinux 限制，只能看到自己与同 UID 的进程。",
    ) { }

    private fun processKill() = tool(
        name = "li_process_kill",
        description = "杀死指定 pid 的进程（SIGKILL）。",
        required = listOf("pid"),
        dangerous = true,
    ) {
        intParam("pid", "目标 pid", required = true)
    }

    // ── 类 ──────────────────────────────────────────────────────

    private fun loaderList() = tool(
        name = "li_classloader_list",
        description = "枚举内存中所有 ClassLoader（含动态加载的 DexClassLoader / InMemoryDexClassLoader）。" +
            "这是找加固壳动态 dex 的入口。返回 index / 类名 / dex 路径 / 已解析类数。",
    ) {
        boolParam("includeSystem", "是否包含 boot ClassLoader（默认 false）", required = false)
    }

    private fun classSearch() = tool(
        name = "li_class_search",
        description = "在所有 ClassLoader 里搜索类名。支持 * 通配（如 com.example.*Activity）。" +
            "能搜到动态加载的类 —— 这是与「反射大师」类工具的核心差异。",
        required = listOf("query"),
    ) {
        stringParam("query", "类名或通配模式", required = true)
        intParam("limit", "最多返回多少条，默认 200", required = false)
    }

    private fun classPreview() = tool(
        name = "li_class_preview",
        description = "查看类的完整结构：修饰符、父类、接口、字段、构造器、方法、内部类。" +
            "不会触发静态初始化块（initialize=false）。",
        required = listOf("className"),
    ) {
        stringParam("className", "类全限定名", required = true)
    }

    // ── So ──────────────────────────────────────────────────────

    private fun soList() = tool(
        name = "li_so_list",
        description = "列出内存中已加载的所有 .so（pathname / base / size / 段数）。" +
            "数据来自 /proc/self/maps，与 Frida 枚举结果一致。",
    ) { }

    private fun soDump() = tool(
        name = "li_so_dump",
        description = "把指定 .so 从内存 dump 到文件（会自动合并相邻段，空洞填 0）。" +
            "用于提取加固壳解密后的 so。",
        required = listOf("path"),
    ) {
        stringParam("path", "so 的完整路径（来自 li_so_list）", required = true)
    }

    // ── Dex ─────────────────────────────────────────────────────

    private fun dexList() = tool(
        name = "li_dex_list",
        description = "列出各 ClassLoader 持有的 dex 文件路径与大小。",
    ) { }

    private fun dexDump() = tool(
        name = "li_dex_dump",
        description = """
            从 ClassLoader dump dex。三种来源依次尝试：
            1. path —— 直接从磁盘路径/zip 抽出（最快，壳把解密 dex 落盘时有效）
            2. maps —— 扫内存匹配 dex magic（对抗抹路径）
            3. 无法对抗「dex 用完就 free」的壳，那种用 li_dex_active_load

            返回每个 dex 的来源、大小、版本、是否 header 合法。
        """.trimIndent(),
    ) {
        intParam("loaderIndex", "ClassLoader 索引，-1 = 全部", required = false)
        enumParam("scheme", "方案", listOf("auto", "path", "maps"), required = false)
    }

    private fun dexActiveLoad() = tool(
        name = "li_dex_active_load",
        description = "主动加载类再 dump —— 对抗「解密后立刻释放内存」的壳（愛加蜜 / dpt-shell 等）。" +
            "会遍历匹配的类名触发加载，然后立即 dump。",
        required = listOf("loaderIndex", "pattern"),
    ) {
        intParam("loaderIndex", "ClassLoader 索引", required = true)
        stringParam("pattern", "类名匹配模式（如 com.app.*）", required = true)
    }

    // ── Maps ────────────────────────────────────────────────────

    private fun mapsList() = tool(
        name = "li_maps_list",
        description = "解析 /proc/self/maps，返回所有内存段（start/end/size/perms/offset/device/inode/pathname）。",
    ) {
        stringParam("filter", "只返回 pathname 包含该子串的段", required = false)
    }

    private fun mapsDump() = tool(
        name = "li_maps_dump",
        description = "dump 指定地址范围的内存到文件。",
        required = listOf("start", "end"),
    ) {
        stringParam("start", "起始地址（十六进制，如 0x7f00000000）", required = true)
        stringParam("end", "结束地址", required = true)
    }

    // ── 安全限制 ────────────────────────────────────────────────

    private fun secureList() = tool(
        name = "li_secure_list",
        description = "列出所有设置 FLAG_SECURE 的窗口 —— 用于找出「谁禁止了截屏」。",
    ) { }

    private fun secureRemove() = tool(
        name = "li_secure_remove",
        description = "清除窗口的 FLAG_SECURE（直接改 layoutParams 并 updateViewLayout，" +
            "不是 Hook 拦截）。index=-1 处理全部窗口。",
    ) {
        intParam("index", "窗口索引，-1 = 全部", required = false)
    }

    // ── 构建 helper ─────────────────────────────────────────────

    private fun tool(
        name: String,
        description: String,
        required: List<String> = emptyList(),
        dangerous: Boolean = false,
        params: ParamBuilder.() -> Unit,
    ) = buildJsonObject {
        put("name", name)
        put("description", description)
        if (dangerous) put("x-dangerous", true)

        putJsonObject("inputSchema") {
            put("type", "object")
            if (required.isNotEmpty()) {
                putJsonArray("required") { required.forEach { add(it) } }
            }
            putJsonObject("properties") {
                ParamBuilder(this).params()
            }
        }
    }

    /** 参数构建器 —— 让上面的定义保持紧凑。 */
    private class ParamBuilder(val props: kotlinx.serialization.json.JsonObjectBuilder) {

        fun stringParam(key: String, desc: String, required: Boolean = false) {
            props.putJsonObject(key) {
                put("type", "string")
                put("description", desc)
            }
        }

        fun intParam(key: String, desc: String, required: Boolean = false) {
            props.putJsonObject(key) {
                put("type", "integer")
                put("description", desc)
            }
        }

        fun boolParam(key: String, desc: String, required: Boolean = false) {
            props.putJsonObject(key) {
                put("type", "boolean")
                put("description", desc)
            }
        }

        fun enumParam(key: String, desc: String, values: List<String>, required: Boolean = false) {
            props.putJsonObject(key) {
                put("type", "string")
                put("description", desc)
                putJsonArray("enum") { values.forEach { add(it) } }
            }
        }
    }
}