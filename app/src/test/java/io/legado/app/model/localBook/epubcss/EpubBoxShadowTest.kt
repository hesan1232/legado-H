package io.legado.app.model.localBook.epubcss

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `box-shadow`（P4-15）的判据。
 *
 * 用例里的值全部取自真书（`诡秘之主` / `凡人修仙传` / `道诡异仙` 的 epub 内嵌 CSS），
 * 不是我编的 —— 制书模板写的 `box-shadow` 形态很杂（无单位、`%`、`rgba`、多重），
 * 凭印象写出来的解析器一定会在某本书上静默失效。
 *
 * 单测能钉死的只有**解析与落盘**两头；「影子画在卡片下面还是压在上面」只能真机看，
 * 那部分靠 `TextLine.drawBoxShadow` 的注释把结论记下来。
 */
class EpubBoxShadowTest {

    private fun styleWith(shadow: String, fontSizePx: Float? = 20f) = EpubComputedStyle(
        fontSizePx = fontSizePx,
        rawDeclarations = mapOf("box-shadow" to EpubStyleValue(shadow, false, 0, 0, 0, 0))
    )

    /** 直接解析一段值（不走 `EpubBox.of`，方便验证单条形态） */
    private fun parse(raw: String, fontSizePx: Float = 20f, basePx: Float = 20f) =
        EpubBoxShadow.parse(raw, fontSizePx, basePx)

    /* ---------------- 真书写法 ---------------- */

    @Test
    fun guimi_galleryCell() {
        // .duokan-image-gallery-cell { margin:10px 0; border-style:solid;
        //   border-width:1px; box-shadow:5px 5px 5px #888888 }
        val s = parse("5px 5px 5px #888888")
        assertNotNull(s)
        assertEquals(5f, s!!.dxPx, 0.01f)
        assertEquals(5f, s.dyPx, 0.01f)
        assertEquals(5f, s.blurPx, 0.01f)
        assertEquals(0f, s.spreadPx, 0.01f)
        assertEquals(0xFF888888.toInt(), s.color)
    }

    @Test
    fun fanren_unitlessAndEm() {
        // box-shadow: 0 0 1em #E659E7 —— 偏移没有单位，模糊半径用 em
        val s = parse("0 0 1em #E659E7", fontSizePx = 24f)
        assertNotNull(s)
        assertEquals(0f, s!!.dxPx, 0.01f)
        assertEquals(0f, s.dyPx, 0.01f)
        assertEquals(24f, s.blurPx, 0.01f) // 1em = 本段字号
        assertEquals(0xFFE659E7.toInt(), s.color)
    }

    @Test
    fun fanren_rgbaKeepsAlpha() {
        // box-shadow: 2% 2% 5% rgba(33,33,33,0.6) —— 作者把 % 当 px 写（CSS 里非法）
        val s = parse("2% 2% 5% rgba(33,33,33,0.6)")
        assertNotNull(s)
        assertEquals(2f, s!!.dxPx, 0.01f)
        assertEquals(5f, s.blurPx, 0.01f)
        /* 🔴 alpha 必须留着：0.6 * 255 = 153。丢了就变成全不透明，
         * 影子糊成一块黑 —— 这正是这个用例存在的理由。 */
        assertEquals(153, (s.color ushr 24) and 0xFF)
        assertEquals(33, (s.color ushr 16) and 0xFF)
    }

    @Test
    fun daogui_rgbaWithSpaces() {
        // box-shadow: 0px 0px 2px rgba(25,25,112,0.1) —— 括号里带空格
        val s = parse("0px 0px 2px rgba(25, 25, 112, 0.1)")
        assertNotNull(s)
        assertEquals(2f, s!!.blurPx, 0.01f)
        assertEquals(26, (s.color ushr 24) and 0xFF) // round(0.1*255)
        assertEquals(112, s.color and 0xFF)
    }

    @Test
    fun multipleShadows_takesFirst() {
        // 多重阴影：CSS 里第一条画在最上层，取它最贴近「作者想让人看见的那个」
        val s = parse("0 0 2px #000000, 0 1px 4px #333333")
        assertNotNull(s)
        assertEquals(2f, s!!.blurPx, 0.01f)
        assertEquals(0xFF000000.toInt(), s.color)
    }

    @Test
    fun spreadIsFourthLength() {
        val s = parse("1px 2px 3px 4px #123456")
        assertNotNull(s)
        assertEquals(4f, s!!.spreadPx, 0.01f)
    }

    /* ---------------- 认不出就当没写 ---------------- */

    @Test
    fun insetIsIgnored() {
        // 内阴影要 clip + 反向绘制，性价比低；书里也没见过。宁可不画也不画错
        assertNull(parse("inset 0 0 5px #000000"))
    }

    @Test
    fun noColor_yieldsNothing() {
        // 拿不到 currentColor（计算样式里 color 可能为 null），
        // 猜一个黑色画出来就是「书里没写阴影的地方多了一块黑」
        assertNull(parse("2px 2px 4px"))
    }

    @Test
    fun oneLength_yieldsNothing() {
        assertNull(parse("2px #000000"))
    }

    @Test
    fun garbage_yieldsNothing() {
        assertNull(parse("none"))
        assertNull(parse(""))
        assertNull(parse("   "))
    }

    /* ---------------- 进盒子 ---------------- */

    @Test
    fun shadowAlone_createsBox() {
        // 很多卡片只有 border + box-shadow，没有底色：
        // `EpubBox.of` 的返回判据必须把 shadow 算进去，否则影子压根落不到盘上
        val box = EpubBox.of(styleWith("5px 5px 5px #888888"))
        assertNotNull("只有阴影也要留盒子", box)
        assertNotNull(box!!.shadow)
        assertFalse("影子不算「可见」——它不该触发背景外扩", box.isVisible)
        assertFalse(box.hasGeometry)
    }

    @Test
    fun emUsesParagraphFontSize() {
        // em 按本段字号折算；段里没写 font-size 时退回基准字号
        val box = EpubBox.of(styleWith("0 0 1em #E659E7", fontSizePx = 30f))
        assertEquals(30f, box!!.shadow!!.blurPx, 0.01f)
        val box2 = EpubBox.of(styleWith("0 0 1em #E659E7", fontSizePx = null), baseTextSizePx = 18f)
        assertEquals(18f, box2!!.shadow!!.blurPx, 0.01f)
    }

    /* ---------------- 落盘往返 ---------------- */

    @Test
    fun shadowSurvivesEncodeDecode() {
        val para = EpubParagraph(
            type = EpubParaType.BODY,
            text = "卡片",
            box = EpubBox(
                backgroundColor = 0xFFFFFFFF.toInt(),
                shadow = EpubBoxShadow(dxPx = 2f, dyPx = 3f, blurPx = 4f, spreadPx = 1f, color = 0x99FF0000.toInt())
            )
        )
        val back = EpubStructuredContent.decode(EpubStructuredContent.encode(listOf(para), 20f))
        val s = back[0].box?.shadow
        assertNotNull("阴影必须过缓存", s)
        assertEquals(2f, s!!.dxPx, 0.01f)
        assertEquals(3f, s.dyPx, 0.01f)
        assertEquals(4f, s.blurPx, 0.01f)
        assertEquals(1f, s.spreadPx, 0.01f)
        assertEquals(0x99FF0000.toInt(), s.color)
    }

    @Test
    fun oldCacheWithoutShadowField_stillReadsBox() {
        // 🔴 老缓存（P4-10 及更早）的 `B|` 行没有第 34 格。
        // 追加字段必须宽容读：取不到当「没写阴影」，绝不能把整段盒子作废。
        val para = EpubParagraph(
            type = EpubParaType.BODY,
            text = "老缓存",
            box = EpubBox(backgroundColor = 0xFFEEEEEE.toInt())
        )
        val raw = EpubStructuredContent.encode(listOf(para), 20f)
        val bLine = raw.lines().first { it.startsWith("B|") }
        // 手工削掉最后一格，模拟老版本写出来的文件
        val trimmed = bLine.substringBeforeLast('|')
        assertTrue("削掉之后确实少了一格", trimmed != bLine)
        val back = EpubStructuredContent.decode(raw.replace(bLine, trimmed))
        assertEquals(1, back.size)
        assertNotNull(back[0].box)
        assertEquals(0xFFEEEEEE.toInt(), back[0].box!!.backgroundColor)
        assertNull(back[0].box!!.shadow)
    }
}
