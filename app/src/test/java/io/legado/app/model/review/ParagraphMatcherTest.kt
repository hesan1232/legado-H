package io.legado.app.model.review

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ParagraphMatcher] 的单测。
 *
 * 关键判据只有一条：**宁可不显示，也不能标错段**。标错段意味着用户点开气泡看到的是
 * 另一段的评论，比不显示糟得多。所以下面有一半用例在钉「什么情况下必须放弃」。
 */
class ParagraphMatcherTest {

    // ── 指纹截取 ──────────────────────────────────────────────────────

    @Test
    fun tail_takesLastRunesAndTrims() {
        assertEquals("三四五", ParagraphMatcher.tail("  一二三四五  ", 3))
        assertEquals("七八九十", ParagraphMatcher.tail("一二三四五六七八九十", 4))
        // 比要求短就整段返回
        assertEquals("短", ParagraphMatcher.tail("短", 24))
        assertEquals("", ParagraphMatcher.tail("   ", 24))
    }

    // ── 唯一命中 ──────────────────────────────────────────────────────

    @Test
    fun locate_uniqueNeedleHitsItsSegment() {
        val flow = ParagraphMatcher.buildFlow(
            listOf("第一段的文字内容", "第二段的文字内容", "第三段的文字内容")
        )

        val hits = ParagraphMatcher.locate(
            flow,
            listOf(ParagraphMatcher.Needle("第二段的文字内容", 2))
        )

        val hit = hits[0]!!
        assertEquals(1, hit.segmentIndex)
        assertEquals(flow.segments[1].start, hit.runeStart)
        assertEquals(flow.segments[1].end, hit.runeEnd)
    }

    // ── 重复文字：靠邻居上下界消歧 ────────────────────────────────────

    /**
     * 段尾文字在章节里出现两次时，用**已定位的邻居**夹逼。
     *
     * 这里 `重复的一段话` 出现在第 1 段和第 3 段。既然「中间独立段落」已经确定在第 2 段，
     * 而它的段落序号（0）小于重复项的序号（2），重复项就只能落在它**之后** ⇒ 第 3 段。
     */
    @Test
    fun locate_usesNeighborBoundsToDisambiguate() {
        val flow = ParagraphMatcher.buildFlow(
            listOf("重复的一段话", "中间独立段落", "重复的一段话")
        )

        val hits = ParagraphMatcher.locate(
            flow,
            listOf(
                ParagraphMatcher.Needle("中间独立段落", 0),
                ParagraphMatcher.Needle("重复的一段话", 2)
            )
        )

        assertEquals("邻居已定位在中间，重复项只能在其后", 2, hits[1]?.segmentIndex)
    }

    /** 方向反过来（重复项在前）也必须落到第 1 段。 */
    @Test
    fun locate_neighborBoundsWorkInReverseDirection() {
        val flow = ParagraphMatcher.buildFlow(
            listOf("重复的一段话", "中间独立段落", "重复的一段话")
        )

        val hits = ParagraphMatcher.locate(
            flow,
            listOf(
                ParagraphMatcher.Needle("重复的一段话", 0),
                ParagraphMatcher.Needle("中间独立段落", 2)
            )
        )

        assertEquals("邻居在后，重复项只能在其前", 0, hits[0]?.segmentIndex)
    }

    /**
     * 🔴 重复文字**且没有邻居可参照**时必须放弃。
     *
     * 这是「宁可不显示」的核心用例：两个候选都合理，随便挑一个就有 50% 概率标错段。
     */
    @Test
    fun locate_givesUpWhenAmbiguousWithoutNeighbor() {
        val flow = ParagraphMatcher.buildFlow(
            listOf("重复的一段话", "中间独立段落", "重复的一段话")
        )

        val hits = ParagraphMatcher.locate(
            flow,
            listOf(ParagraphMatcher.Needle("重复的一段话", 1))
        )

        assertTrue("歧义且无邻居，必须放弃", hits.isEmpty())
    }

    /** 同一个字被反复使用（重叠出现多处）⇒ 放弃。 */
    @Test
    fun locate_givesUpOnOverlappingOccurrences() {
        val flow = ParagraphMatcher.buildFlow(listOf("啊啊啊啊啊啊"))

        val hits = ParagraphMatcher.locate(
            flow,
            listOf(ParagraphMatcher.Needle("啊啊啊", 1))
        )

        assertTrue(hits.isEmpty())
    }

    // ── 跨段假命中 ────────────────────────────────────────────────────

    /**
     * 🔴 指纹必须**完整落在同一段内**。
     *
     * 段与段之间隔了一个 `\n`，所以「上段末尾 + 换行 + 下段开头」会被 `indexOf` 找到，
     * 但那是假命中 —— 标上去就是错段。这里直接构造这种指纹来钉住拒绝逻辑。
     */
    @Test
    fun locate_rejectsMatchSpanningTwoSegments() {
        val flow = ParagraphMatcher.buildFlow(listOf("abcdef", "ghijkl"))
        // 跨了段分隔符
        val crossSegment = "ef\ngh"
        assertTrue(
            "前提：这个指纹确实能在整章流里找到",
            flow.text.contains(crossSegment)
        )

        val hits = ParagraphMatcher.locate(
            flow,
            listOf(ParagraphMatcher.Needle(crossSegment, 1))
        )

        assertTrue("跨段的命中必须丢弃", hits.isEmpty())
    }

    // ── 边界 ──────────────────────────────────────────────────────────

    @Test
    fun locate_skipsBlankNeedles() {
        val flow = ParagraphMatcher.buildFlow(listOf("正文一段"))
        val hits = ParagraphMatcher.locate(
            flow,
            listOf(
                ParagraphMatcher.Needle("", 1),
                ParagraphMatcher.Needle("   ", 2),
                ParagraphMatcher.Needle("正文一段", 3)
            )
        )

        assertEquals("空指纹被跳过，但下标仍是原列表下标", 1, hits.size)
        assertTrue(hits.containsKey(2))
    }

    @Test
    fun locate_handlesEmptyFlow() {
        val flow = ParagraphMatcher.buildFlow(emptyList())
        assertEquals("", flow.text)
        assertTrue(flow.segments.isEmpty())
        assertTrue(ParagraphMatcher.locate(flow, listOf(ParagraphMatcher.Needle("x", 1))).isEmpty())
    }

    @Test
    fun buildFlow_keepsEmptySegmentPlaceholder() {
        val flow = ParagraphMatcher.buildFlow(listOf("甲", "", "乙"))

        assertEquals(3, flow.segments.size)
        assertEquals("空段占位长度为 0", 0, flow.segments[1].length)
        // 段下标必须与调用方的段落列表一一对应
        assertEquals(0, flow.segmentIndexAt(flow.segments[0].start))
        assertEquals(2, flow.segmentIndexAt(flow.segments[2].start))
    }

    /** 段分隔符本身不属于任何一段。 */
    @Test
    fun segmentIndexAt_returnsMinusOneOnSeparator() {
        val flow = ParagraphMatcher.buildFlow(listOf("ab", "cd"))
        // "ab\ncd"，index 2 是换行
        assertEquals(-1, flow.segmentIndexAt(2))
    }
}
