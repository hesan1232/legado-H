package io.legado.app.model.localBook.epubcss

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P2-5 守恒对账的判据。
 *
 * 这条断言的价值全在「**能不能抓出丢字**」上：
 * 结构化路径吞掉一个字不会抛异常，只会让搜索搜不到、TTS 少读、进度偏移多一格。
 * 所以每个用例都对应一种真实的「看起来正常但字符变了」的情形。
 */
class EpubConservationTest {

    private fun para(text: String, type: EpubParaType = EpubParaType.BODY) =
        EpubParagraph(type = type, text = text)

    // ---------- 硬判据：非空白字符序列 ----------

    @Test
    fun identical_ok() {
        val report = EpubConservation.compareText("第一段\n第二段", "第一段\n第二段")
        assertTrue(report.ok)
        assertFalse(report.suspicious)
        assertNull(report.firstDiff)
        assertEquals(0, report.blockDelta)
    }

    @Test
    fun indentSpacesAreNotContent() {
        // 压平路径每段前挂 `　　`；结构化不挂（由 indentEm 在排版时拼）
        val report = EpubConservation.compareText("第一段\n第二段", "　　第一段\n　　第二段")
        assertTrue(report.ok)
        assertEquals(6, report.structuredChars)
        assertEquals(6, report.flatChars)
    }

    @Test
    fun missingChar_isDetectedWithIndex() {
        val report = EpubConservation.compareText("天地玄黄", "天地玄黄宇宙")
        assertFalse(report.ok)
        assertTrue(report.suspicious)
        val diff = report.firstDiff
        assertNotNull(diff)
        // 前 4 个字相同，第 5 个位置结构化侧已结束
        assertEquals(4, diff!!.index)
        assertEquals("宇", diff.expected)
        assertEquals("", diff.actual)
        assertEquals(6, report.flatChars)
        assertEquals(4, report.structuredChars)
    }

    @Test
    fun extraChar_isDetected() {
        val report = EpubConservation.compareText("天地玄黄宙", "天地玄黄")
        assertFalse(report.ok)
        assertEquals("", report.firstDiff!!.expected)
        assertEquals("宙", report.firstDiff!!.actual)
    }

    @Test
    fun reorderedChars_isDetected() {
        val report = EpubConservation.compareText("天地黄玄", "天地玄黄")
        assertFalse(report.ok)
        assertEquals(2, report.firstDiff!!.index)
        assertEquals("玄", report.firstDiff!!.expected)
        assertEquals("黄", report.firstDiff!!.actual)
    }

    @Test
    fun twoParagraphsMergedIntoOne_isNoticeNotBroken() {
        // 字符一个不差，但段结构丢了 —— 只能靠段数变少抓；同时**不能**报成破字
        val report = EpubConservation.compareText("第一段第二段", "第一段\n第二段")
        assertTrue(report.ok)
        assertEquals(-1, report.blockDelta)
        assertEquals(EpubConservation.Level.NOTICE, report.level)
        assertTrue(report.suspicious)
    }

    @Test
    fun brokenCharsAreBrokenLevel() {
        val report = EpubConservation.compareText("天地", "天地玄")
        assertEquals(EpubConservation.Level.BROKEN, report.level)
    }

    @Test
    fun cleanChapter_isOkLevel() {
        val report = EpubConservation.compareText("第一段\n第二段", "　　第一段\n　　第二段")
        assertEquals(EpubConservation.Level.OK, report.level)
    }

    @Test
    fun inlineImageSplitsParagraph_isKnownAndNotSuspicious() {
        // 压平：文字A<img src="x.jpg">文字B 在同一段；结构化把 img 断成独立 IMAGE 段
        val structured = listOf(para("文字A"), para("", EpubParaType.IMAGE), para("文字B"))
        val report = EpubConservation.compare(structured, "　　文字A<img src=\"x.jpg\">文字B")
        assertTrue(report.ok)
        assertTrue(report.blockDelta > 0)
        assertFalse(report.suspicious)
    }

    @Test
    fun htmlEntitiesAndNbsp_areCollapsed() {
        // `&nbsp;` 在压平前已被 HtmlFormatter 换成普通空格，这里模拟残留的 NBSP
        val report = EpubConservation.compareText("一\u00A0二", "一 二")
        assertTrue(report.ok)
        assertEquals(2, report.structuredChars)
    }

    @Test
    fun zeroWidthAndBom_areIgnored() {
        val report = EpubConservation.compareText("\uFEFF一二\u200B三", "一二三")
        assertTrue(report.ok)
        assertEquals(3, report.flatChars)
    }

    @Test
    fun crlf_doesNotChangeBlocks() {
        val report = EpubConservation.compareText("第一段\r\n第二段", "第一段\n第二段")
        assertTrue(report.ok)
        assertEquals(0, report.blockDelta)
        assertEquals(2, report.structuredBlocks)
    }

    @Test
    fun surrogatePair_comparedByCodePoint() {
        // 每个 emoji 是 2 个 UTF-16 单元；按 Char 比较会把「少一个 emoji」算成「少 2 个字」
        val report = EpubConservation.compareText("😀😀", "😀😀")
        assertTrue(report.ok)
        assertEquals(2, report.structuredChars)

        val broken = EpubConservation.compareText("😀", "😀😀")
        assertFalse(broken.ok)
        assertEquals(1, broken.firstDiff!!.index)
        assertEquals("😀", broken.firstDiff!!.expected)
    }

    @Test
    fun blankParagraphs_doNotCountAsBlocks() {
        // `<hr>` / 独立 `IMAGE` 段的 text 为空；它们只产生 `\n`，不该被算成段落
        val structured = listOf(
            para("第一段"),
            para("", EpubParaType.HR),
            para("", EpubParaType.IMAGE),
            para("第二段")
        )
        val report = EpubConservation.compare(structured, "　　第一段\n　　第二段")
        assertTrue(report.ok)
        assertEquals(2, report.structuredBlocks)
        assertEquals(2, report.flatBlocks)
    }

    @Test
    fun realChapter_withStyleArtifacts_stillConserves() {
        val structured = listOf(
            para("第一章　尘埃", EpubParaType.HEADING),
            para("他用了 3 天读完 120 万字。"),
            para("「这不是幻觉。」她说。")
        )
        val flat = """
            　　第一章　尘埃
            　　他用了 3 天读完 120 万字。
            　　「这不是幻觉。」她说。
        """.trimIndent()
        val report = EpubConservation.compare(structured, flat)
        assertTrue(report.ok)
        assertFalse(report.suspicious)
    }
}
