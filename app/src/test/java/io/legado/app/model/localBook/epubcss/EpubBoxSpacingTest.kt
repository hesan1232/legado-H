package io.legado.app.model.localBook.epubcss

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * P4-29：两处「盒子几何」的真机回归。
 *
 * ## 背景
 *
 * 《诡秘之主》卷首页（`h1.volume-title`，`width:35px; padding:10px 5px; margin:30% auto 0`）
 * 真机上白条里的文字被顶上去了 1.6 个字高；序列页（`table.role{margin:0.5em auto}`）
 * 那张八格宽的小表整块贴着版心左边画，右边一大片空白。
 */
class EpubBoxSpacingTest {

    /* ---------------- ① 元素自己的盒子 ≠ 自己的容器 ---------------- */

    @Test
    fun `元素自己的盒子不会被自己当容器再重加一遍段距`() {
        val paras = build(
            """
            <style>
              .vt { font-size:1.3em; margin:20% auto 0 auto; padding:10px 5px;
                    width:35px; background-color:#ffffff }
            </style>
            <h1 class="vt">序列途径</h1>
            """.trimIndent()
        )
        val p = paras.single()
        /* 🔴 关键判据：`h1` 自己是块级、自己又有可见盒子 ⇒ `walk` 会把它记成「容器」，
         * 区间恰好是它自己那一段。若规则 3 不看认领结果，就会把**它自己的 padding**
         * 当成「容器的 padding」再加一遍段距 —— 段前距变成 2 × padding-top。 */
        assertNull("自己的盒子不该变成自己的容器", p.containerBox)
        val padTop = p.box!!.padding.topPx
        val fontPx = 20f * p.sizeScale
        assertEquals(
            "段前距只该等于 padding-top 一次（不再翻倍）",
            padTop / fontPx, p.spaceBeforeEm, 0.001f
        )
    }

    @Test
    fun `真正的容器仍然把 padding 折算给首末段`() {
        val paras = build(
            """
            <style>.card { background-color:#f7faf9; padding:1em }</style>
            <div class="card"><p>一</p><p>二</p></div>
            """.trimIndent()
        )
        assertEquals(2, paras.size)
        assertEquals("首段要带上容器上内边距", true, paras[0].containerFirst)
        assertEquals("末段要带上容器下内边距", true, paras[1].containerLast)
        // padding:1em（1em = 20px）⇒ 段距 1.0em
        assertEquals(1f, paras[0].spaceBeforeEm, 0.001f)
        assertEquals(1f, paras[1].spaceAfterEm, 0.001f)
    }

    /* ---------------- ①b 首末段自带盒子时，容器仍要闭合（P4-43） ---------------- */

    /**
     * 用户报《道诡异仙》制作说明页「下面少一部分」。
     *
     * 真书的卡片常写成「段自带分隔线」：`div.card > p.line{border-top:1px}`。
     * 这类段自己就是可见盒子 ⇒ 规则 2 跳过认领；而旧实现把 `containerLast`
     * 钉在 `i == end - 1`，末段一被跳过，**就没有任何一段带 containerLast** ——
     * 卡片下边与下内边距整块消失，看起来像被裁掉一截。
     */
    @Test
    fun `末段自带边框时容器下边框落到前一个可认领段`() {
        val paras = build(
            """
            <style>
              .card { background-color:#f7faf9; border:1px solid #000; padding:1em }
              .line { border-top:1px solid #000 }
            </style>
            <div class="card">
              <p>正文</p>
              <p class="line">尾注</p>
            </div>
            """.trimIndent()
        )
        assertEquals(2, paras.size)
        assertNull("自带边框的段不认领容器", paras[1].containerBox)
        assertEquals("卡片上边画在正文段", true, paras[0].containerFirst)
        assertEquals("卡片下边也必须有人画（不能因为末段自带盒子就丢）", true, paras[0].containerLast)
        assertEquals("下内边距同样折给这一段", 1f, paras[0].spaceAfterEm, 0.001f)
    }

    @Test
    fun `首段自带边框时容器上边框落到下一个可认领段`() {
        val paras = build(
            """
            <style>
              .card { background-color:#f7faf9; border:1px solid #000; padding:1em }
              .line { border-top:1px solid #000 }
            </style>
            <div class="card">
              <p class="line">第一章</p>
              <p>正文</p>
            </div>
            """.trimIndent()
        )
        assertEquals(2, paras.size)
        assertNull("自带边框的段不认领容器", paras[0].containerBox)
        assertEquals("卡片上边不能丢", true, paras[1].containerFirst)
        assertEquals("卡片下边", true, paras[1].containerLast)
        assertEquals("上内边距折给这一段", 1f, paras[1].spaceBeforeEm, 0.001f)
    }

    /* ---------------- ② `margin:… auto` 的表格居中 ---------------- */

    @Test
    fun `margin auto 的表格行交给排版层居中`() {
        val paras = build(
            """
            <style>
              table.role { margin:0.5em auto; text-align:center; color:#000 }
              td { text-align:left }
            </style>
            <table class="role"><tbody>
              <tr><td>序列9：</td><td>占卜家</td></tr>
              <tr><td>序列8：</td><td>小丑</td></tr>
            </tbody></table>
            """.trimIndent()
        )
        val rows = paras.filter { it.cells.isNotEmpty() }
        assertEquals(2, rows.size)
        /* 🔴 `auto` 在 `edgeValue` 里折成 0（进不了 px），所以「居中」的意图只能记在
         * 段落对齐上 —— 排版层才知道版心多宽（`(版心 - 表格宽)/2`）。 */
        rows.forEach {
            assertEquals("table{margin:… auto} ⇒ 一行就是一整块居中", EpubParaAlign.CENTER, it.align)
        }
    }

    @Test
    fun `没有 margin auto 的表格行保持左对齐`() {
        val paras = build(
            """
            <style>table { margin:0.5em 0 } td { text-align:left }</style>
            <table><tbody><tr><td>甲</td><td>乙</td></tr></tbody></table>
            """.trimIndent()
        )
        val row = paras.single { it.cells.isNotEmpty() }
        assertEquals("作者没写 auto 就别自作主张居中", EpubParaAlign.START, row.align)
    }

    /* ---------------- helpers ---------------- */

    private fun build(html: String): List<EpubParagraph> =
        EpubParagraphBuilder(baseTextSizePx = 20f).build(
            org.jsoup.Jsoup.parseBodyFragment(html).body(),
            EpubStyleComputer(20f, 0xFF000000.toInt(), { _, _ -> "" }),
            ""
        )
}
