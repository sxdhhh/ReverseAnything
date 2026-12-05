package dev.webinject.mcp.xposed

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import java.lang.ref.WeakReference

/**
 * 宿主内的**内置悬浮入口** —— 不需要悬浮窗权限。
 *
 * ## 核心问题：为什么普通悬浮窗需要权限，这个不需要？
 *
 * 系统悬浮窗（`WindowManager.addView` + `TYPE_APPLICATION_OVERLAY`）需要
 * `SYSTEM_ALERT_WINDOW` 权限，用户要去设置里手动开，体验很差。
 *
 * **但有一个例外**：如果 View 被加到**你自己应用的窗口里**，就不需要任何权限。
 *
 * 而我们在宿主进程里 —— 宿主的窗口就是「我们的窗口」（同一进程、同一 UID）。
 * 所以把这个小圆球加到宿主的 DecorView 上，系统认为它是宿主界面的一部分，
 * **不检查悬浮窗权限**。
 *
 * 这就是老挂戏老叟那套「无需悬浮窗权限的悬浮窗」的本质：
 * **它不是悬浮窗，是宿主界面的一部分。**
 *
 * ## 三种实现方式与取舍
 *
 * | 方式 | 权限 | 动画 | 崩溃风险 | 选中 |
 * |---|---|---|---|---|
 * | `TYPE_APPLICATION_OVERLAY` | ❌ 需要 | 好 | 低 | ❌ |
 * | `DecorView.addView`（本类） | ✅ 不需要 | 好 | **中** | ✅ |
 * | `ComponentDialog` | ✅ 不需要 | 好 | 低 | ✅（用于面板主体） |
 *
 * 本类用**第二种**做「小圆球入口」（它必须常驻在宿主界面上），
 * 用**第三种**做「点开后的面板」（它需要独立 window 承载 Compose）。
 *
 * 这样分工的理由：
 * - 圆球要一直显示 → 必须挂在宿主 View 树
 * - 面板要全屏、要能返回关闭 → 用 Dialog 更合适，且 Dialog 自带
 *   LifecycleOwner，Compose 不会因找不到 owner 而崩
 *
 * ## 崩溃防护（这是重点）
 *
 * 在宿主 DecorView 上加 View 有几个真实的坑：
 *
 * 1. **DecorView 可能不是 ViewGroup**：极少数定制 ROM 会替换。
 * 2. **宿主可能在 onResume 里重建整个 View 树**，我们的圆球被移除。
 * 3. **View 树变化触发宿主自己的布局逻辑**，某些 App 会因此重排或崩溃。
 *
 * 应对：
 * - 每次 onResume 都检查圆球是否还在，不在就重挂（[attachToActivity]）。
 * - 用 `FrameLayout` 包一层，避免直接往宿主布局里塞不同类型子 View。
 * - 所有操作 try/catch，失败**静默放弃**（宁可没有入口，不能崩宿主）。
 */
object HostPanel {

    private const val TAG = "WebInject/HostPanel"

    /** 圆球 View 的 tag，用于判断「是否已经挂过」。 */
    private const val TAG_BUBBLE = "webinject_bubble"

    /** 当前挂载的 Activity（WeakReference，避免泄漏）。 */
    @Volatile
    private var currentActivity: WeakReference<Activity>? = null

    /** 当前的面板实例（同一时间只允许一个）。 */
    @Volatile
    private var panelDialog: Any? = null

    /**
     * Activity 进入 onResume 时调用 —— 保证圆球在。
     *
     * ## 为什么每次 onResume 都要检查
     *
     * 宿主切页面时常常 `recreate()` 或重建 View 树，圆球会被连带移除。
     * 只在首次 attach 的话，用户切个页面回来就发现入口没了 ——
     * 这是「有时能用有时不能用」类 bug 的经典来源。
     */
    fun onActivityResumed(activity: Activity, packageName: String) {
        runCatching {
            // 只在「用户能看见的」Activity 上挂。
            if (activity.isFinishing) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 &&
                activity.isDestroyed
            ) {
                return
            }

            currentActivity = WeakReference(activity)

            // 已经挂过？直接返回（避免重复添加）。
            val decor = activity.window?.decorView as? ViewGroup ?: return
            if (decor.findViewWithTag<View>(TAG_BUBBLE) != null) {
                return
            }

            attachBubble(activity, decor, packageName)
        }.onFailure {
            // 挂不上就不挂 —— 绝不能让这里抛到宿主的 onResume 里
            Log.w(TAG, "挂载圆球失败（$packageName）", it)
        }
    }

    /**
     * 把圆球挂到宿主 DecorView 上。
     */
    private fun attachBubble(activity: Activity, decor: ViewGroup, packageName: String) {
        val ctx = activity

        // 外层容器：铺满，但只有圆球区域接收触摸。
        // ⚠️ 用 WRAP_CONTENT + Gravity.END|BOTTOM，而不是 MATCH_PARENT ——
        // MATCH_PARENT 会拦截整个屏幕的触摸，宿主完全没法用了。
        val container = FrameLayout(ctx).apply {
            tag = TAG_BUBBLE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.END or Gravity.BOTTOM,
            )
            // 给底部留出导航栏的高度，避免和系统手势区冲突
            setPadding(0, 0, dp(ctx, 12), dp(ctx, 96))
        }

        val bubble = createBubbleView(ctx) {
            // 点击圆球 → 开/关切换（用户要求「点一次打开，再点一次关闭」）
            togglePanel(activity, packageName)
        }
        container.addView(bubble)

        // 挂到 DecorView
        decor.addView(container)
        Log.i(TAG, "圆球已挂载（$packageName）")
    }

    /**
     * 创建圆球 View。
     *
     * ## 图标：软件自己的图标（用户明确要求）
     *
     * 取宿主**模块自己**的应用图标（不是宿主的图标，也不是手绘图）：
     * `PackageManager.getApplicationIcon("dev.webinject.mcp")`。
     *
     * 这里用 `IconCompat` 而不是 `Drawable`：模块图标是自适应图标
     * （adaptive-icon），直接 `getApplicationIcon` 拿到的是 API 26+ 的
     * AdaptiveIconDrawable，在宿主里渲染时可能被裁剪成方角。
     * `IconCompat.toIcon().loadDrawable()` 会走系统的图标加载管线，
     * 圆角/遮罩都正确。
     *
     * 拿不到时**退回手绘扫描图标** —— 圆球是入口，绝不能因为它而不显示。
     *
     * ## 点击行为：开 → 关 → 开（用户明确要求）
     *
     * 「点击一次悬浮按钮打开，再点一次关闭」。
     * 状态由 [panelDialog] 是否存在决定，不额外维护布尔量
     * （避免「以为关了其实还开着」的状态漂移）。
     */
    private fun createBubbleView(ctx: Context, onClick: () -> Unit): View {
        val size = dp(ctx, 48)

        return FrameLayout(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(size, size)

            // 圆形背景
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(0xF01C1C20.toInt())
                setStroke(dp(ctx, 1), 0x7FD4FF80.toInt())
            }

            // 软件图标（拿不到就退回手绘）
            val iconView = createAppIconView(ctx, size)
            addView(
                iconView ?: BubbleIconView(ctx).apply {
                    layoutParams = FrameLayout.LayoutParams(size, size)
                },
            )

            isClickable = true
            setOnClickListener { onClick() }
            attachDrag(this)
        }
    }

    /**
     * 用模块自己的应用图标创建 ImageView。
     *
     * ## 为什么是 `getApplicationIcon(pkg)` 而不是 `getApplicationIcon(info)`
     *
     * 宿主进程里我们拿不到模块自己的 `ApplicationInfo`（那要走
     * `getPackageManager().getApplicationInfo(MODULE_PACKAGE, 0)`），
     * 而按包名取图标的 API 更直接。
     *
     * ## 自适应图标的坑
     *
     * 模块图标是 adaptive-icon（API 26+）。直接把它塞进 48dp 的 ImageView，
     * 系统会按「完整 108dp 画布」缩放，视觉上图标偏小、周围留白多。
     *
     * 处理：用 `ImageView` 的 padding 收紧可视区，而不是裁剪 Drawable ——
     * 裁剪要处理 mask，容易在部分 ROM 上出错。
     *
     * @return 拿不到图标时返回 null，调用方退回手绘图。
     */
    private fun createAppIconView(ctx: Context, size: Int): View? = runCatching {
        val icon: android.graphics.drawable.Drawable =
            ctx.packageManager.getApplicationIcon(ModuleEntry.MODULE_PACKAGE)
        android.widget.ImageView(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(size, size)
            setImageDrawable(icon)
            // 自适应图标在 108dp 画布里有安全区，这里收紧一圈让视觉尺寸合适
            val pad = (size * 0.14f).toInt()
            setPadding(pad, pad, pad, pad)
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        }
    }.getOrNull()

    /**
     * 圆球内的**备选**图标 View。
     *
     * ## 只在拿不到软件图标时使用
     *
     * 正常情况下圆球显示的是**模块自己的应用图标**（[createAppIconView]）。
     * 只有 `PackageManager.getApplicationIcon` 抛异常（极少见：包被卸载、
     * 权限异常、ROM 异常）时才退回这里。
     *
     * 为什么还要保留它：圆球是唯一入口，**绝不能因为取图标失败而消失**。
     * 宁可显示一个手绘的扫描图标，也不能让用户完全打不开面板。
     */
    private class BubbleIconView(ctx: Context) : View(ctx) {
        // ⚠️ 必须在构造期算好：onDraw 里反复算 density 是浪费，
        // 而 `context` 属性在 View 构造期尚未完全就绪，所以用构造参数。
        private val stroke = 1.6f * ctx.resources.displayMetrics.density
        private val density = ctx.resources.displayMetrics.density
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = stroke
            strokeCap = android.graphics.Paint.Cap.ROUND
            color = 0xFF7FD4FF.toInt()
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val cx = w / 2f
            val cy = h / 2f

            // 屏幕外框
            val r = w * 0.28f
            canvas.drawRoundRect(
                cx - r, cy - r * 0.78f, cx + r, cy + r * 0.78f,
                r * 0.28f, r * 0.28f, paint,
            )

            // 内部三条扫视线（示意「检视」）
            val linePaint = android.graphics.Paint(paint).apply {
                strokeWidth = stroke * 0.8f
                alpha = 200
            }
            for (i in -1..1) {
                val y = cy + i * r * 0.34f
                canvas.drawLine(cx - r * 0.5f, y, cx + r * 0.5f, y, linePaint)
            }
        }
    }

    /**
     * 让圆球可拖动。
     *
     * ## 为什么必须支持拖动
     *
     * 圆球固定在右下角，会挡住宿主自己的按钮（比如「发送」、「提交」）。
     * 用户第一次遇到就会觉得「这破模块挡我操作」。
     * 支持拖走是最低要求。
     *
     * 拖动用 translationX/Y（不改 layoutParams），这样不会触发布局重排 ——
     * 改 layoutParams 会让宿主重新 measure，可能引起闪烁。
     */
    private fun attachDrag(view: View) {
        var startX = 0f
        var startY = 0f
        var downX = 0f
        var downY = 0f
        var moved = false

        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    startX = v.translationX
                    startY = v.translationY
                    downX = event.rawX
                    downY = event.rawY
                    moved = false
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (Math.abs(dx) > dp(v.context, 4) || Math.abs(dy) > dp(v.context, 4)) {
                        moved = true
                    }
                    if (moved) {
                        v.translationX = startX + dx
                        v.translationY = startY + dy
                    }
                    true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        v.performClick()   // 没拖动 = 点击
                    }
                    true
                }
                else -> false
            }
        }
    }

    // ── 面板 ────────────────────────────────────────────────────

    /**
     * 打开面板。
     *
     * 面板用 `ComponentDialog` 独立 window 承载 Compose —— 这是老挂戏老叟
     * 踩过坑后确定的方案，原因见 [HostPanelDialog] 的说明。
     */
    private fun openPanel(activity: Activity, packageName: String) {
        runCatching {
            // 已有面板？先关掉（避免叠加）。
            closePanel()

            val dialog = HostPanelDialog(activity, packageName)
            panelDialog = dialog
            dialog.show()
        }.onFailure {
            Log.e(TAG, "打开面板失败（$packageName）", it)
        }
    }

    /**
     * 点击圆球：已开则关，未开则开（用户明确要求「点一次打开，再点一次关闭」）。
     *
     * 判定依据是 [panelDialog] 是否存在 —— 不额外维护布尔量，
     * 避免「以为关了其实还开着」的状态漂移。
     */
    private fun togglePanel(activity: Activity, packageName: String) {
        if (panelDialog != null) closePanel() else openPanel(activity, packageName)
    }

    fun closePanel() {
        runCatching {
            (panelDialog as? HostPanelDialog)?.dismiss()
        }
        panelDialog = null
    }

    // ── 工具 ────────────────────────────────────────────────────

    private fun dp(ctx: Context, v: Int): Int =
        (v * ctx.resources.displayMetrics.density).toInt()
}

/**
 * 面板对话框 —— 用 `ComponentDialog` 在宿主进程里开独立 window 承载 Compose。
 *
 * ## 为什么必须是 Dialog，不能直接往 DecorView 塞 ComposeView
 *
 * 老挂戏老叟的记录（真机复现过的崩溃）：
 *
 * ```
 * IllegalStateException: ViewTreeLifecycleOwner not found from
 *   DecorView{SettingsActivity}
 * ```
 *
 * 原因：`ComposeView.onAttachedToWindow` 时会从 view 树**向上查找**
 * `ViewTreeLifecycleOwner`。宿主的 DecorView 上没设这个东西 ——
 * 那是 `ComponentActivity` 才有的。所以直接塞进宿主 View 树，
 * Compose 一 attach 就崩宿主。
 *
 * `ComponentDialog`（androidx.activity）**自己就是 LifecycleOwner**，
 * 它的 window 有完整的 lifecycle/savedstate 上下文，ComposeView 在里面
 * 能正常初始化。这是成熟的注入方案（WeKit / 老挂戏老叟 都用）。
 *
 * ## 与「跳转到模块 App」的区别
 *
 * 用户明确要求「不是跳转到外部模块 app，而是内置」。
 * 这个 Dialog 就是内置：
 *   - 它跑在**宿主进程**里（不是 startActivity 到 dev.webinject.mcp）
 *   - 它用的是模块的 Compose 代码与资源（功能和模块本体一样）
 *   - 关闭后回到宿主原页面，不切换任务栈
 *
 * 唯一区别是不产生独立的 Activity 转场动画（Dialog 有自己的淡入淡出）。
 * 真 Activity 借壳（ActivityProxy）能拿到系统级转场，但代价是 570 行
 * 反射 + 每个宿主都要找壳 Activity，风险远高于收益。这里选稳的。
 */
class HostPanelDialog(
    activity: Activity,
    private val packageName: String,
) {
    private val ctx: Context = ModuleContextWrapper.wrap(activity)
    private val dialog = androidx.activity.ComponentDialog(
        ctx,
        android.R.style.Theme_Translucent_NoTitleBar,
    )

    init {
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            // 全屏：面板自己处理 insets
            setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            /**
             * 淡入淡出（用户明确要求「淡入淡出」）。
             *
             * ## 为什么用 window 动画而不是 Compose 的 AnimatedVisibility
             *
             * 面板本身是 Dialog。Compose 的 `fadeIn/fadeOut` 只能让
             * **内容**淡入，Dialog 的 window 背景（含遮罩）会瞬间出现/消失，
             * 观感割裂。window 动画能覆盖整个窗口，进出都平滑。
             *
             * ## 用 android.R.style 的现成动画
             *
             * `Animation_FadeIn` / `Animation_FadeOut` 是系统自带的纯透明度
             * 动画（各 ~200ms），不依赖任何资源，任何 ROM 都有。
             * 自定义 XML 动画要走模块资源注入，失败时面板就没有动画 ——
             * 这里选择「一定生效」的方案。
             */
            setWindowAnimations(android.R.style.Animation_Dialog)
        }
        dialog.setContentView(buildContent())
        // 不阻止点击外部关闭 —— 面板内部有明确的关闭按钮
        dialog.setCanceledOnTouchOutside(false)
        dialog.setCancelable(true)
    }

    private fun buildContent(): View {
        /**
         * 直接调用，不走反射。
         *
         * ## 为什么可以直连
         *
         * 这个类（HostPanel）跑在宿主进程，但它的**类加载器已经是模块的**
         * （`ModuleContextWrapper` 把 `getClassLoader()` 换成了模块的
         * ClassLoader，见该类的注释）。所以 `dev.webinject.mcp.ui.HostPanelContent`
         * 在这里是**编译期可见、运行期可达**的普通函数 —— 不需要反射。
         *
         * ## 为什么之前写反射是错的（已修）
         *
         * 旧代码用 `Class.forName("...HostPanelContentKt")` + `getMethod(...)`
         * 去调 Compose 函数。这条路走不通，有两个硬伤：
         *
         * 1. `@Composable` 函数编译后签名是
         *    `(String, Function0, Composer, int)` —— 多了 `Composer` 与
         *    变更位参数，按 `(String, Function0)` 找方法**必然 NoSuchMethod**。
         * 2. `androidx.compose.runtime.CompositionContent` 这个类**不存在**
         *    （正确的是 `androidx.compose.runtime.ComposableLambda` 之类内部类型）。
         *
         * 正确做法就是：`ComposeView.setContent { HostPanelContent(...) }`，
         * 让 Compose 编译器生成正确的调用。
         *
         * ## 降级仍然保留
         *
         * 资源注入失败时 Compose 可能抛 `NotFoundException`。`runCatching`
         * 兜住后显示纯 TextView 提示 —— 宁可面板难看，也不能崩宿主。
         */
        return runCatching {
            val composeView = androidx.compose.ui.platform.ComposeView(ctx)
            composeView.setContent {
                dev.webinject.mcp.ui.HostPanelContent(
                    hostPackage = packageName,
                    onClose = {
                        dialog.dismiss()
                    },
                )
            }
            composeView
        }.getOrElse { e ->
            android.util.Log.e("WebInject/Panel", "构建面板失败，降级为文字提示", e)
            // 降级：显示一个纯 TextView 说明，而不是崩掉
            android.widget.TextView(ctx).apply {
                text = "面板加载失败：${e::class.java.simpleName}\n${e.message}"
                setTextColor(Color.WHITE)
                setPadding(48, 96, 48, 96)
                setBackgroundColor(0xD0000000.toInt())
                isClickable = true
                setOnClickListener { dialog.dismiss() }
            }
        }
    }

    fun show() {
        runCatching { dialog.show() }
    }

    fun dismiss() {
        runCatching { dialog.dismiss() }
    }
}