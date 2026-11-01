package io.legado.app.ui.book.read.page.provider

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 盒子背景上下延伸的判据（P4-16 复核）。
 *
 * 守的是两条「只有半透明底色才看得见」的叠印规则：
 * 1. 叠缝只给不透明底色（半透明加了 ⇒ 每条行界一道更深 1px 的横带）；
 * 2. 固定延伸与半行距外扩**取大**而不是相加（两者覆盖同一段空隙）。
 *
 * 真书里的半透明卡片：《诡秘之主》`.box` rgba(92,92,73,0.57)、
 * 《道诡异仙》`div.zzsm` rgba(247,250,249,0.8)、《全职高手》`div.v2`。
 */
class BoxSeamTest {

    /* ---------------- overlapPx ---------------- */

    @Test
    fun opaqueColor_getsSeam() {
        assertEquals(BoxSeam.OVERLAP_PX, BoxSeam.overlapPx(alpha(255), 1f), 0.001f)
    }

    @Test
    fun translucentColor_withoutBorder_getsNoSeam() {
        // 诡秘 .box：0.57 → alpha ≈ 145
        assertEquals(0f, BoxSeam.overlapPx(alpha(145), 1f), 0.001f)
        // 道诡异仙 .zzsm：0.8 → alpha ≈ 204
        assertEquals(0f, BoxSeam.overlapPx(alpha(204), 1f), 0.001f)
    }

    /**
     * P4-22：**有边框**的半透明卡片要吃叠缝。
     *
     * 真机现场（诡秘「愚者途径」表格）：`.intro-box` 是
     * `border:1px solid aqua` + `background:rgba(255,255,255,0.8)`，
     * 逐行画出来的矩形在抗锯齿下留下一条 1px 缝 —— 缝里透出的是深色页面背景图，
     * 观感就是「每一行之间一道亮线、右边框逐行断开」。
     *
     * 边框本身就是「这是一整块」的视觉承诺，重叠 1px（0.8 → 0.96）几乎看不出来，
     * 而缝是每行一条、横向贯穿，两害相权取轻。
     */
    @Test
    fun translucentColor_withBorder_getsSeam() {
        assertEquals(BoxSeam.OVERLAP_PX, BoxSeam.overlapPx(alpha(204), 1f, hasBorder = true), 0.001f)
        assertEquals(BoxSeam.OVERLAP_PX, BoxSeam.overlapPx(alpha(145), 1f, hasBorder = true), 0.001f)
    }

    @Test
    fun boxOpacityBelowOne_getsNoSeam() {
        // opacity 本身也是半透明 ⇒ 同样不能叠印（无边框时）
        assertEquals(0f, BoxSeam.overlapPx(alpha(255), 0.6f), 0.001f)
    }

    @Test
    fun noBackgroundColor_treatedAsOpaque() {
        // 没有底色通常意味着「只有背景图」：发丝缝比叠印更碍眼 ⇒ 仍给叠缝
        assertEquals(BoxSeam.OVERLAP_PX, BoxSeam.overlapPx(null, 1f), 0.001f)
    }

    /* ---------------- extendPx ---------------- */

    @Test
    fun noNeighbor_usesPlainExtend() {
        // 一侧没有同背景的邻居：只能用排版层给的 padding 延伸，且**不吃叠缝**
        assertEquals(8f, BoxSeam.extendPx(8f, BoxSeam.NO_NEIGHBOR, 0.5f), 0.001f)
        assertEquals(0f, BoxSeam.extendPx(0f, BoxSeam.NO_NEIGHBOR, 0.5f), 0.001f)
    }

    /**
     * P4-22b：**紧挨着的邻居也必须吃叠缝**。
     *
     * 真机现场（诡秘「愚者途径」表格）：行矩形精确相接（`gap == 0`），
     * 两个半透明边缘在抗锯齿下叠出一条贯穿整行的亮线 —— 这正是用户反馈的
     * 「每一行和每一行之间还有白线」。
     *
     * 老代码用 `0f` 兼表「没有邻居」和「行紧挨着」，于是 `gap <= 0f` 分支把
     * seam 整个丢掉：**最该叠缝的场景反而拿不到叠缝**。现在只有 [BoxSeam.NO_NEIGHBOR]
     * 表示没邻居，`0f` 表示紧挨。
     */
    @Test
    fun tightNeighbor_stillGetsSeam() {
        // extend=0、gap=0：老代码返回 0（缝留着），新代码返回 0.5（缝被压掉）
        assertEquals(BoxSeam.OVERLAP_PX, BoxSeam.extendPx(0f, 0f, BoxSeam.OVERLAP_PX), 0.001f)
        // 上下两行各 0.5 ⇒ 叠印 1px，正好盖掉抗锯齿缝
        val one = BoxSeam.extendPx(0f, 0f, BoxSeam.OVERLAP_PX)
        assertEquals(1f, one + one, 0.001f)
        // 固定延伸更大时取大者，不叠加
        assertEquals(8f, BoxSeam.extendPx(8f, 0f, BoxSeam.OVERLAP_PX), 0.001f)
    }

    @Test
    fun withNeighbor_takesMaxOfExtendAndHalfGap() {
        // 空隙 10px：半行距分到 5px + 0.5 叠缝；固定延伸 2px 更少 ⇒ 取 5.5
        assertEquals(5.5f, BoxSeam.extendPx(2f, 10f, 0.5f), 0.001f)
        // 固定延伸 9px 更多 ⇒ 取 9（不是 9 + 5.5）
        assertEquals(9f, BoxSeam.extendPx(9f, 10f, 0.5f), 0.001f)
    }

    @Test
    fun translucentNeighbor_noSeamAdded() {
        // 半透明：叠缝为 0 ⇒ 正好分到半个空隙，两行边界相接、不重叠
        val half = BoxSeam.extendPx(0f, 10f, 0f)
        assertEquals(5f, half, 0.001f)
        // 上下两行各 5px，空隙 10px ⇒ 叠印高度 = 5 + 5 - 10 = 0
        assertEquals(0f, half + half - 10f, 0.001f)
    }

    @Test
    fun opaqueNeighbor_seamIsOnePixelTotal() {
        // 不透明：叠缝 0.5 ⇒ 叠印 1px（不透明色画两遍看不出来，正好压掉发丝缝）
        val half = BoxSeam.extendPx(0f, 10f, BoxSeam.OVERLAP_PX)
        assertEquals(1f, half + half - 10f, 0.001f)
    }

    private fun alpha(v: Int) = v
}
