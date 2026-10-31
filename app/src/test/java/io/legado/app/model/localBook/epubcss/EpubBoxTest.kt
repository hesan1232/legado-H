package io.legado.app.model.localBook.epubcss

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 段落盒子（P4-1/P4-2）的判据。
 *
 * 这组测试守的是「解析出来的盒子属性有没有原样到达绘制层」，
 * 不是「画出来好不好看」—— 后者只能真机看。
 * 但有几个点单测能抓死并且真机上极难排查，都列在下面各用例的注释里。
 */
class EpubBoxTest {

    private fun style(
        backgroundColor: Int? = null,
        background: EpubBackground = EpubBackground.None,
        border: EpubBorderValue = EpubBorderValue.None,
        borderRadius: EpubBorderRadius = EpubBorderRadius.Zero,
        padding: EpubEdgeValue = EpubEdgeValue.Zero,
        margin: EpubEdgeValue = EpubEdgeValue.Zero,
        opacity: Float = 1f,
        color: Int? = null,
        width: EpubSizeValue = EpubSizeValue.Auto
    ) = EpubComputedStyle(
        backgroundColor = backgroundColor,
        background = background,
        border = border,
        borderRadius = borderRadius,
        padding = padding,
        margin = margin,
        opacity = opacity,
        color = color,
        width = width
    )

    @Test
    fun plainParagraph_hasNoBox() {
        // 绝大多数正文段没有盒子。返回 null 而不是空对象：
        // 落盘不写 `B|` 行、绘制不进分支，两处都靠「null 就是没有」短路
        assertNull(EpubBox.of(style()))
    }

    @Test
    fun backgroundColor_createsBox() {
        val box = EpubBox.of(style(backgroundColor = 0xFFEEEEEE.toInt()))
        assertNotNull(box)
        assertEquals(0xFFEEEEEE.toInt(), box!!.backgroundColor)
        assertTrue(box.isVisible)
    }

    @Test
    fun borderWithoutColor_fallsBackToTextColor() {
        // CSS 的 border-color 初始值是 currentColor。只写 `border:1px solid`
        // 时不补这一条，边框会画成黑色或干脆看不见 —— 真机上表现为「书里写了边框但没边框」
        val box = EpubBox.of(
            style(
                border = EpubBorderValue(color = null, widthPx = 2f),
                color = 0xFF336699.toInt()
            )
        )
        assertNotNull(box)
        assertEquals(0xFF336699.toInt(), box!!.border.color)
        assertEquals(2f, box.border.widthPx, 0.01f)
    }

    @Test
    fun borderWithColor_keepsAuthorColor() {
        val box = EpubBox.of(
            style(
                border = EpubBorderValue(color = 0xFFFF0000.toInt(), widthPx = 1f),
                color = 0xFF336699.toInt()
            )
        )
        assertEquals(0xFFFF0000.toInt(), box!!.border.color)
    }

    @Test
    fun horizontalPadding_needsGeometry() {
        val box = EpubBox.of(
            style(padding = EpubEdgeValue(leftPx = 12f, topPx = 0f, rightPx = 12f, bottomPx = 0f))
        )
        assertNotNull(box)
        assertTrue(box!!.hasGeometry)
        assertEquals(24f, box.horizontalInsetPx, 0.01f)
    }

    @Test
    fun verticalPaddingOnly_hasNoBox() {
        // 🔴 垂直 padding 已在 builder 里折进段距（spaceBefore/AfterEm），
        // 它不改变行宽、也没有东西可画（无底色无边框）⇒ 不该造盒子。
        // 造了就会在绘制层多一次 `box != null` 分支，且给「双重段距」留下入口。
        val box = EpubBox.of(
            style(padding = EpubEdgeValue(leftPx = 0f, topPx = 8f, rightPx = 0f, bottomPx = 8f))
        )
        assertNull(box)
    }

    @Test
    fun borderRadiusAlone_isNotVisible() {
        // 没有底色也没有边框时，圆角没有可裁剪的东西 ⇒ 不该进绘制分支
        val box = EpubBox.of(
            style(borderRadius = EpubBorderRadius(4f, 4f, 4f, 4f))
        )
        assertNull(box)
    }

    @Test
    fun backgroundImage_createsBox() {
        val box = EpubBox.of(
            style(
                background = EpubBackground(
                    imageHref = "images/bg.jpg",
                    repeat = EpubBackgroundRepeat.NoRepeat,
                    size = EpubBackgroundSize.Cover,
                    position = EpubBackgroundPosition(0.5f, 0.5f)
                )
            )
        )
        assertNotNull(box)
        assertEquals("images/bg.jpg", box!!.background.imageHref)
        assertTrue(box.isVisible)
    }

    @Test
    fun opacityIsClamped() {
        val box = EpubBox.of(style(backgroundColor = 0xFF000000.toInt(), opacity = 3f))
        assertEquals(1f, box!!.opacity, 0.001f)
        val box2 = EpubBox.of(style(backgroundColor = 0xFF000000.toInt(), opacity = -1f))
        assertEquals(0f, box2!!.opacity, 0.001f)
    }

    /* ---------------- 落盘往返 ---------------- */

    @Test
    fun boxSurvivesEncodeDecode() {
        val para = EpubParagraph(
            type = EpubParaType.BODY,
            text = "引用块",
            box = EpubBox(
                backgroundColor = 0xFFF5F5F5.toInt(),
                background = EpubBackground(
                    imageHref = "bg/a b.png",
                    repeat = EpubBackgroundRepeat.Repeat,
                    size = EpubBackgroundSize.Explicit(
                        EpubSizeValue.Px(320f),
                        EpubSizeValue.Percent(0.5f)
                    ),
                    position = EpubBackgroundPosition(0.25f, 0.75f)
                ),
                border = EpubBorderValue(0xFF999999.toInt(), 1.5f),
                borderRadius = EpubBorderRadius(3f, 4f, 5f, 6f),
                padding = EpubEdgeValue(8f, 4f, 8f, 4f),
                margin = EpubEdgeValue(2f, 1f, 3f, 1.5f),
                opacity = 0.6f
            )
        )
        val back = EpubStructuredContent.decode(EpubStructuredContent.encode(listOf(para), 20f))
        assertEquals(1, back.size)
        val b = back[0].box
        assertNotNull(b)
        b!!
        assertEquals(0xFFF5F5F5.toInt(), b.backgroundColor)
        // 链接里有空格 ⇒ 必须过 URL 编解码，否则 split('|') 之后解不回来
        assertEquals("bg/a b.png", b.background.imageHref)
        assertEquals(EpubBackgroundRepeat.Repeat, b.background.repeat)
        val size = b.background.size as EpubBackgroundSize.Explicit
        assertEquals(320f, (size.width as EpubSizeValue.Px).value, 0.01f)
        assertEquals(0.5f, (size.height as EpubSizeValue.Percent).value, 0.001f)
        assertEquals(0.25f, b.background.position.xPercent, 0.001f)
        assertEquals(0.75f, b.background.position.yPercent, 0.001f)
        assertEquals(1.5f, b.border.widthPx, 0.01f)
        assertEquals(3f, b.borderRadius.topLeftPx, 0.01f)
        assertEquals(6f, b.borderRadius.bottomLeftPx, 0.01f)
        assertEquals(8f, b.padding.leftPx, 0.01f)
        assertEquals(1.5f, b.margin.bottomPx, 0.01f)
        assertEquals(0.6f, b.opacity, 0.001f)
    }

    @Test
    fun paragraphWithoutBox_stillRoundTrips() {
        // 老格式兼容：没有 `B|` 行的段落必须照常读出来（一条都不能少）
        val paras = listOf(
            EpubParagraph(type = EpubParaType.BODY, text = "第一段"),
            EpubParagraph(type = EpubParaType.BODY, text = "第二段")
        )
        val back = EpubStructuredContent.decode(EpubStructuredContent.encode(paras, 20f))
        assertEquals(2, back.size)
        assertNull(back[0].box)
        assertNull(back[1].box)
        assertEquals("第二段", back[1].text)
    }

    @Test
    fun boxLineAppearsAfterRuns_andOnlyOnce() {
        // 盒子行位置固定在 R 行之后：解析器不做前缀扫描，写错位置 = 整段丢盒子
        val para = EpubParagraph(
            type = EpubParaType.BODY,
            text = "abc",
            runs = listOf(EpubRun(0, 3, bold = true)),
            box = EpubBox(backgroundColor = 0xFF000000.toInt())
        )
        val raw = EpubStructuredContent.encode(listOf(para), 20f)
        val lines = raw.lines()
        // 一段的落盘顺序：P| → 正文 → R|（可多条）→ B|（可选）
        val rIndices = lines.indices.filter { lines[it].startsWith("R|") }
        val bIndex = lines.indexOfFirst { it.startsWith("B|") }
        assertTrue("必须写了盒子行", bIndex > 0)
        assertEquals("盒子行紧跟在最后一条 R 行之后", rIndices.last() + 1, bIndex)
    }

    /* ---------------- P4-10：显式宽度与单边边框 ---------------- */

    @Test
    fun explicitWidth_entersBox() {
        // 诡秘之主卷首 `h1.volume-title{width:35px}`：不消费它，「小丑」会横排铺满版心，
        // 多看那种「窄窄一条带边框、一个字一行」的竖标题就完全不见
        val box = EpubBox.of(style(width = EpubSizeValue.Px(35f)))
        assertNotNull("宽度本身也是几何，必须留下盒子", box)
        assertEquals(35f, box!!.widthPx, 0.01f)
        assertTrue("宽度算几何（要收窄行宽）", box.hasGeometry)
    }

    @Test
    fun percentWidth_isCarriedNotFolded() {
        // 百分比宽度在解析层不知道版心多宽，只能原样带给排版层
        val box = EpubBox.of(style(width = EpubSizeValue.Percent(0.6f)))
        assertEquals(0.6f, box!!.widthPercent, 0.001f)
        assertEquals(0f, box.widthPx, 0.01f)
    }

    @Test
    fun oneSidedBorder_keepsOtherSidesZero() {
        // 凡人修仙传 `p.cr{border-left:…}`：只画左边那条竖线，其余三边一条都不画
        val box = EpubBox.of(
            style(
                border = EpubBorderValue(
                    color = 0xFF999999.toInt(),
                    widthPx = 0f,
                    left = EpubBorderSide(widthPx = 2f, color = 0xFF999999.toInt())
                )
            )
        )
        assertNotNull(box)
        assertTrue("单边也要算可见（否则这行根本不进绘制）", box!!.isVisible)
        assertEquals(2f, box.border.leftWidthPx, 0.01f)
        assertEquals(0f, box.border.rightWidthPx, 0.01f)
        assertEquals(0f, box.border.topWidthPx, 0.01f)
        assertEquals(2f, box.horizontalInsetPx, 0.01f)
    }
}
