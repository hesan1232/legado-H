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
            "border=${b.border.color}/${b.border.widthPx} radius=${b.borderRadius} " +
            "pad=${b.padding} margin=${b.margin} op=${b.opacity} visible=${b.isVisible} geom=${b.hasGeometry}"

    private fun dumpPara(sb: StringBuilder, p: EpubParagraph) {
        sb.appendLine("  [${p.type}] lvl=${p.level} cls=${p.className}")
        sb.appendLine("    text(${p.text.length})=${p.text.orEmpty().take(50).replace("\n", "⏎")}")
        sb.appendLine(
            "    size=${p.sizeScale} indent=${p.indentEm} align=${p.align} " +
                "spB=${p.spaceBeforeEm} spA=${p.spaceAfterEm} color=${p.color} " +
                "lh=${p.lineHeightEm} hardBreak=${p.hardBreak} role=${p.role}"
        )
        if (p.runs.isNotEmpty()) {
            sb.appendLine(
                "    runs=" + p.runs.joinToString(" / ") { r ->
                    "(${r.start}-${r.end} b=${r.bold} i=${r.italic} sz=${r.sizeScale} " +
                        "c=${r.color} u=${r.underline})"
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
            sb.appendLine(
                "    img src=${p.imageSrc} kind=${p.imageKind} bleed=${p.bleedEdges} " +
                    "widthPct=${p.widthPercent} float=${p.floats.size}"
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
                "OEBPS/Text/illustration.xhtml" to "制作说明"
            ),
            rawPages = setOf("OEBPS/Text/copyright.xhtml", "OEBPS/Text/illustration.xhtml")
        )
        val out = File("build/tmp/multi_probe.txt")
        out.parentFile?.mkdirs()
        out.writeText(sb.toString())
        println("written ${out.absolutePath} ${out.length()} bytes")
    }
}
