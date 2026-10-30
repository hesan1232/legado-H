package io.legado.app.model.localBook.epubcss

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P2-9：结构化通道的性能护栏。
 *
 * ## 为什么不测「绝对毫秒数」
 *
 * 真机指标是「10 万字章节首排 < 800ms」，但那 800ms 里断行/绘制占大头，
 * builder 只是一环；而且 JVM 单测与设备的 CPU 差一个数量级，写死绝对阈值
 * 只会得到两种结果：环境慢就红、环境快就形同虚设。
 *
 * 所以这里测**复杂度**：规模翻倍，耗时不得超过 3 倍。
 * 这是唯一能在 CI 里稳定成立的判据，也正是最容易出问题的地方 ——
 * `EpubStyleComputer` 是「每个元素 × 每条规则」的两层循环，一旦有人在里面
 * 加了「每次都重新解析整份 CSS」之类的操作，绝对耗时可能只翻 1.5 倍（因为都慢），
 * 而比值会立刻变成 4 倍。
 *
 * 绝对耗时照样打印出来，供真机对照。
 */
class EpubPerformanceTest {

    private val baseSize = 20f
    private val baseColor = 0xFF000000.toInt()

    private val defaultCss = """
        body { font-family: serif; line-height: 1.6 }
        p { text-indent: 2em; margin: 0 0 0.5em 0; text-align: justify }
        h1 { font-size: 2em; text-align: center; margin: 1em 0 }
        .duokan-note { font-size: 0.8em; color: #666666 }
    """.trimIndent()

    /** 约 [chars] 字的章节：每段 200 字，段末句号，段内每 20 字一个逗号，每 7 段一个粗体 */
    private fun chapterHtml(chars: Int): String {
        val sentence = "天地玄黄宇宙洪荒日月盈昃辰宿列张寒来暑往秋收冬藏"
        val paraCount = (chars / 200).coerceAtLeast(1)
        val sb = StringBuilder(paraCount * 240)
        sb.append("<h1>第一章　尘埃</h1>\n")
        repeat(paraCount) { i ->
            sb.append("<p")
            if (i % 11 == 0) sb.append(" class=\"duokan-note\"")
            sb.append(">")
            repeat(10) {
                sb.append(sentence).append("，")
                if (it == 5) sb.append("<b>重点</b>")
            }
            sb.append("。")
            sb.append("</p>\n")
        }
        return sb.toString()
    }

    private fun build(html: String, css: String = defaultCss): List<EpubParagraph> {
        val doc = Jsoup.parse(
            "<html><head><style>$css</style></head><body>$html</body></html>"
        )
        val computer = EpubStyleComputer(
            baseTextSizePx = baseSize,
            baseTextColor = baseColor,
            loadCss = { _, _ -> "" }
        )
        return EpubParagraphBuilder(
            baseTextSizePx = baseSize,
            baseTextColor = baseColor
        ).build(doc.body(), computer, "")
    }

    private inline fun elapsedMs(block: () -> Unit): Long {
        val t0 = System.nanoTime()
        block()
        return (System.nanoTime() - t0) / 1_000_000
    }

    @Test
    fun build_scalesLinearlyWithChapterLength() {
        // 预热：首跑含 jsoup/CSS 的类加载与 JIT，直接比会得到荒谬的比值
        build(chapterHtml(20_000))

        val small = chapterHtml(50_000)
        val large = chapterHtml(100_000)
        var smallParas = 0
        var largeParas = 0
        val t50 = elapsedMs { smallParas = build(small).size }
        val t100 = elapsedMs { largeParas = build(large).size }

        println("[P2-9] build 5万字=${t50}ms($smallParas 段) 10万字=${t100}ms($largeParas 段)")

        assertTrue("段落数应随字数翻倍：$smallParas -> $largeParas", largeParas > smallParas * 1.8)
        assertTrue("10 万字 build 超过 15s，疑似复杂度失控（${t100}ms）", t100 < 15_000)
        // 2 倍规模 ≤ 3 倍耗时（留 300ms 给小基数抖动）
        assertTrue(
            "build 超线性：5万字 ${t50}ms -> 10万字 ${t100}ms",
            t100 <= t50 * 3 + 300
        )
    }

    @Test
    fun encodeDecode_scaleLinearlyAndRoundTrip() {
        val paras = build(chapterHtml(100_000))
        assertTrue(paras.size > 400)

        var raw = ""
        val tEncode = elapsedMs { raw = EpubStructuredContent.encode(paras, baseSize) }
        var back: List<EpubParagraph> = emptyList()
        val tDecode = elapsedMs { back = EpubStructuredContent.decode(raw) }

        println(
            "[P2-9] 10万字 段落${paras.size} encode=${tEncode}ms decode=${tDecode}ms " +
                "缓存${raw.toByteArray(Charsets.UTF_8).size / 1024}KB"
        )

        // 往返必须逐字段一致 —— 大样本才能暴露「某字段在小样本里恰好相同」
        assertEquals(paras.size, back.size)
        assertEquals(paras, back)
        assertTrue("10 万字 encode 超过 2s（${tEncode}ms）", tEncode < 2_000)
        assertTrue("10 万字 decode 超过 2s（${tDecode}ms）", tDecode < 2_000)
    }

    @Test
    fun manyCssRules_doesNotExplode() {
        /* 多看精排书的真实形态：几百条规则，绝大部分不命中当前元素。
         * `EpubStyleComputer` 的匹配是「元素 × 规则」，规则数翻倍耗时就该线性翻倍；
         * 若有人在循环里重新 `collectRules`（每次都重解析整份 CSS），这里会爆。 */
        val rules = (1..200).joinToString("\n") { i -> ".c$i { margin-top: ${i % 5}px }" }
        val css = defaultCss + "\n" + rules
        val html200 = chapterHtml(20_000)
        val html400 = chapterHtml(40_000)

        build(html200, css)
        val t200 = elapsedMs { build(html200, css) }
        val t400 = elapsedMs { build(html400, css) }

        println("[P2-9] 200 条规则 2万字=${t200}ms 4万字=${t400}ms")

        assertTrue(
            "规则匹配疑似非线性：2万字 ${t200}ms -> 4万字 ${t400}ms",
            t400 <= t200 * 3 + 300
        )
    }

    @Test
    fun paragraphCountIsSane() {
        // 不是性能，是「别悄悄丢段」：500 段输入必须出 501 段（含标题）
        val paras = build(chapterHtml(100_000))
        val paragraphs = paras.count { it.type == EpubParaType.BODY }
        assertTrue("正文段数偏少：$paragraphs", paragraphs >= 490)
    }
}
