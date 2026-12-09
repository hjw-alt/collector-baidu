package com.tigercode.evcollector.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.tigercode.evcollector.AppPreferences
import com.tigercode.evcollector.BuildConfig
import com.tigercode.evcollector.core.model.StationDetail
import com.tigercode.evcollector.core.parser.BaiduPriceParser
import com.tigercode.evcollector.data.CollectorRepository
import com.tigercode.evcollector.engine.CollectionEngine
import com.tigercode.evcollector.engine.readBaiduPileList
import com.tigercode.evcollector.core.parser.BaiduChargingPileParser
import com.tigercode.evcollector.core.engine.PileDetailsPolicy
import com.tigercode.evcollector.core.model.Rect
import kotlinx.coroutines.withTimeout
import com.tigercode.evcollector.accessibility.BaiduPromotionDetector
import com.tigercode.evcollector.accessibility.ChargingAccessibilityService
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Shell-only UI checks; never start dispatch, claim tasks, save results or upload. */
class BaiduPopupVerificationReceiver : BroadcastReceiver() {
    companion object {
        private val busy = AtomicBoolean(false)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }

    override fun onReceive(context: Context, intent: Intent) {
        val verifySearch = intent.action == "com.tigercode.bdcollector.VERIFY_SEARCH_RESULT"
        val verifyPiles = intent.action == "com.tigercode.bdcollector.VERIFY_PILE_LIST"
        val verifyPrice = intent.action == "com.tigercode.bdcollector.VERIFY_PRICE_LOOKUP"
        if (!BuildConfig.DEBUG || (!verifySearch && !verifyPiles && !verifyPrice && intent.action != "com.tigercode.bdcollector.VERIFY_POPUP_CLOSE")) return
        if (!busy.compareAndSet(false, true)) return
        val pending = goAsync()
        scope.launch {
            try {
                check(!AppPreferences.isScanning(context)) { "Stop collection before running a UI verification" }
                val service = checkNotNull(ChargingAccessibilityService.current()) { "Accessibility service is not connected" }
                val before = checkNotNull(service.freshSnapshot()) { "Baidu is not the active window" }
                Log.i("BaiduPopupTest", "SCREEN ${service.screenWidthPx()}x${service.screenHeightPx()} root=${before.bounds}")
                if (intent.getBooleanExtra("dump_snapshot", false)) {
                    context.filesDir.resolve("baidu-popup-verification-before.json").writeText(com.google.gson.Gson().toJson(before))
                }
                if (verifySearch) {
                    val stationName = checkNotNull(intent.getStringExtra("station_name")) { "Station name is required" }
                    check(stationName.length in 4..200) { "Invalid station name" }
                    val engine = CollectionEngine(context, CollectorRepository(context)) { 0 }
                    val detail = checkNotNull(withTimeout(30_000L) {
                        engine.openMatchingSearchResult(service, stationName)
                    }) { "No matching result opened a confirmed detail page" }
                    if (intent.getBooleanExtra("dump_snapshot", false)) {
                        context.filesDir.resolve("baidu-search-verification-after.json")
                            .writeText(com.google.gson.Gson().toJson(detail))
                    }
                    Log.i("BaiduSearchTest", "PASS production result matching and click opened detail for $stationName; no task claimed, saved or uploaded")
                    return@launch
                }
                if (verifyPiles) {
                    var swipes = 0
                    val summary = BaiduChargingPileParser.applySummaries(StationDetail(), BaiduChargingPileParser.tabSummaries(before))
                    val result = checkNotNull(withTimeout(35_000L) {
                        readBaiduPileList(summary, snapshot = { service.freshSnapshot() },
                            clickAll = { service.clickAt(it.centerX, it.centerY) },
                            scrollDown = {
                                val height = service.screenHeightPx()
                                val moved = service.scrollWithin(Rect(0, height / 3, service.screenWidthPx(), height * 94 / 100), height * 30 / 100)
                                if (moved) swipes++
                                moved
                            }, waitForUi = { delay(it) },
                            onAllClick = { Log.i("BaiduPileTest", "Clicked All attempt=$it") },
                            onRead = { Log.i("BaiduPileTest", "READ count=${it.piles.size}/${it.expectedTotal}") })
                    }) { "All tab or pile list did not load" }
                    context.filesDir.resolve("baidu-pile-verification.json").writeText(com.google.gson.Gson().toJson(result))
                    check(result.expectedTotal > 0 && result.piles.size == result.expectedTotal) {
                        "Incomplete pile list: read=${result.piles.size}/${result.expectedTotal} swipes=$swipes"
                    }
                    Log.i("BaiduPileTest", "PASS read=${result.piles.size}/${result.expectedTotal} swipes=$swipes fresh=${PileDetailsPolicy.isComplete(result.expectedTotal, result.piles)}; no task claimed, saved or uploaded")
                    return@launch
                }
                if (verifyPrice) {
                    val engine = CollectionEngine(context, CollectorRepository(context)) { 0 }
                    val result = withTimeout(60_000L) {
                        engine.readPriceFromCurrentDetail(service, "分时电价现场验证", StationDetail())
                    }
                    val periods = result.sheet?.let(BaiduPriceParser::periods).orEmpty()
                    context.filesDir.resolve("baidu-price-verification.json").writeText(com.google.gson.Gson().toJson(result))
                    check(periods.isNotEmpty()) { "Price lookup ended without valid time periods" }
                    Log.i("BaiduPopupTest", "PASS production price lookup read ${periods.size} time periods; no task claimed, saved or uploaded")
                    return@launch
                }
                val target = checkNotNull(service.observeBaiduPromotion(before, inspectImage = false).target) {
                    "No supported popup close control is currently visible; no click performed"
                }
                Log.i("BaiduPopupTest", "BEFORE target=${target.evidence} bounds=${target.bounds}")
                val after = service.closeBaiduPromotionOnce(target) { delay(900L) }
                if (intent.getBooleanExtra("dump_snapshot", false)) {
                    context.filesDir.resolve("baidu-popup-verification-after.json").writeText(com.google.gson.Gson().toJson(after))
                }
                val remaining = service.observeBaiduPromotion(after, inspectImage = false)
                check(remaining.target == null && !remaining.blockingImageCard && !BaiduPromotionDetector.isUpdateDialogVisible(after) &&
                    !service.isBaiduPlaceNameSheetVisible(after)) {
                    "Popup is still present after the production close action"
                }
                Log.i("BaiduPopupTest", "PASS production close action dismissed popup; no collection started")
            } catch (error: Exception) {
                Log.e("BaiduPopupTest", "FAIL ${error.message}")
            } finally {
                busy.set(false)
                pending.finish()
            }
        }
    }
}
