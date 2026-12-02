package com.tigercode.evcollector.engine

import com.tigercode.evcollector.core.model.NodeSnapshot
import com.tigercode.evcollector.core.model.Rect
import com.tigercode.evcollector.core.model.StationDetail
import com.tigercode.evcollector.core.parser.BaiduPriceParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BaiduPriceLookupTest {
    private val detail = StationDetail(stationName = "测试重卡站", currentPrice = "0.9", superAvailable = "6", superTotal = "10")
    private val priceSheet = NodeSnapshot(children = listOf(
        NodeSnapshot(text = "价格详情", bounds = Rect(100, 800, 500, 850)),
        NodeSnapshot(text = "¥0.9/度"), NodeSnapshot(text = "00:00-08:00"),
        NodeSnapshot(text = "电费:0.7"), NodeSnapshot(text = "服务费:0.2"),
    ))

    @Test fun popupDismissalResumesLookupAndKeepsAlreadyReadPilesAndCurrentPrice() = runBlocking {
        var revision = 0L
        var attempts = 0
        var resumes = 0
        val updated = detail.copy(address = "已读取的地址")
        val result = lookupBaiduPriceWithPopupRecovery(detail, { revision }, lookup = { previous ->
            attempts++
            if (attempts == 1) {
                revision++
                BaiduPriceLookupResult(updated, null)
            } else {
                assertEquals(updated, previous)
                BaiduPriceLookupResult(previous, priceSheet)
            }
        }, onResume = { resumes++ })
        assertEquals(2, attempts)
        assertEquals(1, resumes)
        assertEquals("6", result.detail.superAvailable)
        assertEquals("10", result.detail.superTotal)
        assertEquals("0.9", result.detail.currentPrice)
        assertTrue(BaiduPriceParser.periods(result.sheet!!).isNotEmpty())
    }

    @Test fun alreadyReadPricesNeverStartAnotherLookupEvenIfAPopupWasClosed() = runBlocking {
        var revision = 0L
        var attempts = 0
        val result = lookupBaiduPriceWithPopupRecovery(detail, { revision }, lookup = {
            attempts++; revision++
            BaiduPriceLookupResult(it, priceSheet)
        }, onResume = { fail("Finished prices must not be reopened") })
        assertEquals(1, attempts)
        assertSame(priceSheet, result.sheet)
    }

    @Test fun missingPriceWithoutAPopupDoesNotRepeatTheStation() = runBlocking {
        var attempts = 0
        val result = lookupBaiduPriceWithPopupRecovery(detail, { 0L }, lookup = {
            attempts++; BaiduPriceLookupResult(it, null)
        }, onResume = { fail("No popup was dismissed") })
        assertEquals(1, attempts)
        assertNull(result.sheet)
        assertTrue(result.detail.fastPrices.isEmpty())
    }

    @Test fun repeatedPopupsAllowOnlyOneAdditionalLookupAndDoNotInventPeriods() = runBlocking {
        var revision = 0L
        var attempts = 0
        var resumes = 0
        val result = lookupBaiduPriceWithPopupRecovery(detail, { revision }, lookup = {
            attempts++; revision++
            BaiduPriceLookupResult(it, null)
        }, onResume = { resumes++ })
        assertEquals(2, attempts)
        assertEquals(1, resumes)
        assertNull(result.sheet)
        assertTrue(result.detail.fastPrices.isEmpty())
        assertEquals("0.9", result.detail.currentPrice)
    }

    @Test fun stopDuringLookupPropagatesInsteadOfRestarting() = runBlocking {
        var attempts = 0
        try {
            lookupBaiduPriceWithPopupRecovery(detail, { 1L }, lookup = {
                attempts++
                throw CancellationException("用户停止")
            }, onResume = { fail("A stopped lookup cannot resume") })
            fail("Cancellation must propagate")
        } catch (_: CancellationException) {
            assertEquals(1, attempts)
        }
    }
}
