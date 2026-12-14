package com.tigercode.evcollector.engine

import com.tigercode.evcollector.core.model.ChargingPileDialogSnapshot
import com.tigercode.evcollector.core.model.NodeSnapshot
import com.tigercode.evcollector.core.model.Rect
import com.tigercode.evcollector.core.model.StationDetail
import com.tigercode.evcollector.core.parser.BaiduChargingPileParser

/** Read and merge a settled screen before scrolling; an already enumerated list needs no swipe. */
internal suspend fun readBaiduPileList(
    summary: StationDetail,
    snapshot: suspend () -> NodeSnapshot?,
    clickAll: (Rect) -> Boolean,
    scrollDown: () -> Boolean,
    waitForUi: suspend (Long) -> Unit,
    checkStop: () -> Unit = {},
    onAllClick: (Int) -> Unit = {},
    onRead: (ChargingPileDialogSnapshot) -> Unit = {},
): ChargingPileDialogSnapshot? {
    var next: NodeSnapshot? = prepareBaiduPileListForReading(snapshot, clickAll, waitForUi, checkStop, onAllClick)
        ?: return null
    var result = ChargingPileDialogSnapshot(expectedTotal =
        listOf(summary.fastTotal, summary.superTotal, summary.slowTotal).mapNotNull { it.toIntOrNull() }.sum())
    var previousScreen = ""
    var unchangedScreens = 0
    for (screen in 0..30) {
        val countBefore = result.piles.size
        var previousFrame: String? = null
        var settled = false
        var screenSignature = ""
        for (poll in 0 until 10) {
            checkStop()
            val fresh = next.also { next = null } ?: snapshot()
            if (fresh != null) {
                if (!BaiduChargingPileParser.isPilePage(fresh)) return result
                if (BaiduChargingPileParser.isEmptyPilePage(fresh)) return result
                val parsed = BaiduChargingPileParser.parse(fresh, summary)
                result = result.copy(
                    // The current All tab is authoritative if equipment counts have changed.
                    expectedTotal = parsed.expectedTotal.takeIf { it > 0 } ?: result.expectedTotal,
                    piles = BaiduChargingPileParser.merge(result.piles, parsed.piles),
                )
                onRead(result)
                if (result.expectedTotal > 0 && result.piles.size == result.expectedTotal) return result
                val unreadVisible = BaiduChargingPileParser.fullyVisibleDeviceIds(fresh) - parsed.piles.map { it.deviceId }.toSet()
                val signature = BaiduChargingPileParser.visibleSignature(fresh) + parsed.piles.toString()
                if (parsed.piles.isNotEmpty() && unreadVisible.isEmpty() && signature == previousFrame) {
                    settled = true
                    screenSignature = signature
                    break
                }
                previousFrame = signature
            } else {
                previousFrame = null
            }
            waitForUi(400L)
        }
        // Never swipe past a screen whose fully visible rows have not been read.
        if (!settled) return result
        unchangedScreens = if (result.piles.size == countBefore && screenSignature == previousScreen) unchangedScreens + 1 else 0
        previousScreen = screenSignature
        if (unchangedScreens >= 2 || screen == 30) return result
        checkStop()
        if (!scrollDown()) return result
        waitForUi(950L)
    }
    return result
}
