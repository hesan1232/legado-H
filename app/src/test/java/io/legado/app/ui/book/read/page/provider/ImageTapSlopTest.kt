package io.legado.app.ui.book.read.page.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 行内小图的竖直命中容差（P4-40）。
 *
 * 守的是真机取证出来的那条曲线：段评气泡行带 `[745,831]`（高 86），
 * 用户 6 次点击的 y 是 879 / 881 / 886 / 894 / 899 / 908 —— **全部在带外 48~77px**。
 * 容差不够就一个都点不中，容差过大就会把「点上一行文字」抢成「点这个气泡」。
 */
class ImageTapSlopTest {

    // 真机：气泡所在行
    private val top = 745f
    private val bottom = 831f
    private val height = bottom - top // 86

    private fun accept(y: Float, minTarget: Float = 144f) =
        ImageTapSlop.accept(top, bottom, y, upFactor = 0.4f, downFactor = 1f, minTargetPx = minTarget)

    @Test
    fun insideBand_alwaysAccepted() {
        assertTrue(accept(745.1f))
        assertTrue(accept(788f))
        assertTrue(accept(830.9f))
    }

    @Test
    fun realDeviceTaps_belowBand_areAccepted() {
        // 10082 六次点空气泡的原始坐标
        listOf(879f, 881f, 886f, 894f, 899f, 908f).forEach { y ->
            assertTrue("y=$y 应该被兜住", accept(y))
        }
    }

    @Test
    fun belowBand_beyondOneLine_rejected() {
        // 831 + 86 = 917 是「向下满一行」的边界（86 行的 48dp 目标反推只有 58，不生效）
        assertTrue(accept(917f))
        assertFalse(accept(917.1f))
        assertFalse(accept(947f)) // 用户另一次点到空白处
    }

    @Test
    fun aboveBand_onlyFourTenthsOfLine() {
        // 745 - 34.4 = 710.6
        assertTrue(accept(711f))
        assertFalse(accept(710f))
        assertFalse(accept(690f))
    }

    @Test
    fun minTarget_floorKeepsSmallLinesTouchable() {
        // 小字号：行高 30，向下系数只给 30 —— 但「带内 + 向下」要凑够 48dp(144px)
        val smallTop = 100f
        val smallBottom = 130f
        assertTrue(
            ImageTapSlop.accept(
                smallTop, smallBottom, 130f + 114f,
                upFactor = 0.4f, downFactor = 1f, minTargetPx = 144f
            )
        )
        assertFalse(
            ImageTapSlop.accept(
                smallTop, smallBottom, 130f + 115f,
                upFactor = 0.4f, downFactor = 1f, minTargetPx = 144f
            )
        )
    }

    @Test
    fun degenerateLine_rejected() {
        assertFalse(
            ImageTapSlop.accept(100f, 100f, 100f, 0.4f, 1f, 144f)
        )
    }

    @Test
    fun verticalDistance_isZeroInside() {
        assertEquals(0f, ImageTapSlop.verticalDistance(top, bottom, 800f), 0.001f)
        assertEquals(48f, ImageTapSlop.verticalDistance(top, bottom, 879f), 0.001f)
        assertEquals(37f, ImageTapSlop.verticalDistance(top, bottom, 708f), 0.001f)
    }

    @Test
    fun toleranceScalesWithLineHeight() {
        // 大字号的段评气泡：行高 143 时向下满一行 = 143
        val bigTop = 1000f
        val bigBottom = 1143f
        assertTrue(
            ImageTapSlop.accept(bigTop, bigBottom, 1286f, 0.4f, 1f, 144f)
        )
        assertFalse(
            ImageTapSlop.accept(bigTop, bigBottom, 1287f, 0.4f, 1f, 144f)
        )
    }
}
