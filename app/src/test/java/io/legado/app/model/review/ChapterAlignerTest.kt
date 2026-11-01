package io.legado.app.model.review

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ChapterAligner] 的单测。
 *
 * 用例全部对着参考实现（`kindle-forge/backend/weread/doc_match.py` 的
 * `backend/test_doc_match.py`）的口径写，重点钉住三件「静默失效」：
 *
 * 1. 前置多余章节不能让后面整段错开（游标不推进）；
 * 2. **本地带「第N章」前缀、网文不带**的短标题必须匹配上（旧版插件在这里会崩）；
 * 3. 网文把整章拆成 `(1)(2)` 碎片时不能丢内容（碎片归并）。
 */
class ChapterAlignerTest {

    // ── 标题归一化 ────────────────────────────────────────────────────

    @Test
    fun normalize_removesWhitespaceAndPunctuation() {
        assertEquals("第1章流星", ChapterAligner.normalizeTitle("第1章 流星"))
        assertEquals("流星是吗", ChapterAligner.normalizeTitle("《流星》，是吗？"))
        assertEquals("ABCD", ChapterAligner.normalizeTitle("A.B-C(D)"))
    }

    @Test
    fun normalize_convertsChineseNumbers() {
        assertEquals("第10章无敌", ChapterAligner.normalizeTitle("第十章 无敌"))
        assertEquals("第21章归来", ChapterAligner.normalizeTitle("第二十一章 归来"))
        assertEquals("第100章终", ChapterAligner.normalizeTitle("第一百章 终"))
        assertEquals("第2卷风起", ChapterAligner.normalizeTitle("第二卷 风起"))
    }

    @Test
    fun normalize_leavesNonChapterTextAlone() {
        assertEquals("序章开始", ChapterAligner.normalizeTitle("序章 开始"))
        assertEquals("封面", ChapterAligner.normalizeTitle("封面"))
    }

    @Test
    fun chineseNumber_handlesHundredsWithZero() {
        assertEquals(105, ChapterAligner.chineseNumberToDecimal("一百零五"))
        assertEquals(24, ChapterAligner.chineseNumberToDecimal("二十四"))
        assertEquals(1100, ChapterAligner.chineseNumberToDecimal("一千一百"))
        assertNull(ChapterAligner.chineseNumberToDecimal("abc"))
    }

    /**
     * 剥分册尾缀**必须在归一化之前**：归一化会把半角括号当标点删掉，
     * 那时 `(1)` 变成裸 `1`，就分不清「分册序号」和「标题本来的数字」了。
     */
    @Test
    fun stripPartSuffix_removesOnlyVolumeMarkers() {
        assertEquals("第2章 重逢", ChapterAligner.stripPartSuffix("第2章 重逢(1)"))
        assertEquals("第2章 重逢", ChapterAligner.stripPartSuffix("第2章 重逢（二）"))
        assertEquals("第2章 重逢", ChapterAligner.stripPartSuffix("第2章 重逢(上)"))
        assertEquals("第2章 重逢", ChapterAligner.stripPartSuffix("第2章 重逢(1-2)"))
        // 有意义的括注不能剥
        assertEquals("第32章 番外三 年年岁岁（七周年番外）",
            ChapterAligner.stripPartSuffix("第32章 番外三 年年岁岁（七周年番外）"))
    }

    /** 整条标题就是一个分册标记时不能剥成空串。 */
    @Test
    fun stripPartSuffix_keepsPurelyVolumeTitle() {
        assertEquals("(1)", ChapterAligner.stripPartSuffix("(1)"))
    }

    // ── 对齐：基本场景 ────────────────────────────────────────────────

    /** 前置「封面/内容简介」不能让后面整段错开 —— 游标不推进是关键。 */
    @Test
    fun align_skipsLeadingExtraChaptersWithoutShifting() {
        val local = listOf("封面", "内容简介", "第一章 绯红", "第二章 平静的早晨", "第三章 占卜家")
        val origin = listOf("第1章 绯红", "第2章 平静的早晨", "第3章 占卜家")

        val result = ChapterAligner.align(local, origin)

        assertEquals(listOf(0), result.mapping[2])
        assertEquals(listOf(1), result.mapping[3])
        assertEquals(listOf(2), result.mapping[4])
        assertNull("前置章节不该被硬塞一个对应", result.mapping[0])
        assertNull(result.mapping[1])
        assertEquals(3, result.matched)
        assertEquals(5, result.localTotal)
        assertEquals(0.6f, result.ratio, 0.001f)
    }

    /**
     * 🔴 参考实现的关键强化：本地带「第N章」前缀、网文不带（或章号体系不同）的
     * **短标题**必须匹配上。
     *
     * 旧版插件的模糊打分对「主体 < 4 字」封顶在 0.69（低于 0.70 阈值），
     * 所以「重逢」这类两字标题永远匹配不上 —— 这是短标题书对齐率崩掉的根因。
     * 现在靠「剥前缀后主体相等」提前拦截，给 0.92 并归为 related（绕过 margin）。
     */
    @Test
    fun align_shortTitleWithChapterNumberMismatchStillMatches() {
        val local = listOf("第一章 重逢")
        val origin = listOf("第2章 重逢")

        val result = ChapterAligner.align(local, origin)

        assertEquals("短标题 + 章号不同也必须匹配上", listOf(0), result.mapping[0])
    }

    /** 网文把整章拆成 `(1)(2)` 碎片时，两片都要归到同一个本地章。 */
    @Test
    fun align_mergesSplitOriginChapters() {
        val local = listOf("第一章 重逢", "第二章 告别")
        val origin = listOf("第1章 重逢(1)", "第2章 重逢(2)", "第3章 告别")

        val result = ChapterAligner.align(local, origin)

        assertEquals("碎片章不能丢", listOf(0, 1), result.mapping[0])
        assertEquals(listOf(2), result.mapping[1])
        assertEquals(2, result.matched)
        assertEquals("网文三章全被纳入", 3, result.originCovered)
    }

    // ── 对齐：空洞填充 ────────────────────────────────────────────────

    /**
     * 中间某章相似度不够被跳过，但两端锚点确定、空洞数正好等于目标跨度 ⇒ 补齐。
     *
     * 这里「第2章 乙」vs「第2章 乙改」的模糊分只有 0.575（短主体被封顶），
     * 过不了 0.70，只能靠填充捞回来。
     */
    @Test
    fun align_fillsHoleWhenCountsMatch() {
        val local = listOf("第1章 甲", "第2章 乙", "第3章 丙")
        val origin = listOf("第1章 甲", "第2章 乙改", "第3章 丙")

        val result = ChapterAligner.align(local, origin)

        assertEquals(1, result.mapping[1]?.firstOrNull())
        assertEquals(3, result.matched)
    }

    /** 空洞数 != 目标跨度时不猜（那是真实的增删章）。 */
    @Test
    fun align_doesNotFillWhenSpanMismatches() {
        val local = listOf("第1章 甲", "第2章 乙", "第3章 丙")
        val origin = listOf("第1章 甲", "第2章 乙改", "第2章 乙改二", "第3章 丙")

        val result = ChapterAligner.align(local, origin)

        // 中间两章都相似度不够 ⇒ 「第2章 乙」可能被填充到 origin[1]，
        // 但跨度 2 != 空洞 1，填充逻辑不动；主对齐也过不了阈值
        assertTrue(
            "跨度不匹配时不该乱填，命中的只能是两端",
            result.mapping.keys.all { it == 0 || it == 2 }
        )
    }

    // ── 对齐：边界 ────────────────────────────────────────────────────

    @Test
    fun align_handlesEmptyInputs() {
        val empty = ChapterAligner.align(emptyList(), emptyList())
        assertEquals(0, empty.mapping.size)
        assertEquals(0f, empty.ratio, 0.001f)

        val onlyLocal = ChapterAligner.align(listOf("第1章 甲"), emptyList())
        assertEquals(0, onlyLocal.mapping.size)
    }

    @Test
    fun align_ignoresBlankTitlesButKeepsRawIndex() {
        val local = listOf("", "第1章 甲", "  ")
        val origin = listOf("第1章 甲")

        val result = ChapterAligner.align(local, origin)

        assertEquals("空标题被剔除，但输出下标是原始下标", listOf(0), result.mapping[1])
        // 两条空标题都被剔除 ⇒ 参与对齐的只有 1 条
        assertEquals(1, result.localTotal)
        assertEquals(1, result.matched)
    }

    /** 700 章规模必须在秒级内完成（朴素两两比对要 7 秒）。 */
    @Test
    fun align_scalesToHundredsOfChapters() {
        val local = (1..700).map { "第${it}章 标题$it" }
        val origin = (1..690).map { "第${it}章 标题$it" }
        val started = System.currentTimeMillis()

        val result = ChapterAligner.align(local, origin)

        val elapsed = System.currentTimeMillis() - started
        assertEquals(690, result.matched)
        assertTrue("对齐 700 章耗时 ${elapsed}ms，应远低于 7 秒", elapsed < 3000)
        assertNotNull(result.firstOriginOf(0))
    }
}
