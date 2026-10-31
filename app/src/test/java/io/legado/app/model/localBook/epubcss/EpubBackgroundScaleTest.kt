package io.legado.app.model.localBook.epubcss

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * `background-size` → 位图缩放系数（P4-14）。
 *
 * 真机现象：封面/卷首的底图只占屏幕上半截，下半截露出用户自己设的阅读背景色。
 * 根因是 normative 之外最常见的一种写法 **`100% 100%`** 走的是
 * [EpubSizeValue.Percent]，而旧实现只认 [EpubSizeValue.Px] ⇒ 退化成 `scale = 1`
 * ⇒ 按图片原始像素画。这里把 cover/contain/px/% 与「一边 auto」全部钉死。
 */
class EpubBackgroundScaleTest {

    private val bw = 600f    // 位图原始尺寸
    private val bh = 900f
    private val cw = 1080f   // 容器（ screen / 盒子）尺寸
    private val ch = 2160f

    private fun scale(size: EpubBackgroundSize): Pair<Float, Float> =
        size.scaleOf(bw, bh, cw, ch)

    @Test
    fun cover_scalesByTheLongerSide() {
        val (sx, sy) = scale(EpubBackgroundSize.Cover)
        // 容器 1080x2160，图 600x900 ⇒ 撑满高需要 2.4 倍
        assertEquals(2.4f, sx, 0.001f)
        assertEquals(2.4f, sy, 0.001f)
    }

    @Test
    fun contain_scalesByTheShorterSide() {
        val (sx, sy) = scale(EpubBackgroundSize.Contain)
        assertEquals(1.8f, sx, 0.001f)
        assertEquals(1.8f, sy, 0.001f)
    }

    @Test
    fun percent100x100_stretchesToContainer() {
        val size = EpubBackgroundSize.Explicit(
            EpubSizeValue.Percent(100f),
            EpubSizeValue.Percent(100f)
        )
        val (sx, sy) = scale(size)
        /* 🔴 拉伸铺满是非等比的：x/y 必须各自算，不能共用一个倍率 */
        assertEquals(cw / bw, sx, 0.001f)
        assertEquals(ch / bh, sy, 0.001f)
    }

    @Test
    fun percent50_pxIsHalfContainerWidth() {
        val size = EpubBackgroundSize.Explicit(
            EpubSizeValue.Percent(50f),
            EpubSizeValue.Auto
        )
        val (sx, sy) = scale(size)
        assertEquals((cw * 0.5f) / bw, sx, 0.001f)
        assertEquals(sx, sy, 0.001f)   // 一边 auto ⇒ 保持原图比例
    }

    @Test
    fun explicitPx_isAbsolute() {
        val size = EpubBackgroundSize.Explicit(
            EpubSizeValue.Px(300f),
            EpubSizeValue.Px(450f)
        )
        val (sx, sy) = scale(size)
        assertEquals(0.5f, sx, 0.001f)
        assertEquals(0.5f, sy, 0.001f)
    }

    @Test
    fun autoAuto_keepsNaturalSize() {
        val (sx, sy) = scale(EpubBackgroundSize.Auto)
        assertEquals(1f, sx, 0.001f)
        assertEquals(1f, sy, 0.001f)
    }

    @Test
    fun wrongSizedBitmap_doesNotBlowUp() {
        val (sx, sy) = EpubBackgroundSize.Cover.scaleOf(0f, 0f, cw, ch)
        assertEquals(1f, sx, 0.001f)
        assertEquals(1f, sy, 0.001f)
    }
}
