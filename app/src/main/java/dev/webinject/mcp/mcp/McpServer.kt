package dev.webinject.mcp.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * MCP（Model Context Protocol）服务器 —— AI 的接入点。
 *
 * ## 协议版本
 *
 * 实现的是 MCP `2024-11-05` 规范，传输层用 **Streamable HTTP**：
 *
 * - 单个端点 `POST /mcp` 接收 JSON-RPC 2.0 请求
 * - 响应 `Content-Type: application/json`（不用 SSE 也能工作）
 * - 支持 `GET /mcp` 建立 SSE 流（服务端主动推送，本实现用于通知）
 *
 * ## 为什么不用 stdio
 *
 * MCP 的标准传输是 stdio（父进程管道）。但我们是**手机上的常驻服务**，
 * 没有「父进程」—— AI 客户端（如 Claude Desktop、Cline）通过 HTTP
 * 连进来更符合实际。MCP 规范允许 HTTP 传输，这也是官方推荐的远程形态。
 *
 * ## 工具集设计原则
 *
 * 每个工具都必须回答一个**具体的、AI 真的会问的问题**：
 *
 * | 工具 | AI 会问 |
 * |---|---|
 * | `capture_list` | 「刚才那个页面发了哪些请求？」 |
 * | `capture_detail` | 「这个接口返回了什么？」 |
 * | `page_snapshot` | 「这个页面长什么样？有哪些元素？」 |
 * | `page_click` | 「帮我点一下『登录』」 |
 * | `page_script` | 「那个 JS 里是怎么实现的？」 |
 * | `screen_capture` | 「现在屏幕上是啥？」 |
 *
 * 没有「`capture_all`」这种返回全部数据的工具 —— 那会立刻撑爆上下文。
 * 一律分页 + 摘要优先。
 */
object McpServer {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    /** 协议版本。客户端会拿这个值做兼容判断。 */
    const val PROTOCOL_VERSION = "2024-11-05"

    const val SERVER_NAME = "webinject-mcp"
    const val SERVER_VERSION = "1.0.0"

    /**
     * 处理一条 JSON-RPC 请求，返回响应（或 null 表示是通知，不需要响应）。
     *
     * @param body 原始请求体。
     * @param toolHandler 工具执行器 —— 由 [McpService] 注入，
     *   因为它需要访问 Android 侧的能力（文件、截图、WebView）。
     */
    fun handle(body: String, toolHandler: ToolHandler): String? {
        val req: JsonObject = runCatching { json.parseToJsonElement(body).jsonObject }.getOrElse { e ->
            return errorResponse(null, -32700, "Parse error: ${e.message}")
        }

        val id: JsonElement = req["id"] ?: JsonNull
        val method = (req["method"] as? JsonPrimitive)?.contentOrNull ?: ""
        val params = req["params"] as? JsonObject ?: JsonObject(emptyMap())

        // 没有 id = 通知，处理但不回包
        val isNotification = req["id"] == null

        val result: JsonElement? = when (method) {
            "initialize" -> handleInitialize()
            "notifications/initialized" -> null
            "ping" -> buildJsonObject { }
            "tools/list" -> handleToolsList()
            "tools/call" -> handleToolCall(params, toolHandler)
            "resources/list" -> handleResourcesList()
            "resources/read" -> handleResourcesRead(params)
            "prompts/list" -> buildJsonObject { putJsonArray("prompts") { } }
            else -> {
                return if (isNotification) null
                else errorResponse(id, -32601, "Method not found: $method")
            }
        }

        if (isNotification) return null
        if (result == null) return errorResponse(id, -32603, "Internal error")

        return buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("result", result ?: JsonNull)
        }.toString()
    }

    // ── initialize ──────────────────────────────────────────────

    private fun handleInitialize(): JsonObject = buildJsonObject {
        put("protocolVersion", PROTOCOL_VERSION)
        putJsonObject("capabilities") {
            // tools 是核心能力；resources 提供「把抓包当文件读」的接口
            putJsonObject("tools") { put("listChanged", false) }
            putJsonObject("resources") { put("subscribe", false); put("listChanged", true) }
        }
        putJsonObject("serverInfo") {
            put("name", SERVER_NAME)
            put("version", SERVER_VERSION)
        }
        put(
            "instructions",
            """
            这是一个运行在 Android 手机上的网页调试服务。它能做四件事：

            1. 读抓包：`capture_list` 列出最近的网络请求，`capture_detail` 看某条的完整请求/响应。
            2. 看页面：`page_snapshot` 拿当前网页的 DOM、可见文本、可交互元素列表。
            3. 操作页面：`page_click` 点元素、`page_fill` 填表单、`page_scroll` 滚动。
            4. 取资源：`page_script` 拿某段 JS 源码，`screen_capture` 截屏。

            典型工作流：
            - 「这个页面怎么登录的」→ page_snapshot → 找到登录按钮的 selector → page_click → 再看 capture_list 里新出现的请求
            - 「这个接口返回什么」→ capture_list 找到 URL → capture_detail 拿 responseBody
            - 「这段逻辑怎么写的」→ page_snapshot 的 scripts 列表 → page_script 取指定 URL

            注意：抓包来自两个层（js / native）。js 层的 responseBody 是完整的；
            native 层只有请求头没有响应体。看 `source` 字段区分。
            """.trimIndent(),
        )
    }

    // ── tools/list ──────────────────────────────────────────────

    private fun handleToolsList(): JsonObject = buildJsonObject {
        putJsonArray("tools") {
            add(toolCaptureList())
            add(toolCaptureDetail())
            add(toolCaptureStats())
            add(toolCaptureClear())
            add(toolPageSnapshot())
            add(toolPageClick())
            add(toolPageFill())
            add(toolPageScroll())
            add(toolPageScript())
            add(toolScreenCapture())
            // ── 24 个逆向工具（li_ 前缀）──
            //
            // schema 定义在 InspectTools（与执行器 InspectToolHandler 一一对应）。
            // 这里直接展开，AI 一次 tools/list 就能看到全部 34 个工具。
            InspectTools.all().forEach { add(it) }
        }
    }

    private fun toolCaptureList() = buildJsonObject {
        put("name", "capture_list")
        put("description", "列出捕获的网络请求。默认返回最近 50 条，按时间倒序。不含响应体——需要完整内容请用 capture_detail。")
        putJsonObject("inputSchema") {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("limit") {
                    put("type", "integer")
                    put("description", "返回条数，1-200，默认 50")
                    put("default", 50)
                }
                putJsonObject("urlContains") {
                    put("type", "string")
                    put("description", "只返回 URL 包含该子串的记录")
                }
                putJsonObject("method") {
                    put("type", "string")
                    put("description", "按 HTTP 方法过滤，如 GET / POST")
                }
                putJsonObject("packageName") {
                    put("type", "string")
                    put("description", "按宿主应用包名过滤")
                }
                putJsonObject("onlyErrors") {
                    put("type", "boolean")
                    put("description", "只返回失败请求（网络错误或状态码 >= 400）")
                }
                putJsonObject("afterId") {
                    put("type", "integer")
                    put("description", "只返回 id 大于该值的记录（增量拉取）")
                }
            }
        }
    }

    private fun toolCaptureDetail() = buildJsonObject {
        put("name", "capture_detail")
        put("description", "取单条抓包记录的完整内容，包括请求头、请求体、响应头、响应体。响应体可能是截断的（看 responseTruncated）。")
        putJsonObject("inputSchema") {
            put("type", "object")
            putJsonArray("required") { add("id") }
            putJsonObject("properties") {
                putJsonObject("id") {
                    put("type", "integer")
                    put("description", "记录 id（来自 capture_list）")
                }
                putJsonObject("includeBodies") {
                    put("type", "boolean")
                    put("description", "是否包含请求/响应体，默认 true")
                    put("default", true)
                }
            }
        }
    }

    private fun toolCaptureStats() = buildJsonObject {
        put("name", "capture_stats")
        put("description", "抓包统计：总数、按来源/方法/状态码/包名分组，以及时间范围。用于快速了解「这段时间大致发生了什么」。")
        putJsonObject("inputSchema") { put("type", "object"); putJsonObject("properties") { } }
    }

    private fun toolCaptureClear() = buildJsonObject {
        put("name", "capture_clear")
        put("description", "清空内存里的抓包记录。已落盘的文件不受影响。")
        putJsonObject("inputSchema") { put("type", "object"); putJsonObject("properties") { } }
    }

    private fun toolPageSnapshot() = buildJsonObject {
        put(
            "name",
            "page_snapshot",
            )
        put(
            "description",
            """
            取当前网页的完整快照。返回：
            - `text`：可见文本（推荐先读这个，省 token）
            - `html`：完整 DOM（可能很大，超大时 truncated=true）
            - `interactive`：可交互元素列表，每项带 selector / 文本 / 位置 / 是否可见
            - `scripts`：页面加载的 JS 资源 URL 列表
            - `resources`：图片/样式等资源

            拿到 `interactive[].selector` 后可以直接传给 page_click / page_fill。
            """.trimIndent(),
        )
        putJsonObject("inputSchema") {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("includeHtml") {
                    put("type", "boolean")
                    put("description", "是否包含完整 HTML，默认 false（只用 text 通常够）")
                    put("default", false)
                }
                putJsonObject("includeResources") {
                    put("type", "boolean")
                    put("description", "是否包含资源列表，默认 true")
                    put("default", true)
                }
                putJsonObject("maxInteractive") {
                    put("type", "integer")
                    put("description", "可交互元素最多返回多少个，默认 100")
                    put("default", 100)
                }
            }
        }
    }

    private fun toolPageClick() = buildJsonObject {
        put("name", "page_click")
        put("description", "点击页面元素。传入 page_snapshot 返回的 selector。会按真实手指顺序派发 pointer/touch/mouse 事件，兼容大多数前端框架。")
        putJsonObject("inputSchema") {
            put("type", "object")
            putJsonArray("required") { add("selector") }
            putJsonObject("properties") {
                putJsonObject("selector") {
                    put("type", "string")
                    put("description", "CSS 选择器，通常是 [data-ewi-id=\"12\"] 这种形式")
                }
                putJsonObject("waitAfter") {
                    put("type", "integer")
                    put("description", "点击后等待页面稳定的最长时间（毫秒），默认 1500")
                    put("default", 1500)
                }
            }
        }
    }

    private fun toolPageFill() = buildJsonObject {
        put("name", "page_fill")
        put("description", "给输入框/文本域填值。会正确触发 React/Vue 的 onChange（走原生 setter + input 事件）。")
        putJsonObject("inputSchema") {
            put("type", "object")
            putJsonArray("required") { add("selector"); add("value") }
            putJsonObject("properties") {
                putJsonObject("selector") { put("type", "string") }
                putJsonObject("value") { put("type", "string") }
            }
        }
    }

    private fun toolPageScroll() = buildJsonObject {
        put("name", "page_scroll")
        put("description", "滚动页面到指定位置。用于加载瀑布流内容或找到页面下方的元素。")
        putJsonObject("inputSchema") {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("x") { put("type", "integer"); put("default", 0) }
                putJsonObject("y") { put("type", "integer"); put("default", 0) }
                putJsonObject("toBottom") {
                    put("type", "boolean")
                    put("description", "滚到底部（忽略 y）")
                    put("default", false)
                }
            }
        }
    }

    private fun toolPageScript() = buildJsonObject {
        put("name", "page_script")
        put("description", "取某个 JS 文件的源码。URL 来自 page_snapshot 的 scripts 列表。同源可直接取；跨域可能因 CORS 失败，失败时会返回明确原因。")
        putJsonObject("inputSchema") {
            put("type", "object")
            putJsonArray("required") { add("url") }
            putJsonObject("properties") {
                putJsonObject("url") { put("type", "string") }
                putJsonObject("maxChars") {
                    put("type", "integer")
                    put("description", "最多返回多少字符，默认 200000（约 200KB）")
                    put("default", 200000)
                }
            }
        }
    }

    private fun toolScreenCapture() = buildJsonObject {
        put("name", "screen_capture")
        put("description", "截取当前网页的画面，返回图片文件的绝对路径。用于看布局、验证渲染结果、检查图片是否加载。返回的是路径不是图片数据——如果需要图片内容，读那个文件。")
        putJsonObject("inputSchema") {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("fullPage") {
                    put("type", "boolean")
                    put("description", "是否截整页（超出视口的部分也截），默认 false 只截可见区域")
                    put("default", false)
                }
            }
        }
    }

    // ── tools/call ──────────────────────────────────────────────

    private fun handleToolCall(params: JsonObject, handler: ToolHandler): JsonObject {
        val name = (params["name"] as? JsonPrimitive)?.contentOrNull ?: ""
        val args = params["arguments"] as? JsonObject ?: JsonObject(emptyMap())

        val (ok, payload) = runCatching {
            handler.call(name, args)
        }.getOrElse { e ->
            false to buildJsonObject {
                put("error", e.message ?: e::class.java.simpleName)
            }
        }

        // MCP 约定：工具结果放在 content 数组里，isError 标记失败
        return buildJsonObject {
            putJsonArray("content") {
                add(
                    buildJsonObject {
                        put("type", "text")
                        put("text", payload.toString())
                    },
                )
            }
            put("isError", !ok)
        }
    }

    // ── resources ───────────────────────────────────────────────

    private fun handleResourcesList(): JsonObject = buildJsonObject {
        putJsonArray("resources") {
            add(
                buildJsonObject {
                    put("uri", "webinject://capture/recent")
                    put("name", "最近的抓包记录")
                    put("description", "最近 200 条请求的摘要（JSON）")
                    put("mimeType", "application/json")
                },
            )
            add(
                buildJsonObject {
                    put("uri", "webinject://page/current")
                    put("name", "当前页面快照")
                    put("description", "最近一次 page_snapshot 的结果")
                    put("mimeType", "application/json")
                },
            )
        }
    }

    private fun handleResourcesRead(params: JsonObject): JsonObject {
        val uri = (params["uri"] as? JsonPrimitive)?.contentOrNull ?: ""
        return when {
            uri.startsWith("webinject://capture/recent") -> buildJsonObject {
                putJsonArray("contents") {
                    add(
                        buildJsonObject {
                            put("uri", uri)
                            put("mimeType", "application/json")
                            put("text", PageStore.recentCapturesJson())
                        },
                    )
                }
            }
            uri.startsWith("webinject://page/current") -> buildJsonObject {
                putJsonArray("contents") {
                    add(
                        buildJsonObject {
                            put("uri", uri)
                            put("mimeType", "application/json")
                            put("text", PageStore.currentSnapshotJson())
                        },
                    )
                }
            }
            else -> buildJsonObject {
                putJsonArray("contents") { }
            }
        }
    }

    // ── 错误响应 ────────────────────────────────────────────────

    fun errorResponse(id: JsonElement?, code: Int, message: String): String =
        buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id ?: JsonNull)
            putJsonObject("error") {
                put("code", code)
                put("message", message)
            }
        }.toString()
}

/**
 * 工具执行器 —— 由 [McpService] 实现，把 MCP 调用转成 Android 侧的动作。
 *
 * 拆成接口是为了让 [McpServer] 保持纯逻辑（可单元测试），
 * 不依赖任何 Android API。
 */
interface ToolHandler {
    /**
     * @return `(是否成功, 结果 JSON)`。
     */
    fun call(name: String, args: JsonObject): Pair<Boolean, JsonElement>
}