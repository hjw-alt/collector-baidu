package com.tigercode.evcollector.accessibility

import com.tigercode.evcollector.core.model.NodeSnapshot
import com.tigercode.evcollector.core.model.Rect
import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

class BaiduPlaceNameSheetDetectorTest {
    private fun fixture(name: String = "/baidu-place-name-sheet.xml"): NodeSnapshot {
        val input = checkNotNull(javaClass.getResourceAsStream(name))
        val root = input.use { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it).documentElement }
        fun read(element: Element): NodeSnapshot {
            val coordinates = Regex("-?\\d+").findAll(element.getAttribute("bounds")).map { it.value.toInt() }.toList()
            val children = (0 until element.childNodes.length).mapNotNull { element.childNodes.item(it) as? Element }
            return NodeSnapshot(
                text = element.getAttribute("text"), contentDescription = element.getAttribute("content-desc"),
                viewId = element.getAttribute("resource-id"), className = element.getAttribute("class"),
                bounds = if (coordinates.size == 4) Rect(coordinates[0], coordinates[1], coordinates[2], coordinates[3]) else Rect(),
                clickable = element.getAttribute("clickable") == "true", enabled = element.getAttribute("enabled") != "false",
                children = children.map(::read),
            )
        }
        return read(root).children.single()
    }

    private fun map(node: NodeSnapshot, transform: (NodeSnapshot) -> NodeSnapshot): NodeSnapshot =
        transform(node.copy(children = node.children.map { map(it, transform) }))

    private fun assertBackdropTarget(page: NodeSnapshot, width: Int = 1080, height: Int = 2280) {
        val target = BaiduPromotionDetector.fromNodes(page, width, height)
        assertNotNull("The recognised menu must be dismissible through the backdrop", target)
        assertFalse(target!!.visual)
        assertEquals(BaiduPromotionDetector.CloseAction.DISMISS_PLACE_NAME_OUTSIDE, target.action)
        assertTrue(target.bounds.isValid)
        assertTrue(target.bounds.left >= 0 && target.bounds.right <= width)
        assertTrue(target.bounds.top >= 0 && target.bounds.bottom <= height)
        fun findPanel(node: NodeSnapshot): NodeSnapshot? =
            if (node.children.getOrNull(1)?.text in setOf("复制地点名称", "复制地址")) node
            else node.children.firstNotNullOfOrNull(::findPanel)
        val panel = checkNotNull(findPanel(page))
        assertTrue("Tap must stay above the menu, title and copy action", target.bounds.bottom < panel.bounds.top)
    }

    @Test fun capturedMenuWithZeroBoundsCancelUsesBackdrop() {
        val page = fixture()
        assertBackdropTarget(page)
        assertEquals(Rect(), BaiduPlaceNameSheetDetector.cancelableSheet(page, 1080, 2280)?.cancel?.bounds)
        assertTrue(BaiduPlaceNameSheetDetector.isVisible(page, 1080, 2068))
    }

    @Test fun validCancelStillPrefersBackdrop() {
        val page = map(fixture()) { if (it.text == "取消") it.copy(bounds = Rect(0, 2140, 1080, 2280)) else it }
        assertBackdropTarget(page)
    }

    @Test fun ordinaryCancelAndCopyLabelsDoNotQualifyWithoutDetailContext() {
        val page = map(fixture()) { if (it.text == "地点详情") it.copy(text = "搜索结果") else it }
        assertFalse(BaiduPlaceNameSheetDetector.isVisible(page, 1080, 2280))
        assertNull(BaiduPromotionDetector.fromNodes(page, 1080, 2280))
    }

    @Test fun copyAndCancelInDifferentParentsDoNotBecomeACloseTarget() {
        val page = map(fixture()) { n ->
            if (n.children.size == 3 && n.children[1].text == "复制地点名称")
                n.copy(children = listOf(n.children[0], n.children[1].copy(text = "其他操作"))) else n
        }.let { it.copy(children = it.children + NodeSnapshot(text = "复制地点名称") + NodeSnapshot(text = "取消", clickable = true)) }
        assertFalse(BaiduPlaceNameSheetDetector.isVisible(page, 1080, 2280))
        assertNull(BaiduPromotionDetector.fromNodes(page, 1080, 2280))
    }

    @Test fun missingCancelCanStillDismissThroughBackdrop() {
        val page = map(fixture()) { n -> n.copy(children = n.children.filterNot { it.text == "取消" }) }
        assertTrue(BaiduPlaceNameSheetDetector.isVisible(page, 1080, 2280))
        assertNull(BaiduPlaceNameSheetDetector.cancelableSheet(page, 1080, 2280))
        assertBackdropTarget(page)
    }

    @Test fun disabledOrNonClickableCancelDoesNotBlockBackdropDismissal() {
        for (cancel in listOf(NodeSnapshot(text = "取消", enabled = false, clickable = true, className = "android.view.View"),
            NodeSnapshot(text = "取消", clickable = false, className = "android.view.View"))) {
            val page = map(fixture()) { if (it.text == "取消") cancel else it }
            assertNull(BaiduPlaceNameSheetDetector.cancelableSheet(page, 1080, 2280))
            assertBackdropTarget(page)
        }
    }

    @Test fun multipleCancelsOrMultipleMenusAreAmbiguous() {
        val duplicateCancel = map(fixture()) { n ->
            if (n.children.size == 3 && n.children[1].text == "复制地点名称")
                n.copy(children = n.children + n.children.last()) else n
        }
        val page = fixture()
        val duplicateMenu = page.copy(children = page.children + page.children.last())
        for (candidate in listOf(duplicateCancel, duplicateMenu)) {
            assertTrue(BaiduPlaceNameSheetDetector.isVisible(candidate, 1080, 2280))
            assertNull(BaiduPromotionDetector.fromNodes(candidate, 1080, 2280))
        }
    }

    @Test fun invalidCancelCoordinatesAreNeverUsedForBackdropTap() {
        val page = map(fixture()) { if (it.text == "取消") it.copy(bounds = Rect(1200, 2140, 1600, 2280)) else it }
        assertNull(BaiduPlaceNameSheetDetector.cancelableSheet(page, 1080, 2280))
        assertBackdropTarget(page)
    }

    @Test fun backgroundCancelDoesNotOverrideTheMenuBackdrop() {
        val page = fixture().let { it.copy(children = it.children + NodeSnapshot(text = "取消", clickable = true, bounds = Rect(20, 300, 200, 400))) }
        assertBackdropTarget(page)
    }

    @Test fun dismissedSheetDoesNotTriggerAgain() {
        val page = map(fixture()) { n -> n.copy(children = n.children.filterNot { it.children.any { c -> c.text == "复制地点名称" } }) }
        assertFalse(BaiduPlaceNameSheetDetector.isVisible(page, 1080, 2280))
        assertNull(BaiduPromotionDetector.fromNodes(page, 1080, 2280))
    }

    @Test fun appSnapshotUsesFullWindowAndAllowsWebViewRounding() {
        // MIUI reports 1080x2068 metrics for a 1080x2280 window; WebView rounds by three pixels.
        val page = fixture("/baidu-place-name-sheet-app.xml")
        assertBackdropTarget(page, 1080, 2068)
        assertEquals(Rect(0, 2142, 1083, 2283), BaiduPlaceNameSheetDetector.cancelableSheet(page, 1080, 2068)?.cancel?.bounds)
    }

    @Test fun majorOutOfWindowBoundsAreNotARoundingDifference() {
        val page = map(fixture("/baidu-place-name-sheet-app.xml")) {
            if (it.children.size == 3 && it.children[1].text == "复制地点名称")
                it.copy(bounds = Rect(0, 1872, 1300, 2500)) else it
        }
        assertNull(BaiduPromotionDetector.fromNodes(page, 1080, 2068))
    }

    @Test fun backdropScalesWithTheCapturedScreen() {
        val page = map(fixture()) { n ->
            val b = n.bounds
            n.copy(bounds = Rect(b.left / 2, b.top / 2, b.right / 2, b.bottom / 2))
        }
        assertBackdropTarget(page, 540, 1034)
    }

    @Test fun disabledCopyRowIsNotEvidenceForATappableBackdrop() {
        val page = map(fixture()) { if (it.text == "复制地点名称") it.copy(enabled = false) else it }
        assertNull(BaiduPlaceNameSheetDetector.outsideDismissBounds(page, 1080, 2280))
    }

    @Test fun capturedAddressMenuUsesBackdropWithFullWindowCoordinates() {
        val page = fixture("/baidu-address-sheet-app.xml")
        assertTrue(BaiduPlaceNameSheetDetector.isVisible(page, 1080, 2068))
        assertBackdropTarget(page, 1080, 2068)
        assertEquals(Rect(0, 2142, 1083, 2283),
            BaiduPlaceNameSheetDetector.cancelableSheet(page, 1080, 2068)?.cancel?.bounds)
    }

    @Test fun addressMenuWithZeroBoundsCancelStillUsesBackdrop() {
        val page = map(fixture("/baidu-address-sheet-app.xml")) {
            if (it.text == "取消") it.copy(bounds = Rect()) else it
        }
        assertBackdropTarget(page, 1080, 2068)
    }

    @Test fun addressCopyLabelOutsideTheMenuDoesNotQualify() {
        val page = map(fixture("/baidu-address-sheet-app.xml")) {
            if (it.text == "复制地址") it.copy(text = "其他操作") else it
        }.let { it.copy(children = it.children + NodeSnapshot(text = "复制地址", clickable = true)) }
        assertFalse(BaiduPlaceNameSheetDetector.isVisible(page, 1080, 2068))
        assertNull(BaiduPromotionDetector.fromNodes(page, 1080, 2068))
    }

    @Test fun addressMenuWithoutDetailContextDoesNotQualify() {
        val page = map(fixture("/baidu-address-sheet-app.xml")) {
            if (it.text == "地点详情") it.copy(text = "搜索结果") else it
        }
        assertFalse(BaiduPlaceNameSheetDetector.isVisible(page, 1080, 2068))
        assertNull(BaiduPromotionDetector.fromNodes(page, 1080, 2068))
    }
}
