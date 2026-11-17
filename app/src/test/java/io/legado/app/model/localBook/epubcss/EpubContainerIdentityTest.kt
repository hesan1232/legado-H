package io.legado.app.model.localBook.epubcss

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P4-50：容器盒子的「身份」必须跨落盘/还原保持。
 *
 * ## 为什么这条极其重要
 *
 * `K|` 行是**每段各写一份**的（一个 `div` 覆盖 N 段就有 N 行），老 decode 每行都
 * `parseBox` 出一个新实例 —— 落盘还原后同一个容器变成 N 个「值相等、身份不同」的
 * `EpubBox`。而下游按 `===` 判据的地方不少：
 *
 * - `BoxGroup.closingRows`（P4-47 盒尾收口）按身份找连续段 ⇒ 每段都被当成独立盒子，
 *   每段各收一次口（每段都带 `lastLine`）；
 * - `TextPage.prepareBoxGroups` 的 `boxKey` 分组同理。
 *
 * 结果就是**每段各画一次整盒** —— 真机表现是制作说明卡片变成一条条横带。
 */
class EpubContainerIdentityTest {

    private val baseSize = 20f

    private fun box(margin: Float = 20f) = EpubBox(
        backgroundColor = 0x80F7FAF9.toInt(),
        margin = EpubEdgeValue(leftPx = margin, rightPx = margin),
        padding = EpubEdgeValue(leftPx = 20f, rightPx = 20f),
        border = EpubBorderValue(widthPx = 1f)
    )

    private fun para(
        text: String,
        container: EpubBox?,
        first: Boolean = false,
        last: Boolean = false
    ) = EpubParagraph(
        type = EpubParaType.BODY,
        text = text,
        containerBox = container,
        containerFirst = first,
        containerLast = last
    )

    @Test
    fun sameContainerSurvivesRoundTripAsSingleInstance() {
        val container = box()
        val paras = listOf(
            para("制作说明", container, first = true),
            para("狐尾的笔", container),
            para("注：正文", container, last = true)
        )
        val raw = EpubStructuredContent.encode(paras, baseSize)
        val decoded = EpubStructuredContent.decode(raw)

        assertEquals(3, decoded.paragraphs.size)
        val boxes = decoded.paragraphs.map { it.containerBox }
        boxes.forEach { assertNotNull(it) }
        // 关键断言：三段必须是**同一个对象**
        assertTrue("同一容器的多段必须共用一个 EpubBox", boxes[0] === boxes[1])
        assertTrue(boxes[1] === boxes[2])
    }

    @Test
    fun twoIndependentCardsWithSameCssStayDistinct() {
        /* `<div class="box">A</div><div class="box">B</div>`：CSS 完全一样，
         * 但是两张独立卡片。不能因为字段串相同就合并成一个实例 ——
         * 合并后 `closingRows` 认为它们连续，中间那道边框/圆角就没了。 */
        val card = box()
        val paras = listOf(
            para("卡片甲", card, first = true, last = true),
            para("卡片乙", card, first = true, last = true)
        )
        val raw = EpubStructuredContent.encode(paras, baseSize)
        val decoded = EpubStructuredContent.decode(raw)

        val a = decoded.paragraphs[0].containerBox
        val b = decoded.paragraphs[1].containerBox
        assertNotNull(a)
        assertNotNull(b)
        assertNotEquals(null, a)
        assertTrue("两张独立卡片必须是不同实例", a !== b)
        // 值仍然相等（同样的 CSS）
        assertEquals(a, b)
    }

    @Test
    fun containerEndpointsSurviveRoundTrip() {
        val container = box()
        val paras = listOf(
            para("首段", container, first = true),
            para("中段", container),
            para("末段", container, last = true)
        )
        val decoded = EpubStructuredContent.decode(EpubStructuredContent.encode(paras, baseSize))
        assertTrue(decoded.paragraphs.first().containerFirst)
        assertTrue(decoded.paragraphs.last().containerLast)
        assertEquals(1, decoded.paragraphs.count { it.containerFirst })
        assertEquals(1, decoded.paragraphs.count { it.containerLast })
    }

    @Test
    fun paragraphOwnBoxIsNotShared() {
        /* `B|` 行是段落自己的盒子，每段本来就该是独立实例（哪怕字段相同） */
        val own = EpubBox(backgroundColor = 0xFF112233.toInt())
        val paras = listOf(
            EpubParagraph(type = EpubParaType.BODY, text = "甲", box = own),
            EpubParagraph(type = EpubParaType.BODY, text = "乙", box = own)
        )
        val decoded = EpubStructuredContent.decode(EpubStructuredContent.encode(paras, baseSize))
        val a = decoded.paragraphs[0].box
        val b = decoded.paragraphs[1].box
        assertNotNull(a)
        assertNotNull(b)
        assertTrue(a !== b)
    }
}
