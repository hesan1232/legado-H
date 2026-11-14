package io.legado.app.ui.book.read.page.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 盒子边框几何（P4-42）。
 *
 * 守的不变量只有一条，但它就是真机 bug 的全部：
 * **直线端点必须落在对应圆角的圆心线上**，否则直线的端头会从圆弧外侧穿出去，
 * 在角的两个方向各露出一小截直角 —— 用户看到的就是「里面是圆角，
 * 外面还有一个直角的边框线」（《道诡异仙》制作说明卡片）。
 *
 * 真几何参考：卡片 `left=60 right=880 top=1558 bottom=1645`、
 * `border:1px solid` 四边、`border-radius:8px`。
 */
class BoxBorderGeometryTest {

    private val left = 60f
    private val right = 880f
    private val top = 0f
    private val bottom = 86f

    private fun geo(
        lw: Float = 1f,
        rw: Float = 1f,
        tw: Float = 1f,
        bw: Float = 1f,
        rTL: Float = 8f,
        rTR: Float = 8f,
        rBL: Float = 8f,
        rBR: Float = 8f,
        firstLine: Boolean = true,
        lastLine: Boolean = true
    ) = BoxBorderGeometry.of(
        left = left, right = right, top = top, bottom = bottom,
        leftWidth = lw, rightWidth = rw, topWidth = tw, bottomWidth = bw,
        rTL = rTL, rTR = rTR, rBL = rBL, rBR = rBR,
        firstLine = firstLine, lastLine = lastLine
    )

    /* ---------------- 直角回归：这四条就是 bug 本身 ---------------- */

    @Test
    fun topLine_stopsAtRadius_notAtCorner() {
        val g = geo()
        val line = g.top!!
        // 修前是 left + 半线宽 / right - 半线宽 —— 直线一路冲到角尖
        assertEquals(left + 8f, line.x1, 0.001f)
        assertEquals(right - 8f, line.x2, 0.001f)
    }

    @Test
    fun bottomLine_stopsAtRadius() {
        val g = geo(rBL = 6f, rBR = 12f)
        val line = g.bottom!!
        assertEquals(left + 6f, line.x1, 0.001f)
        assertEquals(right - 12f, line.x2, 0.001f)
    }

    @Test
    fun leftLine_stopsAtRadius() {
        val g = geo(rTL = 8f, rBL = 6f)
        val line = g.left!!
        assertEquals(top + 8f, line.y1, 0.001f)
        assertEquals(bottom - 6f, line.y2, 0.001f)
        // 中线仍在盒内半线宽处
        assertEquals(left + 0.5f, line.x1, 0.001f)
    }

    @Test
    fun rightLine_stopsAtRadius() {
        val g = geo(rTR = 4f, rBR = 10f)
        val line = g.right!!
        assertEquals(top + 4f, line.y1, 0.001f)
        assertEquals(bottom - 10f, line.y2, 0.001f)
    }

    /* ---------------- 弧与直线的接点 ---------------- */

    @Test
    fun cornerArc_endpointsMeetLineCenters() {
        val g = geo()
        // 左上角：圆心 (left + r, top + r)，中线半径 r - 半线宽
        val tl = g.corners.first { it.cx == left + 8f && it.cy == top + 8f }
        assertEquals(8f, tl.radius, 0.001f)
        assertEquals(1f, tl.strokeWidth, 0.001f)
        assertEquals(180f, tl.startAngle, 0.001f)
        assertTrue(tl.upper)
        val midRadius = tl.radius - tl.strokeWidth / 2f
        // 180° 端点：x = cx - midRadius（应与左竖线 x 一致）、y = cy（应与左竖线 y1 一致）
        assertEquals(g.left!!.x1, tl.cx - midRadius, 0.001f)
        assertEquals(g.left!!.y1, tl.cy, 0.001f)
        // 270° 端点（180+90）：y = cy - midRadius（应与上边线 y 一致）
        assertEquals(g.top!!.y1, tl.cy - midRadius, 0.001f)
        assertEquals(g.top!!.x1, tl.cx, 0.001f)
    }

    @Test
    fun cornerArc_bottomRight_startsAtZeroDegree() {
        val g = geo()
        val br = g.corners.first { it.cx == right - 8f && it.cy == bottom - 8f }
        assertEquals(0f, br.startAngle, 0.001f)
        assertTrue(!br.upper)
    }

    /* ---------------- 老行为回归 ---------------- */

    @Test
    fun zeroRadius_keepsFullWidthLines() {
        val g = geo(rTL = 0f, rTR = 0f, rBL = 0f, rBR = 0f)
        assertEquals(left + 0.5f, g.top!!.x1, 0.001f)
        assertEquals(right - 0.5f, g.top!!.x2, 0.001f)
        /* 无圆角时竖线端点在「半线宽」处，与上/下边框的中线相接 ——
         * 描边不再越出盒子边界半个线宽（旧实现从 top 直画到 bottom）。 */
        assertEquals(top + 0.5f, g.left!!.y1, 0.001f)
        assertEquals(bottom - 0.5f, g.left!!.y2, 0.001f)
        assertTrue(g.corners.isEmpty())
    }

    @Test
    fun middleLine_ofMultiLineBox_hasNoTopOrBottom() {
        // 跨三行的卡片：中间那一行只有左右竖线，而且通到下沿（不能为不存在的边缘角让位）
        val g = geo(firstLine = false, lastLine = false)
        assertNull(g.top)
        assertNull(g.bottom)
        assertEquals(top, g.left!!.y1, 0.001f)
        assertEquals(bottom, g.left!!.y2, 0.001f)
        assertTrue(g.corners.isEmpty())
    }

    @Test
    fun onlyLeftBorder_drawsOneLineAndNoArc() {
        // 引用竖线：p.cr{border-left:2px solid #999} —— 其他三边宽度为 0
        val g = geo(lw = 2f, rw = 0f, tw = 0f, bw = 0f)
        assertNotNull(g.left)
        assertNull(g.top)
        assertNull(g.bottom)
        assertNull(g.right)
        // 没有上/下边就没有角，不应让位（让了会在角上留缺口）
        assertEquals(top, g.left!!.y1, 0.001f)
        assertEquals(bottom, g.left!!.y2, 0.001f)
        assertTrue(g.corners.isEmpty())
    }

    @Test
    fun radiusSmallerThanStrokeWidth_skipsArc() {
        // 直径 1px 还不如 2px 的线宽：补出来是个碎点，不如不补
        val g = geo(lw = 2f, tw = 2f, rTL = 0.5f, rTR = 0f, rBL = 0f, rBR = 0f)
        assertTrue(g.corners.isEmpty())
        // 直线仍然存在
        assertNotNull(g.top)
    }

    @Test
    fun asymmetricCorners_onlyTopLeftRounded() {
        val g = geo(rTL = 10f, rTR = 0f, rBL = 0f, rBR = 0f)
        assertEquals(1, g.corners.size)
        assertEquals(10f, g.corners[0].radius, 0.001f)
        // 上边线左端让 10，右端不让
        assertEquals(left + 10f, g.top!!.x1, 0.001f)
        assertEquals(right - 0.5f, g.top!!.x2, 0.001f)
    }

    @Test
    fun degenerateBox_doesNotInvertSegments() {
        // 两端让位超过边长（极小盒子 + 大圆角）：端点只能塌成一点，不能反向
        val g = BoxBorderGeometry.of(
            left = 0f, right = 4f, top = 0f, bottom = 4f,
            leftWidth = 1f, rightWidth = 1f, topWidth = 1f, bottomWidth = 1f,
            rTL = 20f, rTR = 20f, rBL = 20f, rBR = 20f,
            firstLine = true, lastLine = true
        )
        assertTrue(g.top!!.x2 >= g.top!!.x1)
        assertTrue(g.left!!.y2 >= g.left!!.y1)
    }
}
