package com.tigercode.evcollector.recovery

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** The rest owner must confirm a usable foreground, rather than trust a startActivity result. */
internal object BaiduRestReopener {
    data class StartResult(val accepted: Boolean, val message: String)
    data class Result(val opened: Boolean, val message: String, val usedShizuku: Boolean = false)

    suspend fun reopen(
        canResume: () -> Boolean,
        screenReady: () -> Boolean,
        mapInForeground: () -> Boolean,
        launchNormally: () -> Unit,
        launchWithShizuku: suspend () -> StartResult,
        awaitMapForeground: suspend () -> Boolean,
    ): Result {
        fun blocked(): Result? = when {
            !canResume() -> Result(false, "轮休恢复已取消")
            !screenReady() -> Result(false, "屏幕已关闭或锁定，亮屏解锁后自动继续")
            else -> null
        }

        currentCoroutineContext().ensureActive()
        blocked()?.let { return it }
        if (mapInForeground()) return Result(true, "已确认百度地图在前台")
        try {
            launchNormally()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // OEM restrictions may throw, or silently accept without bringing the map forward.
        }
        currentCoroutineContext().ensureActive()
        blocked()?.let { return it }
        if (mapInForeground()) return Result(true, "普通启动后已确认百度地图在前台")

        val started = launchWithShizuku()
        currentCoroutineContext().ensureActive()
        blocked()?.let { return it.copy(usedShizuku = true) }
        if (!started.accepted) return Result(false, started.message, usedShizuku = true)
        val visible = awaitMapForeground()
        currentCoroutineContext().ensureActive()
        blocked()?.let { return it.copy(usedShizuku = true) }
        // Recheck after the wait: a stop, lock, or foreground change must not start a new cycle.
        val confirmed = visible && mapInForeground()
        return Result(
            confirmed,
            if (confirmed) "Shizuku 启动后已确认百度地图在前台" else "Shizuku 已请求启动，但尚未确认百度地图前台",
            usedShizuku = true,
        )
    }
}
