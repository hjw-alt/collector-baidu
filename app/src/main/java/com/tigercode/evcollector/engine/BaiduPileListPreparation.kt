package com.tigercode.evcollector.engine

import com.tigercode.evcollector.core.model.NodeSnapshot
import com.tigercode.evcollector.core.model.Rect
import com.tigercode.evcollector.core.model.StationDetail
import com.tigercode.evcollector.core.parser.BaiduChargingPileParser

/** The native title appears before the WebView tabs. Never read the default type filter. */
internal suspend fun prepareBaiduPileListForReading(
    snapshot: suspend () -> NodeSnapshot?,
    clickAll: (Rect) -> Boolean,
    waitForUi: suspend (Long) -> Unit,
    checkStop: () -> Unit = {},
    onClick: (Int) -> Unit = {},
): NodeSnapshot? {
    // Wait for the actual tab, rather than treating the native title as a loaded list.
    var ready: NodeSnapshot? = null
    var readySignature: String? = null
    for (poll in 0 until 20) {
        checkStop()
        val fresh = snapshot()
        if (fresh != null) {
            if (!BaiduChargingPileParser.isPilePage(fresh)) return null
            if (BaiduChargingPileParser.isEmptyPilePage(fresh)) return fresh
            if (BaiduChargingPileParser.findAllTab(fresh) != null) {
                val signature = BaiduChargingPileParser.visibleSignature(fresh) + BaiduChargingPileParser.findAllTab(fresh)
                // Do not tap while the page (or a previous type-tab gesture) is still moving.
                if (signature == readySignature) {
                    ready = fresh
                    break
                }
                readySignature = signature
            } else {
                readySignature = null
            }
        } else {
            readySignature = null
        }
        waitForUi(400L)
    }
    if (ready == null) return null

    for (attempt in 1..3) {
        checkStop()
        val page = if (attempt == 1) ready else snapshot()
        if (page != null && !BaiduChargingPileParser.isPilePage(page)) return null
        val all = page?.let(BaiduChargingPileParser::findAllTab)
        if (all == null || !clickAll(all)) {
            waitForUi(400L)
            continue
        }
        onClick(attempt)
        waitForUi(900L)
        var previous: String? = null
        for (poll in 0 until 10) {
            checkStop()
            val fresh = snapshot()
            if (fresh != null && !BaiduChargingPileParser.isPilePage(fresh)) return null
            val parsed = fresh?.let { BaiduChargingPileParser.parse(it, StationDetail()) }
            // WebView tabs may not expose selected=true. Wait for two settled list snapshots;
            // completeness still requires all expected IDs and fresh statuses after scrolling.
            val signature = if (fresh != null && BaiduChargingPileParser.findAllTab(fresh) != null &&
                parsed != null && parsed.piles.isNotEmpty()
            ) BaiduChargingPileParser.visibleSignature(fresh) + parsed.piles.toString() else null
            if (signature != null && signature == previous) {
                // An accepted gesture can still be ignored during a WebView transition.
                // Never read/scroll a short, complete fast/slow-only list as though it were All.
                if (BaiduChargingPileParser.isClearlyFilteredList(fresh!!)) break
                return fresh
            }
            previous = signature
            waitForUi(400L)
        }
    }
    return null
}
