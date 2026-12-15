package com.pixellab.app.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 滤镜目录 / 风格预设的一致性测试。
 *
 * 这类测试防的是"新增滤镜时漏改某张表"：目录是单一数据源，
 * 但色标表、预设表、分类枚举是分散维护的，漏一处只会表现为
 * "图库里有个灰点"或"预设点了没反应"——跑一遍就全暴露。
 */
class CatalogTest {

    @Test
    fun chipsHaveUniqueKeys() {
        val keys = FilterCatalog.chips.map { it.key }
        assertEquals("滤镜 key 不允许重复", keys.size, keys.toSet().size)
    }

    @Test
    fun everyCategoryExceptCustomIsRepresented() {
        val grouped = FilterCatalog.byCategory()
        FilterCatalog.categoryOrder.forEach { cat ->
            assertTrue("分类 ${cat.name} 没有任何滤镜", grouped[cat]?.isNotEmpty() == true)
        }
    }

    @Test
    fun searchIsCaseInsensitiveAndMatchesLabel() {
        val byKey = FilterCatalog.search("canny").map { it.key }
        assertTrue("小写 canny 应命中 CANNY", byKey.contains("CANNY"))
        val byLabel = FilterCatalog.search("双边").map { it.key }
        assertTrue("按中文名搜索应命中 BILATERAL", byLabel.contains("BILATERAL"))
    }

    @Test
    fun emptySearchReturnsAll() {
        assertEquals(FilterCatalog.chips.size, FilterCatalog.search("  ").size)
    }

    @Test
    fun categoryOrderCoversAllCategories() {
        // 每个 chips 里用到的分类都必须出现在展示顺序里，否则"分类标签"会漏掉一组
        val used = FilterCatalog.chips.map { it.category }.toSet()
        assertTrue(FilterCatalog.categoryOrder.containsAll(used))
    }

    @Test
    fun stylePresetsPointToRegisteredFilters() {
        val keys = FilterCatalog.chips.map { it.key }.toSet()
        StylePreset.presets.forEach { p ->
            assertTrue("预设 ${p.name} 引用了未注册的滤镜 ${p.filterKey}", p.filterKey in keys)
            assertTrue("预设 ${p.name} 的强度应在 0..1", p.strength in 0f..1f)
            assertTrue("预设 ${p.name} 的亮度应在 -100..100", p.brightness in -100..100)
            assertTrue("预设 ${p.name} 的对比度应在 0..100", p.contrast in 0..100)
        }
    }

    @Test
    fun displayNameFallsBackToKey() {
        assertEquals("--", FilterCatalog.displayName(null))
        assertEquals("UNKNOWN_X", FilterCatalog.displayName("UNKNOWN_X"))
        assertEquals("锐化", FilterCatalog.displayName("SHARPEN"))
    }
}
