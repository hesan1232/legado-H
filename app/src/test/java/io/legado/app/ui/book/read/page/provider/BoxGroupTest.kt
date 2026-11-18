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
        lastLine: Boolean = false,
        boxKey: Any? = null
    ) = BoxGroup.LineGeom(
        left = left, right = right, top = top, bottom = bottom,
        extendTop = extendTop, extendBottom = extendBottom,
        gapBefore = gapBefore, gapAfter = gapAfter, seam = seam,
        firstLine = firstLine, lastLine = lastLine, boxKey = boxKey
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

    /* ---------------- P4-49：容器组里的子盒子行 ---------------- */

    @Test
    fun childBoxRow_doesNotBreakContainerIntoPerLine() {
        /* 《道诡异仙》制作说明：`div.zzsm` 容器里夹着 `p.fg`（自带 border-top 的分隔线）。
         * 子盒子行的左右边界与容器不同（差 1em），**不能**因此把整张卡片判成
         * 「不是矩形」—— 那会让卡片退回逐行绘制，真机表现是一道道横带。 */
        val container = Any()
        val child = Any()
        val plans = BoxGroup.plan(
            listOf(
                geom(top = 100f, left = 20f, right = 580f, firstLine = true, boxKey = container),
                geom(top = 130f, left = 45f, right = 555f, boxKey = child),
                geom(top = 160f, left = 20f, right = 580f, lastLine = true, boxKey = container)
            )
        )
        assertEquals(BoxGroup.Role.WHOLE, plans[0].role)
        assertEquals(BoxGroup.Role.SELF, plans[1].role)
        assertEquals(BoxGroup.Role.NONE, plans[2].role)
    }

    @Test
    fun childBoxRow_spanStaysOnItsOwnLine() {
        val container = Any()
        val child = Any()
        val plans = BoxGroup.plan(
            listOf(
                geom(top = 100f, firstLine = true, boxKey = container),
                geom(top = 130f, left = 45f, right = 555f,
                    firstLine = true, lastLine = true, boxKey = child),
                geom(top = 160f, lastLine = true, boxKey = container)
            )
        )
        val self = plans[1].span
        assertNotNull(self)
        assertEquals(45f, self!!.left, 0.01f)
        assertEquals(555f, self.right, 0.01f)
        assertEquals(130f, self.top, 0.01f)
        assertEquals(160f, self.bottom, 0.01f)
        // 子盒子是单行盒，四个角都要画
        assertTrue(self.firstLine)
        assertTrue(self.lastLine)
    }

    @Test
    fun containerSpanIgnoresChildRowEdges() {
        /* 容器矩形必须由**同盒子行**决定：子盒子行既不拉左/右边，也不拉下沿 */
        val container = Any()
        val child = Any()
        val plans = BoxGroup.plan(
            listOf(
                geom(top = 100f, bottom = 130f, left = 20f, right = 580f,
                    firstLine = true, boxKey = container),
                geom(top = 130f, bottom = 260f, left = 45f, right = 555f, boxKey = child),
                geom(top = 260f, bottom = 290f, left = 20f, right = 580f,
                    lastLine = true, boxKey = container)
            )
        )
        val span = plans[0].span!!
        assertEquals(20f, span.left, 0.01f)
        assertEquals(580f, span.right, 0.01f)
        // 下沿落在容器自己的末行（290），不是子盒子行的 260
        assertEquals(290f, span.bottom, 0.01f)
        assertTrue(span.lastLine)
    }

    @Test
    fun floatWrappedRows_stillFallBackToPerLine() {
        /* 同盒子行宽度不一致（float 绕排）仍然必须退回逐行 —— 不能因为「有子盒子行」
         * 就放过这条检查，否则整块背景会盖住绕排图。 */
        val container = Any()
        val plans = BoxGroup.plan(
            listOf(
                geom(top = 100f, left = 20f, right = 580f, firstLine = true, boxKey = container),
                geom(top = 130f, left = 200f, right = 580f, boxKey = container),
                geom(top = 160f, left = 20f, right = 580f, lastLine = true, boxKey = container)
            )
        )
        plans.forEach { assertEquals(BoxGroup.Role.PER_LINE, it.role) }
    }

    /* ---------------- P4-50：同一个盒子不能有多个首行 ---------------- */

    @Test
    fun duplicatedFirstLineOnSameBox_mergedIntoOneGroup() {
        /* 真机症状：卡片变成一条条横带。成因是每一段都被标成「首行 + 末行」
         * （标记落在错误的行上），于是每段各自画一次整盒。
         * 同一个盒子对象不可能有两个首行 —— 后续重复的首行必须降级。 */
        val card = Any()
        val plans = BoxGroup.plan(
            listOf(
                geom(top = 100f, firstLine = true, lastLine = true, boxKey = card),
                geom(top = 130f, firstLine = true, lastLine = true, boxKey = card),
                geom(top = 160f, firstLine = true, lastLine = true, boxKey = card)
            )
        )
        assertEquals(BoxGroup.Role.WHOLE, plans[0].role)
        assertEquals(BoxGroup.Role.NONE, plans[1].role)
        assertEquals(BoxGroup.Role.NONE, plans[2].role)
        // 整块矩形从第一行顶到最后一行底
        assertEquals(100f, plans[0].span!!.top, 0.01f)
        assertEquals(190f, plans[0].span!!.bottom, 0.01f)
    }

    @Test
    fun duplicatedLastLineOnSameBox_droppedUntilRealEnd() {
        val card = Any()
        val plans = BoxGroup.plan(
            listOf(
                geom(top = 100f, firstLine = true, boxKey = card),
                geom(top = 130f, lastLine = true, boxKey = card),
                geom(top = 160f, lastLine = true, boxKey = card)
            )
        )
        // 中间那个「末行」被降级 ⇒ 组一直延伸到真正最后一行
        assertEquals(BoxGroup.Role.NONE, plans[1].role)
        assertEquals(BoxGroup.Role.NONE, plans[2].role)
        assertEquals(190f, plans[0].span!!.bottom, 0.01f)
        assertTrue(plans[0].span!!.lastLine)
    }

    @Test
    fun twoDistinctCardsWithSameCss_staySeparate() {
        /* 两张 CSS 相同的独立卡片（不同实例）不能被合并 —— 各自 had 首末行 */
        val a = Any()
        val b = Any()
        val plans = BoxGroup.plan(
            listOf(
                geom(top = 100f, firstLine = true, lastLine = true, boxKey = a),
                geom(top = 200f, firstLine = true, lastLine = true, boxKey = b)
            )
        )
        assertEquals(BoxGroup.Role.WHOLE, plans[0].role)
        assertEquals(BoxGroup.Role.WHOLE, plans[1].role)
    }

    /* ---------------- P4-53：容器里夹着自带首行的分隔线 ---------------- */

    @Test
    fun separatorWithOwnFirstLine_doesNotSplitContainer() {
        /* 真机症状（第六轮）：卡片被切成「上半张 / 版权声明 / 注」几段横带。
         * 成因是 `p.fg`（分隔线，自带 border-top）**自己是单行盒 ⇒ firstLine=true**，
         * 老规则「遇到 firstLine 就结束上一组」于是在它前面把卡片切开。
         * 判据必须看「owner 在这段之后还有没有行」，而不是看对方自报了什么。 */
        val card = Any()
        val rule = Any()
        val plans = BoxGroup.plan(
            listOf(
                geom(top = 100f, firstLine = true, boxKey = card),
                geom(top = 130f, boxKey = card),
                geom(top = 160f, firstLine = true, lastLine = true, boxKey = rule),
                geom(top = 170f, boxKey = card),
                geom(top = 200f, lastLine = true, boxKey = card)
            )
        )
        assertEquals(BoxGroup.Role.WHOLE, plans[0].role)
        assertEquals(BoxGroup.Role.NONE, plans[1].role)
        assertEquals(BoxGroup.Role.SELF, plans[2].role)
        assertEquals(BoxGroup.Role.NONE, plans[3].role)
        assertEquals(BoxGroup.Role.NONE, plans[4].role)
        /* 关键：卡片是一整块，从首行顶到末行底，中间的缝也被盖住 */
        val span = plans[0].span!!
        assertEquals(100f, span.top, 0.01f)
        assertEquals(230f, span.bottom, 0.01f)
        assertTrue(span.firstLine)
        assertTrue(span.lastLine)
    }

    @Test
    fun separatorWithOwnFirstLine_keepsItsOwnGeometry() {
        val card = Any()
        val rule = Any()
        val plans = BoxGroup.plan(
            listOf(
                geom(top = 100f, firstLine = true, boxKey = card),
                geom(top = 130f, left = 45f, right = 555f,
                    firstLine = true, lastLine = true, boxKey = rule),
                geom(top = 160f, lastLine = true, boxKey = card)
            )
        )
        val self = plans[1].span!!
        assertEquals(45f, self.left, 0.01f)
        assertEquals(555f, self.right, 0.01f)
        assertEquals(130f, self.top, 0.01f)
        assertEquals(160f, self.bottom, 0.01f)
    }

    @Test
    fun multiRowForeignBoxInsideContainer_isGroupedByItself() {
        /* 容器里夹着一个**多行**的外来盒子（嵌套 div）：容器仍是一整块，
         * 外来盒子自己在内部按自己的行分组（递归），不是逐行乱画。 */
        val card = Any()
        val inner = Any()
        val plans = BoxGroup.plan(
            listOf(
                geom(top = 100f, firstLine = true, boxKey = card),
                geom(top = 130f, left = 45f, right = 555f, firstLine = true, boxKey = inner),
                geom(top = 160f, left = 45f, right = 555f, boxKey = inner),
                geom(top = 190f, left = 45f, right = 555f, lastLine = true, boxKey = inner),
                geom(top = 220f, lastLine = true, boxKey = card)
            )
        )
        assertEquals(BoxGroup.Role.WHOLE, plans[0].role)
        assertEquals(BoxGroup.Role.WHOLE, plans[1].role)
        assertEquals(BoxGroup.Role.NONE, plans[2].role)
        assertEquals(BoxGroup.Role.NONE, plans[3].role)
        assertEquals(BoxGroup.Role.NONE, plans[4].role)
        assertEquals(250f, plans[0].span!!.bottom, 0.01f)
        // 外层照样画满上下边；内层是完整的盒子
        assertTrue(plans[0].span!!.firstLine)
        assertTrue(plans[0].span!!.lastLine)
        assertTrue(plans[1].span!!.firstLine)
        assertTrue(plans[1].span!!.lastLine)
        assertEquals(220f, plans[1].span!!.bottom, 0.01f)
    }

    @Test
    fun foreignBoxEscapingContainer_endsTheGroup() {
        /* 外来盒子的行一直延续到容器之后 ⇒ 它不是嵌在里面的，本组必须收手
         *（否则会把下一块当成自己的背景画进去） */
        val card = Any()
        val next = Any()
        val plans = BoxGroup.plan(
            listOf(
                geom(top = 100f, firstLine = true, lastLine = true, boxKey = card),
                geom(top = 130f, firstLine = true, boxKey = next),
                geom(top = 160f, lastLine = true, boxKey = next)
            )
        )
        assertEquals(BoxGroup.Role.WHOLE, plans[0].role)
        assertEquals(BoxGroup.Role.WHOLE, plans[1].role)
        assertEquals(BoxGroup.Role.NONE, plans[2].role)
        assertEquals(130f, plans[0].span!!.bottom, 0.01f)
        assertEquals(190f, plans[1].span!!.bottom, 0.01f)
    }

    /* ---------------- P4-51：章级账本（不猜、只看实例） ---------------- */

    @Test
    fun chapterEdges_firstAndLastByInstance() {
        val card = Any()
        val edges = BoxGroup.chapterEdges(listOf(null, card, card, card, null))
        assertEquals(BoxGroup.Edge(false, false), edges[0])
        assertEquals(BoxGroup.Edge(true, false), edges[1])
        assertEquals(BoxGroup.Edge(false, false), edges[2])
        assertEquals(BoxGroup.Edge(false, true), edges[3])
        assertEquals(BoxGroup.Edge(false, false), edges[4])
    }

    @Test
    fun chapterEdges_nestedOwnBoxDoesNotBreakCard() {
        /* 容器中间夹一条「自带 border-top 的空段」：它的盒子是**另一个实例**，
         * 不能把卡片的首末行搅乱（卡片仍以自己第一次/最后一次出现的行端点）。 */
        val card = Any()
        val rule = Any()
        val edges = BoxGroup.chapterEdges(listOf(card, card, rule, card, card))
        assertTrue(edges[0].isFirst)
        assertTrue(edges[4].isLast)
        // 分隔线自己单行成盒 ⇒ 同时是首和末
        assertEquals(BoxGroup.Edge(true, true), edges[2])
        // 卡片第三行之后还有内容 ⇒ 它不是末行
        assertTrue(!edges[1].isLast)
    }

    @Test
    fun chapterEdges_crossPageBoxOnlyEndsOnce() {
        /* 跨页时两页的行是**摊平**传进来的：盒子的末行只出现在整章最后一行，
         * 中间页的最后一行不是末行（否则每页底都会画一条横线）。 */
        val card = Any()
        val page1 = listOf<Any?>(card, card)
        val page2 = listOf<Any?>(card, card)
        val edges = BoxGroup.chapterEdges(page1 + page2)
        assertTrue(edges[0].isFirst)
        assertTrue(!edges[1].isLast)
        assertTrue(!edges[2].isFirst)
        assertTrue(edges[3].isLast)
    }

    @Test
    fun chapterEdges_twoCardsWithSameCss_stayIndependent() {
        val a = Any()
        val b = Any()
        val edges = BoxGroup.chapterEdges(listOf(a, a, b, b))
        assertTrue(edges[1].isLast)
        assertTrue(edges[2].isFirst)
    }
}
