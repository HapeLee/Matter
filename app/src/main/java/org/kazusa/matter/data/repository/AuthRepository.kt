package org.kazusa.matter.data.repository

import org.kazusa.matter.core.datastore.AuthPreferences
import org.kazusa.matter.core.datastore.LastSessionExpiry
import org.kazusa.matter.core.datastore.UserSession
import org.kazusa.matter.core.network.ApiResult
import org.kazusa.matter.core.network.CredentialAudit
import org.kazusa.matter.core.network.WeiboApiService
import org.kazusa.matter.core.session.SessionExpiryReason
import org.kazusa.matter.core.session.SessionRenewalCoordinator
import org.kazusa.matter.core.session.WebSessionCookieStore
import org.kazusa.matter.data.model.WeiboUserDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull

/** 会话探活结果：只有 [SessionProbe.EXPIRED] 表示服务端明确判定凭据失效。 */
enum class SessionProbe { SKIP, VALID, EXPIRED, NETWORK_ERROR }

class AuthRepository(
    private val authPreferences: AuthPreferences,
    private val apiService: WeiboApiService,
    private val webCookieStore: WebSessionCookieStore,
    /** 探活首次被判失效后的复核间隔；测试注入 0，避免真实等待。 */
    private val probeConfirmDelayMs: Long = PROBE_CONFIRM_DELAY_MS,
    /** 静默续期的跨层握手点；DI 注入同一个单例，默认值只用于测试构造。 */
    private val renewalCoordinator: SessionRenewalCoordinator = SessionRenewalCoordinator(),
    /** 两次静默续期的最小间隔。 */
    private val renewalIntervalMs: Long = RENEWAL_INTERVAL_MS,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {

    /** 同一时刻只跑一次续期；重复进入前台不该叠加多个 WebView。 */
    private val renewalGuard = java.util.concurrent.atomic.AtomicBoolean(false)

    val sessionFlow: Flow<UserSession> = authPreferences.sessionFlow
    val isOnboardingCompletedFlow: Flow<Boolean> = authPreferences.isOnboardingCompletedFlow
    val lastGroupFlow: Flow<Pair<String?, String?>> = authPreferences.lastGroupFlow

    suspend fun saveSelectedGroup(gid: String?, groupName: String?) {
        authPreferences.saveSelectedGroup(gid, groupName)
    }

    suspend fun completeOnboarding() {
        authPreferences.setOnboardingCompleted()
    }

    /**
     * 解析完整的Cookie字符串（如包含 SUB, SUBP, _T_WM 等）
     */
    fun parseCookie(cookieString: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        cookieString.split(";").forEach { item ->
            val parts = item.trim().split("=")
            if (parts.size >= 2) {
                val key = parts[0].trim()
                val value = parts.subList(1, parts.size).joinToString("=").trim()
                map[key] = value
            }
        }
        return map
    }

    /**
     * 通过Cookie或Token进行登录并拉取用户信息校验
     */
    suspend fun loginWithCookie(cookieString: String): ApiResult<UserSession> {
        // 多域 Cookie 池先按「首个非空值生效」去重：不处理的话两个账号的 SUB 会同头
        // 发送，服务端按第一个取值，验证与保存的就可能是两个不同的账号。
        // 验证（verifyConfig）与保存（saveSession）必须用同一份去重结果。
        val formattedCookie = AuthCookieSanitizer.canonicalize(cookieString)
        val cookies = parseCookie(formattedCookie)
        val sub = cookies["SUB"].orEmpty()
        val subp = cookies["SUBP"].orEmpty()

        return when (val result = apiService.verifyConfig(formattedCookie)) {
            is ApiResult.Success -> {
                val config = result.data
                val configUser = config.data?.user
                val uid = configUser?.id?.toString() ?: config.data?.uid.orEmpty().ifBlank { cookies["uid"].orEmpty() }

                // 重要：m.weibo.cn/api/config 只返回 login/uid/st/user_token，不含任何用户资料，
                // 所以必须再按 uid 请求一次资料接口，才能拿到昵称、头像与个性签名。
                val profile = fetchProfileSafely(uid, formattedCookie)

                val screenName = profile?.screenName?.ifBlank { null }
                    ?: configUser?.screenName?.ifBlank { null }
                    ?: "微博用户"
                val avatarUrl = profile?.avatarHd ?: profile?.avatarLarge ?: profile?.profileImageUrl
                    ?: configUser?.avatarHd ?: configUser?.avatarLarge ?: configUser?.profileImageUrl
                    ?: ""
                val description = profile?.description.orEmpty()
                val followersCount = profile?.followersCount.orEmpty()
                    .ifBlank { configUser?.followersCount.orEmpty() }
                val friendsCount = profile?.friendsCount.orEmpty()
                    .ifBlank { profile?.followCount.orEmpty() }
                    .ifBlank { configUser?.friendsCount.orEmpty().ifBlank { configUser?.followCount.orEmpty() } }
                val statusesCount = profile?.statusesCount.orEmpty()
                    .ifBlank { configUser?.statusesCount.orEmpty() }

                authPreferences.saveSession(
                    uid = uid,
                    sub = sub,
                    subp = subp,
                    rawCookie = formattedCookie,
                    screenName = screenName,
                    avatarUrl = avatarUrl,
                    description = description,
                    followersCount = followersCount,
                    friendsCount = friendsCount,
                    statusesCount = statusesCount
                )
                ApiResult.Success(
                    UserSession(
                        uid = uid,
                        sub = sub,
                        subp = subp,
                        rawCookie = formattedCookie,
                        screenName = screenName,
                        avatarUrl = avatarUrl,
                        description = description,
                        followersCount = followersCount,
                        friendsCount = friendsCount,
                        statusesCount = statusesCount,
                        isLoggedIn = true
                    )
                )
            }
            is ApiResult.Error -> {
                ApiResult.Error(code = result.code, message = result.message)
            }
            ApiResult.Loading -> ApiResult.Loading
        }
    }

    /**
     * 拉取并刷新本地缓存的当前用户资料（昵称 / 头像 / 个性签名）。
     *
     * 之所以需要它：`m.weibo.cn/api/config` 只返回 `login/uid/st/user_token`，
     * 不含 `user` 字段，导致登录时昵称只能回退成「微博用户」、头像为空。
     * 进入个人中心时调用本方法即可自愈（也能兼容历史版本遗留的旧缓存）。
     *
     * @return 刷新后的会话；未登录、游客模式或资料请求失败时返回 null。
     */
    suspend fun refreshProfile(): UserSession? {
        val current = authPreferences.sessionFlow.firstOrNull() ?: return null
        if (current.uid.isBlank() || current.uid == "guest") return null

        val profile = fetchProfileSafely(current.uid, current.cookieHeader) ?: return null

        val screenName = profile.screenName.ifBlank { current.screenName }
        val avatarUrl = profile.avatarHd ?: profile.avatarLarge ?: profile.profileImageUrl ?: current.avatarUrl
        val description = profile.description.orEmpty()
        val followersCount = profile.followersCount.ifBlank { current.followersCount }
        val friendsCount = profile.friendsCount.ifBlank { profile.followCount }
            .ifBlank { current.friendsCount }
        val statusesCount = profile.statusesCount.ifBlank { current.statusesCount }

        authPreferences.updateProfile(
            screenName = screenName,
            avatarUrl = avatarUrl,
            description = description,
            followersCount = followersCount,
            friendsCount = friendsCount,
            statusesCount = statusesCount
        )
        return current.copy(
            screenName = screenName,
            avatarUrl = avatarUrl,
            description = description,
            followersCount = followersCount,
            friendsCount = friendsCount,
            statusesCount = statusesCount
        )
    }

    /**
     * 按 uid 请求博主资料，失败或只拿到占位数据时返回 null。
     * `getUserProfile` 在完全取不到资料时会返回「博主 xxx」占位对象，这里需要剔除，
     * 避免把占位昵称写进本地会话。
     */
    private suspend fun fetchProfileSafely(uid: String, cookie: String): WeiboUserDto? {
        if (uid.isBlank() || uid == "guest") return null
        val profile = when (val res = apiService.getUserProfile(uid, cookie)) {
            is ApiResult.Success -> res.data
            else -> return null
        }
        if (profile.screenName.isBlank() || profile.screenName.startsWith("博主 ")) return null
        return profile
    }

    suspend fun saveGuestSession() {
        authPreferences.saveSession(
            uid = "guest",
            sub = "",
            subp = "",
            rawCookie = "",
            screenName = "访客体验用户"
        )
    }

    /**
     * 静默续期：借用 WebView 里仍有效的 passport 会话，重新换一份带新 `ALF` 的 Cookie。
     *
     * 背景（docs/credential-expiry-research.md §10）：微博网页登录态 `ALF` 是 30 天硬过期，
     * 且**不会**因为客户端发请求而顺延；实际使用中一周左右就会掉。参考实现（One）不依赖
     * Cookie 寿命——它拿 `gsid` 每 6 小时换一次 Cookie。Matter 只有网页 Cookie，等价手段
     * 就是隔几天重走一次 `passport.weibo.com/sso/signin`。
     *
     * 触发条件：距上次拿到全新凭据 ≥ [renewalIntervalMs]（或从未记录过）。
     * 传 `force = true` 可跳过间隔判断（手动触发）。
     *
     * 安全约束：
     * - 新 Cookie 必须能通过 `/api/config`，且解析出的 uid 与当前会话一致，否则丢弃；
     * - 续期失败**不改变**任何本地状态，更不会判失效——它只是「这次没换成」。
     *
     * @return 是否真的换到了新凭据。
     */
    suspend fun renewSessionIfDue(force: Boolean = false): Boolean {
        val current = authPreferences.sessionFlow.firstOrNull() ?: return false
        if (!current.isLoggedIn || current.uid.isBlank() || current.uid == "guest") return false
        val now = clock()
        // 到期前兜底：服务端给的 ALF 只剩几天时，不管间隔到没到都换一次。
        // 这一条对应参考实现里「cookie 的 expire 已过就立刻刷新」的判断，
        // 防止间隔计时与实际有效期错位（例如手动导入的旧凭据）。
        val expiringSoon = isRenewalUrgent(
            daysRemaining = current.sessionDaysRemaining(now / 1000),
            marginDays = RENEWAL_EXPIRY_MARGIN_DAYS
        )
        val due = force || expiringSoon || isRenewalDue(
            lastRenewedAt = authPreferences.lastSessionRenewedAt(),
            lastFailedAt = authPreferences.lastSessionRenewalFailedAt(),
            now = now,
            intervalMs = renewalIntervalMs,
            retryIntervalMs = RENEWAL_RETRY_INTERVAL_MS
        )
        if (!due) return false
        if (!renewalGuard.compareAndSet(false, true)) return false

        val renewed = try {
            performRenewal(current, now)
        } finally {
            renewalGuard.set(false)
        }
        if (!renewed) {
            // 失败也记一笔：SSO 确实失效时，不该每次启动都再挂 25 秒的隐藏 WebView
            authPreferences.markSessionRenewalFailed(clock())
        }
        return renewed
    }

    /** 续期主体；任何失败路径都只返回 false，不触碰本地会话。 */
    private suspend fun performRenewal(current: UserSession, now: Long): Boolean {
        try {
            CredentialAudit.log("renew_start")
            val pool = renewalCoordinator.awaitRenewal()
            if (pool.isNullOrBlank()) {
                // 超时或没有 WebView：常见于 SSO 会话本身也过期了
                CredentialAudit.log("renew_skipped", "reason" to "no_cookie")
                return false
            }
            val canonical = AuthCookieSanitizer.canonicalize(pool)
            val cookies = parseCookie(canonical)
            val sub = cookies["SUB"].orEmpty()
            if (sub.isBlank()) {
                CredentialAudit.log("renew_skipped", "reason" to "no_sub")
                return false
            }
            // SSO 可能只是把同一份 Cookie 原样回吐（例如根本没走到换发）。ALF 没往后推
            // 就说明这次续期是空转：既不能当成成功（否则 3 天内不再试），也不必当失败重试。
            val renewedExpiry = cookies["ALF"]?.toLongOrNull()
            if (!isAlfExtended(current.sessionExpiresAt, renewedExpiry)) {
                CredentialAudit.log(
                    "renew_skipped",
                    "reason" to "alf_not_extended",
                    "current" to current.sessionExpiresAt,
                    "renewed" to renewedExpiry
                )
                return false
            }
            when (val verified = apiService.verifyConfig(canonical)) {
                is ApiResult.Success -> {
                    val configData = verified.data.data
                    val verifiedUid = configData?.user?.id?.toString().orEmpty()
                        .ifBlank { configData?.uid.orEmpty() }
                    if (verifiedUid.isNotBlank() && verifiedUid != current.uid) {
                        // 续期窗口里换了账号：绝不能把另一个账号的凭据写进当前会话
                        CredentialAudit.log("renew_rejected", "reason" to "uid_mismatch")
                        return false
                    }
                    val changed = authPreferences.saveRenewedCredentials(
                        expectedUid = current.uid,
                        sub = sub,
                        subp = cookies["SUBP"].orEmpty(),
                        rawCookie = canonical,
                        renewedAt = now
                    )
                    if (!changed) {
                        // 整串 Cookie 与本地完全一致：SSO 没有换发，这次等于空转
                        CredentialAudit.log("renew_skipped", "reason" to "no_change")
                        return false
                    }
                    CredentialAudit.log("renew_ok")
                    return true
                }

                is ApiResult.Error -> {
                    CredentialAudit.log(
                        "renew_failed",
                        "code" to verified.code,
                        "message" to verified.message
                    )
                    return false
                }

                ApiResult.Loading -> return false
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            CredentialAudit.log("renew_failed", "reason" to e.javaClass.simpleName)
            return false
        }
    }

    /**
     * 会话探活：冷启动 / 回前台时用 /api/config 验证一次登录凭据。
     *
     * 三条保守规则，目的都是「宁可保持现状，也不要误判」：
     * 1. 本地凭据读不出来（解密瞬时失败 / 字段缺失）时**直接跳过**。空 Cookie 打
     *    `/api/config` 必然得到 `login=false`，那是本地读取失败的后果，不是服务端的结论。
     * 2. 单次 401 不算数，隔 [probeConfirmDelayMs] 再复核一次，两次都判未登录才算失效。
     *    风控、限流、灰度降级都会让这个接口返回 `login=false`。
     * 3. 复核期间会话被换掉（uid 变化）就以新会话为准，直接放弃本次判断。
     */
    suspend fun probeSession(): SessionProbe {
        val current = authPreferences.sessionFlow.firstOrNull()
            ?: return SessionProbe.SKIP
        if (!current.isLoggedIn || current.uid.isBlank() || current.uid == "guest") {
            return SessionProbe.SKIP
        }
        val cookie = current.cookieHeader
        if (cookie.isBlank()) return SessionProbe.SKIP

        val first = verifySession(cookie)
        if (first != SessionProbe.EXPIRED) {
            CredentialAudit.log("probe", "result" to first)
            return first
        }

        delay(probeConfirmDelayMs)
        val retry = authPreferences.sessionFlow.firstOrNull() ?: return SessionProbe.SKIP
        if (!retry.isLoggedIn || retry.uid != current.uid) {
            CredentialAudit.log("probe", "result" to "ABORT_SESSION_CHANGED")
            return SessionProbe.SKIP
        }
        val retryCookie = retry.cookieHeader
        if (retryCookie.isBlank()) return SessionProbe.SKIP
        val result = if (verifySession(retryCookie) == SessionProbe.EXPIRED) {
            SessionProbe.EXPIRED
        } else {
            // 第一次 401、第二次正常：单次判定会误登出，这条日志就是复核的价值证明
            SessionProbe.VALID
        }
        CredentialAudit.log("probe", "result" to result, "firstWasExpired" to true)
        return result
    }

    private suspend fun verifySession(cookie: String): SessionProbe =
        when (val result = apiService.verifyConfig(cookie)) {
            is ApiResult.Success -> SessionProbe.VALID
            is ApiResult.Error ->
                if (result.code == 401) SessionProbe.EXPIRED else SessionProbe.NETWORK_ERROR
            ApiResult.Loading -> SessionProbe.SKIP
        }

    suspend fun logout() {
        CredentialAudit.log("logout")
        // 正在跑的续期必须立刻停：它写回的是刚被用户放弃的那份凭据
        renewalCoordinator.cancel()
        authPreferences.clearSession()
        // 登录 WebView 的 Cookie 库里同样躺着 SUB/SUBP；不清掉的话下次进登录页
        // 会自动抓回旧凭据登回原账号。清理失败也不能阻断本地登出。
        runCatching { webCookieStore.clearAll() }
    }

    /**
     * 服务端判定会话失效（`-100` / 探活连续未通过）。
     *
     * **与 [logout] 的关键区别：不删凭据。** 判定依据只是一次响应，而风控、限流、
     * 游客凭据降级、解密瞬时失败都会给出同样的信号。把「疑似过期」当成「确定作废」，
     * 代价是用户重新走一遍网页授权（含人机验证），而且密文删掉后无法恢复。
     *
     * 保留密文后：重新登录成功会整体覆盖；若这次只是误判，凭据下次仍然可用。
     */
    suspend fun suspendSession(reason: SessionExpiryReason) {
        CredentialAudit.log("session_suspended", "reason" to reason.name)
        authPreferences.markSessionInvalid(reason)
    }

    /** 上一次自动失效的原因与时间；主动登出后为空。 */
    val lastSessionExpiryFlow: Flow<LastSessionExpiry?> = authPreferences.lastSessionExpiryFlow

    private companion object {
        /** 复核间隔：够短以免拖慢启动，够长以让风控 / 限流的瞬态窗口过去。 */
        const val PROBE_CONFIRM_DELAY_MS = 3_000L

        /**
         * 静默续期间隔。
         *
         * 取 3 天：微博网页会话实测「一周左右掉」，3 天一次能在掉之前换到新凭据；
         * 又不会每次启动都开 WebView（续期要加载 passport 页面，约几秒）。
         * 参考实现 One 是 6 小时一次，那是原生登录接口，成本比 WebView 低得多。
         */
        const val RENEWAL_INTERVAL_MS = 3L * 24 * 60 * 60 * 1000

        /** 续期失败后的退避：6 小时内不再重试，避免每次切前台都挂一次 WebView。 */
        const val RENEWAL_RETRY_INTERVAL_MS = 6L * 60 * 60 * 1000

        /** `ALF` 剩余 ≤ 3 天时无条件续期（到期前兜底）。 */
        const val RENEWAL_EXPIRY_MARGIN_DAYS = 3L
    }
}

/**
 * 是否需要续期。
 *
 * - 从未成功续期过（老版本升级上来）也算需要，好让第一次启动就把旧凭据换掉；
 * - 上次失败后先退避 [retryIntervalMs]：SSO 真的失效时不该每次启动都开 WebView；
 * - 时间回拨一律视为「未到期」，避免系统时钟异常导致反复触发。
 *
 * 抽成顶层函数是为了单测能直接覆盖边界，不必构造整个仓库。
 */
/**
 * 续期是否真的把有效期往后推了。
 *
 * 两边任一缺失（老会话没有 `ALF`、WebView 没拿到）都按「不阻塞」处理，
 * 只有明确「新 `ALF` 不比旧的大」才判定空转。
 */
internal fun isAlfExtended(currentExpiry: Long?, renewedExpiry: Long?): Boolean =
    currentExpiry == null || renewedExpiry == null || renewedExpiry > currentExpiry

/**
 * 是否已经接近硬过期：`ALF` 剩余天数 ≤ [marginDays]。
 *
 * 对应参考实现里「cookie 的 expire 一到就强制刷新」；`ALF` 缺失时返回 false，
 * 交给间隔规则处理（缺 `ALF` 的老会话没有可靠时间轴，不能凭它反复触发）。
 */
internal fun isRenewalUrgent(daysRemaining: Long?, marginDays: Long): Boolean =
    daysRemaining != null && daysRemaining <= marginDays

internal fun isRenewalDue(
    lastRenewedAt: Long?,
    lastFailedAt: Long?,
    now: Long,
    intervalMs: Long,
    retryIntervalMs: Long
): Boolean {
    if (lastFailedAt != null && now - lastFailedAt < retryIntervalMs) return false
    return lastRenewedAt == null || now - lastRenewedAt >= intervalMs
}
