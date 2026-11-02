package io.legado.app.model.localBook.epubcss

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P4-16：逐段 `word-spacing`。
 *
 * ## 为什么单独立一组用例
 *
 * 它和 `letter-spacing` 只差「作用对象」，但错的方式完全不同：
 * 字距写错是「每个字之间都松一格」，词距写错是「整行右边缘对不上」——
 * 后者在真机上极难判断是词距还是对齐算错。所以这里既钉**取值**（em → px、继承），
 * 也钉**落盘**（第 21 格、老缓存容忍），字宽叠加那一半在
 * `ParagraphSpacingTest` 里钉。
 *
 * ## 样书现状
 *
 * 仓库里 5 本 epub **都没有** `word-spacing`（扫描 `*.css` 与内嵌 `<style>` 全为 0 命中）。
 * 也就是说这条能力目前是「按规范补齐」而不是「修某本书」——
 * 真机验证得等一本实际写了它的书，这一点必须先说清楚。
 */
class EpubWordSpacingTest {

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

    @Test
    fun emValue_isFoldedToPx() {
        // 0.1em × 20px = 2px
        val paras = build("<p>hello world</p>", "p{word-spacing:0.1em}")
        assertEquals(1, paras.size)
        assertEquals(2f, paras[0].wordSpacingPx, 0.01f)
    }

    @Test
    fun pxValue_isScaledWithFontSize() {
        // P4-28：CSS px 按 baseTextSizePx/16 缩放（base=20 ⇒ ×1.25），不再原样照搬
        val paras = build("<p>hello world</p>", "p{word-spacing:3px}")
        assertEquals(3.75f, paras[0].wordSpacingPx, 0.01f)
    }

    @Test
    fun normal_meansZero() {
        val paras = build("<p>hello world</p>", "p{word-spacing:normal}")
        assertEquals(0f, paras[0].wordSpacingPx, 0.01f)
    }

    @Test
    fun inheritsFromAncestor() {
        // 与 letter-spacing 同为继承属性：写在 body 上要能到段落
        val paras = build("<p>hello world</p>", "body{word-spacing:0.2em}")
        assertEquals(4f, paras[0].wordSpacingPx, 0.01f)
    }

    @Test
    fun letterAndWordSpacing_areRecordedSeparately() {
        // 两个属性各自落各的字段，不能串（串了就是「中文也变宽」或者「西文不变宽」）
        val paras = build(
            "<p>hello world</p>",
            "p{letter-spacing:1px;word-spacing:5px}"
        )
        // P4-28：px 按 base/16 缩放 ⇒ 1px→1.25、5px→6.25
        assertEquals(1.25f, paras[0].letterSpacingPx, 0.01f)
        assertEquals(6.25f, paras[0].wordSpacingPx, 0.01f)
    }

    @Test
    fun roundTripsThroughCache() {
        val para = EpubParagraph(
            type = EpubParaType.BODY,
            text = "hello world",
            wordSpacingPx = 3.5f
        )
        val back = EpubStructuredContent.decode(EpubStructuredContent.encode(listOf(para), baseSize))
        assertEquals(1, back.size)
        assertEquals(3.5f, back[0].wordSpacingPx, 0.01f)
    }

    @Test
    fun oldCacheWithoutWordSpacingField_stillReadsParagraph() {
        // 🔴 老缓存（P4-14 及更早）的 `P|` 行没有第 21 格。追加字段必须宽容读：
        // 取不到当「没写」，绝不能把整段作废（作废就是丢正文）。
        val para = EpubParagraph(type = EpubParaType.BODY, text = "老缓存", letterSpacingPx = 1f)
        val raw = EpubStructuredContent.encode(listOf(para), baseSize)
        val pLine = raw.lines().first { it.startsWith("P|") }
        val trimmed = pLine.substringBeforeLast('|')
        assertTrue("削掉之后确实少了一格", trimmed != pLine)
        val back = EpubStructuredContent.decode(raw.replace(pLine, trimmed))
        assertEquals(1, back.size)
        assertEquals("老缓存", back[0].text)
        assertEquals(1f, back[0].letterSpacingPx, 0.01f)
        assertEquals(0f, back[0].wordSpacingPx, 0.01f)
    }

    @Test
    fun paragraphWithoutWordSpacing_keepsZero() {
        val paras = build("<p>一二三</p>", "p{letter-spacing:1px}")
        assertNotNull(paras.firstOrNull())
        assertEquals(0f, paras[0].wordSpacingPx, 0.01f)
    }
}
