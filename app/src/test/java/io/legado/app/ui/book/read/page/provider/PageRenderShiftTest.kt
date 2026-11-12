package io.legado.app.ui.book.read.page.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 整页录制器的坐标映射（P4-34）。
 *
 * 这个文件存在的唯一理由：这里的符号**写反了不会崩，只会静默裁掉出血图顶部**，
 * 而且 P4-32 第一版真的写反过一次（真机表现「顶部缺一大块、正文贴着页眉」）。
 * 用纯函数把「录制侧 / 贴图侧 / 图高」钉死，改符号时至少会有测试红。
 */
class PageRenderShiftTest {

    /** 真机常见量级：状态栏 + 页眉 ≈ 100px。 */
    private val headerInset = 100

    /* ---------------- ① 出血区必须落进图片内 ---------------- */

    @Test
    fun bleedTop_landsOnPictureOrigin() {
        /* 出血图的 lineTop 就是 `-contentTopInset`，即 `-renderTop`。
         * 它在图片里的坐标必须是 0 —— 小于 0 会被 Skia 从裁剪矩形里剔除，
         * 大于 0 则说明出血区没顶到屏幕物理顶端。 */
        val top = headerInset
        val contentY = -top.toFloat()
        val pictureY = contentY + PageRenderShift.recordDy(top)
        assertEquals(0f, pictureY, 0.001f)
    }

    @Test
    fun recordDy_mustBePositive() {
        /* 反了（写成 `-renderTop`）就是 P4-32 那个 bug：出血内容被推到图片更上方，
         * 剔得比不修还多。这条断言是给「手滑改符号」准备的。 */
        assertTrue(PageRenderShift.recordDy(headerInset) > 0f)
    }

    /* ---------------- ② 整体不能漂 ---------------- */

    @Test
    fun contentToPage_isIdentityPlusRelativeOffset() {
        /* 两次平移必须相互抵消：正文坐标 c 最终落在页面 c + relativeOffset。
         * 只要 recordDy + drawDy 不等于 relativeOffset，整页就会上下漂。 */
        val top = headerInset
        for (relativeOffset in listOf(0f, 0f, 37.5f, -12f)) { // 非滚动时恒为 0，滚动时是页高
            for (contentY in listOf(-top.toFloat(), -1f, 0f, 42f, 1800f)) {
                assertEquals(
                    contentY + relativeOffset,
                    PageRenderShift.contentToPage(contentY, top, relativeOffset),
                    0.001f
                )
            }
        }
    }

    @Test
    fun noBleed_isPlainTranslation() {
        /* 普通页（renderTop = 0）必须退化成改造前的行为：录制不平移、贴图只用
         * relativeOffset。否则每一页都会整体偏移。 */
        assertEquals(0f, PageRenderShift.recordDy(0), 0.001f)
        assertEquals(0f, PageRenderShift.drawDy(0, 0f), 0.001f)
        assertEquals(25f, PageRenderShift.drawDy(0, 25f), 0.001f)
    }

    /* ---------------- ③ 图高要装得下 ---------------- */

    @Test
    fun pictureHeight_coversBleedBandAndBody() {
        /* 图片高度 = 出血区 + 正文区 + 余量。
         * 出血图底部在正文坐标是 `-top + 图高`，换算到图片坐标是 `图高`，
         * 必须 ≤ 图片高度，否则图的下沿被剔掉（另一种「图片缺一块」）。 */
        val top = headerInset
        val renderHeight = 1600
        val bleedImageHeight = 900
        val h = PageRenderShift.pictureHeight(top, renderHeight, 10)

        val imageBottomInPicture = (-top + bleedImageHeight) + PageRenderShift.recordDy(top)
        assertTrue(imageBottomInPicture <= h)

        /* 正文区末行也必须装得下。 */
        assertEquals(top + renderHeight + 10, h)
    }

    @Test
    fun pictureHeight_noBleed_keepsLegacySize() {
        /* 普通页不能因为这次改动变大 —— 老代码是 `renderHeight + 10dp`，
         * 内存与录制耗时都按这个算，无谓变大等于每页多画一条空白带。 */
        assertEquals(1610, PageRenderShift.pictureHeight(0, 1600, 10))
    }
}
