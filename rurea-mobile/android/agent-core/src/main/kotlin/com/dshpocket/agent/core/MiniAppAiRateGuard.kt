package com.dshpocket.agent.core

/**
 * Pure-JVM concurrency, sliding-window rate fuse, and manual-gesture guard for
 * Mini App `askAI` calls. Applies even in `FULL` mode so a buggy loop inside a
 * mini app can never burn through a user's API quota.
 */
class MiniAppAiRateGuard(
    private val clock: () -> Long = System::currentTimeMillis,
    val windowMs: Long = WINDOW_MS,
    val maxCallsPerWindow: Int = MAX_CALLS_PER_WINDOW,
    val manualTouchWindowMs: Long = MANUAL_TOUCH_WINDOW_MS,
) {
    companion object {
        const val WINDOW_MS = 60_000L
        const val MAX_CALLS_PER_WINDOW = 10
        const val MANUAL_TOUCH_WINDOW_MS = 8_000L
        const val MAX_MEDIA_IDS = 4
    }

    data class Lease(val appId: String, internal val token: Any)

    sealed interface AcquireResult {
        data class Acquired(val lease: Lease) : AcquireResult
        data class Denied(val code: String, val message: String, val retryAfterMs: Long = 0L) : AcquireResult
    }

    private val inFlight = mutableMapOf<String, Any>()
    private val history = mutableMapOf<String, ArrayDeque<Long>>()

    fun hasRecentUserTouch(lastTouchMs: Long, nowMs: Long = clock()): Boolean {
        if (lastTouchMs <= 0L) return false
        val delta = nowMs - lastTouchMs
        return delta in 0L..manualTouchWindowMs
    }

    @Synchronized
    fun tryAcquire(
        appId: String,
        mode: MiniAppAiMode,
        lastTouchMs: Long,
        skipGestureCheck: Boolean = false,
    ): AcquireResult {
        val safeId = MiniAppStore.id(appId)
        val now = clock()
        if (safeId in inFlight) {
            return AcquireResult.Denied(
                code = "BUSY",
                message = "流云正在处理上一条请求，请等待完成后再试",
            )
        }
        if (mode == MiniAppAiMode.MANUAL && !skipGestureCheck && !hasRecentUserTouch(lastTouchMs, now)) {
            return AcquireResult.Denied(
                code = "USER_GESTURE_REQUIRED",
                message = "当前为手动点击触发模式，请点击小工具界面按钮后再调用流云",
            )
        }
        val timestamps = history.getOrPut(safeId) { ArrayDeque() }
        pruneLocked(timestamps, now)
        if (timestamps.size >= maxCallsPerWindow) {
            val oldest = timestamps.first()
            val retryAfter = (oldest + windowMs - now).coerceAtLeast(1L)
            return AcquireResult.Denied(
                code = "RATE_LIMITED",
                message = "调用过于频繁，已触发防死循环熔断保护，请稍后再试",
                retryAfterMs = retryAfter,
            )
        }
        timestamps.addLast(now)
        val token = Any()
        inFlight[safeId] = token
        return AcquireResult.Acquired(Lease(safeId, token))
    }

    @Synchronized
    fun release(lease: Lease) {
        if (inFlight[lease.appId] === lease.token) {
            inFlight.remove(lease.appId)
        }
    }

    @Synchronized
    fun remainingInWindow(appId: String): Int {
        val safeId = MiniAppStore.id(appId)
        val timestamps = history[safeId] ?: return maxCallsPerWindow
        pruneLocked(timestamps, clock())
        return (maxCallsPerWindow - timestamps.size).coerceAtLeast(0)
    }

    @Synchronized
    fun clearApp(appId: String) {
        val safeId = MiniAppStore.id(appId)
        inFlight.remove(safeId)
        history.remove(safeId)
    }

    private fun pruneLocked(timestamps: ArrayDeque<Long>, now: Long) {
        val cutoff = now - windowMs
        while (timestamps.isNotEmpty() && timestamps.first() <= cutoff) {
            timestamps.removeFirst()
        }
    }
}
