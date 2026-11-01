package io.legado.app.model.localBook.epubcss

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P4-20：百分比 `margin` / `padding` 按**包含块宽度**折算。
 *
 * ## 钉的是什么
 *
 * CSS 规定百分比 margin/padding 相对包含块**宽度**（上下方向也一样）。
 * P4-20 之前解析层一律按 `百分比 × 字号` 折成 px，真书后果：
 *
 * - 《诡秘之主》`.box{margin:0 50% 0 0}`：本该只占左半页，实际缩进 25px 都不到；
 * - `.book-title{margin:45% auto}`：本该把标题推到版面中部，实际只推了 20px；
 * - 凡人 `margin:125% auto 0`：卷首页的标题几乎贴着页顶。
 *
 * 所以这里钉三件事：**解析层不换算**（存比例）、**排版层按宽度换**（[EpubBox.resolvedFor]）、
 * **落盘往返不丢**（`B|`/`K|` 尾部 8 格）。
 */
class EpubPercentMarginTest {

    private val baseSize = 20f

    private fun build(html: String, css: String = ""): List<EpubParagraph> {
        val doc = Jsoup.parse(
            if (css.isBlank()) {
                html
            } else {
                "<html><head><style>$css</style></head><body>$html</body></html>"
            }
        )
        val computer = EpubStyleComputer(
            baseTextSizePx = baseSize,
            baseTextColor = 0xFF000000.toInt(),
            loadCss = { _, _ -> "" }
        )
        return EpubParagraphBuilder(
            baseTextSizePx = baseSize,
            defaultIndentEm = 2f,
            defaultAlign = EpubParaAlign.JUSTIFY
        ).build(doc.body(), computer, "")
    }

    /** 《诡秘之主》制作说明卡片同款写法。 */
    @Test
    fun percentMargin_isKeptAsRatioNotFoldedToFontSize() {
        val box = build("<p class='box'>x</p>", ".box{margin:0 50% 0 0}")
            .single().box
        assertNotNull("有百分比 margin 就必须有盒子（否则排版层没机会折宽度）", box)
        assertEquals("右外边距不能按字号折算成像素", 0f, box!!.margin.rightPx, 0.001f)
        assertEquals(0.5f, box.marginRatio.right, 0.001f)
        assertEquals(0f, box.marginRatio.left, 0.001f)
    }

    /** `.book-title{margin:45% auto}`：上下都按宽度算（`auto` 归零）。 */
    @Test
    fun percentMargin_shorthandAppliesToAllFourSides() {
        val box = build("<p>x</p>", "p{margin:45% auto}").single().box
        assertNotNull(box)
        assertEquals(0.45f, box!!.marginRatio.top, 0.001f)
        assertEquals(0.45f, box.marginRatio.bottom, 0.001f)
        assertEquals(0f, box.marginRatio.left, 0.001f)
        assertEquals(0f, box.marginRatio.right, 0.001f)
    }

    /** 真假混合：`margin:2em 3% 2em auto`（道诡异仙）。 */
    @Test
    fun mixedUnits_splitBetweenPxAndRatio() {
        val box = build("<p>x</p>", "p{margin:2em 3% 2em auto}").single().box
        assertNotNull(box)
        assertEquals("em 部分仍按字号折成 px", 40f, box!!.margin.topPx, 0.01f)
        assertEquals(40f, box.margin.bottomPx, 0.01f)
        assertEquals(0f, box.margin.rightPx, 0.001f)
        assertEquals(0.03f, box.marginRatio.right, 0.001f)
    }

    /** `padding` 同一条规范（道诡异仙 `padding:3% 10% 5%`）。 */
    @Test
    fun percentPadding_alsoBecomesRatio() {
        val box = build("<p>x</p>", "p{padding:3% 10% 5%}").single().box
        assertNotNull(box)
        assertEquals(0.03f, box!!.paddingRatio.top, 0.001f)
        assertEquals(0.10f, box.paddingRatio.left, 0.001f)
        assertEquals(0.10f, box.paddingRatio.right, 0.001f)
        assertEquals(0.05f, box.paddingRatio.bottom, 0.001f)
        assertEquals(0f, box.padding.topPx, 0.001f)
    }

    /** 负百分比（`margin:5% -5%`，道诡异仙）不能被夹成 0。 */
    @Test
    fun negativePercent_isPreserved() {
        val box = build("<p>x</p>", "p{margin:5% -5%}").single().box
        assertNotNull(box)
        assertEquals(-0.05f, box!!.marginRatio.right, 0.001f)
        assertEquals(0.05f, box.marginRatio.top, 0.001f)
    }

    @Test
    fun resolvedFor_multipliesByContainerWidth() {
        val box = build("<p>x</p>", "p{margin:0 50% 0 0;padding:10%}").single().box!!
        val resolved = box.resolvedFor(400f)
        assertEquals("50% × 400 = 200px", 200f, resolved.margin.rightPx, 0.01f)
        assertEquals("10% × 400 = 40px（四边都按宽度）", 40f, resolved.padding.topPx, 0.01f)
        assertEquals(40f, resolved.padding.bottomPx, 0.01f)
        assertTrue("折完不能再留比例，否则下次会再折一次", resolved.marginRatio.isZero)
        assertTrue(resolved.paddingRatio.isZero)
    }

    /** 无比例时必须返回**自身**：background 图缓存按 box 实例命中。 */
    @Test
    fun resolvedFor_withoutRatio_returnsSameInstance() {
        val box = build("<p>x</p>", "p{margin:2em}").single().box!!
        assertSame(box, box.resolvedFor(400f))
    }

    @Test
    fun resolvedFor_isIdempotent() {
        val box = build("<p>x</p>", "p{margin:0 50% 0 0}").single().box!!
        val once = box.resolvedFor(400f)
        val twice = once.resolvedFor(400f)
        assertEquals(200f, twice.margin.rightPx, 0.01f)
    }

    /** `margin:5% -5%` 折出来是负的像素，排版层才能做「反向重叠」。 */
    @Test
    fun resolvedFor_keepsNegativeResult() {
        val box = build("<p>x</p>", "p{margin:5% -5%}").single().box!!
        assertEquals(-20f, box.resolvedFor(400f).margin.rightPx, 0.01f)
    }

    /** 没有百分比时 `hasGeometry` 也不能被误判成「有几何」而白造盒子。 */
    @Test
    fun plainParagraph_hasNoRatioAndNoBox() {
        val para = build("<p>x</p>", "p{}").single()
        assertNull("普通段落不该有盒子", para.box)
    }

    /** 只有百分比 margin 的段落也必须有盒子（否则排版层折不了、行宽也收不了）。 */
    @Test
    fun percentOnlyMargin_stillProducesBox() {
        val para = build("<p>x</p>", "p{margin-left:10%}").single()
        assertNotNull(para.box)
        assertTrue(para.box!!.hasGeometry)
    }

    // ---------------- 落盘往返 ----------------

    private fun roundTrip(paras: List<EpubParagraph>): List<EpubParagraph> {
        val encoded = EpubStructuredContent.encode(paras, baseSize)
        return EpubStructuredContent.decode(encoded).paragraphs
    }

    @Test
    fun encodeDecode_keepsPercentRatios() {
        val box = build("<p>x</p>", "p{margin:0 50% 0 0;padding:2% 3% 4% 5%}")
            .single().box!!
        val back = roundTrip(listOf(EpubParagraph(text = "x", type = EpubParaType.BODY, box = box))).single()
        val rb = back.box
        assertNotNull(rb)
        assertEquals(0.5f, rb!!.marginRatio.right, 0.001f)
        assertEquals(0.02f, rb.paddingRatio.top, 0.001f)
        assertEquals(0.03f, rb.paddingRatio.right, 0.001f)
        assertEquals(0.04f, rb.paddingRatio.bottom, 0.001f)
        assertEquals(0.05f, rb.paddingRatio.left, 0.001f)
    }

    /** 老缓存（`B|` 行没有尾部 8 格）必须容忍成「没有百分比」，而不是整段盒子作废。 */
    @Test
    fun decode_oldCacheWithoutRatioFields_isTolerated() {
        val box = build("<p>x</p>", "p{margin:1em}").single().box!!
        val encoded = EpubStructuredContent.encode(listOf(EpubParagraph(text = "x", type = EpubParaType.BODY, box = box)), baseSize)
        /* 老格式的 `B|` 行是「B + 34 个字段」。把多出来的比例格切掉即可。 */
        val older = encoded.lineSequence().joinToString("\n") { line ->
            if (!line.startsWith("B|")) return@joinToString line
            val f = line.split('|').toMutableList()
            while (f.size > 35) f.removeAt(f.lastIndex)
            f.joinToString("|")
        }
        val back = EpubStructuredContent.decode(older).paragraphs.single().box
        assertNotNull("老缓存也要读得出盒子", back)
        assertTrue(back!!.marginRatio.isZero)
        assertEquals("老缓存的 px margin 仍然有效", 20f, back.margin.topPx, 0.01f)
    }
}
