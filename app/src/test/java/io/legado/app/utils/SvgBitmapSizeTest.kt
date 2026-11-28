package io.legado.app.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [SvgUtils.calculateSvgBitmapSize] 的边界判据。
 *
 * 修复背景（上游 PR #488）：旧逻辑只在超出目标尺寸时缩小，固有尺寸很小的 SVG
 * （如 LaTeX 公式 22x19）被拉伸到版面尺寸后发糊。新逻辑按目标尺寸等比缩放，
 * 同时以「最大边长 4096 / 最大像素 4194304」双重封顶，防 OOM。
 */
class SvgBitmapSizeTest {

    // region 核心修复：小图放大

    @Test
    fun smallSource_isScaledUpToTarget() {
        // 22x19 的公式图，只给目标宽 220 → 放大 10 倍，等比高 190
        val (w, h) = SvgUtils.calculateSvgBitmapSize(22, 19, targetWidth = 220)
        assertEquals(220, w)
        assertEquals(190, h)
    }

    @Test
    fun smallSource_bothTargets_usesSmallerScaleToKeepAspect() {
        // 目标 100x100：宽比 1.0、高比 0.5 → 取 0.5，得 50x100，不超目标
        val (w, h) = SvgUtils.calculateSvgBitmapSize(100, 200, 100, 100)
        assertEquals(50, w)
        assertEquals(100, h)
    }

    // endregion

    // region 保旧行为：大图缩小

    @Test
    fun largeSource_isScaledDownToTarget() {
        val (w, h) = SvgUtils.calculateSvgBitmapSize(4000, 3000, 1000, 1000)
        assertEquals(1000, w)
        assertEquals(750, h)
    }

    @Test
    fun onlyWidthProvided_keepsAspectRatio() {
        val (w, h) = SvgUtils.calculateSvgBitmapSize(100, 50, targetWidth = 200)
        assertEquals(200, w)
        assertEquals(100, h)
    }

    @Test
    fun onlyHeightProvided_keepsAspectRatio() {
        val (w, h) = SvgUtils.calculateSvgBitmapSize(100, 50, targetHeight = 25)
        assertEquals(50, w)
        assertEquals(25, h)
    }

    @Test
    fun noTarget_returnsSourceSize() {
        val (w, h) = SvgUtils.calculateSvgBitmapSize(100, 50)
        assertEquals(100, w)
        assertEquals(50, h)
    }

    // endregion

    // region 双重封顶

    @Test
    fun hugeWidth_isCappedByMaxDimension() {
        // 8000x100 无目标：requested=1，边长比 4096/8000=0.512 最小 → 宽正好 4096
        val (w, h) = SvgUtils.calculateSvgBitmapSize(8000, 100)
        assertEquals(4096, w)
        assertEquals(51, h)
        assertTrue(w <= 4096 && h <= 4096)
    }

    @Test
    fun squareSource_isCappedByMaxPixels() {
        // 3000x3000 无目标：像素比 sqrt(4194304/9e6)=2048/3000 → 得 2048x2048
        // 面积恰为 4194304，不超过上限
        val (w, h) = SvgUtils.calculateSvgBitmapSize(3000, 3000)
        assertEquals(2048, w)
        assertEquals(2048, h)
        assertTrue("总像素不得超上限", w.toLong() * h.toLong() <= 4_194_304L)
    }

    @Test
    fun hugeTargetOnTinySource_stillCapped() {
        // 1x1 想要放大到 100000：边长封顶 4096、像素封顶 2048 → 取 2048
        val (w, h) = SvgUtils.calculateSvgBitmapSize(1, 1, 100000, 100000)
        assertEquals(2048, w)
        assertEquals(2048, h)
    }

    // endregion

    // region 非法输入

    @Test(expected = IllegalArgumentException::class)
    fun zeroSourceWidth_throws() {
        SvgUtils.calculateSvgBitmapSize(0, 100)
    }

    @Test(expected = IllegalArgumentException::class)
    fun zeroSourceHeight_throws() {
        SvgUtils.calculateSvgBitmapSize(100, 0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun zeroTargetWidth_throws() {
        SvgUtils.calculateSvgBitmapSize(100, 100, targetWidth = 0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun negativeTargetHeight_throws() {
        SvgUtils.calculateSvgBitmapSize(100, 100, targetHeight = -1)
    }

    // endregion

    @Test
    fun minimumResult_isAtLeastOnePixel() {
        // 极端比例下舍入可能为 0，必须兜底 1px（否则 Bitmap.createBitmap 抛异常）
        // 用一个必然被缩到极小的宽：目标极小不触发（require>0），改用巨大源 + 边长封顶
        // 20000x1：宽被压到 4096/20000 → 1*0.2048=0.2 → roundToInt=0 → coerce 1
        val (w, h) = SvgUtils.calculateSvgBitmapSize(20000, 1)
        assertEquals(4096, w)
        assertEquals(1, h)
    }
}
