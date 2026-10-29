package io.legado.app.ui.book.read.page.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A4 验收：中西文间距（0.25em）与字符分类。
 *
 * 🔴 间距的落点是**前一个字符的 advance**，不是绘制层插空 —— 这样断行/压缩/对齐/绘制
 * 读的是同一份宽度，且不产生额外列（`chapterPosition` 与选择偏移不变，P0-4 硬约束）。
 */
class CjkSpacingTest {

    private val em = 40f
    private val gap = CjkSpacing.EM * em

    private fun widths(text: String): FloatArray = FloatArray(text.length) { em }

    @Test
    fun classification_coreRanges() {
        assertEquals(CharClass.HAN, CharClass.of('字'.code))
        assertEquals(CharClass.HAN, CharClass.of('\u9FFF'.code))
        assertEquals(CharClass.HAN, CharClass.of(0x20000))   // 增补平面汉字
        assertEquals(CharClass.KANA, CharClass.of('の'.code))
        assertEquals(CharClass.LATIN, CharClass.of('a'.code))
        assertEquals(CharClass.LATIN, CharClass.of('Z'.code))
        assertEquals(CharClass.DIGIT, CharClass.of('7'.code))
        assertEquals(CharClass.SPACE, CharClass.of(' '.code))
        assertEquals(CharClass.OTHER, CharClass.of('。'.code))
        /* 全角数字是"宽"，不算半角数字 —— 与汉字同侧，不加间距 */
        assertEquals(CharClass.OTHER, CharClass.of('７'.code))
    }

    @Test
    fun needsGap_matrix() {
        assertTrue("汉字→拉丁", CjkSpacing.needsGap('字'.code, 'a'.code))
        assertTrue("汉字→数字", CjkSpacing.needsGap('字'.code, '1'.code))
        assertTrue("拉丁→汉字", CjkSpacing.needsGap('a'.code, '字'.code))
        assertTrue("数字→汉字", CjkSpacing.needsGap('1'.code, '字'.code))
        assertTrue("假名→拉丁", CjkSpacing.needsGap('の'.code, 'A'.code))
        assertFalse("汉字→汉字", CjkSpacing.needsGap('字'.code, '文'.code))
        assertFalse("拉丁→数字", CjkSpacing.needsGap('a'.code, '1'.code))
        assertFalse("拉丁→拉丁", CjkSpacing.needsGap('a'.code, 'b'.code))
        assertFalse("汉字→标点", CjkSpacing.needsGap('字'.code, '。'.code))
        assertFalse("标点→拉丁", CjkSpacing.needsGap('。'.code, 'a'.code))
        assertFalse("空格不参与", CjkSpacing.needsGap('字'.code, ' '.code))
    }

    @Test
    fun needsGap_skipsPlaceholders() {
        val src = ChapterProvider.srcReplaceStr.codePointAt(0)
        val review = ChapterProvider.reviewStr.codePointAt(0)
        assertFalse("图片占位符→拉丁 不加间距", CjkSpacing.needsGap('a'.code, src))
        assertFalse("汉字→段评占位符 不加间距", CjkSpacing.needsGap('字'.code, review))
    }

    @Test
    fun apply_putsGapOnPreviousChar() {
        val text = "字a字1"
        val w = widths(text)
        val n = CjkSpacing.apply(text, w, em)
        assertEquals("三个中西边界", 3, n)
        assertEquals(em + gap, w[0], 0.01f)   // 字→a
        assertEquals(em + gap, w[1], 0.01f)   // a→字
        assertEquals(em + gap, w[2], 0.01f)   // 字→1
        assertEquals(em, w[3], 0.01f)         // 末尾无后继，不加
    }

    @Test
    fun apply_pureChineseAndPureLatin_untouched() {
        val cn = "汉字排版".toCharArray().let { String(it) }
        val w1 = widths(cn)
        assertEquals(0, CjkSpacing.apply(cn, w1, em))
        assertTrue(w1.all { it == em })

        val en = "hello"
        val w2 = widths(en)
        assertEquals(0, CjkSpacing.apply(en, w2, em))
        assertTrue(w2.all { it == em })
    }

    @Test
    fun apply_isIdempotentInValue_butNotAccumulatingTwice() {
        /* 幂等性不是目标（重复调用会重复加），但同一份 widths 只该调用一次：
           这里锁住"apply 只改前一个字符"这个落点，避免以后有人改成"两个字符各加一半" */
        val text = "字a"
        val w = widths(text)
        CjkSpacing.apply(text, w, em)
        assertEquals(gap, w[0] - em, 0.01f)
        assertEquals(0f, w[1] - em, 0.01f)
    }

    @Test
    fun apply_emojiBoundary_noGap() {
        val text = "字\uD83D\uDE00"
        val w = widths(text)
        assertEquals("emoji 属 OTHER，不加间距", 0, CjkSpacing.apply(text, w, em))
    }
}
