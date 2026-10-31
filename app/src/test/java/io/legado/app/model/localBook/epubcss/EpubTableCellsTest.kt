package io.legado.app.model.localBook.epubcss

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 表格列模型（P4-10）的判据。
 *
 * 守三件事：
 * 1. **正文里不能有填充字符** —— P4-7d 用全角空格对齐列，空格进了 `text`，
 *    字数统计/搜索高亮/TTS 偏移全部多出几个不存在的字符；
 * 2. **列宽是整表的，不是单行的** —— 每行各自算宽度会让列边界参差不齐；
 * 3. **落盘能原样读回** —— cells 不进磁盘，翻页/重进就退化成「一行一段」。
 */
class EpubTableCellsTest {

    private val baseSize = 20f

    private fun build(html: String, css: String = ""): List<EpubParagraph> {
        val doc = Jsoup.parse(
            if (css.isBlank()) html else "<html><head><style>$css</style></head><body>$html</body></html>"
        )
        val computer = EpubStyleComputer(
            baseTextSizePx = baseSize,
            baseTextColor = 0xFF000000.toInt(),
            loadCss = { _, _ -> "" }
        )
        return EpubParagraphBuilder(
            baseTextSizePx = baseSize,
            defaultIndentEm = 2f,
            defaultAlign = EpubParaAlign.JUSTIFY
        ).build(doc.body(), computer, "")
    }

    /** 诡秘之主「序列途径」页的真实结构：两列表，第一列 4em 居中 */
    private val serialTable = """
        <div class="intro-box">
          <h3 class="role-title">愚者途径</h3>
          <table class="role">
            <tbody>
              <tr><td class="role">序列9：</td><td>占卜家</td></tr>
              <tr><td class="role">序列8：</td><td>小丑</td></tr>
            </tbody>
          </table>
        </div>
    """.trimIndent()

    private val serialCss = """
        table.role { margin: 0.5em auto; text-align: center; color: #000; }
        td { padding: 0 0 5px 0; font-size: 0.95em; text-align: left; }
        td.role { width: 4em; font-size: 0.9em; text-align: center; }
        .intro-box { padding: 8px; border: 1px solid aqua; background-color: rgba(255,255,255,0.8); }
    """.trimIndent()

    @Test
    fun tableRow_becomesCells_withoutFillerCharacters() {
        val rows = build(serialTable, serialCss).filter { it.isTableRow }
        assertEquals("两行 = 两段", 2, rows.size)
        // 🔴 关键断言：不加全角空格。旧实现是「序列9：　占卜家」（8 个字符）
        assertEquals("序列9：占卜家", rows[0].text)
        assertEquals(2, rows[0].cells.size)
        assertEquals("序列9：", rows[0].cells[0].text)
        assertEquals("占卜家", rows[0].cells[1].text)
    }

    @Test
    fun cellKeepsOwnAlign_andCssWidth() {
        val row = build(serialTable, serialCss).first { it.isTableRow }
        val first = row.cells[0]
        assertEquals("td.role 自己写了居中", EpubParaAlign.CENTER, first.align)
        // width:4em，基准字号 20px ⇒ 80px（td.role 的 font-size 是 0.9em，em 按自身字号折算）
        assertTrue("第一列必须有作者写的固定宽", first.widthPx > 0f)
        assertFalse("第二列没有 width，按内容估宽", row.cells[1].widthPx <= 0f)
    }

    @Test
    fun columnWidth_isSharedAcrossRows() {
        // 第二行第二列更长 ⇒ 两行的第二列都必须拿到同一个宽度，否则列边界会错开
        val html = """
            <table>
              <tr><td>序列9：</td><td>占卜家</td></tr>
              <tr><td>序列8：</td><td>诡秘侍者与古代学者</td></tr>
            </table>
        """.trimIndent()
        val rows = build(html).filter { it.isTableRow }
        assertEquals(2, rows.size)
        assertEquals(
            "同列不同行必须同宽",
            rows[0].cells[1].widthPx, rows[1].cells[1].widthPx, 0.01f
        )
        assertTrue("宽度取该列最宽的那一格", rows[0].cells[1].widthPx >= 20f * 5)
    }

    @Test
    fun tableCells_surviveRoundTrip() {
        val row = build(serialTable, serialCss).first { it.isTableRow }
        val raw = EpubStructuredContent.encode(listOf(row), baseSize)
        assertTrue("必须写了 TB 行", raw.lines().any { it.startsWith("TB|") })
        val decoded = EpubStructuredContent.decode(raw)
        val back = decoded.firstOrNull { it.isTableRow }
        assertNotNull("cells 必须能读回来（读不回就退化成一行一段）", back)
        assertEquals(row.text, back!!.text)
        assertEquals(row.cells.size, back.cells.size)
        row.cells.forEachIndexed { i, cell ->
            assertEquals(cell.text, back.cells[i].text)
            assertEquals(cell.align, back.cells[i].align)
            assertEquals(cell.widthPx, back.cells[i].widthPx, 0.01f)
        }
    }

    @Test
    fun cellInlineStyles_areOffsetPerCell() {
        // 格内 `b` 的 run 偏移必须相对**本格**，读回时再整体对位
        val html = """
            <table>
              <tr><td><b>粗</b>细</td><td>平凡</td></tr>
            </table>
        """.trimIndent()
        val row = build(html).first { it.isTableRow }
        val cell = row.cells[0]
        assertEquals("粗细", cell.text)
        assertEquals(1, cell.runs.size)
        assertEquals(0, cell.runs[0].start)
        assertEquals(1, cell.runs[0].end)
        assertTrue(cell.runs[0].bold)

        val decoded = EpubStructuredContent.decode(
            EpubStructuredContent.encode(listOf(row), baseSize)
        ).first { it.isTableRow }
        assertEquals(1, decoded.cells[0].runs.size)
        assertTrue("格内加粗必须读回来", decoded.cells[0].runs[0].bold)
        assertEquals(1, decoded.cells[0].runs[0].end)
    }
}
