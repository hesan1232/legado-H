package io.legado.app.model.localBook.epubcss

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P4-49：容器内「自带可见盒子」的段落，几何必须落在容器内容区。
 *
 * ## 守的是什么
 *
 * 真机样本《道诡异仙》`banquan.xhtml`：
 *
 * ```html
 * <div class="zzsm">                      <!-- 半透明卡片：margin 0 1em / padding 1em / 1px 边 -->
 *   <h2 class="zzsm1">制作说明</h2>
 *   <p class="zzsm2">狐尾的笔·著</p>
 *   <p class="fg"></p>                    <!-- 自带 border-top:1px，一条分隔线 -->
 *   <p class="zzsm3">版权声明：…</p>
 *   <p class="zzsm4">注：…</p>
 * </div>
 * ```
 *
 * `p.fg` 有自己的可见盒子 ⇒ 按 P4-9 **不被容器认领**（它的边框比容器底更具体）。
 * 但「不被认领」只该影响**画谁**，不该影响**在哪画**：它仍在容器内容区里。
 *
 * 老实现两者一起丢了，`boxLeft` 回到版心左边缘，分隔线伸出卡片外 1em；更糟的是
 * 它的左右边界与容器行差 1em，`BoxGroup` 判「不是矩形」⇒ 整张卡片退回逐行绘制，
 * 真机表现就是「制作说明变成一条条横带」。
 */
class EpubContainerNestedBoxTest {

    private val baseSize = 20f

    /** 与 `dgyx/OEBPS/Styles/main.css` 里 `zzsm` 那一段等价（只留与盒子有关的声明） */
    private val css = """
        body { line-height: 130%; }
        p { text-indent: 2em; margin-left: 0.5%; margin-right: 0.5%; }
        div.zzsm {
            margin: -1em 1em 0em 1em;
            padding: 1em;
            background-color: rgba(247, 250, 249, 0.8);
            border: 1px solid rgba(0, 0, 0, 0.8);
            border-radius: 28px;
        }
        h2.zzsm1 { margin: 1em auto; padding: 0 4px; font-size: 85%; }
        p.zzsm1 { text-indent: 0em; font-size: 90%; }
        p.zzsm2 { font-size: 75%; text-indent: 0em; }
        p.fg { border-top-style: solid; border-color: #000; border-width: 1px;
               margin: 1em 0 0.5em auto; }
        p.zzsm3 { margin-top: 1em; font-size: 75%; text-indent: 0em; }
        p.zzsm4 { font-size: 60%; text-indent: 0em; padding-bottom: 15px; }
    """

    private val html = """
        <div class="zzsm">
            <h2 class="zzsm1"><u>制作说明</u></h2>
            <p class="zzsm1"><b>道诡异仙</b></p>
            <p class="zzsm2">狐尾的笔·著</p>
            <p class="zzsm2">制作排版：如若北音</p>
            <p class="fg"></p>
            <p class="zzsm3">版权声明：本书仅作个人排版参考学习之用。</p>
            <p class="zzsm4">注：为获得最佳阅读效果。</p>
        </div>
    """.trimIndent()

    private fun build(): List<EpubParagraph> {
        val doc = Jsoup.parse(
            "<html><head><style>$css</style></head><body>$html</body></html>"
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

    @Test
    fun containerCoversWholeCard_firstAndLastOnEndpoints() {
        val paras = build()
        val claimed = paras.filter { it.containerBox != null }
        assertTrue("容器应认领多段，实际 ${claimed.size}", claimed.size >= 4)
        assertTrue(paras.first { it.text.contains("制作说明") }.containerFirst)
        assertTrue(paras.last { it.text.contains("注：") }.containerLast)
    }

    /** P4-52：空段落（只有 `border-top`）也必须产段，否则分隔线永远不出现 */
    private fun separator(): EpubParagraph =
        build().first { it.text.isEmpty() && it.box?.isVisible == true }

    @Test
    fun separatorLine_keepsItsOwnBox() {
        val fg = separator()
        // 自带可见盒子 ⇒ 不被容器认领（P4-9 的让位规则）
        assertNull("分隔线段不应被容器认领", fg.containerBox)
        assertNotNull(fg.box)
        assertTrue(fg.box!!.isVisible)
    }

    @Test
    fun separatorLine_onlyHasTopBorder() {
        /* P4-54：`.fg{border-width:1px;border-top-style:solid}` 的真实语义是
         * **只有上边一条线** —— 其余三边的 style 是初始值 `none`，宽度算作 0。
         * 老实现只读 `border-width` ⇒ 四边都是 1px，这条 1px 高的空段被画成
         * 一个空心白框（真机：「多了两个白框」）。 */
        val border = separator().box!!.border
        assertTrue("上边应有线", border.topWidthPx > 0f)
        assertEquals("左边不应有线", 0f, border.leftWidthPx, 0.01f)
        assertEquals("右边不应有线", 0f, border.rightWidthPx, 0.01f)
        assertEquals("下边不应有线", 0f, border.bottomWidthPx, 0.01f)
        /* 显式落成 side（宽度 0）而不是 null：null 会回退到统一宽度 1px */
        assertNotNull(border.left)
    }

    @Test
    fun separatorLine_geometrySitsInsideContainer() {
        /* 分隔线的左右必须**对称**地缩进到容器内容区（`p` 的左右 margin 都是 0.5%，
         * 而 `div.zzsm` 是 1em：折进容器外沿后两侧都不该再顶到版心边）。
         * 具体像素由 CSS 解析决定（px 有 base/16 缩放），这里只钉「两侧相等且明显内缩」。*/
        val fg = separator()
        val margin = fg.box!!.margin
        assertEquals(margin.leftPx, margin.rightPx, 0.01f)
        val container = build().first { it.text.contains("制作说明") }.containerBox!!
        val outer = container.margin.leftPx +
            container.border.leftWidthPx + container.padding.leftPx
        assertTrue(
            "分隔线应缩进到容器内容区：margin=${margin.leftPx} 容器外沿=$outer",
            margin.leftPx >= outer - 0.01f
        )
    }

    @Test
    fun nestedIn_addsContainerOuterEdges() {
        /* 纯函数层：容器的 margin + border + padding 全部折进子盒子 margin */
        val container = EpubBox(
            backgroundColor = 0x80FFFFFF.toInt(),
            margin = EpubEdgeValue(leftPx = 20f, rightPx = 20f, topPx = -20f),
            padding = EpubEdgeValue(leftPx = 20f, rightPx = 20f, topPx = 20f, bottomPx = 20f),
            border = EpubBorderValue(
                widthPx = 1f,
                left = EpubBorderSide(widthPx = 1f, color = 0xFF000000.toInt()),
                right = EpubBorderSide(widthPx = 1f, color = 0xFF000000.toInt())
            )
        )
        val child = EpubBox(
            border = EpubBorderValue(
                widthPx = 1f,
                top = EpubBorderSide(widthPx = 1f, color = 0xFF000000.toInt())
            )
        )
        val nested = child.nestedIn(container)
        assertEquals(41f, nested.margin.leftPx, 0.01f)
        assertEquals(41f, nested.margin.rightPx, 0.01f)
        // 垂直不动：段距已由 builder 折进 spaceBefore/After
        assertEquals(0f, nested.margin.topPx, 0.01f)
        assertEquals(0f, nested.margin.bottomPx, 0.01f)
        // 子盒子自己的边框与容器背景不受影响
        assertTrue(nested.border.top != null)
        assertNull(nested.backgroundColor)
    }

    @Test
    fun nestedIn_isIdentityWithoutOuterInset() {
        val plain = EpubBox(backgroundColor = 0xFF112233.toInt())
        val child = EpubBox(border = EpubBorderValue(widthPx = 1f))
        assertTrue(child === child.nestedIn(plain))
    }

    @Test
    fun containerParagraphs_keepOnlyContainerMargin() {
        /* 被认领的段用容器盒子，margin 只有容器自己的 1em —— 若这里也被叠加了
         * 容器 padding，文字会双重缩进（卡片内边距变成 2em）。 */
        val para = build().first { it.text.contains("狐尾的笔") }
        assertNotNull(para.containerBox)
        assertEquals(20f, para.containerBox!!.margin.leftPx, 0.01f)
    }

    @Test
    fun noContainer_noNestingApplied() {
        /* 没有容器的普通段落不该被改：回归保护 */
        val doc = Jsoup.parse("<html><body><p>正文</p></body></html>")
        val computer = EpubStyleComputer(
            baseTextSizePx = baseSize,
            baseTextColor = 0xFF000000.toInt(),
            loadCss = { _, _ -> "" }
        )
        val paras = EpubParagraphBuilder(baseSize, 2f, EpubParaAlign.JUSTIFY)
            .build(doc.body(), computer, "")
        assertEquals(1, paras.size)
        assertNull(paras[0].containerBox)
    }
}
