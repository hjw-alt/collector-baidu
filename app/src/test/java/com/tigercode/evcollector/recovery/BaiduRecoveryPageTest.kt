package com.tigercode.evcollector.recovery

import com.google.gson.Gson
import com.tigercode.evcollector.core.model.NodeSnapshot
import com.tigercode.evcollector.core.model.PageKind
import com.tigercode.evcollector.core.model.Rect
import org.junit.Assert.*
import org.junit.Test

class BaiduRecoveryPageTest {
    private fun root(vararg children: NodeSnapshot) = NodeSnapshot(bounds = Rect(0, 0, 540, 1080), children = children.toList())
    private fun button(label: String, bounds: Rect = Rect(150, 460, 390, 520)) =
        NodeSnapshot(text = label, className = "android.widget.Button", clickable = true, bounds = bounds)
    private fun evidence(root: NodeSnapshot) = BaiduAiRecoveryPolicy.evidence(root, RecoveryStage.READ_DETAIL, RecoveryCause.STAGE_TIMEOUT)!!
    private fun reply(content: String) = Gson().toJson(mapOf("choices" to listOf(
        mapOf("finish_reason" to "stop", "message" to mapOf("content" to content)),
    )))

    @Test fun hierarchyPreservesStructureWithoutPrivateContent() {
        val input = NodeSnapshot(text = "私人搜索词 13312345678", contentDescription = "secret-input",
            className = "android.widget.EditText", bounds = Rect(12, 65, 520, 132),
            children = listOf(NodeSnapshot(text = "加载中")))
        val retry = button("重试")
        val web = NodeSnapshot(className = "android.webkit.WebView", bounds = Rect(0, 160, 540, 1080), children = listOf(
            NodeSnapshot(text = "站点名称和地址 私人站 88341", viewId = "private-view-id", className = "private-widget-class"),
            NodeSnapshot(text = "网络异常，请检查网络后重试"), retry,
        ))
        val data = evidence(root(input, web))
        val nodes = data.pageStructure.nodes
        val webHint = nodes.single { it.kind == "WEB_CONTENT" }
        assertEquals("p1", webHint.parentId)
        assertEquals(webHint.nodeId, nodes.single { it.controlId == "r1" }.parentId)
        assertEquals("RETRY_LOAD", data.pageControls.single().purpose)
        assertEquals("MIDDLE_CENTER", data.pageControls.single().position)
        assertTrue(nodes.single { it.kind == "INPUT_REDACTED" }.labels.isEmpty())
        assertFalse(nodes.any { "加载中" in it.labels })
        val request = DeepSeekRecoveryClient.requestBody(data)
        for (privateValue in listOf("私人搜索词", "13312345678", "secret-input", "88341", "private-view-id", "private-widget-class", "460")) {
            assertFalse(privateValue, request.contains(privateValue))
        }
        assertTrue(request.contains("网络异常"))
        assertTrue(request.contains("parentId"))
        assertTrue(request.contains("pageStructure"))
    }

    @Test fun retryRequiresErrorAndUniqueUnchangedControl() {
        val retry = button("重试")
        assertTrue(evidence(root(retry)).pageControls.isEmpty())
        val screen = AiRecoveryScene(5, root(NodeSnapshot(text = "加载失败"), retry))
        val data = evidence(screen.snapshot)
        assertEquals(setOf("r1"), data.clickableNodeIds)
        assertEquals(retry, BaiduAiRecoveryPolicy.clickNodeTarget(screen, screen, "r1"))
        assertNull(BaiduAiRecoveryPolicy.clickNodeTarget(screen, screen.copy(windowId = 6), "r1"))
        assertNull(BaiduAiRecoveryPolicy.clickNodeTarget(screen, screen.copy(snapshot = root(retry)), "r1"))
        assertEquals(RecoveryRecommendation(RecoveryDecision.CLICK_NODE, "r1", "网络异常，点击重试"),
            DeepSeekRecoveryClient.parse(reply("""{"action":"CLICK_NODE","nodeId":"r1","reason":"网络异常，点击重试"}"""),
                data.allowedActions, data.clickableNodeIds))
    }

    @Test fun navigationOffersExplicitHomeAndTopLeftBack() {
        val back = button("返回", Rect(5, 50, 80, 120))
        val home = button("返回首页", Rect(150, 900, 390, 960))
        val data = evidence(root(back, home, button("首页"), button("领取奖励")))
        assertEquals(listOf("NAVIGATE_BACK", "MAP_HOME"), data.pageControls.map { it.purpose })
        assertTrue(evidence(root(button("返回"))).pageControls.isEmpty())
    }

    @Test fun unsafeAndAmbiguousControlsAreExcluded() {
        val retry = button("重试")
        val error = NodeSnapshot(text = "网络异常")
        for (children in listOf(
            listOf(retry, retry.copy(bounds = Rect(150, 600, 390, 660))),
            listOf(retry.copy(enabled = false)), listOf(retry.copy(visibleToUser = false)),
            listOf(retry.copy(className = "android.widget.EditText")),
            listOf(retry.copy(contentDescription = "领取奖励")),
            listOf(retry.copy(bounds = Rect(0, 200, 540, 900))),
            listOf(retry.copy(children = listOf(button("重试")))),
        )) {
            assertTrue(evidence(root(error, *children.toTypedArray())).pageControls.isEmpty())
        }
    }

    @Test fun overlayPreventsBackgroundClicksAndWaits() {
        val data = evidence(root(NodeSnapshot(text = "广告"), NodeSnapshot(text = "正在加载"),
            NodeSnapshot(text = "加载失败"), button("重试"), button("返回首页")))
        assertTrue(data.pageControls.isEmpty())
        assertFalse(RecoveryDecision.WAIT in data.allowedActions)
        assertNull(BaiduAiRecoveryPolicy.evidence(root(NodeSnapshot(text = "安全验证"), button("返回首页")),
            RecoveryStage.READ_DETAIL, RecoveryCause.STAGE_TIMEOUT))
    }

    @Test fun waitIsOfferedOnlyForLoadingAndKeepsServerCompatibility() {
        assertTrue(RecoveryDecision.WAIT in evidence(root(NodeSnapshot(text = "正在加载"))).allowedActions)
        assertFalse(RecoveryDecision.WAIT in evidence(root(NodeSnapshot(text = "加载失败"))).allowedActions)
        assertNull(RecoveryDecision.WAIT.telemetryAction)
        assertEquals("CLICK_NODE", RecoveryDecision.CLICK_NODE.telemetryAction)
    }

    @Test fun structureIsBoundedAndOmitsSensitiveSubtrees() {
        val hidden = NodeSnapshot(visibleToUser = false, children = listOf(NodeSnapshot(text = "重试")))
        val password = NodeSnapshot(password = true, children = listOf(NodeSnapshot(text = "返回首页")))
        val short = BaiduRecoveryPage.structure(root(hidden, password, button("返回")), emptyList(), emptyList())
        assertEquals(2, short.nodes.size)
        val many = root(*(1..200).map { NodeSnapshot(text = "private row " + it) }.toTypedArray())
        val large = BaiduRecoveryPage.structure(many, emptyList(), emptyList())
        assertEquals(64, large.nodes.size)
        assertTrue(large.truncated)
        var deep = button("重试")
        repeat(50) { deep = root(deep) }
        assertTrue(BaiduRecoveryPage.structure(deep, emptyList(), emptyList()).truncated)
    }

    @Test fun responseReasonIsStrictlyTypedBoundedAndSingleLine() {
        val allowed = setOf(RecoveryDecision.WAIT)
        assertEquals(RecoveryRecommendation(RecoveryDecision.WAIT, reason = "正在加载，先短暂观察"),
            DeepSeekRecoveryClient.parse(reply("""{"action":"WAIT","reason":"正在加载，先短暂观察"}"""), allowed))
        for (content in listOf(
            """{"action":"WAIT","reason":""}""", """{"action":"WAIT","reason":"first","reason":"again"}""",
            """{"action":"WAIT","reason":"first\nsecond"}""", """{"action":"WAIT","reason":true}""",
            """{"action":"WAIT","nodeId":"r1"}""", Gson().toJson(mapOf("action" to "WAIT", "reason" to "长".repeat(121))),
        )) assertNull(content, DeepSeekRecoveryClient.parse(reply(content), allowed))
        assertNull(DeepSeekRecoveryClient.parse(reply("""{"action":"WAIT"}"""), setOf(RecoveryDecision.PAUSE_AND_BACK)))
    }

    @Test fun followUpIncludesOnlyClassifiedOutcomeHistory() {
        val history = listOf(RecoveryObservation(1, RecoveryDecision.WAIT, null, PageKind.UNKNOWN,
            PageKind.UNKNOWN, RecoveryStepOutcome.UNCHANGED))
        val data = evidence(root(NodeSnapshot(text = "加载中")))
        val request = Gson().fromJson(DeepSeekRecoveryClient.requestBody(data, history), Map::class.java)
        val messages = request["messages"] as List<*>
        val user = Gson().fromJson((messages[1] as Map<*, *>)["content"] as String, Map::class.java)
        val sent = (user["history"] as List<*>).single() as Map<*, *>
        assertEquals("WAIT", sent["action"])
        assertEquals("UNCHANGED", sent["outcome"])
        assertEquals("UNKNOWN", sent["afterPage"])
        assertFalse(sent.containsKey("snapshot"))
    }
    @Test fun unknownPopupDoesNotExposeBackgroundPageControls() {
        val screen = root(NodeSnapshot(text = "加载失败"), button("重试"), button("返回首页"))
        val popup = BaiduAiRecoveryPolicy.evidence(screen, RecoveryStage.READ_DETAIL, RecoveryCause.POPUP)!!
        assertTrue(popup.pageControls.isEmpty())
        assertFalse(RecoveryDecision.CLICK_NODE in popup.allowedActions)
    }

}
