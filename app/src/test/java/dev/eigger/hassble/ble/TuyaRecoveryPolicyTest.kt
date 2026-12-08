package dev.eigger.hassble.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TuyaRecoveryPolicyTest {

    @Test
    fun `stale watchdog waits for three poll intervals with a five minute floor`() {
        assertEquals(450_000L, TuyaRecoveryPolicy.staleTimeoutMs(150_000L))
        assertEquals(900_000L, TuyaRecoveryPolicy.staleTimeoutMs(300_000L))
        assertEquals(TuyaRecoveryPolicy.MIN_STALE_TIMEOUT_MS, TuyaRecoveryPolicy.staleTimeoutMs(1_000L))
    }

    @Test
    fun `stale watchdog threshold is inclusive`() {
        val last = 1_000_000L
        val timeout = TuyaRecoveryPolicy.staleTimeoutMs(150_000L)

        assertFalse(TuyaRecoveryPolicy.isStale(last, last + timeout - 1L, timeout))
        assertTrue(TuyaRecoveryPolicy.isStale(last, last + timeout, timeout))
    }

    @Test
    fun `stale watchdog ignores missing or backwards timestamps`() {
        assertFalse(TuyaRecoveryPolicy.isStale(0L, 10_000L, 300_000L))
        assertFalse(TuyaRecoveryPolicy.isStale(20_000L, 10_000L, 300_000L))
    }

    @Test
    fun `a GATT session enables direct retries even when no DP report arrives`() {
        assertTrue(TuyaRecoveryPolicy.shouldWaitForAdvertisement(hasEstablishedGattSession = false))
        assertFalse(TuyaRecoveryPolicy.shouldWaitForAdvertisement(hasEstablishedGattSession = true))
    }

    @Test
    fun `session timeout includes response report and connection setup budgets`() {
        assertEquals(90_000L, TuyaRecoveryPolicy.sessionTimeoutMs(20_000L, 20_000L))
        assertEquals(60_000L, TuyaRecoveryPolicy.sessionTimeoutMs(5_000L, 5_000L))
    }

    @Test
    fun `session timeout saturates instead of overflowing`() {
        assertEquals(
            Long.MAX_VALUE,
            TuyaRecoveryPolicy.sessionTimeoutMs(Long.MAX_VALUE, Long.MAX_VALUE),
        )
        assertEquals(Long.MAX_VALUE, TuyaRecoveryPolicy.staleTimeoutMs(Long.MAX_VALUE))
    }
}
