package io.legado.app.ui.book.read.page.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 图集手势的纯计算回归（P4-24）。
 *
 * 这里的每一条都是「真机上手滑很难稳、但用户一定能感觉到」的行为，
 * 尤其是：换帧后画面必须**不瞬移**（第二条𞓄断言的值就是它的凭证），
 * 以及拖不到位时必须原样弹回。
 */
class GallerySwipeTest {

    private val w = 1000f

    /* ---------------- ① 松手落点 ---------------- */

    @Test
    fun dragPastThresholdForward_stepsToNext_andReboundsFromCurrentOffset() {
        // 拖了 -600（过阈值 250）⇒ 去第 4 帧。
        // 关键在第二个值：第 4 帧此刻正画在 (4-3)*1000 + (-600) = +400 处，
        // 切帧后它必须**仍然在 +400** 起步 —— 差一点就是肉眼可见的瞬移。
        val plan = GallerySwipe.settle(w, dragOffset = -600f, frame = 3, count = 10)
        assertEquals(4, plan!!.first)
        assertEquals(400f, plan.second, 0.001f)
    }

    @Test
    fun dragPastThresholdBackward_stepsToPrev() {
        // 往右拖 500 ⇒ 回到第 2 帧，起点 -500（第 2 帧此刻显示在左侧 500 处）
        val plan = GallerySwipe.settle(w, dragOffset = 500f, frame = 3, count = 10)
        assertEquals(2, plan!!.first)
        assertEquals(-500f, plan.second, 0.001f)
    }

    @Test
    fun dragBelowThreshold_staysOnSameFrame_butStillRebounds() {
        // 拖了 -200（未过阈值）⇒ 留在原地，补间起点就是当前位移 ——
        // 否则会停在「图被推歪 200px」的中间态让用户自己掰回去。
        val plan = GallerySwipe.settle(w, dragOffset = -200f, frame = 3, count = 10)
        assertEquals(3, plan!!.first)
        assertEquals(-200f, plan.second, 0.001f)
    }

    @Test
    fun exactlyAtThreshold_steps() {
        // 阈值取闭区间：拖满 1/4 就该动，否则用户会觉得「拖了半天没反应」
        val plan = GallerySwipe.settle(w, dragOffset = -250f, frame = 0, count = 5)
        assertEquals(1, plan!!.first)
        assertEquals(750f, plan.second, 0.001f)
    }

    @Test
    fun noOffset_noAnimation() {
        assertNull(GallerySwipe.settle(w, dragOffset = 0f, frame = 3, count = 10))
    }

    @Test
    fun zeroWidth_noAnimation() {
        // 图片区还没量出来（首帧 layout 之前）时不能算出奇怪的帧号
        assertNull(GallerySwipe.settle(0f, dragOffset = -800f, frame = 3, count = 10))
    }

    @Test
    fun emptyGallery_noAnimation() {
        assertNull(GallerySwipe.settle(w, dragOffset = -800f, frame = 0, count = 0))
    }

    /* ---------------- ② 边界：撞墙时不换帧 ---------------- */

    @Test
    fun firstFrame_dragBackward_doesNotStepBelowZero() {
        val plan = GallerySwipe.settle(w, dragOffset = 700f, frame = 0, count = 5)
        assertEquals("帧号不变", 0, plan!!.first)
        assertEquals("位移要收回原位", 700f, plan.second, 0.001f)
    }

    @Test
    fun lastFrame_dragForward_doesNotStepPastEnd() {
        val plan = GallerySwipe.settle(w, dragOffset = -700f, frame = 4, count = 5)
        assertEquals(4, plan!!.first)
        assertEquals(-700f, plan.second, 0.001f)
    }

    @Test
    fun singleFrame_neverSteps() {
        val plan = GallerySwipe.settle(w, dragOffset = -900f, frame = 0, count = 1)
        assertEquals(0, plan!!.first)
        assertEquals(-900f, plan.second, 0.001f)
    }

    /* ---------------- ③ previewFrame 与 settle 必须同源 ---------------- */

    @Test
    fun previewFrame_matchesSettleTarget() {
        // 圆点指示的是「松手会停在哪一帧」。两处判据一旦漂移，就会出现
        // 「圆点已经跳到第 3 帧、松手却弹回第 2 帧」这种最难受的手感 bug。
        for (offset in listOf(-100f, -249f, -250f, -499f, -700f, 0f, 100f, 300f, 900f)) {
            val plan = GallerySwipe.settle(w, offset, frame = 2, count = 6)
            val target = plan?.first ?: 2
            assertEquals(
                "offset=$offset", target, GallerySwipe.previewFrame(w, offset, 2, 6)
            )
        }
    }

    @Test
    fun previewFrame_staysInRange() {
        assertEquals(5, GallerySwipe.previewFrame(w, -900f, frame = 5, count = 6))
        assertEquals(0, GallerySwipe.previewFrame(w, 900f, frame = 0, count = 6))
    }

    /* ---------------- ④ 还能不能往这个方向动 ---------------- */

    @Test
    fun canStep_insideRange() {
        assertTrue(GallerySwipe.canStep(3, 10, 1))
        assertTrue(GallerySwipe.canStep(3, 10, -1))
    }

    @Test
    fun canStep_blockedAtEdges() {
        assertTrue("首帧还能往后", GallerySwipe.canStep(0, 5, 1))
        assertTrue("首帧不能再往前", !GallerySwipe.canStep(0, 5, -1))
        assertTrue("末帧不能再往后", !GallerySwipe.canStep(4, 5, 1))
        assertTrue("末帧还能往前", GallerySwipe.canStep(4, 5, -1))
    }

    @Test
    fun canStep_emptyGallery() {
        assertTrue(!GallerySwipe.canStep(0, 0, 1))
    }

    /* ---------------- ⑤ 预热窗口 ---------------- */

    @Test
    fun window_coversNeighborsOnly() {
        val range = GallerySwipe.window(3, count = 10)
        assertEquals(2, range.first)
        assertEquals(4, range.last)
    }

    @Test
    fun window_clipsAtEdges() {
        val first = GallerySwipe.window(0, count = 10)
        assertEquals(0, first.first)
        assertEquals(1, first.last)
        val last = GallerySwipe.window(9, count = 10)
        assertEquals(8, last.first)
        assertEquals(9, last.last)
    }

    @Test
    fun window_singleFrame_isJustItself() {
        val range = GallerySwipe.window(0, count = 1)
        assertEquals(0, range.first)
        assertEquals(0, range.last)
    }

    @Test
    fun window_emptyGallery_isEmpty() {
        assertTrue(GallerySwipe.window(0, count = 0).isEmpty())
    }

    /* ---------------- ⑥ 补间必须收敛到 0 ---------------- */

    @Test
    fun offsetAt_reachesZeroExactly() {
        assertEquals(400f, GallerySwipe.offsetAt(400f, 0f), 0.001f)
        assertEquals(200f, GallerySwipe.offsetAt(400f, 0.5f), 0.001f)
        assertEquals(
            "progress=1 必须刚好到 0，否则浮点残值会让图永远差半像素",
            0f, GallerySwipe.offsetAt(400f, 1f), 0.001f
        )
    }

    @Test
    fun offsetAt_monotonic() {
        var prev = Float.MAX_VALUE
        for (p in 0..20) {
            val v = kotlin.math.abs(GallerySwipe.offsetAt(-600f, p / 20f))
            assertTrue("p=$p 必须单调收敛", v <= prev + 0.001f)
            prev = v
        }
    }
}
