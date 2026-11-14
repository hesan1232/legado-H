package io.legado.app.ui.book.read.page.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 容器盒子「一个盒子只画一次」的分组判据（P4-26 / 未做项清单 #37）。
 *
 * 守的是三条最容易写错的语义：
 * 1. `firstLine` 开组 / `lastLine` 闭组 —— 两个相邻同底色卡片**不能**并成一块；
 * 2. 容器多段（中间段两端都是 false）**必须**并在一组；
 * 3. 左右边界不一致（float 绕排）**必须**退回逐行。
 */
class BoxGroupTest {

    private fun geom(
        top: Float,
        bottom: Float = top + 30f,
        left: Float = 20f,
        right: Float = 580f,
        extendTop: Float = 0f,
        extendBottom: Float = 0f,
        gapBefore: Float = BoxSeam.NO_NEIGHBOR,
        gapAfter: Float = BoxSeam.NO_NEIGHBOR,
        seam: Float = 0.5f,
        firstLine: Boolean = false,
        lastLine: Boolean = false
    ) = BoxGroup.LineGeom(
        left = left, right = right, top = top, bottom = bottom,
        extendTop = extendTop, extendBottom = extendBottom,
        gapBefore = gapBefore, gapAfter = gapAfter, seam = seam,
        firstLine = firstLine, lastLine = lastLine
    )

    /* ---------------- 基本分组 ---------------- */

    @Test
    fun noBoxAtAll_allNone() {
        val plans = BoxGroup.plan(listOf(null, null))
        assertEquals(2, plans.size)
        plans.forEach { assertEquals(BoxGroup.Role.NONE, it.role) }
    }

    @Test
    fun singleLineBox_ownerIsWhole_spanCoversTheLine() {
        val plans = BoxGroup.plan(listOf(geom(top = 100f, firstLine = true, lastLine = true)))
        assertEquals(BoxGroup.Role.WHOLE, plans[0].role)
        val span = plans[0].span!!
        assertEquals(100f, span.top, 0.001f)
        assertEquals(130f, span.bottom, 0.001f)
        assertTrue(span.firstLine)
        assertTrue(span.lastLine)
    }

    /**
     * 一个段落排成 3 行：只有首行画，其余两行必须 NONE ——
     * 否则每段行界都会再叠一层（这就是用户看到的「每行一道白线」）。
     */
    @Test
    fun multiLineBox_onlyFirstLineDraws() {
        val plans = BoxGroup.plan(
            listOf(
                geom(top = 0f, firstLine = true),
                geom(top = 30f),
                geom(top = 60f, lastLine = true)
            )
        )
        assertEquals(BoxGroup.Role.WHOLE, plans[0].role)
        assertEquals(BoxGroup.Role.NONE, plans[1].role)
        assertEquals(BoxGroup.Role.NONE, plans[2].role)
        // 整块必须覆盖到末行的落脚点
        val span = plans[0].span!!
        assertEquals(0f, span.top, 0.001f)
        assertEquals(90f, span.bottom, 0.001f)
    }

    /**
     * 🔴 两个相邻、同底色的独立卡片必须分成两组。
     *
     * 用「背景签名」当判据会把它们并成一块 ⇒ 中间本该有的分隔边框消失。
     */
    @Test
    fun twoAdjacentSameStyleCards_stayTwoGroups() {
        val plans = BoxGroup.plan(
            listOf(
                geom(top = 0f, firstLine = true, lastLine = true),
                geom(top = 60f, firstLine = true, lastLine = true)
            )
        )
        assertEquals(BoxGroup.Role.WHOLE, plans[0].role)
        assertEquals(BoxGroup.Role.WHOLE, plans[1].role)
        assertEquals(0f, plans[0].span!!.top, 0.001f)
        assertEquals(30f, plans[0].span!!.bottom, 0.001f)
        assertEquals(60f, plans[1].span!!.top, 0.001f)
        assertEquals(90f, plans[1].span!!.bottom, 0.001f)
    }

    /**
     * 🔴 容器盒子横跨多段：中间段两端都是 false，必须并在一组 ——
     * 用「实例同一性」当判据会把它们拆开，段距空隙又露出来。
     */
    @Test
    fun containerSpanningParagraphs_mergesIntoOneGroup() {
        val plans = BoxGroup.plan(
            listOf(
                geom(top = 0f, firstLine = true, extendBottom = 8f),   // 段1 首行
                geom(top = 60f, extendTop = 8f, extendBottom = 8f),    // 段2
                geom(top = 120f, lastLine = true, extendTop = 8f)      // 段3 末行
            )
        )
        assertEquals(BoxGroup.Role.WHOLE, plans[0].role)
        assertEquals(BoxGroup.Role.NONE, plans[1].role)
        assertEquals(BoxGroup.Role.NONE, plans[2].role)
        // 整块从首行顶到末行底，段距空隙被盖住
        assertEquals(0f, plans[0].span!!.top, 0.001f)
        assertEquals(150f, plans[0].span!!.bottom, 0.001f)
    }

    /**
     * 跨页：本页只是盒子的中段（首行 first=false、末行 last=false）
     * ⇒ 仍然是一组，但上下边框/圆角都不画。
     */
    @Test
    fun pageMiddleSlice_noTopOrBottomEdge() {
        val plans = BoxGroup.plan(listOf(geom(top = 0f), geom(top = 30f)))
        assertEquals(BoxGroup.Role.WHOLE, plans[0].role)
        assertEquals(BoxGroup.Role.NONE, plans[1].role)
        val span = plans[0].span!!
        assertEquals(false, span.firstLine)
        assertEquals(false, span.lastLine)
    }

    /* ---------------- 退回逐行 ---------------- */

    /**
     * float 绕排让某一行变窄/右移 ⇒ 盒子不是矩形，整块画会盖错，
     * 必须退回逐行（此时每一行都要画，span 只用来挑阴影 owner）。
     */
    @Test
    fun nonRectangularBox_fallsBackToPerLine() {
        val plans = BoxGroup.plan(
            listOf(
                geom(top = 0f, firstLine = true),
                geom(top = 30f, right = 400f),   // 绕排区内的窄行
                geom(top = 60f, lastLine = true)
            )
        )
        plans.forEach { assertEquals(BoxGroup.Role.PER_LINE, it.role) }
        // 退回时 span 仍要给（阴影 owner 要用），且 owner 还是第一行
        assertEquals(0, plans[0].span!!.ownerIndex)
        assertNotNull(plans[1].span)
    }

    @Test
    fun tinyEdgeDifference_staysWhole() {
        // 0.3px 在容差内（抗锯齿级别的差异不该触发回退）
        val plans = BoxGroup.plan(
            listOf(
                geom(top = 0f, firstLine = true),
                geom(top = 30f, right = 579.7f),
                geom(top = 60f, lastLine = true)
            )
        )
        assertEquals(BoxGroup.Role.WHOLE, plans[0].role)
    }

    /* ---------------- 几何：extend / gap / seam ---------------- */

    @Test
    fun extendIsUsedAtBoxEnds() {
        val plans = BoxGroup.plan(
            listOf(
                geom(top = 100f, firstLine = true, extendTop = 6f),
                geom(top = 130f, lastLine = true, extendBottom = 4f)
            )
        )
        val span = plans[0].span!!
        assertEquals(94f, span.top, 0.001f)      // 100 - 6
        assertEquals(164f, span.bottom, 0.001f)  // 160 + 4
    }

    @Test
    fun halfLineGapExtendsBoxEnds_takesMaxNotSum() {
        // 上方紧邻一个同背景行（gap=10）⇒ 分到 5 + 0.5 叠缝；extend=2 更少 ⇒ 取 5.5
        val plans = BoxGroup.plan(
            listOf(
                geom(top = 100f, firstLine = true, extendTop = 2f, gapBefore = 10f),
                geom(top = 130f, lastLine = true)
            )
        )
        assertEquals(94.5f, plans[0].span!!.top, 0.001f)
    }

    @Test
    fun noNeighbor_doesNotEatSeam() {
        // 一侧没有同背景邻居 ⇒ 只吃 extend，不加叠缝（否则盒子端点会整体外扩）
        val plans = BoxGroup.plan(
            listOf(geom(top = 100f, firstLine = true, lastLine = true, extendTop = 0f))
        )
        assertEquals(100f, plans[0].span!!.top, 0.001f)
    }

    @Test
    fun nullLineSplitsGroups() {
        // 中间夹一行没有盒子的正文 ⇒ 前后各成一组
        val plans = BoxGroup.plan(
            listOf(
                geom(top = 0f, firstLine = true, lastLine = true),
                null,
                geom(top = 90f, firstLine = true, lastLine = true)
            )
        )
        assertEquals(BoxGroup.Role.WHOLE, plans[0].role)
        assertNull(plans[1].span)
        assertEquals(BoxGroup.Role.WHOLE, plans[2].role)
    }

    /* ---------------- P4-47：盒尾兜底收口 ---------------- */

    @Test
    fun closingRows_marksEndOfRunWhoseBoxDoesNotContinue() {
        val a = Any()
        val rows = BoxGroup.closingRows(listOf(a, a, a)) { false }
        assertEquals(listOf(2), rows)
    }

    @Test
    fun closingRows_skipsBoxThatContinuesOnNextPage() {
        val a = Any()
        assertTrue(BoxGroup.closingRows(listOf(a, a)) { true }.isEmpty())
    }

    @Test
    fun closingRows_onlyLastRunOfSameBox() {
        // 同一个盒子被一段正文打断（不该发生，但要保证只在「连续段尾」收口）
        val a = Any()
        val rows = BoxGroup.closingRows(listOf(a, null, a)) { false }
        assertEquals(listOf(0, 2), rows)
    }

    @Test
    fun closingRows_identityNotEquality() {
        /* 两张 CSS 完全相同的独立卡片：值相等但**不是同一个实例**，
         * 必须各自收口（用 equals 会把它们并成一块，中间那道边框就没了）。 */
        val a = java.util.ArrayList<String>()
        val b = java.util.ArrayList<String>()
        assertEquals(a, b)
        val rows = BoxGroup.closingRows(listOf(a, b)) { false }
        assertEquals(listOf(0, 1), rows)
    }

    @Test
    fun closingRows_noBoxNoRow() {
        assertTrue(BoxGroup.closingRows(listOf(null, null)) { false }.isEmpty())
    }
}
