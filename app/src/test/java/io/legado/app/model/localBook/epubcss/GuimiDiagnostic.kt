package io.legado.app.model.localBook.epubcss

import org.jsoup.Jsoup
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/**
 * 真机反馈复现探针（诊断用，非断言测试）。
 *
 * 用户截图问题：封面不全屏 / 制作说明文字重影 / 序列途径白条 / 背景色丢失 /
 * 章节标题无样式。把关键页跑一遍结构化解析，落盘全部段落细节。
 *
 * 输出 `build/tmp/guimi_probe.txt`。
 */
class GuimiDiagnostic {

    private fun locate(name: String): File {
        var dir = File(System.getProperty("user.dir")!!)
        repeat(6) {
            val f = File(dir, name)
            if (f.exists()) return f
            dir = dir.parentFile ?: return@repeat
        }
        error("找不到 $name，cwd=${System.getProperty("user.dir")}")
    }

    private val epub by lazy { locate("《诡秘之主》插图版（含番外）.epub").absolutePath }
    private val baseSize = 44f

    private fun dumpPara(sb: StringBuilder, p: EpubParagraph) {
        sb.appendLine("  [${p.type}] lvl=${p.level} cls=${p.className}")
        sb.appendLine(
            "    text(${p.text.length})=${p.text.orEmpty().take(40).replace("\n", "⏎")}"
        )
        sb.appendLine(
            "    size=${p.sizeScale} indent=${p.indentEm} align=${p.align} " +
                "spB=${p.spaceBeforeEm} spA=${p.spaceAfterEm} color=${p.color} " +
                "hardBreak=${p.hardBreak} role=${p.role}"
        )
        if (p.runs.isNotEmpty()) {
            sb.appendLine(
                "    runs=" + p.runs.joinToString(" / ") { r ->
                    "(${r.start}-${r.end} b=${r.bold} i=${r.italic} sz=${r.sizeScale} " +
                        "c=${r.color} u=${r.underline} link=${r.link ?: ""})"
                }
            )
        }
        p.box?.let { sb.appendLine("    box=${fmtBox(it)}") }
        p.containerBox?.let {
            sb.appendLine("    containerBox(first=${p.containerFirst},last=${p.containerLast})=${fmtBox(it)}")
        }
        if (p.imageKind != EpubImageKind.PLAIN || !p.imageSrc.isNullOrBlank()) {
            sb.appendLine(
                "    img src=${p.imageSrc} kind=${p.imageKind} bleed=${p.bleedEdges} " +
                    "widthPct=${p.widthPercent} srcs=${p.imageSrcs} clicks=${p.imageClicks}"
            )
        }
        if (p.floats.isNotEmpty()) {
            sb.appendLine(
                "    floats=" + p.floats.joinToString(" / ") { f ->
                    "${f.side} img=${f.imageSrc} letter=${f.letter} sz=${f.letterSizePx} " +
                        "rows=${f.letterRows} w=${f.widthPx} h=${f.heightPx} pct=${f.widthPercent}"
                }
            )
        }
        if (p.cells.isNotEmpty()) {
            sb.appendLine(
                "    cells=" + p.cells.joinToString(" / ") { c ->
                    "[${c.text} W=${c.widthPx} pad=${c.padEndPx} al=${c.align} sz=${c.sizeScale}]"
                }
            )
        }
        p.fontPath?.let { sb.appendLine("    font=$it") }
    }

    private fun fmtBox(b: EpubBox): String =
        "bgC=${b.backgroundColor} bgImg=${b.background.imageHref} repeat=${b.background.repeat} " +
            "size=${b.background.size} pos=(${b.background.position.xPercent},${b.background.position.yPercent}) " +
            "border=${b.border.color}/${b.border.widthPx} " +
            "borderSides=[L ${b.border.leftWidthPx} T ${b.border.topWidthPx} " +
            "R ${b.border.rightWidthPx} B ${b.border.bottomWidthPx}] " +
            "w=${b.widthPx} wPct=${b.widthPercent} radius=${b.borderRadius} " +
            "pad=${b.padding} margin=${b.margin} op=${b.opacity} visible=${b.isVisible} geom=${b.hasGeometry}\n" +
            "      ratio: margin=${b.marginRatio} padding=${b.paddingRatio} " +
            "insetH=${b.horizontalInsetPx}"

    @Test
    fun dump() {
        val zip = ZipFile(epub)
        val sb = StringBuilder()
        val xhtmls = zip.entries().asSequence()
            .filter { !it.isDirectory && (it.name.endsWith(".xhtml") || it.name.endsWith(".html")) }
            .map { it.name }
            .toList()
        sb.appendLine("=== xhtml 文件数 ${xhtmls.size} ===")
        xhtmls.forEach { sb.appendLine("  $it") }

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

        // 按 内容关键词 找目标页
        val targets = linkedMapOf<String, String>()
        for (name in xhtmls) {
            val t = zipText(name) ?: continue
            when {
                "制作说明" in t && !targets.containsKey("制作说明") -> targets["制作说明"] = name
            }
        }
        listOf(
            "OEBPS/Text/cover.xhtml" to "封面",
            "OEBPS/Text/copyright.xhtml" to "版权页",
            "OEBPS/Text/introduction.xhtml" to "简介",
            "OEBPS/Text/illustration.xhtml" to "制作说明",
            "OEBPS/Text/serial-num1.xhtml" to "序列途径1",
            "OEBPS/Text/serial-num2.xhtml" to "序列途径2",
            "OEBPS/Text/gallery.xhtml" to "画廊",
            "OEBPS/Text/volume1.xhtml" to "卷1",
            "OEBPS/Text/foreword1.xhtml" to "foreword1",
            "OEBPS/Text/chapter1_0.xhtml" to "章首0",
            "OEBPS/Text/chapter1_1.xhtml" to "章首1",
            "OEBPS/Text/chapter1_2.xhtml" to "章首2"
        ).forEach { (n, tag) ->
            if (xhtmls.contains(n)) targets[tag] = n
        }
        val rawDump = setOf("OEBPS/Text/illustration.xhtml", "OEBPS/Text/serial-num1.xhtml",
            "OEBPS/Text/copyright.xhtml", "OEBPS/Text/chapter1_1.xhtml")

        for ((tag, name) in targets) {
            sb.appendLine()
            sb.appendLine("========== $tag : $name ==========")
            if (tag in setOf("封面", "版权页", "制作说明", "序列途径1", "章首1")) {
                sb.appendLine("---- RAW ----")
                sb.appendLine(zipText(name)?.take(4000) ?: "")
            }
            val ch = buildPage(name) ?: continue
            ch.pageBackground?.let {
                sb.appendLine(
                    "PAGE_BG color=${it.color} img=${it.background.imageHref} " +
                        "repeat=${it.background.repeat} size=${it.background.size} " +
                        "pos=(${it.background.position.xPercent},${it.background.position.yPercent}) " +
                        "visible=${it.isVisible}"
                )
            } ?: sb.appendLine("PAGE_BG = null")
            sb.appendLine("段落 ${ch.paragraphs.size}")
            ch.paragraphs.take(30).forEachIndexed { i, p ->
                sb.appendLine(" #$i")
                dumpPara(sb, p)
            }
        }
        /* ---- 落盘往返（B|/K| 行 → decode）：真机排版读的是这一份 ---- */
        sb.appendLine()
        sb.appendLine("########## 落盘往返 ##########")
        listOf(
            "OEBPS/Text/volume1.xhtml" to "卷1",
            "OEBPS/Text/illustration.xhtml" to "制作说明"
        ).forEach { (n, tag) ->
            val ch = buildPage(n) ?: return@forEach
            val encoded = EpubStructuredContent.encodeChapter(ch, baseSize)
            val back = EpubStructuredContent.decode(encoded)
            sb.appendLine("== $tag : 原 ${ch.paragraphs.size} 段 / 回读 ${back.paragraphs.size} 段")
            ch.paragraphs.forEachIndexed { i, p ->
                val q = back.paragraphs.getOrNull(i) ?: return@forEachIndexed
                fun eq(a: EpubBox?, b: EpubBox?) =
                    "w=${a?.widthPx}/${b?.widthPx} wPct=${a?.widthPercent}/${b?.widthPercent} " +
                        "padL=${a?.padding?.leftPx}/${b?.padding?.leftPx} " +
                        "padR=${a?.padding?.rightPx}/${b?.padding?.rightPx} " +
                        "bL=${a?.border?.leftWidthPx}/${b?.border?.leftWidthPx} " +
                        "bR=${a?.border?.rightWidthPx}/${b?.border?.rightWidthPx} " +
                        "bg=${a?.backgroundColor}/${b?.backgroundColor}"
                sb.appendLine(" #$i box: " + eq(p.box, q.box))
                sb.appendLine(" #$i cbox: " + eq(p.containerBox, q.containerBox))
                if (p.containerFirst != q.containerFirst || p.containerLast != q.containerLast) {
                    sb.appendLine(
                        " #$i cFlag 变化: ${p.containerFirst}/${p.containerLast}" +
                            " -> ${q.containerFirst}/${q.containerLast}"
                    )
                }
            }
        }

        val out = File("build/tmp/guimi_probe.txt")
        out.parentFile?.mkdirs()
        out.writeText(sb.toString())
        println("written ${out.absolutePath}")
    }
}
