package com.tigercode.evcollector.recovery

import com.tigercode.evcollector.core.model.PageKind
import com.tigercode.evcollector.core.parser.PageAssessor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class RecoveryStepOutcome(val label: String) {
    PAGE_CHANGED("页面已变化"), UNCHANGED("页面未变化"), REJECTED("操作校验未通过"),
    STALE("页面已变化，重新分析"), HOME_CONFIRMED("已连续确认首页"),
    HOME_UNCONFIRMED("发现首页，尚未连续确认"), NO_PAGE("暂时无法读取页面"),
    REPEATED("跳过无效果的重复建议"),
}

/** Only classified observations, never snapshots, are sent back to the model. */
internal data class RecoveryObservation(
    val step: Int,
    val action: RecoveryDecision,
    val nodeId: String?,
    val beforePage: PageKind,
    val afterPage: PageKind?,
    val outcome: RecoveryStepOutcome,
)

internal data class BaiduPageRecoveryResult(
    val home: AiRecoveryScene?,
    val lastScene: AiRecoveryScene,
    val allowFallback: Boolean,
)

/** At most three model steps; the existing bounded navigation/restart remains the fallback. */
internal suspend fun recoverBaiduPage(
    initial: AiRecoveryScene,
    firstRecommendation: RecoveryRecommendation,
    recommendNext: suspend (AiRecoveryScene, List<RecoveryObservation>) -> RecoveryRecommendation?,
    readScene: () -> AiRecoveryScene?,
    applyRecommendation: (AiRecoveryScene, RecoveryRecommendation) -> Boolean,
    canOperate: () -> Boolean,
    awaitNextRead: suspend () -> Unit,
    onObservation: (RecoveryObservation) -> Unit = {},
): BaiduPageRecoveryResult {
    var protectedSeen = BaiduAiRecoveryPolicy.isProtected(initial.snapshot)
    var latest = initial
    fun active() = !protectedSeen && canOperate()
    fun result(home: AiRecoveryScene? = null) = BaiduPageRecoveryResult(home, latest, active())
    fun readSafe(): AiRecoveryScene? {
        if (!active()) return null
        val fresh = readScene() ?: return null
        latest = fresh
        if (BaiduAiRecoveryPolicy.isProtected(fresh.snapshot)) {
            protectedSeen = true
            return null
        }
        return fresh
    }
    suspend fun waitForRead() {
        currentCoroutineContext().ensureActive()
        awaitNextRead()
        currentCoroutineContext().ensureActive()
    }
    suspend fun confirmHome(seen: AiRecoveryScene): AiRecoveryScene? {
        if (!active()) return null
        waitForRead()
        return readSafe()?.takeIf { it.windowId == seen.windowId && BaiduAiRecoveryPolicy.isHome(it.snapshot) }
    }
    val history = mutableListOf<RecoveryObservation>()
    val attempted = mutableSetOf<Triple<AiRecoveryScene, RecoveryDecision, String?>>()
    var expected = initial
    var recommendation = firstRecommendation
    repeat(3) { index ->
        currentCoroutineContext().ensureActive()
        if (!active()) return result()
        val fresh = readSafe() ?: return result()
        if (BaiduAiRecoveryPolicy.isHome(fresh.snapshot)) return result(confirmHome(fresh))
        val action = recommendation.decision.firstAction ?: return result()
        val before = PageAssessor.assess(expected.snapshot).kind
        fun observe(outcome: RecoveryStepOutcome, after: AiRecoveryScene?): RecoveryObservation {
            val observation = RecoveryObservation(index + 1, recommendation.decision, recommendation.nodeId,
                before, after?.let { PageAssessor.assess(it.snapshot).kind }, outcome)
            history += observation
            onObservation(observation)
            return observation
        }
        if (!BaiduAiRecoveryPolicy.canApplyAction(expected, fresh, action)) {
            observe(RecoveryStepOutcome.STALE, fresh)
        } else {
            if (!attempted.add(Triple(fresh, recommendation.decision, recommendation.nodeId))) {
                observe(RecoveryStepOutcome.REPEATED, fresh)
                return result()
            }
            val applied = active() && applyRecommendation(expected, recommendation)
            if (!active()) return result()
            var after: AiRecoveryScene? = null
            // Allow a short animation/load; never send a second action while observing this one.
            for (poll in 0 until 6) {
                waitForRead()
                if (!active()) return result()
                after = readSafe()
                if (!active()) return result()
                if (after != null && BaiduAiRecoveryPolicy.isHome(after.snapshot)) {
                    val home = confirmHome(after)
                    observe(if (home != null) RecoveryStepOutcome.HOME_CONFIRMED else RecoveryStepOutcome.HOME_UNCONFIRMED, latest)
                    return result(home)
                }
                if (!applied || (poll >= 2 && after != null && after != fresh)) break
            }
            observe(when {
                !applied -> RecoveryStepOutcome.REJECTED
                after == null -> RecoveryStepOutcome.NO_PAGE
                after == fresh -> RecoveryStepOutcome.UNCHANGED
                else -> RecoveryStepOutcome.PAGE_CHANGED
            }, after)
            if (after == null) return result()
        }
        if (!active() || index == 2) return result()
        expected = latest
        recommendation = recommendNext(expected, history.toList()) ?: return result()
        currentCoroutineContext().ensureActive()
    }
    return result()
}
