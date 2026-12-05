package dev.webinject.mcp.inspect

import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Log
import android.view.View
import android.view.ViewGroup
import java.io.ByteArrayOutputStream

/**
 * View 操作与截图。
 *
 * ## 所有操作必须在主线程
 *
 * View 的任何修改（`setVisibility` / `layoutParams` / `invalidate`）
 * 都必须在主线程。子线程改会抛：
 *
 * ```
 * android.view.ViewRootImpl$CalledFromWrongThreadException:
 *   Only the original thread that created a view hierarchy can touch its views.
 * ```
 *
 * 所以这个类的方法都设计成「在调用线程执行，调用方负责切主线程」。
 * 实际的线程切换放在 [ToolHandlerImpl] 里（它有 Context，能拿 Handler）。
 */
object ViewOps {

    private const val TAG = "WebInject/ViewOps"

    // ── 操作 ────────────────────────────────────────────────────

    /**
     * 移除 View。
     *
     * ## 为什么不能只调 `setVisibility(GONE)`
     *
     * GONE 只是不显示，View 还在树里，还会占内存、参与某些计算。
     * 「移除」要真的从 parent 里摘掉 —— 这样才能测试「没有这个控件会怎样」。
     */
    fun remove(index: Int): OpResult {
        val v = ViewInspector.viewAt(index)
            ?: return OpResult(false, "index=$index 不存在（需重新采集）")
        return runCatching {
            val parent = v.parent as? ViewGroup
                ?: return OpResult(false, "该节点没有 parent（是窗口根节点，不能移除）")
            parent.removeView(v)
            OpResult(true, "已从 ${parent.javaClass.simpleName} 移除")
        }.getOrElse { OpResult(false, "移除失败：${it.message}") }
    }

    fun setVisibility(index: Int, visible: Boolean): OpResult {
        val v = ViewInspector.viewAt(index) ?: return OpResult(false, "index 不存在")
        return runCatching {
            v.visibility = if (visible) View.VISIBLE else View.GONE
            OpResult(true, "已设为 ${if (visible) "VISIBLE" else "GONE"}")
        }.getOrElse { OpResult(false, "失败：${it.message}") }
    }

    // ── 上帝模式 ────────────────────────────────────────────────

    /**
     * 修改 View 属性（临时，不落盘）。
     *
     * ## 支持哪些属性
     *
     * | 属性 | 类型 | 说明 |
     * |---|---|---|
     * | `width` / `height` | int(px) | 改 layoutParams |
     * | `padding` | "l,t,r,b" | 改 padding |
     * | `margin` | "l,t,r,b" | 改 layoutParams 的 margin |
     * | `background` | "#AARRGGBB" | 改背景色 |
     * | `alpha` | float | 透明度 |
     * | `text` | string | TextView 文本 |
     * | `textSize` | float(sp) | 字号 |
     * | `textColor` | "#AARRGGBB" | 文字颜色 |
     * | `visibility` | visible/gone | 可见性 |
     *
     * ## 为什么改完要 requestLayout
     *
     * 改 `layoutParams` 的宽高/边距后，必须让父容器重新测量布局，
     * 否则界面不变。`requestLayout()` 是这个信号。
     *
     * 改背景/文字颜色只需要 `invalidate()`（重绘）。
     */
    fun godMode(index: Int, property: String, value: String): OpResult {
        val v = ViewInspector.viewAt(index)
            ?: return OpResult(false, "index 不存在（重新采集后再试）")

        return runCatching {
            when (property.lowercase()) {
                "width" -> {
                    val px = value.toIntOrNull() ?: return OpResult(false, "宽度需为整数")
                    v.layoutParams = (v.layoutParams ?: ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    )).apply { width = px }
                    v.requestLayout()
                    OpResult(true, "宽度 → ${px}px")
                }
                "height" -> {
                    val px = value.toIntOrNull() ?: return OpResult(false, "高度需为整数")
                    v.layoutParams = (v.layoutParams ?: ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    )).apply { height = px }
                    v.requestLayout()
                    OpResult(true, "高度 → ${px}px")
                }
                "padding" -> {
                    val p = parseQuad(value) ?: return OpResult(false, "格式应为 l,t,r,b")
                    v.setPadding(p[0], p[1], p[2], p[3])
                    OpResult(true, "padding → ${p.joinToString(",")}")
                }
                "margin" -> {
                    val lp = v.layoutParams as? ViewGroup.MarginLayoutParams
                        ?: return OpResult(false, "该控件的 layoutParams 不支持 margin")
                    val p = parseQuad(value) ?: return OpResult(false, "格式应为 l,t,r,b")
                    lp.setMargins(p[0], p[1], p[2], p[3])
                    v.layoutParams = lp
                    v.requestLayout()
                    OpResult(true, "margin → ${p.joinToString(",")}")
                }
                "background" -> {
                    val c = parseColor(value) ?: return OpResult(false, "颜色格式应为 #RRGGBB 或 #AARRGGBB")
                    v.setBackgroundColor(c)
                    OpResult(true, "背景 → #${Integer.toHexString(c)}")
                }
                "alpha" -> {
                    val a = value.toFloatOrNull()?.coerceIn(0f, 1f)
                        ?: return OpResult(false, "alpha 需为 0..1")
                    v.alpha = a
                    OpResult(true, "alpha → $a")
                }
                "visibility" -> {
                    val vis = when (value.lowercase()) {
                        "visible", "0" -> View.VISIBLE
                        "invisible", "1" -> View.INVISIBLE
                        "gone", "2" -> View.GONE
                        else -> return OpResult(false, "visibility 应为 visible/invisible/gone")
                    }
                    v.visibility = vis
                    OpResult(true, "visibility → $value")
                }
                "text" -> {
                    val tv = v as? android.widget.TextView
                        ?: return OpResult(false, "该控件不是 TextView")
                    tv.text = value
                    OpResult(true, "文本 → ${value.take(40)}")
                }
                "textsize" -> {
                    val tv = v as? android.widget.TextView
                        ?: return OpResult(false, "该控件不是 TextView")
                    val sp = value.toFloatOrNull() ?: return OpResult(false, "字号需为数字")
                    tv.textSize = sp
                    OpResult(true, "字号 → ${sp}sp")
                }
                "textcolor" -> {
                    val tv = v as? android.widget.TextView
                        ?: return OpResult(false, "该控件不是 TextView")
                    val c = parseColor(value) ?: return OpResult(false, "颜色格式不对")
                    tv.setTextColor(c)
                    OpResult(true, "文字颜色 → #${Integer.toHexString(c)}")
                }
                else -> OpResult(false, "不支持的属性：$property")
            }
        }.getOrElse { OpResult(false, "设置失败：${it.message}") }
    }

    private fun parseQuad(s: String): IntArray? {
        val parts = s.split(",").map { it.trim() }
        if (parts.size != 4) return null
        return try {
            IntArray(4) { parts[it].toInt() }
        } catch (e: NumberFormatException) {
            null
        }
    }

    private fun parseColor(s: String): Int? = runCatching {
        val hex = s.removePrefix("#")
        when (hex.length) {
            6 -> (0xFF000000.toInt()) or hex.toLong(16).toInt()
            8 -> hex.toLong(16).toInt()
            else -> null
        }
    }.getOrNull()

    // ── 截图 ────────────────────────────────────────────────────

    /**
     * 把 View 转成 PNG。
     *
     * ## 为什么用 `view.draw(Canvas)` 而不是 MediaProjection
     *
     * MediaProjection 要用户授权、要前台服务、还有系统级限制（FLAG_SECURE
     * 的窗口截不到）。而 `view.draw()` 是**直接渲染这个 View 到 Bitmap**：
     *
     * - 不需要任何权限
     * - 不受 FLAG_SECURE 限制（那是窗口级标志，不影响 View 自身绘制）
     * - 输出的是 View 本身，不带周围的系统 UI
     *
     * 所以这是「控件转图片」的正确做法。整屏截图才需要用别的方案。
     *
     * ## 为什么要考虑 scrollX/scrollY
     *
     * 对一个可滚动容器（ScrollView / RecyclerView），`view.draw()`
     * 只画当前可见区域。要截全内容需要：
     * - 临时改高度到 `child.getChildAt(0).height`
     * - 或手动平移 canvas 多次
     *
     * 这里选择**只截可见区域** —— 更可预测，也符合「控件转图片」的语义。
     */
    fun screenshot(index: Int, maxWidth: Int = 2048): ScreenshotResult {
        val v = ViewInspector.viewAt(index)
            ?: return ScreenshotResult(false, null, 0, 0, null, "index 不存在")

        val w = v.width
        val h = v.height
        if (w <= 0 || h <= 0) {
            return ScreenshotResult(false, null, 0, 0, null, "View 尺寸为 0（可能未布局或已隐藏）")
        }

        return runCatching {
            // 超大 View 缩一下，避免 OOM
            val scale = if (w > maxWidth) maxWidth.toFloat() / w else 1f
            val bw = (w * scale).toInt().coerceAtLeast(1)
            val bh = (h * scale).toInt().coerceAtLeast(1)

            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.scale(scale, scale)

            // 关键：先把 View 的绘制状态复位，避免受 translation/alpha 影响
            val oldAlpha = v.alpha
            v.alpha = 1f
            v.draw(canvas)
            v.alpha = oldAlpha

            val bos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, bos)
            val bytes = bos.toByteArray()
            bmp.recycle()

            ScreenshotResult(true, bytes, bw, bh, null, null)
        }.getOrElse {
            Log.e(TAG, "截图失败", it)
            ScreenshotResult(false, null, 0, 0, null, "渲染失败：${it.message}")
        }
    }

    // ── 堆栈 ────────────────────────────────────────────────────

    /**
     * 取 View 的构造堆栈。
     *
     * ## 为什么这对逆向有用
     *
     * 想知道「这个奇怪的布局是哪个 XML 写的」时：
     * 1. 看 `id` → 如果是 `0x7f0b0xxx` 说明来自 XML
     * 2. 但具体是哪个 XML？需要看堆栈
     *
     * 然而 **View 的构造堆栈在创建时就丢了** —— 除非当时就记录。
     *
     * 所以这里能做的是：在**当前时刻** dump 一次调用栈，
     * 反映的是「谁在调用这个 View 的方法」，不是「谁创建了它」。
     *
     * 对调试仍有价值：如果是在某个 Adapter 的 `getView` 里、
     * 或某个 Fragment 的 `onCreateView` 里，堆栈能看出来。
     */
    fun stacktrace(index: Int): String {
        val v = ViewInspector.viewAt(index) ?: return "index 不存在"
        return runCatching {
            val sw = java.io.StringWriter()
            java.io.PrintWriter(sw).use { pw ->
                pw.println("View: ${v.javaClass.name} (index=$index)")
                pw.println("id: ${v.id}")
                pw.println("--- 当前调用栈（非创建栈）---")
                Throwable("stacktrace-marker").printStackTrace(pw)
            }
            sw.toString()
        }.getOrElse { "获取堆栈失败：${it.message}" }
    }
}

data class OpResult(val ok: Boolean, val message: String)

data class ScreenshotResult(
    val ok: Boolean,
    val png: ByteArray?,
    val width: Int,
    val height: Int,
    val path: String?,
    val error: String?,
)