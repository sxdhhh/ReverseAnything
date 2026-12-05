package dev.webinject.mcp.mcp

import android.content.Context
import android.util.Log
import dev.webinject.mcp.inspect.ActivityInspector
import dev.webinject.mcp.inspect.ClassInspector
import dev.webinject.mcp.inspect.DexDumper
import dev.webinject.mcp.inspect.HostRuntime
import dev.webinject.mcp.inspect.MemoryInspector
import dev.webinject.mcp.inspect.ProcessInspector
import dev.webinject.mcp.inspect.SecureFlagRemover
import dev.webinject.mcp.inspect.ViewInspector
import dev.webinject.mcp.inspect.ViewOps
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.File

/**
 * 逆向工具（`li_` 前缀）的执行器。
 *
 * ## 为什么和 [ToolHandlerImpl] 分开
 *
 * `ToolHandlerImpl` 已经有 10 个网页/抓包工具，541 行。再塞 24 个逆向工具
 * 会让它冲到 1200 行以上。按职责拆开：
 *
 * | 文件 | 职责 |
 * |---|---|
 * | `InspectTools.kt` | 24 个工具的 **JSON schema**（给 AI 看） |
 * | `InspectToolHandler.kt`（本文件） | 24 个工具的 **执行**（真正干活） |
 * | `ToolHandlerImpl.kt` | 网页/抓包工具 + 把 `li_` 转发到本类 |
 *
 * 三处一一对应：加一个能力 = schema 加一条 + 本文件加一个分支。
 *
 * ## 全部在宿主进程内直读
 *
 * 本类只在宿主进程里被调用（MCP 由 `ModuleEntry.installHooks` 在宿主里起）。
 * 所以 View 树、ClassLoader、`/proc/self/maps` 都是**本进程**的，
 * 没有任何 IPC。
 *
 * ## 参数读取
 *
 * MCP 传进来的是 `JsonObject`。这里用 `JsonPrimitive.contentOrNull` /
 * `intOrNull` 读，**不做类型强转** —— AI 可能把数字传成字符串（"123"），
 * 直接强转会抛异常，整次调用失败。宁可宽松解析。
 */
class InspectToolHandler(private val context: Context) {

    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    /**
     * 输出目录：`<app files>/inspect/`。
     *
     * 放 files 而不是 external：宿主进程（别人的 App）不一定有外部存储权限，
     * 而 files 目录永远可写。用户要取文件时，模块 UI 会从这里复制出去。
     */
    private fun outDir(sub: String): File =
        File(context.filesDir, "inspect/$sub").apply { mkdirs() }

    /**
     * 执行一个 `li_` 工具。
     *
     * @return `(是否成功, 结果)`。未知工具返回 false。
     */
    fun call(name: String, args: JsonObject): Pair<Boolean, JsonElement> = try {
        when (name) {
            "li_ping" -> true to ping()
            "li_view_tree" -> true to viewTree()
            "li_view_detail" -> true to viewDetail(args)
            "li_view_action" -> true to viewAction(args)
            "li_view_god_mode" -> true to viewGodMode(args)
            "li_view_screenshot" -> true to viewScreenshot(args)
            "li_view_stacktrace" -> true to viewStacktrace(args)
            "li_activity_running" -> true to activityRunning()
            "li_activity_declared" -> true to activityDeclared()
            "li_activity_launch" -> true to activityLaunch(args)
            "li_process_list" -> true to processList()
            "li_process_kill" -> true to processKill(args)
            "li_classloader_list" -> true to loaderList(args)
            "li_class_search" -> true to classSearch(args)
            "li_class_preview" -> true to classPreview(args)
            "li_so_list" -> true to soList()
            "li_so_dump" -> true to soDump(args)
            "li_dex_list" -> true to dexList(args)
            "li_dex_dump" -> true to dexDump(args)
            "li_dex_active_load" -> true to dexActiveLoad(args)
            "li_maps_list" -> true to mapsList(args)
            "li_maps_dump" -> true to mapsDump(args)
            "li_secure_list" -> true to secureList()
            "li_secure_remove" -> true to secureRemove(args)
            else -> false to err("未知逆向工具：$name")
        }
    } catch (t: Throwable) {
        // 任何异常都转成结构化错误，不让它冒到 MCP 协议层（那样 AI 只看到 500）
        Log.e(TAG, "执行 $name 失败", t)
        false to err("$name 执行失败：${t.javaClass.simpleName}: ${t.message}")
    }

    // ── 健康检查 ────────────────────────────────────────────────

    private fun ping(): JsonObject = buildJsonObject {
        put("ok", true)
        put("package", context.packageName)
        put("process", currentProcessName())
        put("pid", android.os.Process.myPid())
        put("sdk", android.os.Build.VERSION.SDK_INT)
        put("abi", android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "?")
        put("hostAttached", HostRuntime.context() != null)
        put(
            "capabilities",
            """["view","class","dex","memory","activity","process","secure"]""",
        )
    }

    private fun currentProcessName(): String = runCatching {
        val at = Class.forName("android.app.ActivityThread")
        val m = at.getDeclaredMethod("currentProcessName")
        m.isAccessible = true
        m.invoke(null) as? String
    }.getOrNull() ?: context.packageName

    // ── 布局 ────────────────────────────────────────────────────

    private fun viewTree(): JsonElement {
        val capture = ViewInspector.capture()
        return json.encodeToJsonElement(
            dev.webinject.mcp.inspect.ViewCapture.serializer(),
            capture,
        )
    }

    private fun viewDetail(args: JsonObject): JsonElement {
        val index = args.int("index") ?: return err("缺少 index")
        val d = ViewInspector.detail(index) ?: return err("index=$index 不存在或已失效，请重新 li_view_tree")
        return json.encodeToJsonElement(
            dev.webinject.mcp.inspect.ViewDetail.serializer(),
            d,
        )
    }

    private fun viewAction(args: JsonObject): JsonElement {
        val index = args.int("index") ?: return err("缺少 index")
        val action = args.str("action") ?: return err("缺少 action")
        val r = when (action) {
            "remove" -> ViewOps.remove(index)
            "hide" -> ViewOps.setVisibility(index, false)
            "show" -> ViewOps.setVisibility(index, true)
            "screenshot" -> {
                val s = ViewOps.screenshot(index)
                return buildJsonObject {
                    put("ok", s.ok)
                    put("width", s.width)
                    put("height", s.height)
                    put("path", s.path ?: "")
                    s.error?.let { put("error", it) }
                }
            }
            else -> return err("未知 action：$action")
        }
        return buildJsonObject {
            put("ok", r.ok)
            put("message", r.message)
        }
    }

    private fun viewGodMode(args: JsonObject): JsonElement {
        val index = args.int("index") ?: return err("缺少 index")
        val property = args.str("property") ?: return err("缺少 property")
        val value = args.str("value") ?: return err("缺少 value")
        val r = ViewOps.godMode(index, property, value)
        return buildJsonObject {
            put("ok", r.ok)
            put("message", r.message)
        }
    }

    private fun viewScreenshot(args: JsonObject): JsonElement {
        val index = args.int("index") ?: return err("缺少 index")
        val maxWidth = args.int("maxWidth") ?: 2048
        val s = ViewOps.screenshot(index, maxWidth)
        return buildJsonObject {
            put("ok", s.ok)
            put("width", s.width)
            put("height", s.height)
            put("path", s.path ?: "")
            s.error?.let { put("error", it) }
        }
    }

    private fun viewStacktrace(args: JsonObject): JsonElement {
        val index = args.int("index") ?: return err("缺少 index")
        return buildJsonObject {
            put("index", index)
            put("stacktrace", ViewOps.stacktrace(index))
        }
    }

    // ── 活动 ────────────────────────────────────────────────────

    private fun activityRunning(): JsonElement {
        val list = ActivityInspector.runningActivities()
        return buildJsonObject {
            put("count", list.size)
            put(
                "activities",
                json.encodeToJsonElement(
                    kotlinx.serialization.builtins.ListSerializer(
                        dev.webinject.mcp.inspect.ActivityInspector.RunningActivity.serializer(),
                    ),
                    list,
                ),
            )
        }
    }

    private fun activityDeclared(): JsonElement {
        val list = ActivityInspector.declaredActivities()
        return buildJsonObject {
            put("count", list.size)
            put(
                "activities",
                json.encodeToJsonElement(
                    kotlinx.serialization.builtins.ListSerializer(
                        dev.webinject.mcp.inspect.ActivityInspector.DeclaredActivity.serializer(),
                    ),
                    list,
                ),
            )
        }
    }

    private fun activityLaunch(args: JsonObject): JsonElement {
        val className = args.str("className") ?: return err("缺少 className")
        val (ok, msg) = ActivityInspector.launch(className)
        return buildJsonObject {
            put("ok", ok)
            put("message", msg)
        }
    }

    // ── 进程 ────────────────────────────────────────────────────

    private fun processList(): JsonElement {
        val list = ProcessInspector.listProcesses()
        return buildJsonObject {
            put("count", list.size)
            put(
                "processes",
                json.encodeToJsonElement(
                    kotlinx.serialization.builtins.ListSerializer(
                        dev.webinject.mcp.inspect.ProcessInspector.ProcessInfo.serializer(),
                    ),
                    list,
                ),
            )
        }
    }

    private fun processKill(args: JsonObject): JsonElement {
        val pid = args.int("pid") ?: return err("缺少 pid")
        val (ok, msg) = ProcessInspector.kill(pid)
        return buildJsonObject {
            put("ok", ok)
            put("message", msg)
        }
    }

    // ── 类 ──────────────────────────────────────────────────────

    private fun loaderList(args: JsonObject): JsonElement {
        val includeSystem = args.bool("includeSystem") ?: false
        val list = ClassInspector.listLoaders(includeSystem)
        return buildJsonObject {
            put("count", list.size)
            put(
                "loaders",
                json.encodeToJsonElement(
                    kotlinx.serialization.builtins.ListSerializer(
                        dev.webinject.mcp.inspect.ClassInspector.LoaderInfo.serializer(),
                    ),
                    list,
                ),
            )
        }
    }

    private fun classSearch(args: JsonObject): JsonElement {
        val query = args.str("query") ?: return err("缺少 query")
        val limit = args.int("limit") ?: 200
        val list = ClassInspector.search(query, limit)
        return buildJsonObject {
            put("count", list.size)
            put(
                "classes",
                json.encodeToJsonElement(
                    kotlinx.serialization.builtins.ListSerializer(
                        dev.webinject.mcp.inspect.ClassInspector.ClassHit.serializer(),
                    ),
                    list,
                ),
            )
        }
    }

    private fun classPreview(args: JsonObject): JsonElement {
        val className = args.str("className") ?: return err("缺少 className")
        val s = ClassInspector.previewClass(className)
            ?: return err("类不存在或加载失败：$className")
        return json.encodeToJsonElement(
            dev.webinject.mcp.inspect.ClassInspector.ClassStructure.serializer(),
            s,
        )
    }

    // ── So ──────────────────────────────────────────────────────

    private fun soList(): JsonElement {
        val list = MemoryInspector.listSo()
        return buildJsonObject {
            put("count", list.size)
            put(
                "soFiles",
                json.encodeToJsonElement(
                    kotlinx.serialization.builtins.ListSerializer(
                        dev.webinject.mcp.inspect.MemoryInspector.SoEntry.serializer(),
                    ),
                    list,
                ),
            )
        }
    }

    private fun soDump(args: JsonObject): JsonElement {
        val soPath = args.str("path") ?: return err("缺少 path")
        val name = soPath.substringAfterLast('/').ifBlank { "lib.so" }
        val out = File(outDir("so"), name)
        val r = MemoryInspector.dumpSo(soPath, out)
        return buildJsonObject {
            put("ok", r.ok)
            put("path", r.path)
            put("bytes", r.bytes)
            put("segments", r.segments)
            r.error?.let { put("error", it) }
        }
    }

    // ── Dex ─────────────────────────────────────────────────────

    private fun dexList(args: JsonObject): JsonElement {
        val includeSystem = args.bool("includeSystem") ?: false
        val loaders = ClassInspector.listLoaders(includeSystem)
        return buildJsonObject {
            put("count", loaders.size)
            put(
                "loaders",
                json.encodeToJsonElement(
                    kotlinx.serialization.builtins.ListSerializer(
                        dev.webinject.mcp.inspect.ClassInspector.LoaderInfo.serializer(),
                    ),
                    loaders,
                ),
            )
        }
    }

    private fun dexDump(args: JsonObject): JsonElement {
        val loaderIndex = args.int("loaderIndex") ?: -1
        val scheme = args.str("scheme") ?: "auto"
        val report = DexDumper.dump(loaderIndex, scheme, outDir("dex"))
        return json.encodeToJsonElement(
            dev.webinject.mcp.inspect.DexDumper.DumpReport.serializer(),
            report,
        )
    }

    private fun dexActiveLoad(args: JsonObject): JsonElement {
        val loaderIndex = args.int("loaderIndex") ?: return err("缺少 loaderIndex")
        // pattern 是必填：没有它就无法确定要主动加载哪些类，脱壳会退化成普通 dump。
        val pattern = args.str("pattern") ?: return err("缺少 pattern（如 com.app.*）")
        val report = DexDumper.dumpWithActiveLoad(loaderIndex, pattern, outDir("dex_active"))
        return json.encodeToJsonElement(
            dev.webinject.mcp.inspect.DexDumper.DumpReport.serializer(),
            report,
        )
    }

    // ── Maps ────────────────────────────────────────────────────

    private fun mapsList(args: JsonObject): JsonElement {
        val filter = args.str("filter")
        var list = MemoryInspector.listMaps()
        if (!filter.isNullOrBlank()) {
            list = list.filter { it.pathname.contains(filter, ignoreCase = true) }
        }
        return buildJsonObject {
            put("count", list.size)
            put(
                "maps",
                json.encodeToJsonElement(
                    kotlinx.serialization.builtins.ListSerializer(
                        dev.webinject.mcp.inspect.MemoryInspector.MapEntry.serializer(),
                    ),
                    list,
                ),
            )
        }
    }

    private fun mapsDump(args: JsonObject): JsonElement {
        val startStr = args.str("start") ?: return err("缺少 start")
        val endStr = args.str("end") ?: return err("缺少 end")
        val start = MemoryInspector.parseAddr(startStr) ?: return err("start 地址非法：$startStr")
        val end = MemoryInspector.parseAddr(endStr) ?: return err("end 地址非法：$endStr")
        val out = File(outDir("maps"), "dump_${start.toString(16)}_${end.toString(16)}.bin")
        val r = MemoryInspector.dumpRange(start, end, out)
        return buildJsonObject {
            put("ok", r.ok)
            put("path", r.path)
            put("bytes", r.bytes)
            put("segments", r.segments)
            r.error?.let { put("error", it) }
        }
    }

    // ── 安全限制 ────────────────────────────────────────────────

    private fun secureList(): JsonElement {
        val list = SecureFlagRemover.listSecureWindows()
        return buildJsonObject {
            put("count", list.size)
            put(
                "windows",
                json.encodeToJsonElement(
                    kotlinx.serialization.builtins.ListSerializer(
                        dev.webinject.mcp.inspect.SecureFlagRemover.SecureWindow.serializer(),
                    ),
                    list,
                ),
            )
        }
    }

    private fun secureRemove(args: JsonObject): JsonElement {
        val index = args.int("index") ?: -1
        val (ok, msg) = SecureFlagRemover.removeSecure(index)
        return buildJsonObject {
            put("ok", ok)
            put("message", msg)
        }
    }

    // ── 参数读取辅助 ────────────────────────────────────────────

    /** 读字符串参数。数字/布尔也接受（AI 常把数字传成字符串）。 */
    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    /** 读整数参数。接受 "123" 这种字符串形式。 */
    private fun JsonObject.int(key: String): Int? {
        val p = this[key] as? JsonPrimitive ?: return null
        p.intOrNull?.let { return it }
        return p.contentOrNull?.trim()?.toIntOrNull()
    }

    /** 读布尔参数。接受 "true" / "1"。 */
    private fun JsonObject.bool(key: String): Boolean? {
        val p = this[key] as? JsonPrimitive ?: return null
        return when (p.contentOrNull?.trim()?.lowercase()) {
            "true", "1", "yes" -> true
            "false", "0", "no" -> false
            else -> null
        }
    }

    private fun err(msg: String): JsonElement = buildJsonObject { put("error", msg) }

    private companion object {
        const val TAG = "WebInject/InspectTools"
    }
}