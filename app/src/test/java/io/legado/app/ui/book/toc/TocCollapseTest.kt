package io.legado.app.ui.book.toc

import io.legado.app.data.entities.BookChapter
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 目录折叠（P4-14）。
 *
 * 真机现象：点一下卷名，整份目录变空白。根因是「不在折叠子树里」用了 `-1` 当哨兵，
 * 而 `tocLevelOf` 缺键返回 **0** ⇒ `0 > -1` 恒真 ⇒ 每一项都被过滤掉。
 * 这几个用例就是把那几条边界钉死。
 */
class TocCollapseTest {

    private fun chapter(index: Int, level: Int?, title: String = "第${index}章"): BookChapter =
        BookChapter(index = index, title = title).also {
            /* 🔴 JVM 单测里**不能**走 `putVariable`：它会连带调 `putBigVariable` →
             * `RuleBigDataHelp` 静态初始化（依赖缓存目录），直接 `ClassNotFoundException`。
             * `variableMap` 本来就是 `variable` 串懒解析出来的，直接给串完全等价，
             * 而且键存在时 `getVariable` 不会再去问 `getBigVariable`。 */
            if (level != null) it.variable = """{"${BookChapter.TOC_LEVEL_KEY}":$level}"""
        }

    /** 卷1(0) / 1-1(1) / 1-2(1) / 卷2(0) / 2-1(1) */
    private fun twoVolumes() = listOf(
        chapter(0, 0, "第一卷 绯红"),
        chapter(1, 1, "第一章"),
        chapter(2, 1, "第二章"),
        chapter(3, 0, "第二卷"),
        chapter(4, 1, "第三章")
    )

    @Test
    fun noCollapsed_keepsEverything() {
        assertEquals(5, TocCollapse.filter(twoVolumes(), emptySet()).size)
    }

    @Test
    fun collapsedVolume_keepsItselfAndHidesChildren() {
        val out = TocCollapse.filter(twoVolumes(), setOf(0))
        assertEquals(listOf("第一卷 绯红", "第二卷", "第三章"), out.map { it.title })
    }

    @Test
    fun firstItemIsNeverDropped_levelStartsAtZero() {
        /* 哨兵口径回归：第一项在 MANY 实现里会因为 `level > sentinel` 被吞掉 */
        val out = TocCollapse.filter(twoVolumes(), setOf(3))
        assertEquals("第一卷 绯红", out.first().title)
        assertEquals(4, out.size)
    }

    @Test
    fun collapseSecondVolume_onlyItsSubtreeGoes() {
        val out = TocCollapse.filter(twoVolumes(), setOf(3))
        assertEquals(listOf("第一卷 绯红", "第一章", "第二章", "第二卷"), out.map { it.title })
    }

    @Test
    fun collapseLeaf_doesNothing() {
        val out = TocCollapse.filter(twoVolumes(), setOf(1))
        assertEquals(5, out.size)
    }

    @Test
    fun flatToc_missingLevelsStillSurvivesCollapse() {
        /* 老书没有 tocLevel ⇒ 全是 0 级。同级彼此独立：折叠任意一个都不该连带别的，
         * 「走到同级就停止」这条正是靠 `skipDeeperThan = level` 之后
         * 下一项 `level > limit` 为假来触发的。 */
        val flat = listOf(chapter(0, null, "一"), chapter(1, null, "二"), chapter(2, null, "三"))
        assertEquals(listOf("一", "二", "三"), TocCollapse.filter(flat, setOf(0)).map { it.title })
        assertEquals(listOf("一", "二", "三"), TocCollapse.filter(flat, setOf(-1)).map { it.title })
    }

    @Test
    fun threeLevels_nestedNodesCollapseTogether() {
        val toc = listOf(
            chapter(0, 0, "卷"),
            chapter(1, 1, "篇"),
            chapter(2, 2, "节"),
            chapter(3, 1, "篇2"),
            chapter(4, 0, "卷2")
        )
        assertEquals(
            listOf("卷", "篇", "篇2", "卷2"),
            TocCollapse.filter(toc, setOf(1)).map { it.title }
        )
        assertEquals(
            listOf("卷", "卷2"),
            TocCollapse.filter(toc, setOf(0)).map { it.title }
        )
    }
}
