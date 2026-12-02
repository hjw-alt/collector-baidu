package com.tigercode.evcollector.recovery

import com.tigercode.evcollector.core.model.NodeSnapshot
import com.tigercode.evcollector.core.model.Rect

internal data class RecoveryPageNode(
    val nodeId: String,
    val parentId: String?,
    val kind: String,
    val position: String,
    val labels: List<String>,
    val clickable: Boolean,
    val enabled: Boolean,
    val scrollable: Boolean,
    val controlId: String?,
)

internal data class RecoveryPageStructure(val nodes: List<RecoveryPageNode>, val truncated: Boolean)
internal data class RecoveryPageControl(
    val nodeId: String,
    val label: String,
    val purpose: String,
    val position: String,
)

/** A structural summary, never raw text, resource IDs, editable contents or screen coordinates. */
internal object BaiduRecoveryPage {
    private const val MAX_NODES = 64
    private const val MAX_DEPTH = 32
    private const val MAX_CONTROLS = 6
    private val spacing = Regex("\\s+")
    private val retryLabels = setOf("重试", "点击重试", "重新尝试", "重新加载", "重新加载页面", "刷新", "点击刷新", "刷新页面", "retry", "reload", "try again")
    private val homeLabels = setOf("返回首页", "回到首页", "回首页", "返回地图", "回到地图", "地图首页")
    private val backLabels = setOf("返回", "上一页", "返回上一页", "back")
    private val pageLabels = retryLabels + homeLabels + backLabels + setOf(
        "首页", "地图", "我的", "打车", "搜索", "取消", "清空", "关闭", "关闭广告", "跳过广告", "关闭弹窗", "关闭弹层",
        "暂不需要", "以后再说", "稍后再说", "我知道了", "立即领取", "立即更新", "去看看", "查看详情", "了解更多",
        "正在加载", "正在检索", "加载中", "加载失败", "请求失败", "网络异常", "网络连接失败", "网络错误", "网络不给力",
        "电价", "分时电价", "充电价格", "电价详情", "电桩", "充电桩", "空闲", "快充", "慢充", "营业时间", "详情", "站点详情",
        "广告", "推广", "版本更新", "地点名称", "没有找到相关结果", "暂无结果", "换个搜索词", "×", "✕", "✖",
    )
    private val statusLabels = setOf("正在加载", "正在检索", "加载中", "加载失败", "请求失败", "网络异常", "网络连接失败", "网络错误", "网络不给力")

    internal data class Control(val hint: RecoveryPageControl, val node: NodeSnapshot)

    fun controls(root: NodeSnapshot, loadError: Boolean): List<Control> {
        if (!root.bounds.isValid) return emptyList()
        val found = mutableListOf<Pair<NodeSnapshot, Pair<String, String>>>()
        var visited = 0
        var overflow = false
        fun visit(node: NodeSnapshot, depth: Int) {
            if (!node.visibleToUser || node.password || editable(node)) return
            if (++visited > 512 || depth > MAX_DEPTH) { overflow = true; return }
            if (node.enabled && node.clickable && !node.scrollable && contains(root.bounds, node.bounds) &&
                node.bounds.width * 5L <= root.bounds.width * 4L && node.bounds.height * 4L <= root.bounds.height) {
                val label = buttonLabel(node)
                val purpose = when {
                    loadError && label in retryLabels -> "RETRY_LOAD"
                    label in homeLabels -> "MAP_HOME"
                    label in backLabels && position(node.bounds, root.bounds) == "TOP_LEFT" -> "NAVIGATE_BACK"
                    else -> null
                }
                if (label != null && purpose != null) found += node to (label to purpose)
            }
            // A clickable container is one target; never offer a nested target from it.
            if (!node.clickable) for (child in node.children) {
                if (overflow) break
                visit(child, depth + 1)
            }
        }
        visit(root, 0)
        if (overflow || found.size > MAX_CONTROLS) return emptyList()
        val counts = found.groupingBy { it.second }.eachCount()
        return found.filter { counts[it.second] == 1 }.mapIndexed { index, (node, data) ->
            Control(RecoveryPageControl("r" + (index + 1), data.first, data.second, position(node.bounds, root.bounds)), node)
        }
    }

    fun structure(root: NodeSnapshot, dialogs: List<BaiduDialogNodes.Control>, controls: List<Control>): RecoveryPageStructure {
        val nodes = mutableListOf<RecoveryPageNode>()
        var truncated = false
        fun visit(node: NodeSnapshot, parentId: String?, depth: Int) {
            if (!node.visibleToUser || node.password) return
            if (nodes.size == MAX_NODES || depth > MAX_DEPTH) { truncated = true; return }
            val id = "p" + (nodes.size + 1)
            val input = editable(node)
            val labels = if (input) emptyList() else listOf(node.text, node.contentDescription)
                .map(::normalize).flatMap { text ->
                    when {
                        text in pageLabels -> listOf(text)
                        else -> statusLabels.filter { it in text }
                    }
                }.distinct().sorted()
            val kind = when {
                input -> "INPUT_REDACTED"
                node.className.endsWith("WebView") -> "WEB_CONTENT"
                node.className.endsWith("Dialog") -> "DIALOG"
                node.scrollable -> "SCROLL_CONTAINER"
                node.className.endsWith("ImageButton") -> "ICON_BUTTON"
                node.className.endsWith("Button") -> "BUTTON"
                node.clickable -> "CLICKABLE_CONTROL"
                node.className.endsWith("ImageView") -> "IMAGE"
                node.children.isNotEmpty() -> "CONTAINER"
                else -> "TEXT"
            }
            val controlId = dialogs.firstOrNull { it.node === node }?.hint?.nodeId
                ?: controls.firstOrNull { it.node === node }?.hint?.nodeId
            nodes += RecoveryPageNode(id, parentId, kind, position(node.bounds, root.bounds), labels,
                node.clickable, node.enabled, node.scrollable, controlId)
            if (!input) for (child in node.children) {
                if (nodes.size == MAX_NODES) { truncated = true; break }
                visit(child, id, depth + 1)
            }
        }
        visit(root, null, 0)
        return RecoveryPageStructure(nodes, truncated)
    }

    private fun buttonLabel(node: NodeSnapshot): String? {
        val labels = mutableSetOf<String>()
        var count = 0
        fun visit(current: NodeSnapshot, first: Boolean): Boolean {
            if (!current.visibleToUser) return true
            if (++count > 32 || current.password || editable(current) || (!first && current.clickable)) return false
            listOf(current.text, current.contentDescription).map(::normalize).filterTo(labels) { it.isNotEmpty() }
            return labels.size <= 1 && current.children.all { visit(it, false) }
        }
        return if (visit(node, true)) labels.singleOrNull() else null
    }

    private fun editable(node: NodeSnapshot): Boolean = node.className.endsWith("EditText") ||
        node.className.endsWith("AutoCompleteTextView") || node.viewId.endsWith(":id/tvSearchBoxInput")

    private fun normalize(text: String): String = text.trim().lowercase().replace(spacing, " ")

    private fun contains(outer: Rect, inner: Rect): Boolean = inner.isValid && outer.isValid &&
        inner.left >= outer.left && inner.top >= outer.top && inner.right <= outer.right && inner.bottom <= outer.bottom

    private fun position(bounds: Rect, screen: Rect): String {
        if (!bounds.isValid || !screen.isValid) return "UNKNOWN"
        val col = (3L * (bounds.centerX.toLong() - screen.left) / screen.width).toInt().coerceIn(0, 2)
        val row = (3L * (bounds.centerY.toLong() - screen.top) / screen.height).toInt().coerceIn(0, 2)
        return listOf("TOP", "MIDDLE", "BOTTOM")[row] + "_" + listOf("LEFT", "CENTER", "RIGHT")[col]
    }
}
