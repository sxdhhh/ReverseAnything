package dev.webinject.mcp.mcp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import dev.webinject.mcp.ui.MainActivity

/**
 * MCP 服务 —— 前台服务，保证 MCP HTTP 端口常驻。
 *
 * ## 为什么必须是前台服务
 *
 * 后台 Service 在 Android 8+ 会被系统在几分钟内回收（后台执行限制）。
 * MCP 服务如果被回收，电脑上的 AI 客户端就会突然连不上 ——
 * 用户体验是「时好时坏」，很难归因。
 *
 * 前台服务有常驻通知，用户能看到它在跑 —— 这也是对的：
 * 一个能读你所有网络请求的服务，本来就应该显式可见。
 *
 * ## 为什么用 dataSync 类型
 *
 * Android 14+ 要求前台服务声明类型。`dataSync` 是对的：
 * 我们做的是「在本地进程间同步数据」（HTTP 请求 → 抓包记录）。
 * 
 * ⚠️ dataSync 类型在某些 ROM 上有「每天最多运行 6 小时」的限制
 * （Android 15 引入）。对本工具影响不大 —— 用户通常按需开启，
 * 用完就关。
 */
class McpService : Service() {

    private var toolHandler: ToolHandler? = null

    override fun onCreate() {
        super.onCreate()
        toolHandler = ToolHandlerImpl(this)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                startForeground(NOTIFICATION_ID, buildNotification("MCP 服务运行中"))
                val err = McpRuntime.start(
                    context = this,
                    toolHandler = toolHandler ?: ToolHandlerImpl(this),
                    // 模块进程：false（宿主进程的 MCP 由 ModuleEntry 单独启动）
                    hostProcess = false,
                )
                if (err != null) {
                    // 启动失败：更新通知告知原因，并停止服务（否则会留一个无用通知）
                    updateNotification("启动失败：$err")
                    Log.e(TAG, "MCP 启动失败：$err")
                    stopSelf()
                    return START_NOT_STICKY
                }
            }
        }
        // START_STICKY：被系统杀掉后自动重启。
        // 对「常驻服务」这是对的；如果用户主动 stop，用 ACTION_STOP 走上面分支。
        return START_STICKY
    }

    override fun onDestroy() {
        McpRuntime.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ── 通知 ────────────────────────────────────────────────────

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(
            CHANNEL_ID,
            "MCP 服务",
            NotificationManager.IMPORTANCE_LOW,   // LOW：不发声、不弹窗，但常驻
        ).apply {
            description = "AI 通过 MCP 协议访问抓包数据"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(text: String): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, McpService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        return builder
            .setContentTitle("WebInject MCP")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentIntent(openApp)
            .addAction(
                Notification.Action.Builder(
                    null, "停止", stop,
                ).build(),
            )
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFICATION_ID, buildNotification(text))
        }
    }

    companion object {
        private const val TAG = "WebInject/McpService"
        private const val CHANNEL_ID = "webinject_mcp"
        private const val NOTIFICATION_ID = 0x57A1

        const val ACTION_START = "dev.webinject.mcp.START"
        const val ACTION_STOP = "dev.webinject.mcp.STOP"

        fun start(context: Context) {
            val i = Intent(context, McpService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
        }

        fun stop(context: Context) {
            context.startService(Intent(context, McpService::class.java).setAction(ACTION_STOP))
        }
    }
}