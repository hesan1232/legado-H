package io.legado.app.ui.book.read.page.provider

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * `BoxAlpha`：盒子底色最终不透明度的钉子（P4-17）。
 *
 * 钉的是「`paint.alpha` 是赋值语义，不能把颜色自带的 alpha 抹掉」这一条 ——
 * 抹掉的表现是「所有 rgba 底色都变成实心色」，而单测里只要断言组合结果就能发现。
 */
class BoxAlphaTest {

    /** rgba(92,92,73,0.57) —— 诡秘之主 `div.box`（制作说明页的卡片）。0.57 × 255 ≈ 145。 */
    private val guimiBox = 0x91_5C5C49.toInt()

    /** rgba(247,250,249,0.8) —— 道诡异仙 `div.zzsm`。0.8 × 255 = 204。 */
    private val daoguiZzsm = 0xCC_F7FAF9.toInt()

    /** 不透明色。 */
    private val opaqueGray = 0xFF_808080.toInt()

    private fun compositeOverWhite(color: Int, alpha: Int): Int {
        val a = alpha / 255f
        fun channel(shift: Int): Int {
            val fg = (color shr shift) and 0xFF
            return (fg * a + 255 * (1 - a) + 0.5f).toInt().coerceIn(0, 255)
        }
        return (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    @Test
    fun `不透明色 opacity=1 仍是 255`() {
        assertEquals(255, BoxAlpha.of(opaqueGray, 1f))
    }

    @Test
    fun `半透明底色不会被抹成不透明`() {
        // 旧写法（opacity*255）会得到 255 ⇒ 深橄榄实心块；正确是保留 145
        assertEquals(145, BoxAlpha.of(guimiBox, 1f))
        assertEquals(204, BoxAlpha.of(daoguiZzsm, 1f))
    }

    @Test
    fun `叠在白底上应该是浅色而不是实心深色`() {
        // 诡秘 .box 叠白底：0.57×92 + 0.43×255 ≈ 162 ⇒ 浅暖灰
        val alpha = BoxAlpha.of(guimiBox, 1f)
        val composed = compositeOverWhite(guimiBox, alpha)
        val r = (composed shr 16) and 0xFF
        assertEquals(162, r)
        // 如果 alpha 被抹成 255，合成结果就是原色 92（明显的实心深色）
        assertEquals(92, (guimiBox shr 16) and 0xFF)
    }

    @Test
    fun `opacity 与颜色 alpha 相乘`() {
        // 255 × 0.5 = 127.5 ⇒ 128
        assertEquals(128, BoxAlpha.of(opaqueGray, 0.5f))
        // 145 × 0.5 = 72.5 ⇒ 73
        assertEquals(73, BoxAlpha.of(guimiBox, 0.5f))
    }

    @Test
    fun `transparent 无论 opacity 都是 0`() {
        assertEquals(0, BoxAlpha.of(0x00000000, 1f))
        assertEquals(0, BoxAlpha.of(0x00000000, 0.9f))
    }

    @Test
    fun `opacity 越界被夹住`() {
        assertEquals(255, BoxAlpha.of(opaqueGray, 1.7f))
        assertEquals(0, BoxAlpha.of(opaqueGray, -0.3f))
    }

    @Test
    fun `背景图按不透明算 只乘 opacity`() {
        assertEquals(255, BoxAlpha.ofOpaque(1f))
        assertEquals(204, BoxAlpha.ofOpaque(0.8f))
        assertEquals(0, BoxAlpha.ofOpaque(0f))
    }
}
