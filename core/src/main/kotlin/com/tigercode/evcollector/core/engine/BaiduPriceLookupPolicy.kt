package com.tigercode.evcollector.core.engine

import com.tigercode.evcollector.core.model.NodeSnapshot
import com.tigercode.evcollector.core.model.Rect
import com.tigercode.evcollector.core.parser.BaiduCouponSheetDetector
import com.tigercode.evcollector.core.parser.BaiduPriceParser

/** Only click a currently visible link inside the detail content, away from fixed controls. */
object BaiduPriceEntryFinder {
    fun find(snapshot: NodeSnapshot, screenWidth: Int, screenHeight: Int): Rect? {
        if (BaiduPriceParser.findSheet(snapshot) != null || BaiduCouponSheetDetector.isVisible(snapshot)) return null
        val safeTop = (screenHeight * 0.10f).toInt()
        val safeBottom = (screenHeight * 0.90f).toInt()
        fun walk(node: NodeSnapshot): Rect? {
            if (!node.visibleToUser) return null
            val text = node.text.ifBlank { node.contentDescription }.trim()
            val bounds = node.bounds
            if (node.enabled && text.contains("查看价格详情") && bounds.isValid &&
                bounds.top >= safeTop && bounds.bottom <= safeBottom &&
                bounds.centerX in 8 until (screenWidth - 8)) return bounds
            return node.children.firstNotNullOfOrNull(::walk)
        }
        return walk(snapshot)
    }
}

/** A dispatched gesture is not evidence that the detail actually scrolled. */
class BaiduPriceScrollPolicy(val maxScrolls: Int = 6) {
    enum class Step { SWIPE, CONTENT_SCROLL, STOP_NO_PROGRESS, STOP_LIMIT }

    private data class Anchor(val text: String, val left: Int, val top: Int)
    private var previousContent: List<Anchor>? = null
    private var previousPopupRevision: Long? = null
    private var unchangedScrolls = 0
    var scrollAttempts: Int = 0
        private set

    fun next(snapshot: NodeSnapshot, screenHeight: Int, popupRevision: Long): Step {
        val anchors = mutableListOf<Anchor>()
        fun walk(node: NodeSnapshot) {
            if (!node.visibleToUser) return
            val text = node.text.ifBlank { node.contentDescription }.trim()
            val bounds = node.bounds
            if (text.isNotBlank() && bounds.isValid && bounds.bottom > screenHeight * 0.10f &&
                bounds.top < screenHeight * 0.90f) {
                anchors += Anchor(text, bounds.left, bounds.top)
            }
            node.children.forEach(::walk)
        }
        walk(snapshot)
        val content = anchors.distinct().sortedWith(compareBy({ it.top }, { it.left }, { it.text }))
        unchangedScrolls = if (previousContent == content && previousPopupRevision == popupRevision) {
            unchangedScrolls + 1
        } else 0
        previousContent = content
        previousPopupRevision = popupRevision
        if (unchangedScrolls >= 2) return Step.STOP_NO_PROGRESS
        if (scrollAttempts >= maxScrolls) return Step.STOP_LIMIT
        scrollAttempts++
        return if (unchangedScrolls == 1) Step.CONTENT_SCROLL else Step.SWIPE
    }
}
