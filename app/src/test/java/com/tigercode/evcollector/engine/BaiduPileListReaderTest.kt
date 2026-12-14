package com.tigercode.evcollector.engine

import com.tigercode.evcollector.core.engine.PileDetailsPolicy
import com.tigercode.evcollector.core.model.ChargingPileDialogSnapshot
import com.tigercode.evcollector.core.model.NodeSnapshot
import com.tigercode.evcollector.core.model.Rect
import com.tigercode.evcollector.core.model.StationDetail
import com.tigercode.evcollector.core.parser.BaiduChargingPileParser
import com.tigercode.evcollector.core.parser.XmlSnapshotParser
import com.tigercode.evcollector.recovery.BaiduUiBlockedException
import com.tigercode.evcollector.recovery.RecoveryCause
import com.tigercode.evcollector.recovery.runBaiduAiFallback
import kotlinx.coroutines.yield
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BaiduPileListReaderTest {
    private val summary = StationDetail(fastTotal = "4", slowTotal = "3")
    private fun fixture(name: String): NodeSnapshot = checkNotNull(XmlSnapshotParser.parse(
        checkNotNull(javaClass.classLoader!!.getResource(name)).readText()))
    private val filtered get() = fixture("baidu-pile-details-fast.xml")
    private val all get() = fixture("baidu-pile-details-all.xml")
    private val titleOnly = NodeSnapshot(bounds = Rect(0, 0, 1080, 2400), children = listOf(
        NodeSnapshot(text = "充电桩详情", bounds = Rect(168, 137, 912, 201))))

    private fun page(total: Int, ids: List<Int>, missingPower: Set<Int> = emptySet(), clippedLast: Boolean = false): NodeSnapshot {
        val nodes = mutableListOf(
            NodeSnapshot(text = "充电桩详情", bounds = Rect(168, 137, 912, 201)),
            NodeSnapshot(text = "全部空0共$total", bounds = Rect(23, 266, 265, 350)),
        )
        ids.forEachIndexed { index, id ->
            val top = if (clippedLast && index == ids.lastIndex) 2300 else 445 + index * 225
            nodes += NodeSnapshot(text = "编号:$id", bounds = Rect(273, top, 1029, top + 60))
            nodes += NodeSnapshot(text = "空闲", bounds = Rect(89, top + 23, 160, top + 73))
            if (id !in missingPower) nodes += NodeSnapshot(text = "160KW", bounds = Rect(351, top + 55, 456, top + 100))
        }
        return NodeSnapshot(bounds = Rect(0, 0, 1080, 2400), children = nodes)
    }

    @Test fun popupDuringPileReadPropagatesInsteadOfAcceptingPartialDataOrSwiping() = runBlocking {
        val blocked = BaiduUiBlockedException(RecoveryCause.POPUP, "update dialog")
        var popup = false
        var clicks = 0
        var reads = 0
        val error = runCatching {
            readBaiduPileList(StationDetail(fastTotal = "3"), snapshot = {
                yield() // Production snapshots can suspend while closing an overlay.
                if (popup) throw blocked
                page(3, listOf(1, 2))
            }, clickAll = { clicks++; true }, scrollDown = { fail("Do not scroll through a popup"); false },
                waitForUi = {}, onRead = { reads++; popup = true })
        }.exceptionOrNull()
        assertSame(blocked, error)
        assertEquals(1, clicks)
        assertEquals(1, reads)
    }

    @Test fun recoveredPileReadStillSelectsAllAndCollectsEveryPile() = runBlocking {
        var popup = true
        var current = filtered
        var recoveries = 0
        var clicks = 0
        val result = runBaiduAiFallback(collect = {
            readBaiduPileList(summary, snapshot = {
                yield()
                if (popup) throw BaiduUiBlockedException(RecoveryCause.POPUP, "update dialog")
                current
            }, clickAll = { clicks++; current = all; true },
                scrollDown = { fail("All piles fit on one screen"); false }, waitForUi = {})
        }, recover = { cause ->
            assertEquals(RecoveryCause.POPUP, cause)
            recoveries++
            popup = false
            true
        })
        assertEquals(1, recoveries)
        assertEquals(1, clicks)
        assertEquals(7, result!!.piles.size)
    }

    @Test fun realPhoneSwitchesFromFourFastPilesToAllSevenWithoutScrolling() = runBlocking {
        assertEquals(4, BaiduChargingPileParser.parse(filtered, summary).piles.size)
        var current = filtered
        var clicks = 0
        var swipes = 0
        val result = checkNotNull(readBaiduPileList(summary, snapshot = { current }, clickAll = {
            assertEquals(Rect(23, 266, 265, 350), it)
            clicks++
            current = all
            true
        }, scrollDown = { swipes++; true }, waitForUi = {}, onRead = {
            assertEquals("Read only after All has been clicked", 1, clicks)
        }))
        assertEquals(1, clicks)
        assertEquals(0, swipes)
        assertEquals(7, result.expectedTotal)
        assertEquals(7, result.piles.size)
        assertEquals(listOf("160kW", "160kW", "60kW", "60kW", "14kW", "14kW", "20kW"), result.piles.map { it.ratedPower })
        assertEquals(5, result.piles.count { it.status == "未更新" })
        assertFalse("Unupdated statuses are preserved, never reported as fresh", PileDetailsPolicy.isComplete(7, result.piles))
    }

    @Test fun waitsForWebViewTabsAfterNativeTitleAppears() = runBlocking {
        var waits = 0
        var clicked = false
        val result = readBaiduPileList(summary, snapshot = { if (clicked) all else if (waits < 2) titleOnly else filtered },
            clickAll = { assertTrue(waits >= 2); clicked = true; true },
            scrollDown = { fail("All seven fit on one screen"); false }, waitForUi = { waits++ })
        assertEquals(7, result!!.piles.size)
    }

    @Test fun rejectedAllTapRetriesBeforeAnyRead() = runBlocking {
        var clicks = 0
        var current = filtered
        val result = readBaiduPileList(summary, snapshot = { current }, clickAll = {
            clicks++
            if (clicks == 3) { current = all; true } else false
        }, scrollDown = { fail("No scrolling required"); false }, waitForUi = {}, onRead = { assertEquals(3, clicks) })
        assertEquals(3, clicks)
        assertEquals(7, result!!.piles.size)
    }

    @Test fun acceptedButIgnoredAllTapRetriesBeforeReadingTheFilteredList() = runBlocking {
        var clicks = 0
        var current = filtered
        val result = readBaiduPileList(summary, snapshot = { current }, clickAll = {
            clicks++
            if (clicks == 2) current = all
            true
        }, scrollDown = { fail("All seven fit on one screen"); false }, waitForUi = {}, onRead = {
            assertEquals(2, clicks)
        })
        assertEquals(2, clicks)
        assertEquals(7, result!!.piles.size)
    }

    @Test fun threeIgnoredAllTapsNeverReadOrScrollAFilteredList() = runBlocking {
        var clicks = 0
        val result = readBaiduPileList(summary, snapshot = { filtered }, clickAll = { clicks++; true },
            scrollDown = { fail("All did not take effect"); false }, waitForUi = {},
            onRead = { fail("The fast-only list must not be accepted") })
        assertNull(result)
        assertEquals(3, clicks)
    }

    @Test fun missingAllTabTimesOutWithoutReadingOrSwipingAFilteredList() = runBlocking {
        var reads = 0
        var waits = 0
        val result = readBaiduPileList(summary, snapshot = { titleOnly },
            clickAll = { fail("No All tab is present"); false },
            scrollDown = { fail("Never scroll before selecting All"); false }, waitForUi = { waits++ }, onRead = { reads++ })
        assertNull(result)
        assertEquals(0, reads)
        assertEquals(20, waits)
    }

    @Test fun manyPilesAreReadBeforeSwipeAndOverlapIsDeduplicated() = runBlocking {
        var screen = 0
        var swipes = 0
        var saved = emptySet<String>()
        val result = checkNotNull(readBaiduPileList(StationDetail(fastTotal = "99"),
            snapshot = { if (screen == 0) page(10, (1..6).toList()) else page(10, (5..10).toList()) },
            clickAll = { true }, scrollDown = {
                assertEquals((1..6).map { it.toString() }.toSet(), saved)
                swipes++; screen++; true
            }, waitForUi = {}, onRead = { saved = it.piles.map { row -> row.deviceId }.toSet() }))
        assertEquals(1, swipes)
        assertEquals("The current All-tab count replaces a stale summary count", 10, result.expectedTotal)
        assertEquals((1..10).map { it.toString() }.toSet(), result.piles.map { it.deviceId }.toSet())
        assertTrue(PileDetailsPolicy.isComplete(10, result.piles))
    }

    @Test fun waitsForUnreadUpperRowBeforeScrolling() = runBlocking {
        var waits = 0
        var screen = 0
        var saved = emptySet<String>()
        val result = readBaiduPileList(StationDetail(), snapshot = {
            if (screen > 0) page(3, listOf(2, 3))
            else page(3, listOf(1, 2), missingPower = if (waits < 3) setOf(2) else emptySet())
        }, clickAll = { true }, scrollDown = {
            assertEquals(setOf("1", "2"), saved)
            assertTrue(waits >= 3)
            screen++; true
        }, waitForUi = { waits++ }, onRead = { saved = it.piles.map { row -> row.deviceId }.toSet() })
        assertEquals(3, result!!.piles.size)
        assertEquals(1, screen)
    }

    @Test fun neverSwipesPastAnUnreadFullyVisibleRow() = runBlocking {
        val result = readBaiduPileList(StationDetail(), snapshot = { page(3, listOf(1, 2), missingPower = setOf(2)) },
            clickAll = { true }, scrollDown = { fail("An upper row is still unread"); false }, waitForUi = {})
        assertEquals(listOf("1"), result!!.piles.map { it.deviceId })
        assertFalse(PileDetailsPolicy.isComplete(result.expectedTotal, result.piles))
    }

    @Test fun clippedBottomRowIsReadOnTheNextOverlappingScreen() = runBlocking {
        var screen = 0
        var saved = emptySet<String>()
        val result = readBaiduPileList(StationDetail(), snapshot = {
            if (screen == 0) page(3, listOf(1, 2), missingPower = setOf(2), clippedLast = true)
            else page(3, listOf(2, 3))
        }, clickAll = { true }, scrollDown = {
            assertEquals(setOf("1"), saved)
            screen++; true
        }, waitForUi = {}, onRead = { saved = it.piles.map { row -> row.deviceId }.toSet() })
        assertEquals(1, screen)
        assertEquals(3, result!!.piles.size)
    }

    @Test fun unchangedBottomStopsWithAnIncompleteResult() = runBlocking {
        var swipes = 0
        val result = readBaiduPileList(StationDetail(), snapshot = { page(3, listOf(1, 2)) },
            clickAll = { true }, scrollDown = { swipes++; true }, waitForUi = {})
        assertTrue(swipes in 1..3)
        assertEquals(2, result!!.piles.size)
        assertFalse(PileDetailsPolicy.isComplete(3, result.piles))
    }

    @Test fun cancellationAfterAllTapNeverStartsASwipe() = runBlocking {
        try {
            readBaiduPileList(summary, snapshot = { filtered }, clickAll = { true },
                scrollDown = { fail("Cancelled"); false }, waitForUi = { throw CancellationException("停止") })
            fail("Cancellation must propagate")
        } catch (_: CancellationException) { }
    }

    @Test fun hiddenOrDisabledAllTabsAreNotClicked() {
        for (tab in listOf(
            NodeSnapshot(text = "全部空2共7", bounds = Rect(23, 266, 265, 350), visibleToUser = false),
            NodeSnapshot(text = "全部空2共7", bounds = Rect(23, 266, 265, 350), enabled = false),
            NodeSnapshot(text = "全部空2共7", bounds = Rect(23, 2401, 265, 2490)),
        )) {
            assertNull(BaiduChargingPileParser.findAllTab(page(7, listOf(1)).let { it.copy(children = it.children.filterNot { child -> child.text.startsWith("全部") } + tab) }))
        }
    }
}
