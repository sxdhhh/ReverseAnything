package dev.webinject.mcp.scope

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.util.Log
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * LSPosed 作用域读写（真实 API，非猜测）。
 *
 * ## 为什么作用域能在这里读写
 *
 * 官方 `io.github.libxposed:api` 包里**没有任何**作用域方法 —— 官方
 * index-all 里搜不到 `getScope` / `setScope`。作用域读写全在
 * `io.github.libxposed:service` 包里：
 *
 * ```
 * io.github.libxposed.service.XposedService
 *     getScope(): List<String>
 *     requestScope(List<String>, OnScopeEventListener)
 *     removeScope(List<String>)
 * ```
 *
 * 而拿到 `XposedService` 的唯一途径是 `XposedProvider`（ContentProvider）：
 * 框架把 IBinder 通过 `ContentProvider.call()` 递进来，
 * `XposedProvider` 转给 `XposedServiceHelper.onBinderReceived()`，
 * 我们在 `XposedServiceHelper.registerListener()` 里收。
 *
 * 这些签名来自 `service-102.0.0.aar` 的 classes.jar（javap 确认），
 * 不是凭印象写的。
 *
 * ## 声明要求（漏一个就连不上）
 *
 * 1. `implementation("io.github.libxposed:service")` —— 打进 APK
 * 2. Manifest 注册 `io.github.libxposed.service.XposedProvider`，
 *    `authorities = "${applicationId}.XposedService"`（**逐字**，不可加后缀）
 * 3. 本类在 Application.onCreate 里 `init()`，注册监听
 *
 * ## 状态模型
 *
 * [state] 把「连没连上 / 作用域有哪些 / 有没有在请求中」收成一个不可变快照，
 * UI 只读它。这样避免 UI 直接持有 binder 引用（进程死了会崩）。
 */
object ScopeManager {

    private const val TAG = "WebInject/Scope"

    /** 作用域页的状态快照。 */
    data class State(
        /** 是否已连上 LSPosed 框架（XposedService 可用）。 */
        val connected: Boolean = false,
        /** 框架名（LSPosed / 其它）。null 表示未连上。 */
        val frameworkName: String? = null,
        /** 框架 API 版本。0 表示未知。 */
        val apiVersion: Int = 0,
        /** 当前模块的作用域包名集合。 */
        val scope: Set<String> = emptySet(),
        /** 是否正在等待框架确认（requestScope 是异步的）。 */
        val pending: Boolean = false,
        /** 最近一次操作的错误，给 UI 显示。 */
        val lastError: String? = null,
        /** 已安装应用列表（可勾选的全集）。 */
        val installedApps: List<InstalledApp> = emptyList(),
    )

    /** 一个可被勾选的应用。 */
    data class InstalledApp(
        val packageName: String,
        val label: String,
        val isSystem: Boolean,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile
    private var service: XposedService? = null

    @Volatile
    private var initialized = false

    /**
     * 注册监听。**必须只调一次**（Application.onCreate）。
     *
     * `XposedServiceHelper.registerListener` 内部是静态单例，
     * 重复注册会覆盖前一个 listener，导致前一次的回调失效。
     */
    fun init(context: Context) {
        if (initialized) return
        initialized = true

        runCatching {
            XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
                override fun onServiceBind(service: XposedService) {
                    Log.i(TAG, "框架已连接：${service.frameworkName} API ${service.apiVersion}")
                    this@ScopeManager.service = service
                    refresh(service)
                    // 连上后立刻拉一次已安装应用（列表页要显示全集）
                    loadInstalledApps(context)
                }

                override fun onServiceDied(service: XposedService) {
                    Log.w(TAG, "框架连接断开")
                    this@ScopeManager.service = null
                    _state.value = _state.value.copy(
                        connected = false,
                        frameworkName = null,
                        apiVersion = 0,
                        lastError = "与 LSPosed 的连接已断开，请确认模块已在 LSPosed 中启用",
                    )
                }
            })
        }.onFailure {
            Log.e(TAG, "注册 XposedService 监听失败", it)
            _state.value = _state.value.copy(
                connected = false,
                lastError = "无法注册 LSPosed 服务：${it.message}",
            )
        }
    }

    /**
     * 拉取当前作用域，刷新 [state]。
     *
     * `getScope()` 可能抛 `ServiceException`（框架侧死亡 / 未授权），
     * 一律转成 [State.lastError]，不让异常冒到 UI。
     */
    fun refresh(service: XposedService? = this.service) {
        val svc = service ?: return
        runCatching {
            val scope = svc.scope ?: emptyList()
            _state.value = _state.value.copy(
                connected = true,
                frameworkName = svc.frameworkName,
                apiVersion = svc.apiVersion,
                scope = scope.toSet(),
                pending = false,
                lastError = null,
            )
        }.onFailure {
            Log.w(TAG, "读取作用域失败", it)
            _state.value = _state.value.copy(
                lastError = "读取作用域失败：${it.message}",
                pending = false,
            )
        }
    }

    /**
     * 把一批包加入作用域。
     *
     * ## 为什么是异步
     *
     * `requestScope` 只是「提交请求」，真正生效要用户在 LSPosed 管理器里
     * 确认（或框架直接放行）。结果通过 `OnScopeEventListener` 回调：
     *  - `onScopeRequestApproved(packages)` → 成功，刷新
     *  - `onScopeRequestFailed(message)`   → 失败，记错误
     *
     * 所以 UI 上要显示「等待确认」状态（[State.pending]）。
     */
    fun addScope(packages: Collection<String>) {
        val svc = service ?: run {
            _state.value = _state.value.copy(lastError = "未连接 LSPosed，无法修改作用域")
            return
        }
        if (packages.isEmpty()) return

        _state.value = _state.value.copy(pending = true, lastError = null)
        runCatching {
            svc.requestScope(
                packages.toList(),
                object : XposedService.OnScopeEventListener {
                    override fun onScopeRequestApproved(packages: List<String>) {
                        Log.i(TAG, "作用域已生效：$packages")
                        refresh(svc)
                    }

                    override fun onScopeRequestFailed(message: String) {
                        Log.w(TAG, "作用域请求失败：$message")
                        _state.value = _state.value.copy(
                            pending = false,
                            lastError = "添加失败：$message",
                        )
                    }
                },
            )
        }.onFailure {
            Log.e(TAG, "requestScope 调用失败", it)
            _state.value = _state.value.copy(
                pending = false,
                lastError = "添加失败：${it.message}",
            )
        }
    }

    /** 把一批包移出作用域。同步生效，无需确认。 */
    fun removeScope(packages: Collection<String>) {
        val svc = service ?: run {
            _state.value = _state.value.copy(lastError = "未连接 LSPosed，无法修改作用域")
            return
        }
        if (packages.isEmpty()) return

        runCatching {
            svc.removeScope(packages.toList())
            refresh(svc)
        }.onFailure {
            Log.e(TAG, "removeScope 调用失败", it)
            _state.value = _state.value.copy(lastError = "移除失败：${it.message}")
        }
    }

    /** 切换单个包的开关。已在作用域 → 移除；不在 → 添加。 */
    fun toggle(packageName: String) {
        val inScope = packageName in _state.value.scope
        if (inScope) removeScope(listOf(packageName)) else addScope(listOf(packageName))
    }

    /**
     * 加载已安装应用（可勾选的全集）。
     *
     * 需要 `QUERY_ALL_PACKAGES` 权限（已在 Manifest 声明），
     * 否则 Android 11+ 只能看到十几个包。
     *
     * 过滤：去掉自己、去掉没有启动入口的（无 launcher intent 的通常是
     * 系统组件，勾了没意义），保留系统应用但标记出来。
     */
    fun loadInstalledApps(context: Context) {
        runCatching {
            val pm = context.packageManager
            val self = context.packageName
            val launchable = pm.getInstalledApplications(PackageManager.GET_META_DATA)
                .asSequence()
                .filter { it.packageName != self }
                .filter { pm.getLaunchIntentForPackage(it.packageName) != null }
                .map {
                    InstalledApp(
                        packageName = it.packageName,
                        label = runCatching {
                            pm.getApplicationLabel(it).toString()
                        }.getOrDefault(it.packageName),
                        isSystem = (it.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                    )
                }
                .sortedBy { it.label.lowercase() }
                .toList()

            _state.value = _state.value.copy(installedApps = launchable)
            Log.i(TAG, "已加载 ${launchable.size} 个可启动应用")
        }.onFailure {
            Log.e(TAG, "加载应用列表失败", it)
            _state.value = _state.value.copy(lastError = "加载应用列表失败：${it.message}")
        }
    }
}