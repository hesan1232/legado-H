package io.legado.app.ui.book.read.page.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 簇切分的 emoji 原子化（真机 S13 暴露的 bug）。
 *
 * 现象：`👨‍👩‍👧‍👦` 与后面的「和」重合。成因不是绘制，是**簇切分**：
 * Android 的 `getTextWidths` 逐 char 返回 `[2em, 0(ZWJ), 2em, 0, 2em, 0, 2em]`？不对 ——
 * 实际返回里 ZWJ 序列的**非首码点宽度为 0**，而 `isZeroWidthChar` 又把 ZWJ 豁免出"归并"，
 * 于是 ZWJ 结束前一簇、它后面的 emoji 以宽 0 成为新簇首 ⇒ 宽 0 的簇按 2em 画出去 ⇒ 压住后字。
 *
 * 这里锁定修复后的不变量：
 *  1. ZWJ 序列必须合并成**一个**簇（簇内文本含全部码点）；
 *  2. 该簇宽度 > 0（不能用"各码点相加"的 0）；
 *  3. 合并后总文本不变（守恒，选择/搜索/TTS 依赖）。
 *
 * JVM 上 `paint = null` ⇒ 走"宽度相加"分支，所以这里只断言结构与守恒，
 * 真实宽度由 `Paint` 决定（真机验）。
 */
class EmojiClusterTest {

    /** 家族 emoji：👨 ZWJ 👩 ZWJ 👧 ZWJ 👦 */
    private val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66"

    /** 模拟 Android：emoji 主码点 2em，低位代理 0，ZWJ 0 */
    private fun widthsOf(text: String, em: Float): FloatArray {
        val out = FloatArray(text.length)
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            val n = Character.charCount(cp)
            if (n == 2) {
                out[i] = em * 2f
                out[i + 1] = 0f
            } else {
                out[i] = when (cp) {
                    0x200D -> 0f
                    0x20 -> em * 0.5f
                    else -> em
                }
            }
            i += n
        }
        return out
    }

    @Test
    fun zwjSequence_becomesOneCluster() {
        val text = "然后${family} 和"
        val em = 44f
        val (words, widths) = measureTextSplit(text, widthsOf(text, em))

        val famIdx = words.indexOfFirst { it.contains('\u200D') }
        assertTrue("必须存在含 ZWJ 的簇（实际：$words）", famIdx >= 0)
        assertEquals(
            "ZWJ 序列必须合成一个簇，簇内文本完整：$words",
            family,
            words[famIdx]
        )
        assertTrue("该簇宽度必须 > 0（否则绘制会压住后面的字）：${widths[famIdx]}", widths[famIdx] > 0f)
        assertEquals("簇文本拼接必须守恒", text, words.joinToString(""))
        assertEquals("簇数与宽度数一致", words.size, widths.size)
    }

    @Test
    fun plainCjk_unchangedByMerge() {
        val text = "他来了。她走了。"
        val em = 44f
        val (words, _) = measureTextSplit(text, widthsOf(text, em))
        assertEquals("纯中文每字一簇", text.length, words.size)
        assertEquals(text, words.joinToString(""))
    }

    @Test
    fun regionalIndicatorFlag_isOneCluster() {
        /* 🇨🇳 = U+1F1E8 U+1F1F3，第二个码点宽度 0 且不是零宽字符 ⇒ 走原有归并 */
        val text = "旗🇨🇳尾"
        val em = 44f
        val (words, widths) = measureTextSplit(text, widthsOf(text, em))
        assertEquals("国旗必须一个簇", 3, words.size)
        assertEquals("🇨🇳", words[1])
        assertTrue("国旗簇宽 > 0", widths[1] > 0f)
        assertEquals(text, words.joinToString(""))
    }
}
