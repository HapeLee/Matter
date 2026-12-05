package org.kazusa.matter.data.repository

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「该不该续期」的边界。
 *
 * 口径：
 * - 从未成功过（老版本升级上来）就算该续期，第一次启动就把旧凭据换掉；
 * - 失败后先退避 6 小时，否则 SSO 真失效时每次切前台都会挂一次隐藏 WebView；
 * - 系统时间回拨不能判定为到期，避免反复触发。
 */
class SessionRenewalPolicyTest {

    private val interval = 3L * 24 * 60 * 60 * 1000
    private val retry = 6L * 60 * 60 * 1000
    private val now = 1_800_000_000_000L

    private fun due(lastRenewedAt: Long?, lastFailedAt: Long? = null): Boolean =
        isRenewalDue(
            lastRenewedAt = lastRenewedAt,
            lastFailedAt = lastFailedAt,
            now = now,
            intervalMs = interval,
            retryIntervalMs = retry
        )

    @Test
    fun `从未续期过就算到期`() {
        assertTrue(due(lastRenewedAt = null))
    }

    @Test
    fun `间隔内不续期`() {
        assertFalse(due(lastRenewedAt = now - interval + 1))
    }

    @Test
    fun `刚好到间隔就续期`() {
        assertTrue(due(lastRenewedAt = now - interval))
    }

    @Test
    fun `失败后退避期内不重试`() {
        assertFalse(
            due(
                lastRenewedAt = now - interval - 1,
                lastFailedAt = now - retry + 1
            )
        )
    }

    @Test
    fun `退避期过后可以重试`() {
        assertTrue(
            due(
                lastRenewedAt = now - interval - 1,
                lastFailedAt = now - retry
            )
        )
    }

    @Test
    fun `时间回拨不视为到期`() {
        assertFalse(due(lastRenewedAt = now + 60_000))
        assertFalse(due(lastRenewedAt = null, lastFailedAt = now + 60_000))
    }

    @Test
    fun `ALF 剩余不多时无条件续期`() {
        // 对应参考实现里「cookie 的 expire 已到就立刻刷新」
        assertTrue(isRenewalUrgent(daysRemaining = 0, marginDays = 3))
        assertTrue(isRenewalUrgent(daysRemaining = 3, marginDays = 3))
        assertFalse(isRenewalUrgent(daysRemaining = 4, marginDays = 3))
        // 没有 ALF 的老会话不能凭它反复触发，交给间隔规则
        assertFalse(isRenewalUrgent(daysRemaining = null, marginDays = 3))
        // 已过期（负数）当然要续
        assertTrue(isRenewalUrgent(daysRemaining = -1, marginDays = 3))
    }

    @Test
    fun `ALF 没往后推视为空转`() {
        // 同一个值或更小：SSO 只是把旧 Cookie 原样回吐
        assertFalse(isAlfExtended(currentExpiry = 1_000L, renewedExpiry = 1_000L))
        assertFalse(isAlfExtended(currentExpiry = 1_000L, renewedExpiry = 999L))
        assertTrue(isAlfExtended(currentExpiry = 1_000L, renewedExpiry = 1_001L))
        // 任一侧缺失都不阻塞：老会话可能没有 ALF，WebView 也可能没带过来
        assertTrue(isAlfExtended(currentExpiry = null, renewedExpiry = 1_000L))
        assertTrue(isAlfExtended(currentExpiry = 1_000L, renewedExpiry = null))
    }
}
