package io.legado.app.ui.book.read.page.provider

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * `letter-spacing` / `word-spacing` 折进字宽数组（P4-14 / P4-16）的判据。
 *
 * 这组测试守的是**作用对象**，不是数值换算（单位为 px 的换算在
 * `EpubStyleComputer` 那边已经折完了）。真机上「词距错位」的样子和「字距没生效」
 * 几乎一样，但根因完全不同，所以每一条用例都钉一个具体的字符位置。
 */
class ParagraphSpacingTest {

    private fun widths(vararg values: Float) = values.copyOf()

    /* ---------------- letter-spacing ---------------- */

    @Test
    fun letterSpacing_addsToEveryChar() {
        // 正文「ab 中」：三个字都加，空格也加（letter-spacing 是每个字符都加）
        val w = widths(10f, 10f, 5f, 20f)
        ParagraphSpacing.applyLetterSpacing("ab 中", w, 0, 2f)
        assertArrayEquals(widths(12f, 12f, 7f, 22f), w, 0.001f)
    }

    @Test
    fun letterSpacing_skipsIndentPlaceholders() {
        // 首行缩进的占位字符不是字形，加宽会让首行起点更靠右
        // text = 「　　AB」（两个缩进占位 + 正文）
        val w = widths(20f, 20f, 10f, 10f)
        ParagraphSpacing.applyLetterSpacing("　　AB", w, 2, 3f)
        assertArrayEquals(widths(20f, 20f, 13f, 13f), w, 0.001f)
    }

    @Test
    fun letterSpacing_zeroIsNoOp() {
        val w = widths(10f, 10f)
        ParagraphSpacing.applyLetterSpacing("ab", w, 0, 0f)
        assertArrayEquals(widths(10f, 10f), w, 0.001f)
    }

    @Test
    fun negativeSpacing_neverGoesBelowZero() {
        // `letter-spacing:-0.5em` 这种写法真的存在；字宽算成负数会让断行疯掉
        val w = widths(10f, 1f)
        ParagraphSpacing.applyLetterSpacing("ab", w, 0, -20f)
        assertArrayEquals(widths(0f, 0f), w, 0.001f)
    }

    /* ---------------- word-spacing ---------------- */

    @Test
    fun wordSpacing_onlyTouchesAsciiSpace() {
        // 🔴 只认 U+0020：全角空格（U+3000）与不断行空格（U+00A0）都不加。
        // 多折一个就是「断行按宽算、绘制按原宽画」，整行右边缘一路偏出去。
        val w = widths(10f, 5f, 10f, 5f, 10f, 5f, 10f)
        ParagraphSpacing.applyWordSpacing("a b\u3000c\u00A0d", w, 0, 4f)
        assertArrayEquals(widths(10f, 9f, 10f, 5f, 10f, 5f, 10f), w, 0.001f)
    }

    @Test
    fun wordSpacing_skipsIndentPlaceholders() {
        // 缩进用的是空格字符时也不许加 —— 否则首行缩进会随词距一起变宽
        val w = widths(20f, 20f, 10f, 5f, 10f)
        ParagraphSpacing.applyWordSpacing("  a b", w, 2, 4f)
        assertArrayEquals(widths(20f, 20f, 10f, 9f, 10f), w, 0.001f)
    }

    @Test
    fun wordSpacing_chineseWithoutSpaces_isUntouched() {
        // 中文正文没有空格 ⇒ 词距对它完全无效（这也是它只对西文书有用的原因）
        val w = widths(20f, 20f, 20f)
        ParagraphSpacing.applyWordSpacing("一二三", w, 0, 8f)
        assertArrayEquals(widths(20f, 20f, 20f), w, 0.001f)
    }

    @Test
    fun wordSpacing_isIndependentOfLetterSpacing() {
        // 两个属性叠加：空格拿两份，其它字只拿字距
        val w = widths(10f, 10f, 5f, 10f)
        ParagraphSpacing.applyLetterSpacing("ab c", w, 0, 2f)
        ParagraphSpacing.applyWordSpacing("ab c", w, 0, 4f)
        assertArrayEquals(widths(12f, 12f, 11f, 12f), w, 0.001f)
    }

    @Test
    fun outOfRangeIndent_doesNotCrash() {
        // 缩进数比正文还多（书籍 `text-indent:5em` + 极短段落）时不能越界
        val w = widths(10f, 10f)
        ParagraphSpacing.applyWordSpacing("a b", w, 9, 4f)
        assertArrayEquals(widths(10f, 10f), w, 0.001f)
        assertEquals(2, w.size)
    }
}
