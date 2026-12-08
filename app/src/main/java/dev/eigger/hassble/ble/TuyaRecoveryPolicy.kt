package dev.eigger.hassble.ble

/**
 * Timing rules for automatically recovering a Tuya BLE device when HassBle stops
 * receiving complete DP snapshots. Kept pure so the thresholds can be unit-tested.
 */
internal object TuyaRecoveryPolicy {
    const val CHECK_INTERVAL_MS = 30_000L
    const val MIN_STALE_TIMEOUT_MS = 5 * 60_000L
    private const val MISSED_POLL_INTERVALS = 3L
    private const val MIN_SESSION_TIMEOUT_MS = 60_000L
    private const val CONNECTION_SETUP_GRACE_MS = 30_000L

    /** Require three missed poll intervals, with a five-minute floor. */
    fun staleTimeoutMs(pollIntervalMs: Long): Long {
        val interval = pollIntervalMs.coerceAtLeast(1_000L)
        val tripled = if (interval > Long.MAX_VALUE / MISSED_POLL_INTERVALS) {
            Long.MAX_VALUE
        } else {
            interval * MISSED_POLL_INTERVALS
        }
        return maxOf(MIN_STALE_TIMEOUT_MS, tripled)
    }

    fun isStale(lastReadingMs: Long, nowMs: Long, timeoutMs: Long): Boolean {
        if (lastReadingMs <= 0L || nowMs < lastReadingMs) return false
        return nowMs - lastReadingMs >= timeoutMs.coerceAtLeast(1L)
    }

    /** Advertisement scanning is only needed before the first successful GATT/service session. */
    fun shouldWaitForAdvertisement(hasEstablishedGattSession: Boolean): Boolean =
        !hasEstablishedGattSession

    /**
     * Bounds GATT connect/service discovery, notification setup, DEVICE_INFO/PAIR
     * responses and the DP-report window. A timed-out session is torn down and retried.
     */
    fun sessionTimeoutMs(responseTimeoutMs: Long, reportTimeoutMs: Long): Long {
        val response = responseTimeoutMs.coerceAtLeast(1_000L)
        val report = reportTimeoutMs.coerceAtLeast(1_000L)
        val doubledResponse = if (response > Long.MAX_VALUE / 2L) Long.MAX_VALUE else response * 2L
        val withReport = saturatedAdd(doubledResponse, report)
        val total = saturatedAdd(withReport, CONNECTION_SETUP_GRACE_MS)
        return maxOf(MIN_SESSION_TIMEOUT_MS, total)
    }

    private fun saturatedAdd(a: Long, b: Long): Long =
        if (Long.MAX_VALUE - a < b) Long.MAX_VALUE else a + b
}
