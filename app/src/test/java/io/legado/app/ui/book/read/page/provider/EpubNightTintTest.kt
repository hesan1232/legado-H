package io.legado.app.ui.book.read.page.provider

import io.legado.app.model.localBook.epubcss.EpubParaAlign
import io.legado.app.model.localBook.epubcss.EpubParagraphBuilder
import io.legado.app.model.localBook.epubcss.EpubStyleComputer
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * `EpubNightTint`：夜间纯数学反色的钉子（P4-21）。
 *
 * 每条断言都对着**实测数据**（用户 2026-11-01 在多看上逐条量出来的《诡秘之主》
 * 制作说明页）。这类「颜色对不对」的问题在真机上极难用肉眼判定，只能靠这张表钉死 ——
 * 一旦有人把反色写成「取补色」「按亮度反转」或干脆改成主题色，这里立刻红。
 */
class EpubNightTintTest {

    private fun rgb(r: Int, g: Int, b: Int, a: Int = 0xFF) =
        (a shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun invert_whiteBecomesBlack() {
        // .box-bg 背景 #FFFFFF
        assertEquals(rgb(0, 0, 0), EpubNightTint.invert(rgb(255, 255, 255)))
    }

    @Test
    fun invert_cyanBorderBecomesRed() {
        // .box 边框 #20F2f0 → #DF0D0F
        assertEquals(rgb(0xDF, 0x0D, 0x0F), EpubNightTint.invert(rgb(0x20, 0xF2, 0xF0)))
    }

    @Test
    fun invert_keepsAlpha() {
        // .box 背景 rgba(92,92,73,0.57) → rgba(163,163,182,0.57)
        val alpha = 145
        assertEquals(
            rgb(163, 163, 182, alpha),
            EpubNightTint.invert(rgb(92, 92, 73, alpha))
        )
    }

    @Test
    fun invert_titleColor() {
        // .box-title #C1B0CC → #3E4F33
        assertEquals(rgb(0x3E, 0x4F, 0x33), EpubNightTint.invert(rgb(0xC1, 0xB0, 0xCC)))
    }

    @Test
    fun invert_bodyColor() {
        // .box-txt #92EBA8 → #6D1457
        assertEquals(rgb(0x6D, 0x14, 0x57), EpubNightTint.invert(rgb(0x92, 0xEB, 0xA8)))
    }

    @Test
    fun invert_ruleColor() {
        // .box-line #A2906A → #5D6F95
        assertEquals(rgb(0x5D, 0x6F, 0x95), EpubNightTint.invert(rgb(0xA2, 0x90, 0x6A)))
    }

    @Test
    fun invert_noteColor() {
        // .box-note #E2DA9A → #1D2565
        assertEquals(rgb(0x1D, 0x25, 0x65), EpubNightTint.invert(rgb(0xE2, 0xDA, 0x9A)))
    }

    @Test
    fun apply_dayModeKeepsColor() {
        val c = rgb(0x20, 0xF2, 0xF0)
        assertEquals("白天一个字节都不能动", c, EpubNightTint.apply(c, night = false))
    }

    @Test
    fun invert_isInvolution() {
        val c = rgb(0x92, 0xEB, 0xA8, 0x91)
        assertEquals("反两次必须回到原色", c, EpubNightTint.invert(EpubNightTint.invert(c)))
    }

    @Test
    fun invert_transparentBlackStaysValid() {
        // 全透明色：alpha 仍为 0，RGB 反成白（视觉上仍是「看不见」）
        assertEquals(rgb(255, 255, 255, 0), EpubNightTint.invert(rgb(0, 0, 0, 0)))
    }

    /**
     * 反色的**前置条件**：段落级 `color` 必须真的解析到 `EpubParagraph.color` 上。
     *
     * 没有这条，反色这条链路整段空转 —— 而且不会有任何报错（P4-21 之前的状态正是
     * 「颜色解析出来、落进 `P|` 行、就是没人读」）。这里用诡秘制作说明页的真实写法
     * `.box-txt{color:#92EBA8}` 走一遍 builder。
     */
    @Test
    fun paragraphColor_reachesParagraphModel() {
        val base = rgb(0x3E, 0x3D, 0x3B)
        val doc = Jsoup.parse(
            "<html><head><style>.box-txt{color:#92EBA8}</style></head>" +
                "<body><p class='box-txt'>制作说明</p><p>正文</p></body></html>"
        )
        val computer = EpubStyleComputer(
            baseTextSizePx = 20f,
            baseTextColor = base,
            loadCss = { _, _ -> "" }
        )
        val paras = EpubParagraphBuilder(
            baseTextSizePx = 20f,
            defaultIndentEm = 2f,
            defaultAlign = EpubParaAlign.JUSTIFY,
            baseTextColor = base
        ).build(doc.body(), computer, "")
        assertEquals(2, paras.size)
        assertEquals(
            "书里显式写的颜色必须带进段落模型",
            rgb(0x92, 0xEB, 0xA8),
            paras[0].color
        )
        assertNull("没写颜色的段落 = null（跟随阅读主题）", paras[1].color)
    }
}
