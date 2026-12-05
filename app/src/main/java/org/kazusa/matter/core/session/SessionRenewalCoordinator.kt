package org.kazusa.matter.core.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 「静默续期」的跨层握手点。
 *
 * 数据层不能自己开 WebView，UI 层也不该知道续期什么时候该发生，所以这里只做一个
 * 极薄的会合点：
 *
 * - [AuthRepository][org.kazusa.matter.data.repository.AuthRepository] 调 [awaitRenewal] 挂起等待；
 * - 导航根把 [renewing] 当开关，渲染一个不可见的 WebView 去走 passport SSO；
 * - WebView 抓到期盼的 Cookie 后调 [deliver] 唤醒等待者。
 *
 * 为什么需要它：微博网页会话的有效期（`ALF`）是 30 天且**不会**因为发请求而顺延，
 * 而实际用起来一周左右就会掉。参考实现（One）不依赖 Cookie 寿命，它拿着 `gsid`
 * 每 6 小时重新换一次 Cookie；Matter 只有网页 Cookie，等价手段就是隔几天重走一次
 * SSO —— 只要 passport 的会话还在，就能无感换到一份带新 `ALF` 的 Cookie。
 */
class SessionRenewalCoordinator(
    /** 单次续期的等待上限：SSO 跳转通常 3~8 秒，超过这个值就当这次没戏。 */
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MS
) {

    private val lock = Any()

    /** 当前正在等待的那次续期；同一时刻只允许一个。 */
    private var pending: CompletableDeferred<String?>? = null

    private val _renewing = MutableStateFlow(false)

    /** 为 true 时 UI 需要挂载续期 WebView。 */
    val renewing: StateFlow<Boolean> = _renewing.asStateFlow()

    /**
     * 挂起等待一份新 Cookie。
     *
     * @return 抓到的新 Cookie 池；超时、被取消、或已有另一次续期在进行时返回 null。
     *   返回 null 一律按「这次续期没成功」处理，调用方不得据此判定会话失效。
     */
    suspend fun awaitRenewal(): String? {
        val deferred = synchronized(lock) {
            // 并发调用不加队列：续期是尽力而为，第二次直接放弃即可
            if (pending != null) return null
            CompletableDeferred<String?>().also { pending = it }
        }
        _renewing.value = true
        return try {
            withTimeoutOrNull(timeoutMillis) { deferred.await() }
        } finally {
            synchronized(lock) {
                if (pending === deferred) pending = null
            }
            _renewing.value = false
        }
    }

    /** WebView 抓到 Cookie 后调用；没有等待者时静默丢弃。 */
    fun deliver(cookiePool: String) {
        if (cookiePool.isBlank()) return
        val target = synchronized(lock) { pending } ?: return
        target.complete(cookiePool.trim())
    }

    /** 主动放弃（例如用户切到登录页）；等待者会立刻收到 null。 */
    fun cancel() {
        val target = synchronized(lock) { pending } ?: return
        target.complete(null)
    }

    private companion object {
        const val DEFAULT_TIMEOUT_MS = 25_000L
    }
}
