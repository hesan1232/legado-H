package io.legado.app.model.localBook.epubcss

import io.legado.app.ui.book.read.page.entities.column.RunStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P4-12 验收：跨页图半边判定（D-05）与行内样式判定（#51）的**纯逻辑部分**。
 *
 * 排版/绘制两层的接线不在这里（那需要 Android 的 Paint/Canvas），
 * 由 `MultiBookDiagnostic` 的 dump 与真机截图覆盖。这里锁的是两个最容易错、
 * 又完全脱离 Android 的判据：
 *
 * 1. `spread-left` / `spread-right` 的**整 token** 匹配（`contains` 会让左右互认）；
 * 2. 「纯链接的 run 不该让整行退出快绘制」—— 这条判错就是全书脚注行掉性能。
 */
class EpubInlineStyleAndSpreadTest {

    /* ---------------- 1. 跨页图半边 ---------------- */

    @Test
    fun spreadSide_leftAndRight() {
        assertEquals(
            EpubDuokanCompat.SPREAD_LEFT,
            EpubDuokanCompat.spreadSideOf("duokan-page-fullscreen-spread-left")
        )
        assertEquals(
            EpubDuokanCompat.SPREAD_RIGHT,
            EpubDuokanCompat.spreadSideOf("duokan-page-fullscreen-spread-right")
        )
    }

    @Test
    fun spreadSide_legadoVariants() {
        assertEquals(
            EpubDuokanCompat.SPREAD_LEFT,
            EpubDuokanCompat.spreadSideOf("legado-page-fullscreen-spread-left extra")
        )
        assertEquals(
            EpubDuokanCompat.SPREAD_RIGHT,
            EpubDuokanCompat.spreadSideOf("legado-page-fullscreen-spread-right")
        )
    }

    @Test
    fun spreadSide_plainFullscreen_isZero() {
        // 普通整页图不是跨页图：不该被 D-05 拼合
        assertEquals(0, EpubDuokanCompat.spreadSideOf("duokan-page-fullscreen"))
        assertEquals(0, EpubDuokanCompat.spreadSideOf("duokan-image-single"))
        assertEquals(0, EpubDuokanCompat.spreadSideOf(null))
        assertEquals(0, EpubDuokanCompat.spreadSideOf(""))
    }

    @Test
    fun spreadSide_doesNotMixUpLeftRight() {
        /* 🔴 这条是 P4-11 图集那次 `contains` 事故的同类检查：
         * 判半边必须按**整 token**，不取子串。下面三种「看着像但不对」的写法
         * 一旦被 `contains` 吃掉，就会出现「半张图被当整幅、或左右半边拼反」的惨案。 */
        assertEquals("未注册的前缀形态不认（`page-spread-right`）", 0,
            EpubDuokanCompat.spreadSideOf("page-spread-right duokan-image-single"))
        assertEquals("子串不算（`my-spread-book-cover`）", 0,
            EpubDuokanCompat.spreadSideOf("my-spread-book-cover"))
        // 与普通整页类同时出现时，跨页语义仍然生效
        assertEquals(
            EpubDuokanCompat.SPREAD_LEFT,
            EpubDuokanCompat.spreadSideOf("duokan-page-fullscreen-spread-left duokan-page-fullscreen")
        )
    }

    @Test
    fun spreadSide_stillFullscreenKind() {
        // D-05 只加「拼合」，不改图片语义：单页模式仍然是整页图
        assertEquals(
            EpubImageKind.FULLSCREEN,
            EpubDuokanCompat.imageKindOf("duokan-page-fullscreen-spread-left", 0)
        )
        assertEquals(
            EpubImageKind.FULLSCREEN,
            EpubDuokanCompat.imageKindOf("duokan-page-fullscreen-spread-right", 0)
        )
    }

    /* ---------------- 2. 行内样式 ---------------- */

    @Test
    fun runStyle_plainRun_isNull() {
        // 多看模板爱给每个词套一层什么都没改的 span —— 不能为它建对象
        assertNull(RunStyle.of(EpubRun(0, 3)))
    }

    @Test
    fun runStyle_bold_needsOwnPaint() {
        val style = RunStyle.of(EpubRun(0, 3, bold = true))
        assertNotNull(style)
        assertTrue(style!!.needsOwnPaint)
    }

    @Test
    fun runStyle_linkOnly_isStyledButNeedsNoPaint() {
        val style = RunStyle.of(EpubRun(0, 3, link = "#fn1"))!!
        assertTrue("链接要能点，所以必须有 RunStyle", style.isStyled)
        /* 🔴 但没有**看得见的**样式：`<a href="#fn1">` 与正文同色同粗细。
         * 为它让整行退出快绘制是纯亏（一章节几十个脚注锚点，每行都变慢绘制）。 */
        assertFalse(style.needsOwnPaint)
    }

    @Test
    fun runStyle_sizeScale_needsOwnPaint() {
        val style = RunStyle.of(EpubRun(0, 3, sizeScale = 1.2f))!!
        assertTrue(style.needsOwnPaint)
        assertEquals(1.2f, style.sizeScale, 0.0001f)
    }

    @Test
    fun runStyle_zeroSizeScale_fallsBackToOne() {
        // 坏数据（sizeScale=0）不能把字画成 0 号字
        val style = RunStyle.of(EpubRun(0, 3, sizeScale = 0f, bold = true))!!
        assertEquals(1f, style.sizeScale, 0.0001f)
    }
}
