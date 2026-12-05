package dev.webinject.mcp.inspect

import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ImageView
import android.widget.TextView
import kotlinx.serialization.Serializable
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicInteger

/**
 * View 树采集与操作。
 *
 * ## 关键难点：怎么拿到「所有窗口」的 View 树，而不只是当前 Activity
 *
 * Layout Inspect 的核心卖点之一是「兼容 SystemUI、各种窗口类型
 * （PopupWindow / Dialog / Menu / 悬浮窗）」。
 *
 * 因为 `activity.window.decorView` **只包含这个 Activity 自己的窗口**。
 * Popup / Dialog / Toast 是**独立的 Window**，它们的 View 不在那个树里。
 *
 * 正解是反射 `WindowManagerGlobal.mViews` —— 它维护着当前进程里
 * **所有**已 `addView` 的根 View（`ViewRootImpl`）。
 *
 * ```java
 * WindowManagerGlobal global = WindowManagerGlobal.getInstance();
 * List<View> views = (List<View>) global.mViews;   // 每个窗口的 root
 * ```
 *
 * 这就是「上帝视角」的来源。
 *
 * ## 节点引用策略
 *
 * 采集出的 JSON 里每个节点带一个 `index`。用户/AI 后续操作
 * （详情、隐藏、上帝模式）都只传这个 index。
 *
 * 所以必须在采集时建立 `index → View` 的映射。用 [slotTable]：
 * 每轮采集重置，索引稳定（同一轮内 index 不变）。
 *
 * ⚠️ **跨轮次 index 会变**（页面刷新、动画）。所以「采集 → 操作」
 * 必须在同一轮里完成。UI 上表现为：改动后要重新采集才能看到新树 ——
 * 这和 Layout Inspector 的行为一致。
 */
object ViewInspector {

    private const val TAG = "WebInject/View"

    /** 采集上限。防止超深/超宽的树把内存打爆。 */
    private const val MAX_NODES = 3000
    private const val MAX_DEPTH = 60

    /** 当前轮的 index → View 映射。 */
    @Volatile
    private var slotTable: List<WeakReference<View>> = emptyList()

    fun viewAt(index: Int): View? = slotTable.getOrNull(index)?.get()

    // ── 采集 ────────────────────────────────────────────────────

    /**
     * 采集所有窗口的 View 树。
     *
     * ⚠️ **必须在主线程调用**。View 树不是线程安全的，
     * 在子线程遍历会拿到不一致的状态或抛 `IllegalStateException`。
     */
    fun capture(): ViewCapture {
        val slots = ArrayList<WeakReference<View>>()
        val counter = AtomicInteger(0)
        val roots = rootViews()

        val windows = roots.mapIndexedNotNull { i, root ->
            if (root == null) return@mapIndexedNotNull null
            val node = walk(root, depth = 0, parentIndex = -1, slots, counter)
                ?: return@mapIndexedNotNull null
            WindowNode(
                index = i,
                // 窗口标题：root 的 windowAttachCount 拿不到名字，
                // 用 class 名 + 尺寸描述更有用
                title = describeWindow(root),
                width = root.width,
                height = root.height,
                view = node,
            )
        }

        slotTable = slots
        return ViewCapture(windows = windows, totalNodes = counter.get())
    }

    /**
     * 取当前进程所有窗口的根 View。
     *
     * ## 为什么走 WindowManagerGlobal
     *
     * 见类注释。补充一点：`mViews` 是 `ArrayList<View>`，
     * 元素是每个窗口的 `DecorView`（或 addView 时传的 root）。
     *
     * 失败时（字段改名 / ROM 定制）退化为「只用当前 Activity 的 decorView」——
     * 至少还能看主窗口。
     */
    @Suppress("UNCHECKED_CAST")
    private fun rootViews(): List<View?> {
        // 方案 A：WindowManagerGlobal.mViews —— 全窗口
        runCatching {
            val clazz = Class.forName("android.view.WindowManagerGlobal")
            val instance = clazz.getMethod("getInstance").invoke(null)
            val mViews = clazz.getDeclaredField("mViews").apply { isAccessible = true }
            val views = mViews.get(instance) as? List<View>
            if (!views.isNullOrEmpty()) return views
        }

        // 方案 B：退化到当前 Activity
        val decor = HostRuntime.targetActivity()?.window?.decorView
        return if (decor != null) listOf(decor) else emptyList()
    }

    private fun describeWindow(root: View): String {
        val sb = StringBuilder(root.javaClass.simpleName)
        val lp = runCatching {
            val vrp = Class.forName("android.view.ViewRootImpl")
            // 从 root View 的 parent 拿不到 ViewRootImpl，用 mAttachInfo 反查太绕。
            // 退一步：用 View 的 layoutParams 判断窗口类型。
            root.layoutParams
        }.getOrNull()
        if (lp is WindowManager.LayoutParams) {
            sb.append(" type=").append(windowTypeName(lp.type))
        }
        sb.append(" ").append(root.width).append("x").append(root.height)
        return sb.toString()
    }

    private fun windowTypeName(type: Int): String = when (type) {
        WindowManager.LayoutParams.TYPE_APPLICATION -> "APPLICATION"
        WindowManager.LayoutParams.TYPE_APPLICATION_PANEL -> "PANEL"
        WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG -> "ATTACHED_DIALOG"
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY -> "OVERLAY"
        WindowManager.LayoutParams.TYPE_SYSTEM_ALERT -> "SYSTEM_ALERT"
        WindowManager.LayoutParams.TYPE_TOAST -> "TOAST"
        WindowManager.LayoutParams.TYPE_PHONE -> "PHONE"
        else -> type.toString()
    }

    /**
     * 递归遍历。返回节点 JSON。
     *
     * ## 为什么不用递归 return 而是「收集到 slots」
     *
     * 每访问一个 View 就 append 一个 WeakReference 到 slots，
     * 并把当前 slots.size 作为它的 index。这样 index 是**稳定的自然序**，
     * 且和返回的树结构一一对应。
     */
    private fun walk(
        view: View,
        depth: Int,
        parentIndex: Int,
        slots: MutableList<WeakReference<View>>,
        counter: AtomicInteger,
    ): ViewNode? {
        if (depth > MAX_DEPTH) return null
        if (counter.get() >= MAX_NODES) return null

        val index = slots.size
        slots.add(WeakReference(view))
        counter.incrementAndGet()

        val id = describeId(view)
        val node = ViewNode(
            index = index,
            depth = depth,
            className = view.javaClass.name,
            simpleName = view.javaClass.simpleName,
            id = id,
            text = (view as? TextView)?.text?.toString()?.take(200),
            contentDescription = view.contentDescription?.toString()?.take(200),
            visible = view.visibility == View.VISIBLE,
            visibility = when (view.visibility) {
                View.VISIBLE -> "visible"
                View.INVISIBLE -> "invisible"
                else -> "gone"
            },
            clickable = view.isClickable,
            enabled = view.isEnabled,
            width = view.width,
            height = view.height,
            x = view.x,
            y = view.y,
            tag = view.tag?.toString()?.take(120),
            hasClickListener = hasClickListener(view),
        )

        if (view is ViewGroup) {
            val children = ArrayList<ViewNode>()
            for (i in 0 until view.childCount) {
                val child = view.getChildAt(i) ?: continue
                walk(child, depth + 1, index, slots, counter)?.let { children.add(it) }
            }
            return node.copy(children = children)
        }
        return node
    }

    private fun describeId(view: View): String {
        val id = view.id
        if (id == View.NO_ID) return ""
        // 尝试解析成 "aapt:type/name" —— 需要 Resources 的 getResourceName
        return runCatching {
            val res = HostRuntime.resources() ?: return ""
            res.getResourceName(id)   // 形如 "com.example:layout/main"
        }.getOrElse {
            "0x${Integer.toHexString(id)}"
        }
    }

    /**
     * 判断是否有 OnClickListener。
     *
     * ## 为什么反射 `getListenerInfo`
     *
     * `View` 没有公开的 `hasOnClickListener()`。但内部有
     * `mListenerInfo.mOnClickListener`。这是 Layout Inspect 这类
     * 工具的标准做法 —— 用来「快速定位点击事件绑在哪」。
     */
    private fun hasClickListener(view: View): Boolean = runCatching {
        val mListenerInfo = View::class.java.getDeclaredField("mListenerInfo")
            .apply { isAccessible = true }
            .get(view) ?: return false
        val listener = mListenerInfo.javaClass.getDeclaredField("mOnClickListener")
            .apply { isAccessible = true }
            .get(mListenerInfo)
        listener != null
    }.getOrDefault(false)

    // ── 详情 ────────────────────────────────────────────────────

    /**
     * 取单个 View 的完整信息。
     */
    fun detail(index: Int): ViewDetail? {
        val v = viewAt(index) ?: return null

        return ViewDetail(
            index = index,
            className = v.javaClass.name,
            id = describeId(v),
            width = v.width,
            height = v.height,
            x = v.x,
            y = v.y,
            translationX = v.translationX,
            translationY = v.translationY,
            padding = "${v.paddingLeft},${v.paddingTop},${v.paddingRight},${v.paddingBottom}",
            margin = describeMargin(v),
            clickable = v.isClickable,
            longClickable = v.isLongClickable,
            focusable = v.isFocusable,
            enabled = v.isEnabled,
            selected = v.isSelected,
            alpha = v.alpha,
            visibility = v.visibility,
            background = v.background?.javaClass?.name ?: "",
            foreground = runCatching {
                @Suppress("DEPRECATION")
                v.foreground?.javaClass?.name ?: ""
            }.getOrDefault(""),
            tag = v.tag?.toString() ?: "",
            contentDescription = v.contentDescription?.toString() ?: "",
            hasClickListener = hasClickListener(v),
            text = describeText(v),
            image = describeImage(v),
            adapter = describeAdapter(v),
            webView = describeWebView(v),
        )
    }

    private fun describeMargin(v: View): String = runCatching {
        val lp = v.layoutParams
        if (lp is ViewGroup.MarginLayoutParams) {
            "${lp.leftMargin},${lp.topMargin},${lp.rightMargin},${lp.bottomMargin}"
        } else ""
    }.getOrDefault("")

    private fun describeText(v: View): TextInfo? {
        if (v !is TextView) return null
        return TextInfo(
            text = v.text?.toString() ?: "",
            textSize = v.textSize,
            // getCurrentTextColor 需要 API，且可能被主题覆盖
            textColor = runCatching { v.currentTextColor }.getOrDefault(0),
            hint = v.hint?.toString() ?: "",
            hintColor = runCatching {
                v.hintTextColors?.defaultColor ?: 0
            }.getOrDefault(0),
            maxLines = v.maxLines,
            ellipsize = v.ellipsize?.toString() ?: "",
        )
    }

    private fun describeImage(v: View): ImageInfo? {
        if (v !is ImageView) return null
        return ImageInfo(
            scaleType = v.scaleType?.toString() ?: "",
            drawable = v.drawable?.javaClass?.name ?: "",
            hasDrawable = v.drawable != null,
        )
    }

    private fun describeAdapter(v: View): AdapterInfo? {
        if (v !is AdapterView<*>) return null
        val adapter = v.adapter ?: return AdapterInfo(count = 0, adapterClass = "", viewTypeCount = 1)
        return AdapterInfo(
            count = adapter.count,
            adapterClass = adapter.javaClass.name,
            viewTypeCount = runCatching {
                (adapter as? android.widget.BaseAdapter)?.viewTypeCount ?: 1
            }.getOrDefault(1),
        )
    }

    private fun describeWebView(v: View): WebInfo? {
        // 不用 `is WebView` 是因为那要求编译期依赖 android.webkit（有，但要避免 import 冲突）
        if (!v.javaClass.name.startsWith("android.webkit.WebView") &&
            !v.javaClass.name.contains("WebView")
        ) {
            return null
        }
        return runCatching {
            val wv = v as? android.webkit.WebView ?: return null
            WebInfo(
                url = wv.url ?: "",
                title = runCatching { wv.title ?: "" }.getOrDefault(""),
                userAgent = runCatching {
                    wv.settings?.userAgentString ?: ""
                }.getOrDefault(""),
                canGoBack = runCatching { wv.canGoBack() }.getOrDefault(false),
                // javascriptInterface 数量（判断有没有桥）
                jsInterfaceCount = runCatching {
                    // WebView 内部有 mJavascriptInterfaces，反射读它
                    val f = android.webkit.WebView::class.java
                        .getDeclaredField("mJavascriptInterfaces")
                        .apply { isAccessible = true }
                    (f.get(wv) as? Map<*, *>)?.size ?: 0
                }.getOrDefault(0),
            )
        }.getOrNull()
    }
}

// ── 数据模型 ────────────────────────────────────────────────────

@Serializable
data class ViewCapture(
    val windows: List<WindowNode> = emptyList(),
    val totalNodes: Int = 0,
)

@Serializable
data class WindowNode(
    val index: Int,
    val title: String,
    val width: Int,
    val height: Int,
    val view: ViewNode,
)

@Serializable
data class ViewNode(
    val index: Int,
    val depth: Int,
    val className: String,
    val simpleName: String,
    val id: String = "",
    val text: String? = null,
    val contentDescription: String? = null,
    val visible: Boolean = true,
    val visibility: String = "visible",
    val clickable: Boolean = false,
    val enabled: Boolean = true,
    val width: Int = 0,
    val height: Int = 0,
    val x: Float = 0f,
    val y: Float = 0f,
    val tag: String? = null,
    val hasClickListener: Boolean = false,
    val children: List<ViewNode> = emptyList(),
)

@Serializable
data class ViewDetail(
    val index: Int,
    val className: String,
    val id: String,
    val width: Int,
    val height: Int,
    val x: Float,
    val y: Float,
    val translationX: Float,
    val translationY: Float,
    val padding: String,
    val margin: String,
    val clickable: Boolean,
    val longClickable: Boolean,
    val focusable: Boolean,
    val enabled: Boolean,
    val selected: Boolean,
    val alpha: Float,
    val visibility: Int,
    val background: String,
    val foreground: String,
    val tag: String,
    val contentDescription: String,
    val hasClickListener: Boolean,
    val text: TextInfo? = null,
    val image: ImageInfo? = null,
    val adapter: AdapterInfo? = null,
    val webView: WebInfo? = null,
)

@Serializable
data class TextInfo(
    val text: String,
    val textSize: Float,
    val textColor: Int,
    val hint: String,
    val hintColor: Int,
    val maxLines: Int,
    val ellipsize: String,
)

@Serializable
data class ImageInfo(
    val scaleType: String,
    val drawable: String,
    val hasDrawable: Boolean,
)

@Serializable
data class AdapterInfo(
    val count: Int,
    val adapterClass: String,
    val viewTypeCount: Int,
)

@Serializable
data class WebInfo(
    val url: String,
    val title: String,
    val userAgent: String,
    val canGoBack: Boolean,
    val jsInterfaceCount: Int,
)