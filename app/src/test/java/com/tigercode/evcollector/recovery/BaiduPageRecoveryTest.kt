package com.tigercode.evcollector.recovery

import com.tigercode.evcollector.core.model.NodeSnapshot
import com.tigercode.evcollector.core.model.Rect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BaiduPageRecoveryTest {
    private fun page(text: String) = AiRecoveryScene(1, NodeSnapshot(bounds = Rect(0, 0, 540, 1080), children = listOf(NodeSnapshot(text = text))))
    private val detail = page("站点详情")
    private val home = AiRecoveryScene(1, NodeSnapshot(bounds = Rect(0, 0, 540, 1080), children = listOf(
        NodeSnapshot(viewId = "com.baidu.BaiduMap:id/maphome_searchbar_bg", bounds = Rect(12, 65, 520, 132)),
    )))
    private val back = RecoveryRecommendation(RecoveryDecision.PAUSE_AND_BACK)
    private val wait = RecoveryRecommendation(RecoveryDecision.WAIT)

    private inner class Harness(var initial: AiRecoveryScene = detail) {
        var active = true
        var current: AiRecoveryScene? = initial
        var requests = 0
        var waits = 0
        val actions = mutableListOf<Pair<AiRecoveryScene, RecoveryRecommendation>>()
        val observations = mutableListOf<RecoveryObservation>()
        val histories = mutableListOf<List<RecoveryObservation>>()
        var apply: (AiRecoveryScene, RecoveryRecommendation) -> Boolean = { _, _ -> true }
        var read: () -> AiRecoveryScene? = { current }
        var recommend: suspend (AiRecoveryScene, List<RecoveryObservation>) -> RecoveryRecommendation? = { _, _ -> back }
        var awaitRead: suspend () -> Unit = {}
        suspend fun recover(first: RecoveryRecommendation = back) = recoverBaiduPage(initial, first,
            recommendNext = { scene, history -> requests++; histories += history; recommend(scene, history) },
            readScene = { read() },
            applyRecommendation = { scene, recommendation -> actions += scene to recommendation; apply(scene, recommendation) },
            canOperate = { active }, awaitNextRead = { waits++; awaitRead() },
            onObservation = { observations += it },
        )
    }

    @Test fun failedLoadCanRetryThenChooseHomeUsingTheNewPage() = runBlocking {
        val retry = NodeSnapshot(text = "重试", clickable = true, bounds = Rect(150, 460, 390, 520))
        val homeControl = retry.copy(text = "返回首页")
        val loadError = detail.copy(snapshot = detail.snapshot.copy(children = listOf(NodeSnapshot(text = "加载失败"), retry)))
        val next = detail.copy(snapshot = detail.snapshot.copy(children = listOf(NodeSnapshot(text = "站点详情"), homeControl)))
        val h = Harness(loadError)
        h.apply = { expected, recommendation ->
            assertNotNull(BaiduAiRecoveryPolicy.clickNodeTarget(expected, h.current!!, recommendation.nodeId))
            h.current = if (h.actions.size == 1) next else home
            true
        }
        h.recommend = { scene, history ->
            assertEquals(next, scene)
            assertEquals(RecoveryStepOutcome.PAGE_CHANGED, history.single().outcome)
            RecoveryRecommendation(RecoveryDecision.CLICK_NODE, "r1", "详情页可直接返回首页")
        }
        val result = h.recover(RecoveryRecommendation(RecoveryDecision.CLICK_NODE, "r1"))
        assertEquals(home, result.home)
        assertEquals(1, h.requests)
        assertEquals(2, h.actions.size)
        assertEquals(next, h.actions[1].first)
        assertEquals(RecoveryStepOutcome.HOME_CONFIRMED, h.observations.last().outcome)
    }

    @Test fun unchangedLoadingFeedbackCanChangeTheNextSuggestion() = runBlocking {
        val h = Harness(page("加载中"))
        h.apply = { _, recommendation -> if (recommendation == back) h.current = home; true }
        h.recommend = { _, history ->
            assertEquals(RecoveryStepOutcome.UNCHANGED, history.single().outcome)
            assertEquals(RecoveryDecision.WAIT, history.single().action)
            back
        }
        assertEquals(home, h.recover(wait).home)
        assertEquals(listOf(wait, back), h.actions.map { it.second })
        assertEquals(1, h.requests)
    }

    @Test fun unchangedPageDoesNotExecuteTheSameRecommendationAgain() = runBlocking {
        val h = Harness(page("加载中"))
        h.recommend = { _, _ -> wait.copy(reason = "再等一会") }
        val result = h.recover(wait)
        assertNull(result.home)
        assertTrue(result.allowFallback)
        assertEquals(1, h.actions.size)
        assertEquals(1, h.requests)
        assertEquals(RecoveryStepOutcome.REPEATED, h.observations.last().outcome)
    }

    @Test fun pageAnalysisHasAtMostThreeModelSteps() = runBlocking {
        val h = Harness()
        h.apply = { _, _ -> h.current = page("第 " + h.actions.size + " 层页面"); true }
        val result = h.recover()
        assertNull(result.home)
        assertTrue(result.allowFallback)
        assertEquals(3, h.actions.size)
        assertEquals(2, h.requests)
        assertEquals(listOf(1, 2), h.histories.map { it.size })
        assertTrue(h.waits <= 18)
    }

    @Test fun staleClickIsReanalysedWithoutClickingTheOldNode() = runBlocking {
        val h = Harness()
        val changed = page("新详情页")
        h.current = changed
        h.recommend = { scene, history ->
            assertEquals(changed, scene)
            assertEquals(RecoveryStepOutcome.STALE, history.single().outcome)
            back
        }
        h.apply = { _, _ -> h.current = home; true }
        assertEquals(home, h.recover(RecoveryRecommendation(RecoveryDecision.CLICK_NODE, "r1")).home)
        assertEquals(listOf(back), h.actions.map { it.second })
    }

    @Test fun rejectedClickFeedsBackBeforeSelectingAnotherAction() = runBlocking {
        val h = Harness()
        h.apply = { _, recommendation ->
            if (recommendation.decision == RecoveryDecision.CLICK_NODE) false else { h.current = home; true }
        }
        h.recommend = { _, history -> assertEquals(RecoveryStepOutcome.REJECTED, history.single().outcome); back }
        assertEquals(home, h.recover(RecoveryRecommendation(RecoveryDecision.CLICK_NODE, "n2")).home)
        assertEquals(2, h.actions.size)
    }

    @Test fun protectedPageCancelsFurtherAnalysisAndRestartFallback() = runBlocking {
        val h = Harness()
        h.apply = { _, _ -> h.current = page("请完成验证"); true }
        val result = h.recover()
        assertNull(result.home)
        assertFalse(result.allowFallback)
        assertEquals(1, h.actions.size)
        assertEquals(0, h.requests)
        val initiallyProtected = Harness(page("登录后继续"))
        assertFalse(initiallyProtected.recover().allowFallback)
        assertTrue(initiallyProtected.actions.isEmpty())
    }

    @Test fun manualStopWhileObservingDoesNotRequestAnotherSuggestion() = runBlocking {
        val h = Harness()
        h.awaitRead = { h.active = false }
        val result = h.recover()
        assertNull(result.home)
        assertFalse(result.allowFallback)
        assertEquals(1, h.actions.size)
        assertEquals(0, h.requests)
    }

    @Test fun noFollowUpRecommendationKeepsTheDeterministicFallback() = runBlocking {
        for (next in listOf(null, RecoveryRecommendation(RecoveryDecision.NONE))) {
            val h = Harness()
            h.recommend = { _, _ -> next }
            val result = h.recover()
            assertTrue(result.allowFallback)
            assertNull(result.home)
            assertEquals(1, h.actions.size)
        }
    }

    @Test fun homeRequiresTwoConsecutiveReadsInTheSameWindow() = runBlocking {
        val h = Harness()
        var reads = 0
        h.apply = { _, _ -> h.read = { home.copy(windowId = ++reads) }; true }
        val result = h.recover()
        assertNull(result.home)
        assertEquals(RecoveryStepOutcome.HOME_UNCONFIRMED, h.observations.single().outcome)
        assertEquals(1, h.actions.size)
        assertEquals(0, h.requests)
    }

    @Test fun homeArrivingDuringModelRequestIsConfirmedBeforeAnyMoreActions() = runBlocking {
        val h = Harness()
        h.recommend = { _, _ -> h.current = home; back }
        assertEquals(home, h.recover().home)
        assertEquals(1, h.actions.size)
    }

    @Test fun coroutineCancellationDuringFollowUpPropagatesWithoutFallback() = runBlocking {
        val h = Harness()
        val stopped = CancellationException("user stop")
        h.recommend = { _, _ -> throw stopped }
        assertSame(stopped, runCatching { h.recover() }.exceptionOrNull())
        assertEquals(1, h.actions.size)
    }

    @Test fun unreadablePageDoesNotReuseAnEarlierClick() = runBlocking {
        val h = Harness()
        h.read = { null }
        val result = h.recover(RecoveryRecommendation(RecoveryDecision.CLICK_NODE, "r1"))
        assertNull(result.home)
        assertTrue(h.actions.isEmpty())
        assertEquals(0, h.requests)
    }
}
