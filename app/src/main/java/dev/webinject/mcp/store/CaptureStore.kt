package dev.webinject.mcp.store

import dev.webinject.mcp.model.CaptureSource
import dev.webinject.mcp.model.CaptureStats
import dev.webinject.mcp.model.CapturedRequest

/**
 * 抓包数据仓库（进程内单例）。
 *
 * ## 为什么用内存环形缓冲 + 可选落盘，而不是直接写数据库
 *
 * 抓包的特点是**写多读少、旧数据价值低**。一条请求从发出到被读取，
 * 通常只关心最近几分钟的。用 SQLite 会带来两个实际问题：
 *
 * 1. 写入在 WebView 的 UI 线程回调里发生，事务开销会直接卡住页面渲染；
 * 2. 数据库文件在模块进程与抓包进程之间**不能同时打开**（SQLite 的锁），
 *    而我们的数据恰恰跨进程产生、跨进程消费。
 *
 * 所以策略是：**内存为主（环形缓冲），落盘为副本（append-only JSONL）**。
 * MCP 读内存（实时），导出功能读落盘文件（完整）。
 *
 * ## 线程安全
 *
 * WebView 的回调可能来自任意线程，MCP 的 HTTP 线程也会读。
 * 所有读写都用 [lock] 保护；`@Volatile` 不足以保证 List 的一致性。
 */
object CaptureStore {

    private val lock = Any()

    /** 环形缓冲。用 ArrayDeque，两端操作都是 O(1)。 */
    private val records = ArrayDeque<CapturedRequest>()

    /** 自增 id，用于 MCP 游标「给我 id > N 的记录」。 */
    private var nextId: Long = 1L

    /** 内存保留上限，可由设置页调整。 */
    @Volatile
    var maxRecords: Int = 2000

    /** 落盘目录；null 表示不落盘。 */
    @Volatile
    var saveDir: String? = null

    /** 落盘失败时的最近一次原因，给 UI 显示。 */
    @Volatile
    var lastSaveError: String? = null

    /**
     * 存入一条记录。
     *
     * @return 分配好的 id。
     *
     * 同时做三件事：分配 id、入环形缓冲、异步落盘。
     * 落盘在独立线程做，**不能**在 WebView 回调线程里做磁盘 IO。
     */
    fun add(req: CapturedRequest): Long {
        val assigned: CapturedRequest
        val dropped: CapturedRequest?
        synchronized(lock) {
            val id = nextId++
            assigned = req.copy(id = id)
            records.addLast(assigned)
            dropped = if (records.size > maxRecords) records.removeFirst() else null
        }
        // 落盘放在锁外：磁盘慢，不能占着锁。
        CaptureSink.append(assigned)
        // dropped 目前不单独处理：落盘文件保留全量，内存只保留最近的。
        // 保留这个变量是为了将来做「内存溢出告警」时有用。
        @Suppress("UNUSED_EXPRESSION")
        dropped
        return assigned.id
    }

    /** 批量取（MCP 用）。 */
    fun snapshot(): List<CapturedRequest> = synchronized(lock) { records.toList() }

    /**
     * 增量取：返回 id > [afterId] 的记录。
     *
     * MCP 的 AI 客户端通常这样用：记住上次拿到的最大 id，
     * 下次只要新的。这样避免每次拉全量。
     */
    fun since(afterId: Long, limit: Int = 200): List<CapturedRequest> = synchronized(lock) {
        records.asSequence()
            .filter { it.id > afterId }
            .take(limit)
            .toList()
    }

    /** 按条件过滤（MCP 的 `capture_search` 用）。 */
    fun search(
        urlContains: String? = null,
        method: String? = null,
        minStatus: Int? = null,
        maxStatus: Int? = null,
        pageUrlContains: String? = null,
        packageName: String? = null,
        onlyErrors: Boolean = false,
        limit: Int = 100,
    ): List<CapturedRequest> = synchronized(lock) {
        records.asSequence()
            .filter { r ->
                (urlContains == null || r.url.contains(urlContains, ignoreCase = true)) &&
                    (method == null || r.method.equals(method, ignoreCase = true)) &&
                    (minStatus == null || (r.status ?: 0) >= minStatus) &&
                    (maxStatus == null || (r.status ?: 999) <= maxStatus) &&
                    (pageUrlContains == null ||
                        r.pageUrl.contains(pageUrlContains, ignoreCase = true)) &&
                    (packageName == null || r.packageName == packageName) &&
                    (!onlyErrors || r.error != null || (r.status ?: 0) >= 400)
            }
            .take(limit)
            .toList()
    }

    /** 取一条完整记录（MCP 的 `capture_detail` 用）。 */
    fun byId(id: Long): CapturedRequest? = synchronized(lock) {
        records.firstOrNull { it.id == id }
    }

    fun clear() {
        synchronized(lock) { records.clear() }
    }

    fun stats(): CaptureStats = synchronized(lock) {
        if (records.isEmpty()) return@synchronized CaptureStats()
        val bySource = records.groupingBy { it.source.name }.eachCount()
        val byMethod = records.groupingBy { it.method }.eachCount()
        val byStatus = records.groupingBy {
            val s = it.status ?: return@groupingBy "none"
            "${s / 100}xx"
        }.eachCount()
        val byPkg = records.groupingBy { it.packageName }.eachCount()
        CaptureStats(
            total = records.size,
            bySource = bySource,
            byMethod = byMethod,
            byStatusClass = byStatus,
            byPackage = byPkg,
            oldestTimestamp = records.firstOrNull()?.timestamp,
            newestTimestamp = records.lastOrNull()?.timestamp,
            totalBodyBytes = records.sumOf { (it.responseBody?.length ?: 0).toLong() },
        )
    }

    /** 给 UI 用：最近 N 条，新的在前。 */
    fun recent(limit: Int = 100): List<CapturedRequest> = synchronized(lock) {
        records.asReversed().take(limit)
    }

    /** 来源过滤（抓包页的筛选器用）。 */
    fun filterSource(source: CaptureSource?): List<CapturedRequest> = synchronized(lock) {
        if (source == null) records.toList()
        else records.filter { it.source == source }
    }
}