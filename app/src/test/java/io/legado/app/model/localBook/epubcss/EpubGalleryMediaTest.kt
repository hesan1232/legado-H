package io.legado.app.model.localBook.epubcss

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 图集块与音视频块（P4-11）的判据。
 *
 * 守四件事：
 * 1. **一个图集是一段、不是 23 段** —— 逐格成段会变成 23 屏的竖排长卷；
 * 2. **`duokan-image-gallery-cell` 不能被当成容器** —— 它的类名里含
 *    `duokan-image-gallery`（子串），用 `contains` 判容器会把每格切成单帧图集；
 * 3. **音视频不能消失** —— `<audio>`/`<video>` 在旧实现里递归子节点后产出零内容；
 * 4. **落盘能读回** —— 图集/媒体不进缓存的话，翻页重进就退回「23 张图各占一页」。
 */
class EpubGalleryMediaTest {

    private val baseSize = 20f

    private fun build(html: String, baseHref: String = "OEBPS/Text/ch1.xhtml"): List<EpubParagraph> {
        val doc = Jsoup.parse("<html><head></head><body>$html</body></html>")
        val computer = EpubStyleComputer(
            baseTextSizePx = baseSize,
            baseTextColor = 0xFF000000.toInt(),
            loadCss = { _, _ -> "" }
        )
        return EpubParagraphBuilder(
            baseTextSizePx = baseSize,
            defaultIndentEm = 2f,
            defaultAlign = EpubParaAlign.JUSTIFY
        ).build(doc.body(), computer, baseHref)
    }

    /** 诡秘之主 `OEBPS/Text/gallery.xhtml` 的真实结构（截三帧） */
    private val galleryHtml = """
        <h3 class="gallery-title">画廊图</h3>
        <div class="duokan-image-gallery gallery-pic">
          <div class="duokan-image-gallery-cell">
            <img alt="" src="../Images/00.jpg"/>
            <p class="duokan-image-maintitle">22全途径魔药徽章UI设计</p>
          </div>
          <div class="duokan-image-gallery-cell">
            <img alt="" src="../Images/01.jpg"/>
            <p class="duokan-image-maintitle">占卜家</p>
            <p class="duokan-image-subtitle">“半个象征隐秘的无瞳之眼”</p>
          </div>
          <div class="duokan-image-gallery-cell">
            <img alt="" src="../Images/02.jpg"/>
            <p class="duokan-image-maintitle">学徒</p>
          </div>
        </div>
    """.trimIndent()

    @Test
    fun gallery_becomesOneBlockWithAllFrames() {
        val paragraphs = build(galleryHtml)
        val galleries = paragraphs.filter { it.isGallery }
        assertEquals("整个图集只能是一段", 1, galleries.size)
        val frames = galleries[0].gallery!!.frames
        assertEquals("三格 = 三帧", 3, frames.size)
        assertEquals("OEBPS/Images/00.jpg", frames[0].src)
        assertEquals("22全途径魔药徽章UI设计", frames[0].title)
        assertNull("第一格没有图注", frames[0].subtitle)
        assertEquals("占卜家", frames[1].title)
        assertEquals("“半个象征隐秘的无瞳之眼”", frames[1].subtitle)
        // 图题/图注不能再作为独立段落出现（否则它们会排在画廊页后面）
        assertTrue(
            "图题不能被当成正文段重复排一遍",
            paragraphs.none { it.text.contains("22全途径魔药徽章UI设计") }
        )
        // 图集里的 img 不能各出一段
        assertTrue("图集里的图片不能再各占一段", paragraphs.none { it.type == EpubParaType.IMAGE })
    }

    /**
     * P4-33：图集容器自己的 `margin-top` 必须留下来（未做项 #4）。
     *
     * 诡秘 `style.css` 里 `.gallery-pic{margin:8em 0 .5em}`，而图集整块被收成一段、
     * 容器样式从不参与段距 ⇒ 真机上图集一进页就贴住页眉。这里断言它被**折成 em**
     * 存进段里（不是 px：读者改字号后要等比缩放）。
     */
    @Test
    fun galleryContainerMarginTop_becomesSpaceBeforeEm() {
        val paragraphs = build(
            """
            <style>.gallery-pic{margin:8em 0 .5em}</style>
            $galleryHtml
            """.trimIndent()
        )
        val gallery = paragraphs.first { it.isGallery }
        assertEquals("8em 折成 8（运行期再乘字号）", 8f, gallery.spaceBeforeEm, 0.05f)
    }

    /** 没写 margin 时不能凭空多出段前距（图集本来就从新页开始） */
    @Test
    fun galleryWithoutMargin_hasNoSpaceBefore() {
        val gallery = build(galleryHtml).first { it.isGallery }
        assertEquals(0f, gallery.spaceBeforeEm, 0.001f)
    }

    @Test
    fun galleryCell_isNotTreatedAsContainer() {        val doc = Jsoup.parse(
            """<div class="duokan-image-gallery-cell"><img src="../Images/00.jpg"/>
               <p class="duokan-image-maintitle">单格</p></div>"""
        )
        assertNull("cell 的类名含容器名子串，但它是格子不是容器", EpubGalleryParser.of(doc.body().child(0), "OEBPS/Text/ch1.xhtml"))
    }

    @Test
    fun oneCellGallery_fallsBackToPlainImage() {
        val paragraphs = build(
            """
            <div class="duokan-image-gallery">
              <div class="duokan-image-gallery-cell">
                <img src="../Images/00.jpg"/>
                <p class="duokan-image-maintitle">只有一张</p>
              </div>
            </div>
            """.trimIndent()
        )
        assertTrue("一帧的图集按普通图片处理", paragraphs.none { it.isGallery })
        assertNotNull(
            "图不能丢：退化成图片段 + 图题段",
            paragraphs.firstOrNull { it.type == EpubParaType.IMAGE }
        )
    }

    @Test
    fun gallery_survivesRoundTrip() {
        val paragraph = build(galleryHtml).first { it.isGallery }
        val raw = EpubStructuredContent.encode(listOf(paragraph), baseSize)
        assertTrue("必须写了 GAL 行", raw.lines().count { it.startsWith("GAL|") } == 3)
        val back = EpubStructuredContent.decode(raw).firstOrNull { it.isGallery }
        assertNotNull("图集必须能读回来（读不回就退回 23 桌长卷）", back)
        assertEquals(3, back!!.gallery!!.frames.size)
        assertEquals("OEBPS/Images/01.jpg", back.gallery!!.frames[1].src)
        assertEquals("占卜家", back.gallery!!.frames[1].title)
        assertEquals("“半个象征隐秘的无瞳之眼”", back.gallery!!.frames[1].subtitle)
    }

    @Test
    fun audioTag_becomesMediaBlock() {
        val paragraphs = build("""<audio src="../Media/bgm.mp3" title="背景音乐"/>""")
        val media = paragraphs.firstOrNull { it.isMedia }
        assertNotNull("audio 不能凭空消失", media)
        assertEquals(EpubMedia.Kind.AUDIO, media!!.media!!.kind)
        assertEquals("相对路径要按章节资源解析", "OEBPS/Media/bgm.mp3", media.media!!.src)
        assertEquals("背景音乐", media.media!!.label)
    }

    @Test
    fun videoTag_keepsPosterAndSourceChild() {
        val paragraphs = build(
            """
            <video poster="../Images/poster.jpg" title="演示">
              <source src="../Media/clip.mp4" type="video/mp4"/>
            </video>
            """.trimIndent()
        )
        val media = paragraphs.first { it.isMedia }.media!!
        assertEquals(EpubMedia.Kind.VIDEO, media.kind)
        assertEquals("OEBPS/Media/clip.mp4", media.src)
        assertEquals("OEBPS/Images/poster.jpg", media.poster)
        assertEquals("演示", media.label)
    }

    @Test
    fun duokanAudioLink_becomesMediaBlock() {
        val paragraphs = build(
            """<div class="duokan-audio"><a href="../Media/note1.mp3">▶ 点击播放</a></div>"""
        )
        val media = paragraphs.firstOrNull { it.isMedia }
        assertNotNull("多看的行内小喇叭也要有块", media)
        assertEquals("OEBPS/Media/note1.mp3", media!!.media!!.src)
        assertEquals("▶ 点击播放", media.media!!.label)
        assertTrue(
            "链接文字不能又被当正文排一遍",
            paragraphs.none { it.text.contains("点击播放") }
        )
    }

    @Test
    fun mediaLabel_fallsBackToFileName_forSymbolOnlyLink() {
        val paragraphs = build(
            """<div class="duokan-audio"><a href="../Media/track-07.m4a">▶</a></div>"""
        )
        val media = paragraphs.first { it.isMedia }.media!!
        assertEquals("track-07.m4a", media.label)
    }

    @Test
    fun media_survivesRoundTrip() {
        val mediaPara = build(
            """<video src="../Media/clip.mp4" poster="../Images/p.jpg" title="片头"></video>"""
        ).first { it.isMedia }
        val raw = EpubStructuredContent.encode(listOf(mediaPara), baseSize)
        assertTrue(raw.lines().any { it.startsWith("MED|") })
        val back = EpubStructuredContent.decode(raw).firstOrNull { it.isMedia }
        assertNotNull("媒体块必须能读回来", back)
        assertEquals(EpubMedia.Kind.VIDEO, back!!.media!!.kind)
        assertEquals("OEBPS/Media/clip.mp4", back.media!!.src)
        assertEquals("OEBPS/Images/p.jpg", back.media!!.poster)
        assertEquals("片头", back.media!!.label)
    }

    @Test
    fun strip_removesGalleryAndMedia_fromConservationClone() {
        // 守恒对账克隆：图题/图注/链接文字在结构化侧搬进了块对象，
        // 压平侧却算正文 ⇒ 不摘掉就是「结构化丢字」的误报。
        val doc = Jsoup.parse("<body>$galleryHtml<audio src='a.mp3'/></body>")
        EpubGalleryParser.strip(doc.body())
        EpubMediaParser.strip(doc.body())
        val text = doc.body().text()
        assertTrue("图题应被摘掉", !text.contains("占卜家"))
        assertTrue("audio 应被摘掉", doc.body().select("audio").isEmpty())
        // 没有图集/媒体时不能误删普通内容
        val plain = Jsoup.parse("<body><p>正文</p><div><img src='x.jpg'/></div></body>")
        EpubGalleryParser.strip(plain.body())
        EpubMediaParser.strip(plain.body())
        assertEquals("正文", plain.body().text())
    }
}
