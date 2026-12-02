package com.tigercode.evcollector.core.engine

import com.tigercode.evcollector.core.model.NodeSnapshot
import com.tigercode.evcollector.core.model.Rect
import com.tigercode.evcollector.core.parser.BaiduPriceParser
import org.junit.Assert.*
import org.junit.Test

class BaiduPriceLookupPolicyTest {
    private fun page(top: Int = 900, visible: Boolean = true) = NodeSnapshot(
        bounds = Rect(0, 0, 1080, 2280),
        children = listOf(NodeSnapshot(text = "查看价格详情", bounds = Rect(167, top, 368, top + 41), visibleToUser = visible)),
    )

    @Test fun copiedPlaceNameMenuIsNotAPriceSheet() {
        // Coordinates from the connected MI 8 Lite: the root includes system bars, metrics do not.
        val snapshot = page(2113).copy(children = page(2113).children + listOf(
            NodeSnapshot(text = "地点详情", bounds = Rect(0, 850, 1080, 2068)),
            NodeSnapshot(text = "复制地点名称", bounds = Rect(0, 1940, 1080, 2020)),
            NodeSnapshot(text = "取消", bounds = Rect(0, 2040, 1080, 2150)),
        ))
        assertNull(BaiduPriceParser.findSheet(snapshot))
        assertTrue(BaiduPriceParser.periods(snapshot).isEmpty())
        assertNull(BaiduPriceEntryFinder.find(snapshot, 1080, 2068))
        assertEquals(Rect(167, 1700, 368, 1741), BaiduPriceEntryFinder.find(page(1700), 1080, 2068))
    }

    @Test fun hiddenOrDisabledPriceEntryIsNeverClicked() {
        assertNull(BaiduPriceEntryFinder.find(page(900, visible = false), 1080, 2068))
        val disabled = page().copy(children = page().children.map { it.copy(enabled = false) })
        assertNull(BaiduPriceEntryFinder.find(disabled, 1080, 2068))
    }

    @Test fun openedPriceSheetPreventsClickingBackgroundLink() {
        val sheet = NodeSnapshot(bounds = Rect(0, 700, 1080, 2000), children = listOf(
            NodeSnapshot(text = "价格详情", bounds = Rect(350, 720, 730, 800)),
            NodeSnapshot(text = "暂无电价", bounds = Rect(350, 920, 730, 1000)),
        ))
        val snapshot = page().copy(children = page().children + sheet)
        assertNotNull(BaiduPriceParser.findSheet(snapshot))
        assertNull(BaiduPriceEntryFinder.find(snapshot, 1080, 2068))
    }

    @Test fun unchangedGestureUsesContentScrollBeforeGivingUp() {
        val policy = BaiduPriceScrollPolicy()
        assertEquals(BaiduPriceScrollPolicy.Step.SWIPE, policy.next(page(), 2068, 0))
        assertEquals(BaiduPriceScrollPolicy.Step.CONTENT_SCROLL, policy.next(page(), 2068, 0))
        assertEquals(BaiduPriceScrollPolicy.Step.STOP_NO_PROGRESS, policy.next(page(), 2068, 0))
        assertEquals(2, policy.scrollAttempts)
    }

    @Test fun successfulContentScrollResumesNormalSearch() {
        val policy = BaiduPriceScrollPolicy()
        policy.next(page(), 2068, 0)
        policy.next(page(), 2068, 0)
        assertEquals(BaiduPriceScrollPolicy.Step.SWIPE, policy.next(page(700), 2068, 0))
    }

    @Test fun closingAPopupDoesNotCountAsAStalledScroll() {
        val policy = BaiduPriceScrollPolicy()
        policy.next(page(), 2068, 0)
        assertEquals(BaiduPriceScrollPolicy.Step.SWIPE, policy.next(page(), 2068, 1))
        assertEquals(BaiduPriceScrollPolicy.Step.CONTENT_SCROLL, policy.next(page(), 2068, 1))
    }

    @Test fun longDetailCanPassTheOldThreeScrollLimitButIsStillBounded() {
        val policy = BaiduPriceScrollPolicy()
        repeat(6) { attempt ->
            assertEquals(BaiduPriceScrollPolicy.Step.SWIPE, policy.next(page(1700 - attempt * 100), 2068, 0))
        }
        assertEquals(BaiduPriceScrollPolicy.Step.STOP_LIMIT, policy.next(page(1000), 2068, 0))
        assertEquals(6, policy.scrollAttempts)
    }
}
