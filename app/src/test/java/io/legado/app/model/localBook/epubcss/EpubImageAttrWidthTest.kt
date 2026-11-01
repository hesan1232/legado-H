package io.legado.app.model.localBook.epubcss

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P4-23：图片宽度也认 **HTML 属性** `width="85%"`。
 *
 * 现场：《龙族Ⅰ》作者简介页 `OEBPS/Text/writer.xhtml`
 * ```html
 * <div class="imgw duokan-image-static" style="margin-top: 16%">
 *   <img src="../Images/writer.png" width="85%"/>
 *   <p class="duokan-image-maintitle"><img src="../Images/sign_01.png" width="25%"/></p>
 * </div>
 * ```
 * 只读 CSS 的 `width` ⇒ 两张图都按 100% 版心宽画：85% 的照片撑满版心、
 * 25% 的书法签名撑成满宽巨型字，正文被挤到页外。
 */
class EpubImageAttrWidthTest {

    private val baseSize = 20f

    private fun build(html: String, css: String = ""): List<EpubParagraph> {
        val doc = Jsoup.parse(
            if (css.isBlank()) html else "<html><head><style>$css</style></head><body>$html</body></html>"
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
    fun imgWidthAttributePercent_isUsedAsWidthPercent() {
        val paras = build("<p><img src='a.png' width='85%'/></p>")
        val img = paras.single { it.type == EpubParaType.IMAGE }
        assertEquals(85f, img.widthPercent, 0.01f)
    }

    @Test
    fun nestedSmallImages_keepTheirOwnPercent() {
        val paras = build(
            "<div><img src='writer.png' width='85%'/>" +
                "<p><img src='sign.png' width='25%'/></p></div>"
        )
        val widths = paras.filter { it.type == EpubParaType.IMAGE }.map { it.widthPercent }
        assertEquals(listOf(85f, 25f), widths)
    }

    /** 像素属性（SVG 里的 `<image width="1000">`）是坐标，不是版心比例。 */
    @Test
    fun imgWidthAttributePx_isIgnored() {
        val paras = build("<p><img src='a.png' width='600'/></p>")
        val img = paras.single { it.type == EpubParaType.IMAGE }
        assertEquals("像素宽度不能被当成百分比", 0f, img.widthPercent, 0.01f)
    }

    /**
     * P4-26b：无单位像素属性是 **CSS px 展示宽**，进 [EpubParagraph.attrWidthPx]。
     *
     * 现场：《龙族Ⅰ》序幕 `<img src="logo.png" width="120"/>`，logo 自然尺寸
     * 1500×1500 —— 旧判据「无单位 → 忽略」让它按自然尺寸缩到版心宽，
     * 一张满屏方块图把章节标题顶走（多看按 120px 显示小 logo）。
     */
    @Test
    fun imgWidthAttributePx_becomesAttrWidthPx() {
        val paras = build("<p><img src='logo.png' width='120'/></p>")
        val img = paras.single { it.type == EpubParaType.IMAGE }
        assertEquals("无单位属性宽进 attrWidthPx", 120f, img.attrWidthPx, 0.01f)
        assertEquals("仍然不是百分比", 0f, img.widthPercent, 0.01f)
    }

    @Test
    fun imgWidthAttrPx_zeroOrGarbage_isZero() {
        val paras = build("<p><img src='a.png' width='0'/><img src='b.png' width='abc'/></p>")
        assertEquals(2, paras.count { it.type == EpubParaType.IMAGE })
        assertTrue(paras.filter { it.type == EpubParaType.IMAGE }.all { it.attrWidthPx == 0f })
    }

    /** 落盘往返：attrWidthPx 必须能过一遍缓存（`M|` 尾部追加格）。 */
    @Test
    fun attrWidthPx_roundTrips() {
        val paras = build("<p><img src='logo.png' width='120'/></p>")
        val encoded = EpubStructuredContent.encode(paras, baseSize)
        val back = EpubStructuredContent.decode(encoded).paragraphs
            .single { it.type == EpubParaType.IMAGE }
        assertEquals(120f, back.attrWidthPx, 0.01f)
    }

    /** CSS 与属性同时存在时取较大者（属性写得比样式宽，就按属性来）。 */
    @Test
    fun cssAndAttribute_takesTheLarger() {
        val paras = build(
            "<p><img src='a.png' width='90%'/></p>",
            "img{width:40%}"
        )
        val img = paras.single { it.type == EpubParaType.IMAGE }
        assertEquals(90f, img.widthPercent, 0.01f)
    }
}
