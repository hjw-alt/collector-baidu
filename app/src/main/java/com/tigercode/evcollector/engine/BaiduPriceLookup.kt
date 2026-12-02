package com.tigercode.evcollector.engine

import com.tigercode.evcollector.core.model.NodeSnapshot
import com.tigercode.evcollector.core.model.StationDetail

data class BaiduPriceLookupResult(val detail: StationDetail, val sheet: NodeSnapshot?)

/** Resume this detail once after a dismissed overlay; never requeue or repeat the whole station. */
internal suspend fun lookupBaiduPriceWithPopupRecovery(
    initialDetail: StationDetail,
    popupRevision: () -> Long,
    lookup: suspend (StationDetail) -> BaiduPriceLookupResult,
    onResume: suspend () -> Unit,
): BaiduPriceLookupResult {
    val before = popupRevision()
    val first = lookup(initialDetail)
    if (first.sheet != null || popupRevision() == before) return first
    onResume()
    return lookup(first.detail)
}
