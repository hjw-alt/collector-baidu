package com.tigercode.evcollector.core

import com.tigercode.evcollector.core.parser.BaiduStationIdentityMatcher
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BaiduStationIdentityMatcherTest {
    private val task = "畅行重卡超充站(106国道岗李店街北路东站)"
    private val actual = "畅行兆瓦液冷超级充电站(106国道岗李店街北路东站)"

    @Test
    fun acceptsReversedBrandAndCompleteSiteFromShengkunPhoneScreen() {
        val task = "河南晟坤重卡快充1站(金冠智充汽车充电站)"
        val actual = "金冠智充充电站(河南晟坤重卡快充1站)"
        assertTrue(BaiduStationIdentityMatcher.matchesReversedBrandWrapper(task, actual))
        assertTrue(BaiduStationIdentityMatcher.matchesReversedBrandWrapper(actual, task))
        assertTrue(BaiduStationIdentityMatcher.matchesReversedBrandWrapper(
            task, actual.replace('(', '（').replace(')', '）'),
        ))
    }

    @Test
    fun reversedWrapperRejectsOtherVisibleJinguanStations() {
        val task = "河南晟坤重卡快充1站(金冠智充汽车充电站)"
        for (site in listOf(
            "公铁港重卡快速充电站", "德平南门重卡超级快充电站(24把枪)",
            "聚鑫重卡充电站", "乾丰新能源重卡充电站", "鑫淼汽车快充站",
            "平顶山众之城集中式快速充电站有限公司",
        )) assertFalse(site, BaiduStationIdentityMatcher.matchesReversedBrandWrapper(task, "金冠智充充电站($site)"))
    }

    @Test
    fun reversedWrapperPreservesFullSiteNumbersPowerDirectionsAndPhase() {
        val task = "河南晟坤重卡快充1站(金冠智充汽车充电站)"
        for (site in listOf(
            "河南晟坤重卡快充2站", "河南晟坤重卡快充站", "晟坤重卡快充1站",
            "河南晟坤快充1站", "河南晟坤重卡快充1站东", "河南晟坤重卡快充1站一期",
            "河南晟坤重卡快充1站400kW", "河南晟坤重卡快充1站(南门)",
        )) assertFalse(site, BaiduStationIdentityMatcher.matchesReversedBrandWrapper(task, "金冠智充充电站($site)"))
        assertFalse(BaiduStationIdentityMatcher.matchesReversedBrandWrapper(
            task.replace("1站", "1站240kW"), "金冠智充充电站(河南晟坤重卡快充1站400kW)",
        ))
    }

    @Test
    fun reversedWrapperRequiresTheSameCompleteBrand() {
        val task = "河南晟坤重卡快充1站(金冠智充汽车充电站)"
        for (brand in listOf("金冠", "金冠智充新能源", "金冠智充400kW", "京冠智充")) {
            assertFalse(brand, BaiduStationIdentityMatcher.matchesReversedBrandWrapper(
                task, "${brand}充电站(河南晟坤重卡快充1站)",
            ))
        }
    }

    @Test
    fun reversedWrapperRejectsGenericOrIncompleteTitles() {
        val task = "河南晟坤重卡快充1站(金冠智充汽车充电站)"
        val actual = "金冠智充充电站(河南晟坤重卡快充1站)"
        for (candidate in listOf(
            actual.dropLast(1), actual + "2号", actual + "(北门)",
            actual.replace("快充1站", "快充…"), actual.replace("1站", "1站..."),
        )) assertFalse(candidate, BaiduStationIdentityMatcher.matchesReversedBrandWrapper(task, candidate))
        for (site in listOf("充电站", "汽车充电站", "重卡充电站", "新能源充电站", "东站")) {
            assertFalse(site, BaiduStationIdentityMatcher.matchesReversedBrandWrapper(
                "$site(金冠智充充电站)", "金冠智充充电站($site)",
            ))
        }
        assertFalse(BaiduStationIdentityMatcher.matchesReversedBrandWrapper(
            "河南晟坤重卡快充1站(汽车充电站)", "汽车充电站(河南晟坤重卡快充1站)",
        ))
        assertFalse(BaiduStationIdentityMatcher.matchesReversedBrandWrapper(task, task))
    }

    @Test
    fun acceptsChangedChargingDescriptorsForSameBrandAndFullSite() {
        assertTrue(BaiduStationIdentityMatcher.matchesDescriptorVariant(task, actual))
        assertTrue(BaiduStationIdentityMatcher.matchesDescriptorVariant(actual, task))
        assertTrue(BaiduStationIdentityMatcher.matchesDescriptorVariant(task, actual.replace('(', '（').replace(')', '）')))
        assertTrue(BaiduStationIdentityMatcher.matchesDescriptorVariant(
            "畅行重卡超充站(飞砂走石重卡站(无梁服务区))",
            "畅行兆瓦液冷超级充电站(飞砂走石重卡站(无梁服务区))",
        ))
    }

    @Test
    fun rejectsDifferentSiteDirectionRoadNumberStationNumberPowerAndPhase() {
        for (candidate in listOf(
            actual.replace("路东", "路西"), actual.replace("106", "107"),
            actual.replace("北路", "南路"), actual.replace("岗李店", "岗李庄"),
            actual.replace("东站", "东站2号"), actual.replace("东站", "东站一期"),
            actual.replace("东站", "东站400kW"),
        )) {
            assertFalse(candidate, BaiduStationIdentityMatcher.matchesDescriptorVariant(task, candidate))
        }
        assertFalse(BaiduStationIdentityMatcher.matchesDescriptorVariant(
            task.replace("东站", "东站240kW"), actual.replace("东站", "东站400kW"),
        ))
    }

    @Test
    fun rejectsDifferentBrandsAndPreservesNonDescriptorBrandWords() {
        assertFalse(BaiduStationIdentityMatcher.matchesDescriptorVariant(task, actual.replace("畅行", "畅通")))
        assertFalse(BaiduStationIdentityMatcher.matchesDescriptorVariant(task, actual.replace("畅行", "畅行新能源")))
        assertFalse(BaiduStationIdentityMatcher.matchesDescriptorVariant(
            task, actual.replace("兆瓦", "400kW"),
        ))
    }

    @Test
    fun rejectsGenericAndIncompleteIdentities() {
        for (candidate in listOf(actual.dropLast(1), actual + "2号", actual.replace("东站", "东…"))) {
            assertFalse(candidate, BaiduStationIdentityMatcher.matchesDescriptorVariant(task, candidate))
        }
        assertFalse(BaiduStationIdentityMatcher.matchesDescriptorVariant(
            "重卡超充站(106国道岗李店街北路东站)", "兆瓦液冷充电站(106国道岗李店街北路东站)",
        ))
        assertFalse(BaiduStationIdentityMatcher.matchesDescriptorVariant(
            "畅行重卡超充站(重卡充电站)", "畅行兆瓦液冷充电站(重卡充电站)",
        ))
        assertFalse(BaiduStationIdentityMatcher.matchesDescriptorVariant(
            task, "畅行兆瓦液冷超级充电站106国道岗李店街北路东站",
        ))
    }
    @Test
    fun acceptsSameBrandLocalityWithMovedChargingWordsAndVillageSuffix() {
        val task = "京能汽车充电站(续发重卡充电站小滹沱站)"
        val actual = "京能新能源充电站(续发重卡小滹沱村充电站)"
        assertTrue(BaiduStationIdentityMatcher.matchesVillageStationVariant(task, actual))
        assertTrue(BaiduStationIdentityMatcher.matchesVillageStationVariant(actual, task))
        assertTrue(BaiduStationIdentityMatcher.matchesVillageStationVariant(task,
            actual.replace('(', '（').replace(')', '）')))
        assertTrue(BaiduStationIdentityMatcher.matchesVillageStationVariant(task,
            actual.replace("小滹沱村", "小滹沱")))
    }

    @Test
    fun villageVariantPreservesBrandLocalityDirectionNumbersPowerAndPhase() {
        val task = "京能汽车充电站(续发重卡充电站小滹沱站)"
        val actual = "京能新能源充电站(续发重卡小滹沱村充电站)"
        for (candidate in listOf(
            actual.replace("京能", "京东"), actual.replace("小滹沱村", "庙口"),
            actual.replace("小滹沱村", "淇县107高村"), actual.replace("村充电站", "村东充电站"),
            actual.replace("村充电站", "村2号充电站"), actual.replace("村充电站", "村一期充电站"),
            actual.replace("村充电站", "村400kW充电站"), actual.replace("续发重卡", "续发"),
            actual.dropLast(1), actual + "2号", actual.replace("小滹沱村", "小滹…"),
        )) assertFalse(candidate, BaiduStationIdentityMatcher.matchesVillageStationVariant(task, candidate))
        assertFalse(BaiduStationIdentityMatcher.matchesVillageStationVariant(
            "京能充电站(小村东充电站)", "京能新能源充电站(小东村充电站)"))
        assertFalse(BaiduStationIdentityMatcher.matchesVillageStationVariant(
            "京能充电站(重卡充电站)", "京能新能源充电站(重卡村充电站)"))
        assertFalse(BaiduStationIdentityMatcher.matchesVillageStationVariant(
            "充电站(续发重卡小滹沱站)", "新能源充电站(续发重卡小滹沱村充电站)"))
    }

    @Test
    fun acceptsSameBrandAndCompleteSiteWithAffordablePileSuffix() {
        val task = "云快充汽车充电站(蓝鑫重卡充电站)"
        val actual = "云快充充电站(蓝鑫重卡平价桩)"
        assertTrue(BaiduStationIdentityMatcher.matchesAffordablePileVariant(task, actual))
        assertTrue(BaiduStationIdentityMatcher.matchesAffordablePileVariant(actual, task))
        assertTrue(BaiduStationIdentityMatcher.matchesAffordablePileVariant(task,
            actual.replace('(', '（').replace(')', '）')))
        assertTrue(BaiduStationIdentityMatcher.matchesAffordablePileVariant(
            task.replace("充电站)", "超充站)"), actual))
    }

    @Test
    fun affordablePileVariantPreservesFullBrandSiteAndQualifiers() {
        val task = "云快充汽车充电站(蓝鑫重卡充电站)"
        val actual = "云快充充电站(蓝鑫重卡平价桩)"
        for (candidate in listOf(
            actual.replace("云快充", "星星"), actual.replace("蓝鑫", "蓝新"),
            actual.replace("蓝鑫重卡", "蓝鑫"), actual.replace("蓝鑫重卡", "中澳迎宾高速口重卡"),
            actual.replace("平价桩", "东平价桩"), actual.replace("平价桩", "2号平价桩"),
            actual.replace("平价桩", "400kW平价桩"), actual.replace("平价桩", "一期平价桩"),
            actual.dropLast(1), actual + "2号", actual.replace("蓝鑫重卡", "蓝鑫重…"),
        )) assertFalse(candidate, BaiduStationIdentityMatcher.matchesAffordablePileVariant(task, candidate))
        assertFalse(BaiduStationIdentityMatcher.matchesAffordablePileVariant(
            "云快充充电站(重卡充电站)", "云快充充电站(重卡平价桩)"))
        assertFalse(BaiduStationIdentityMatcher.matchesAffordablePileVariant(
            "云快充充电站(蓝鑫平价重卡充电站)", "云快充充电站(蓝鑫重卡平价桩)"))
        assertFalse(BaiduStationIdentityMatcher.matchesAffordablePileVariant(
            "云快充充电站(蓝鑫重卡路东充电站)", "云快充充电站(蓝鑫重卡路西平价桩)"))
    }

}
