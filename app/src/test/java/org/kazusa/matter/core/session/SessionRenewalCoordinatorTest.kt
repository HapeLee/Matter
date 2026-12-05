package org.kazusa.matter.core.session

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 续期握手点的时序约束：一次只跑一个、超时必须放行、放弃要立刻醒来。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionRenewalCoordinatorTest {

    @Test
    fun `抓到 Cookie 后唤醒等待者`() = runTest {
        val coordinator = SessionRenewalCoordinator(timeoutMillis = 5_000)
        val waiting = async { coordinator.awaitRenewal() }
        runCurrent()
        assertTrue(coordinator.renewing.value)

        coordinator.deliver("SUB=abc; SUBP=def")
        assertEquals("SUB=abc; SUBP=def", waiting.await())
        assertFalse(coordinator.renewing.value)
    }

    @Test
    fun `超时返回 null 且不残留等待态`() = runTest {
        val coordinator = SessionRenewalCoordinator(timeoutMillis = 1_000)
        val waiting = async { coordinator.awaitRenewal() }
        runCurrent()

        advanceTimeBy(1_100)
        assertNull(waiting.await())
        assertFalse(coordinator.renewing.value)
    }

    @Test
    fun `并发第二次直接放弃`() = runTest {
        val coordinator = SessionRenewalCoordinator(timeoutMillis = 5_000)
        val first = async { coordinator.awaitRenewal() }
        runCurrent()

        // 不再排队：续期是尽力而为，重复请求只会多开一个 WebView
        assertNull(coordinator.awaitRenewal())

        coordinator.deliver("SUB=abc")
        assertEquals("SUB=abc", first.await())
    }

    @Test
    fun `主动取消立刻放行`() = runTest {
        val coordinator = SessionRenewalCoordinator(timeoutMillis = 5_000)
        val waiting = async { coordinator.awaitRenewal() }
        runCurrent()

        coordinator.cancel()
        assertNull(waiting.await())
        assertFalse(coordinator.renewing.value)
    }

    @Test
    fun `空白 Cookie 不算交付`() = runTest {
        val coordinator = SessionRenewalCoordinator(timeoutMillis = 1_000)
        val waiting = async { coordinator.awaitRenewal() }
        runCurrent()

        coordinator.deliver("   ")
        advanceTimeBy(1_100)
        assertNull(waiting.await())
    }
}
