package io.legado.app.model.localBook.epubcss

import org.jsoup.Jsoup
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/**
 * 多书诊断探针（P4-9，非断言测试）。
 *
 * 真机反馈：
 * - 凡人修仙传 / 全职高手的**制作说明页封面图大小不对**
 * - 凡人修仙传「第一卷」单独开了一页
 * - 版权信息 / 制作说明的**样式怪**
 *
 * 输出 `build/tmp/multi_probe.txt`：逐页 dump 页面背景、每个段落的
 * type/字号/对齐/缩进/段距/色/runs/box/containerBox/图片(kind, widthPercent) 与 RAW HTML。
 */
class MultiBookDiagnostic {

    private fun locate(name: String): File {
        var dir = File(System.getProperty("user.dir")!!)
        repeat(6) {
            val f = File(dir, name)
            if (f.exists()) return f
            dir = dir.parentFile ?: return@repeat
        }
        error("找不到 $name，cwd=${System.getProperty("user.dir")}")
    }

    private val baseSize = 44f

    private fun fmtBox(b: EpubBox): String =
        "bgC=${b.backgroundColor} bgImg=${b.background.imageHref} repeat=${b.background.repeat} " +
            "size=${b.background.size} pos=(${b.background.position.xPercent},${b.background.position.yPercent}) " +
            "border=${b.border.color}/${b.border.widthPx} " +
            "borderSides=[L ${b.border.leftWidthPx} T ${b.border.topWidthPx} " +
            "R ${b.border.rightWidthPx} B ${b.border.bottomWidthPx}] " +
            "w=${b.widthPx} wPct=${b.widthPercent} radius=${b.borderRadius} " +
            "pad=${b.padding} margin=${b.margin} op=${b.opacity} visible=${b.isVisible} geom=${b.hasGeometry}"

    private fun dumpPara(sb: StringBuilder, p: EpubParagraph) {
        sb.appendLine("  [${p.type}] lvl=${p.level} cls=${p.className}")
        sb.appendLine("    text(${p.text.length})=${p.text.orEmpty().take(50).replace("\n", "⏎")}")
        sb.appendLine(
            "    size=${p.sizeScale} indent=${p.indentEm} align=${p.align} " +
                "spB=${p.spaceBeforeEm} spA=${p.spaceAfterEm} color=${p.color} " +
                "lh=${p.lineHeightEm} hardBreak=${p.hardBreak} role=${p.role}"
        )
        if (p.cells.isNotEmpty()) {
            sb.appendLine(
                "    cells=" + p.cells.joinToString(" / ") { c ->
                    "[${c.text} W=${c.widthPx} pad=${c.padEndPx} al=${c.align} sz=${c.sizeScale}]"
                }
            )
        }
        if (p.runs.isNotEmpty()) {
            sb.appendLine(
                "    runs=" + p.runs.joinToString(" / ") { r ->
                    "(${r.start}-${r.end} b=${r.bold} i=${r.italic} sz=${r.sizeScale} " +
                        "c=${r.color} u=${r.underline} sc=${r.script} link=${r.link})"
                }
            )
        }
        p.box?.let { sb.appendLine("    box=${fmtBox(it)}") }
        p.containerBox?.let {
            sb.appendLine(
                "    containerBox(first=${p.containerFirst},last=${p.containerLast})=${fmtBox(it)}"
            )
        }
        if (p.imageKind != EpubImageKind.PLAIN || !p.imageSrc.isNullOrBlank()) {
            /* P4-12：`spread` 是 D-05 的唯一可观测口 —— 双页模式下它决定「两半拼不拼」。 */
            val spread = EpubDuokanCompat.spreadSideOf(p.className)
            sb.appendLine(
                "    img src=${p.imageSrc} kind=${p.imageKind} bleed=${p.bleedEdges} " +
                    "widthPct=${p.widthPercent} float=${p.floats.size} spread=$spread"
            )
        }
        /* P4-11：图集与音视频。 */
        p.gallery?.let { g ->
            sb.appendLine("    gallery frames=${g.size}")
            g.frames.take(8).forEachIndexed { i, f ->
                sb.appendLine("      [$i] ${f.src} title=${f.title} sub=${f.subtitle}")
            }
        }
        p.media?.let { m ->
            sb.appendLine(
                "    media kind=${m.kind} src=${m.src} poster=${m.poster} label=${m.label}"
            )
        }
        p.fontPath?.let { sb.appendLine("    font=$it") }
    }

    private fun dumpBook(
        sb: StringBuilder,
        bookFile: String,
        pages: List<Pair<String, String>>,
        rawPages: Set<String> = emptySet()
    ) {
        val file = locate(bookFile)
        val zip = ZipFile(file)
        sb.appendLine()
        sb.appendLine("################## $bookFile ##################")

        fun zipText(path: String): String? {
            val e = zip.getEntry(path) ?: return null
            return zip.getInputStream(e).readBytes().toString(Charsets.UTF_8)
        }

        fun readCss(base: String, href: String): String {
            val path = EpubPath.resolve(base, href.substringBefore('#').trim())
            return zipText(path) ?: ""
        }

        fun buildPage(name: String): StructuredChapter? {
            val html = zipText(name) ?: return null
            val doc = Jsoup.parse(html)
            val computer = EpubStyleComputer(
                baseTextSizePx = baseSize,
                baseTextColor = 0xFF000000.toInt(),
                loadCss = ::readCss
            )
            val builder = EpubParagraphBuilder(
                baseTextSizePx = baseSize,
                fontFaces = computer.collectFontFaces(doc.body(), name),
                fontLoader = null
            )
            val paras = builder.build(doc.body(), computer, name)
            return StructuredChapter(paras, builder.pageBackground)
        }

        for ((name, tag) in pages) {
            if (zip.getEntry(name) == null) {
                sb.appendLine("-- 缺页 $tag : $name")
                continue
            }
            sb.appendLine()
            sb.appendLine("========== $tag : $name ==========")
            if (name in rawPages) {
                sb.appendLine("---- RAW ----")
                sb.appendLine(zipText(name)?.take(3000) ?: "")
            }
            val ch = buildPage(name) ?: continue
            ch.pageBackground?.let {
                sb.appendLine(
                    "PAGE_BG color=${it.color} img=${it.background.imageHref} " +
                        "repeat=${it.background.repeat} size=${it.background.size} " +
                        "pos=(${it.background.position.xPercent},${it.background.position.yPercent})"
                )
            } ?: sb.appendLine("PAGE_BG = null")
            sb.appendLine("段落 ${ch.paragraphs.size}")
            ch.paragraphs.take(30).forEachIndexed { i, p ->
                sb.appendLine(" #$i")
                dumpPara(sb, p)
            }
        }
    }

    @Test
    fun dump() {
        val sb = StringBuilder()
        dumpBook(
            sb,
            "凡人修仙传合集(精排版).epub",
            listOf(
                "OEBPS/Text/cover.xhtml" to "封面",
                "OEBPS/Text/Section0001.xhtml" to "制作说明(含封面图)",
                "OEBPS/Text/Section0002.xhtml" to "第一卷",
                "OEBPS/Text/Section0003.xhtml" to "卷?Section0003"
            ),
            rawPages = setOf(
                "OEBPS/Text/Section0001.xhtml",
                "OEBPS/Text/Section0002.xhtml",
                "OEBPS/Text/cover.xhtml"
            )
        )
        dumpBook(
            sb,
            "全职高手.epub",
            listOf(
                "OEBPS/Text/intor.xhtml" to "intor",
                "OEBPS/Text/Section0001.xhtml" to "制作说明?",
                "OEBPS/Text/chapter0001.xhtml" to "第一卷"
            ),
            rawPages = setOf(
                "OEBPS/Text/Section0001.xhtml",
                "OEBPS/Text/chapter0001.xhtml",
                "OEBPS/Text/intor.xhtml"
            )
        )
        dumpBook(
            sb,
            "道诡异仙【完本+番外】 - 27464167.epub",
            listOf("OEBPS/Text/banquan.xhtml" to "版权"),
            rawPages = setOf("OEBPS/Text/banquan.xhtml")
        )
        dumpBook(
            sb,
            "《诡秘之主》插图版（含番外）.epub",
            listOf(
                "OEBPS/Text/copyright.xhtml" to "版权信息",
                "OEBPS/Text/illustration.xhtml" to "制作说明",
                // P4-11：23 帧图集（多看是「一帧一屏 + 圆点」，不是 23 屏长卷）
                "OEBPS/Text/gallery.xhtml" to "画廊图(23帧)"
            ),
            rawPages = setOf("OEBPS/Text/copyright.xhtml", "OEBPS/Text/illustration.xhtml")
        )
        /* P4-11：四本样书里**都没有**音视频，写一段合成样张验证解析与块语义。
         * 不造整本 epub 的理由：音视频的判据全在 DOM → 段落这一层，
         * 外面套一层 zip 只会把失败原因藏进打包细节。 */
        sb.appendLine()
        sb.appendLine("========== 合成样张：音视频（无真实书，见 PATCHES P4-11）==========")
        run {
            val html = """
                <p>下面是本章配乐：</p>
                <audio src="../Media/bgm.mp3" title="背景音乐"></audio>
                <p>以及一段视频：</p>
                <video poster="../Images/poster.jpg" title="演示">
                  <source src="../Media/clip.mp4" type="video/mp4"/>
                </video>
                <p>多看的行内小喇叭：<span class="duokan-audio"><a href="../Media/note1.mp3">▶</a></span></p>
            """.trimIndent()
            val doc = Jsoup.parse("<html><head></head><body>$html</body></html>")
            val computer = EpubStyleComputer(
                baseTextSizePx = baseSize,
                baseTextColor = 0xFF000000.toInt(),
                loadCss = { _, _ -> "" }
            )
            val paras = EpubParagraphBuilder(
                baseTextSizePx = baseSize,
                defaultIndentEm = 2f,
                defaultAlign = EpubParaAlign.JUSTIFY
            ).build(doc.body(), computer, "OEBPS/Text/ch1.xhtml")
            paras.forEachIndexed { i, p ->
                sb.appendLine(" #$i")
                dumpPara(sb, p)
            }
        }
        val out = File("build/tmp/multi_probe.txt")
        out.parentFile?.mkdirs()
        out.writeText(sb.toString())
        println("written ${out.absolutePath} ${out.length()} bytes")
    }
}
