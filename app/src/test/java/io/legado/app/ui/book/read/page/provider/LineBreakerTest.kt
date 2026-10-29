package io.legado.app.ui.book.read.page.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.random.Random

/**
 * A3 新断行器的验收测试（JVM 单测，**不需要真机 / Robolectric**）。
 *
 * 之所以能在 JVM 上跑：断行算法只依赖 [LineMetrics]，本文件用 [FakeMetrics] 提供"假但同构"的
 * 度量（宽度、墨迹左右界、标点分类），真实实现 [PaintLineMetrics] 只是把同样几个问题转发给
 * `Paint`。所以这里覆盖的**就是线上跑的那份断行与压缩逻辑**（`Paint` 在 JVM 上是桩，
 * `measureText` 直接抛异常，真机才跑得起来）。
 *
 * 验收条件（TODO A3）：随机中文 + 随机行宽 1000 次 —— 无越界、行宽 ≤ maxWidth + 0.5em。
 * 另外补一组"手工边界"用例：连续标点、行尾开引号、单簇段落、缩进、半角标点、宽簇（emoji）
 * —— 随机撒 1000 次也很难精准命中这些形态。
 */
class LineBreakerTest {

    /* ---------------- 假度量 ---------------- */

    /**
     * 墨迹左右界（em 的比例）+ 标点分类直接取自生产真值表 [PunctSets]，
     * `tailReclaim` 与 [PunctMetrics] 同式 —— 假度量的"假"只在字形墨迹数值上。
     */
    private class FakeMetrics(
        private val words: List<String>,
        override val em: Float,
        private val adv: FloatArray,
        /** 哪些簇算「不可拆的词字符」（null = 全 false，老用例语义不变） */
        private val wordSet: Set<Int>? = null,
    ) : LineMetrics {

        override val clusterCount: Int get() = words.size

        private val starts = IntArray(words.size + 1).also { a ->
            var acc = 0
            for (i in words.indices) {
                a[i] = acc
                acc += words[i].length
            }
            a[words.size] = acc
        }

        private val inkLeft = FloatArray(words.size) { inkOf(words[it]).first * em }
        private val inkRight = FloatArray(words.size) { inkOf(words[it]).second * em }

        override fun advance(cluster: Int): Float = adv[cluster]

        override fun tailReclaim(cluster: Int): Float =
            (adv[cluster] - inkRight[cluster] - GAP_EM * em).coerceIn(0f, 0.25f * em)

        override fun gapBetween(left: Int, right: Int): Float {
            if (right != left + 1) return 0f
            return ((adv[left] - inkRight[left]) + inkLeft[right]).coerceAtLeast(0f)
        }

        override fun isPostPanc(cluster: Int): Boolean = PunctSets.isPost(words[cluster])

        override fun isPrePanc(cluster: Int): Boolean = PunctSets.isPre(words[cluster])

        override fun isWordChar(cluster: Int): Boolean = wordSet?.contains(cluster) ?: false

        override fun charStart(cluster: Int): Int = starts[cluster]

        override fun charEnd(cluster: Int): Int = starts[cluster + 1]

        fun text(cluster: Int): String = words[cluster]
    }

    companion object {
        /** 与 PunctMetrics.GAP_EM 一致（宁可少压一点，也不让墨迹贴死邻字） */
        private const val GAP_EM = 0.0785f

        /** 全角标点墨迹界（实际字体里句号在左下、开引号在右上，都不居中） */
        private val INK = mapOf(
            "字" to (0.06f to 0.94f),
            "。" to (0.10f to 0.45f),
            "，" to (0.15f to 0.55f),
            "！" to (0.30f to 0.72f),
            "？" to (0.15f to 0.85f),
            "、" to (0.28f to 0.62f),
            "；" to (0.20f to 0.58f),
            "：" to (0.30f to 0.70f),
            "）" to (0.25f to 0.72f),
            "》" to (0.12f to 0.60f),
            "」" to (0.15f to 0.55f),
            "”" to (0.45f to 0.85f),
            "（" to (0.28f to 0.75f),
            "《" to (0.40f to 0.88f),
            "「" to (0.45f to 0.85f),
            "“" to (0.15f to 0.55f),
            "　" to (0f to 0f),
            "," to (0.05f to 0.40f),
            "." to (0.05f to 0.40f),
            "!" to (0.15f to 0.50f),
            "?" to (0.08f to 0.45f),
            ":" to (0.20f to 0.45f),
            ";" to (0.10f to 0.42f),
            "a" to (0.03f to 0.52f),
            "😀" to (0.05f to 1.95f),
        )

        private fun inkOf(cluster: String): Pair<Float, Float> = INK[cluster] ?: (0.06f to 0.94f)

        /** 自然 advance（em 的比例）：全角 1.0、半角标点 0.45、拉丁 0.55、emoji 2.0 */
        private fun baseAdvance(cluster: String): Float = when (cluster) {
            "字", "。", "，", "！", "？", "、", "；", "：", "）", "》", "」", "”",
            "（", "《", "「", "“", "　" -> 1f

            ",", ".", "!", "?", ":", ";" -> 0.45f
            "a" -> 0.55f
            "😀" -> 2f
            else -> 1f
        }

        /** 抽签池：前 6 个是汉字（占比高，贴近中文正文），后面是各类标点与拉丁 */
        private val POOL = listOf(
            "字", "字", "字", "字", "字", "字",
            "，", "，", "。", "。", "！", "？", "、", "；", "：",
            "）", "》", "」", "”",
            "（", "《", "「", "“",
            ",", ".", "!", "?", ":", ";",
            "a",
        )

        private fun metricsOf(words: List<String>, em: Float, jitter: Random? = null): FakeMetrics {
            val adv = FloatArray(words.size) { i ->
                val base = baseAdvance(words[i]) * em
                if (jitter != null) base + (jitter.nextFloat() - 0.5f) * 0.06f * em else base
            }
            return FakeMetrics(words, em, adv)
        }
    }

    /* ---------------- 断言工具 ---------------- */

    private fun assertOk(
        case: String,
        metrics: FakeMetrics,
        maxWidth: Float,
        boxes: List<LineBox>,
        rangeStart: Int = 0,
        rangeEnd: Int = metrics.clusterCount,
    ) {
        val errs = LineBoxInvariants.check(boxes, rangeStart, rangeEnd, maxWidth, metrics)
        if (errs.isNotEmpty()) {
            val text = (rangeStart until rangeEnd).joinToString("") { metrics.text(it) }
            fail(
                "用例 $case 违规 ${errs.size} 处\n" +
                    "em=${metrics.em} maxWidth=$maxWidth clusters=${metrics.clusterCount}\n" +
                    "text=${text.take(80)}\n" +
                    errs.take(6).joinToString("\n")
            )
        }
    }

    private fun breakAndCheck(
        case: String,
        words: List<String>,
        em: Float,
        maxWidthEm: Float,
    ): List<LineBox> {
        val metrics = metricsOf(words, em)
        val maxWidth = maxWidthEm * em
        val boxes = LineBreaker(metrics, maxWidth).breakParagraph(0, words.size)
        assertOk(case, metrics, maxWidth, boxes)
        return boxes
    }

    /* ---------------- 验收：模糊测试 1000 次 ---------------- */

    @Test
    fun fuzz_1000_randomParagraphs() {
        val rnd = Random(20261028)
        repeat(1000) { case ->
            val em = 10f + rnd.nextInt(61)                      // 10..70px 字号
            val n = 1 + rnd.nextInt(400)                        // 1..400 簇
            val words = ArrayList<String>(n)
            repeat(n) {
                /* 10% 概率从"纯标点区"抽签，制造连续禁首标点 / 行尾开引号这些形态 */
                val idx = if (rnd.nextInt(10) == 0) {
                    rnd.nextInt(13, POOL.size)
                } else {
                    rnd.nextInt(POOL.size)
                }
                words.add(POOL[idx])
            }
            val maxWidthEm = 3f + rnd.nextFloat() * 13f         // 3..16 em
            val metrics = metricsOf(words, em, rnd)             // 带 ±0.03em 抖动，模拟真实字宽差异
            val maxWidth = maxWidthEm * em
            val boxes = LineBreaker(metrics, maxWidth).breakParagraph(0, n)
            assertOk("fuzz#$case", metrics, maxWidth, boxes)
        }
    }

    /* ---------------- 手工边界用例 ---------------- */

    @Test
    fun emptyParagraph_returnsNoLines() {
        val metrics = metricsOf(emptyList(), 20f)
        assertTrue(LineBreaker(metrics, 200f).breakParagraph(0, 0).isEmpty())
    }

    @Test
    fun outOfRange_throws() {
        val metrics = metricsOf(listOf("字", "字"), 20f)
        try {
            LineBreaker(metrics, 200f).breakParagraph(0, 3)
            fail("越界未抛异常")
        } catch (e: IndexOutOfBoundsException) {
            assertTrue(e.message!!.contains("簇区间越界"))
        }
    }

    /**
     * 单个禁首标点溢出（一句的收尾标点）：**硬塞进本行**，压缩吸收后
     * 有效宽度不超过 maxWidth + 0.5em，且下一行不以标点开头。
     */
    @Test
    fun trailingPunctuation_stuffedAndCompressed() {
        val words = ArrayList<String>()
        repeat(8) { words.add("字") }
        words.add("。")
        repeat(20) { words.add("字") }
        val boxes = breakAndCheck("行尾句号", words, 20f, 8f)
        assertEquals("句号必须留在第一行（硬塞）", 9, boxes.first().clusterEnd)
        assertTrue("该行应产生压缩", boxes.first().isCompressed)
        assertTrue("第二行不能以标点开头", !PunctSets.isPost(words[boxes[1].clusterStart]))
    }

    /**
     * 长标点串（6 个「。」）：**特性断言，不是期望行为**。
     * 上游 `ZhLayout` 同样会产生"以标点开头的行"（CPS 每次只硬塞一个），真解是 A4 全量折叠 +
     * A6 悬挂 clamp。这里只锁住两条底线：不许崩、不许级联出现一串禁首行。
     */
    @Test
    fun longPunctuationRun_documentedLimitation() {
        val words = ArrayList<String>()
        repeat(30) { words.add("字") }
        repeat(6) { words.add("。") }
        repeat(30) { words.add("字") }
        val boxes = breakAndCheck("连标点", words, 20f, 8f)
        val badStarts = boxes.drop(1).count { PunctSets.isPost(words[it.clusterStart]) }
        assertTrue("禁首行不应级联（实际 $badStarts 行）", badStarts <= 2)
    }

    /** 行尾开引号（禁尾）：必须连同后一个字一起下移，不许行尾留「（」 */
    @Test
    fun openingQuoteAtLineEnd_movesDown() {
        val words = ArrayList<String>()
        repeat(7) { words.add("字") }
        words.add("（")
        repeat(20) { words.add("字") }
        val boxes = breakAndCheck("开引号", words, 20f, 8f)
        boxes.dropLast(1).forEachIndexed { i, box ->
            val last = words[box.clusterEnd - 1]
            assertTrue("第 $i 行以禁尾标点结尾: $last", !PunctSets.isPre(last))
        }
        assertEquals("（应被推到第二行行首", "（", words[boxes[1].clusterStart])
    }

    /** 单簇段落 / 超宽簇（图片占位、超大 emoji）：独占一行且不死循环 */
    @Test
    fun singleCluster_and_oversizeCluster() {
        val one = breakAndCheck("单簇", listOf("字"), 20f, 8f)
        assertEquals(1, one.size)

        val words = listOf("字", "😀", "字")
        breakAndCheck("宽簇", words, 20f, 1.5f)
        val metrics = metricsOf(words, 20f)
        val boxes = LineBreaker(metrics, 1.5f * 20f).breakParagraph(0, words.size)
        assertEquals("超宽簇必须独占一行", 3, boxes.size)
    }

    /** 段首缩进就是头两个簇（`ContentProcessor` 把 paragraphIndent 拼进正文），宽度照常参与累加 */
    @Test
    fun paragraphIndentIsPlainClusters() {
        val words = ArrayList<String>()
        words.add("　")
        words.add("　")
        repeat(20) { words.add("字") }
        val boxes = breakAndCheck("缩进", words, 20f, 8f)
        assertEquals(0, boxes.first().clusterStart)
        assertEquals(words.size, boxes.last().clusterEnd)
        /* 缩进占 2em ⇒ 首行只能再放 6 字 */
        assertEquals(8, boxes.first().clusterEnd)
    }

    /** 半角标点：advance 只有 0.45em，压缩护栏（3/4）必须生效，不能算出负列宽 */
    @Test
    fun halfWidthPunctuation_compressCapped() {
        val words = ArrayList<String>()
        repeat(9) { words.add("a") }
        repeat(4) { words.add(",") }
        repeat(9) { words.add("a") }
        val boxes = breakAndCheck("半角", words, 20f, 5f)
        boxes.forEach { box -> assertTrue("有效宽度为非正: $box", box.width > 0f) }
    }

    /** 整段无标点：不许有任何压缩（compress 全 null），保住 fastDraw 快路径 */
    @Test
    fun plainCjk_noCompression() {
        val boxes = breakAndCheck("纯中文", List(50) { "字" }, 20f, 9f)
        assertTrue("无标点段落不该有压缩行", boxes.none { it.isCompressed })
    }

    /** 行中折叠（非末簇压缩）必须能被绘制层识别 ⇒ `hasInnerCompress` 置位、fastDraw 让路 */
    @Test
    fun innerFold_isVisibleToFastDrawGate() {
        val words = ArrayList<String>()
        repeat(8) { words.add("字") }
        repeat(3) { words.add("，") }
        val metrics = metricsOf(words, 20f)
        val boxes = LineBreaker(metrics, 8f * 20f).breakParagraph(0, words.size)
        val last = boxes.last()
        assertTrue("末行应有折叠", last.isCompressed)
        assertTrue("折叠发生在末簇之前 ⇒ 必须让 fastDraw 让路", last.hasInnerCompress)
    }

    /** 长段落取消检查：每 TICK_EVERY 簇回调一次 */
    @Test
    fun longParagraph_ticksCancellationCheck() {
        val words = List(2000) { "字" }
        val metrics = metricsOf(words, 20f)
        var ticks = 0
        LineBreaker(metrics, 9f * 20f, tick = { ticks++ }).breakParagraph(0, words.size)
        assertEquals(2000 / LineBreaker.TICK_EVERY, ticks)
    }

    /** 分片断行（A5 分段排版用）：行不越出片边界，片内不变式照样成立 */
    @Test
    fun sliceByParagraph_staysInsideSlice() {
        val all = List(120) { if (it % 17 == 0) "。" else "字" }
        val slice = all.subList(0, 40)
        val metrics = metricsOf(slice, 20f)
        val boxes = LineBreaker(metrics, 9f * 20f).breakParagraph(0, slice.size)
        assertOk("片", metrics, 9f * 20f, boxes, 0, slice.size)
        assertEquals(40, boxes.last().clusterEnd)
    }

    /**
     * 拉丁词不从中间断开（真机 S7）：整词能放进**一整行**时必须整词下移。
     *
     * 版心 10em = 6 汉字 + 约 7 个字母；`pneumonia`（9 字母 = 4.95em）放不进第一行剩余 4em，
     * 但自己占不满一行 ⇒ 必须整词移到第二行，不能拆成 `pneum` + `onia`。
     */
    @Test
    fun latinWord_movesWholeWordToNextLine() {
        val prefix = List(6) { "字" }
        val word = "pneumonia"
        val words = prefix + word.map { it.toString() }
        val em = 20f
        val adv = FloatArray(words.size) { i -> if (i < 6) em else 0.55f * em }
        val metrics = FakeMetrics(words, em, adv, (6 until words.size).toSet())
        val maxWidth = 10f * em
        val boxes = LineBreaker(metrics, maxWidth).breakParagraph(0, words.size)
        assertEquals("整词下移：第一行只能有 6 个汉字", 6, boxes.first().clusterEnd)
        assertEquals("词独占第二行，共 2 行", 2, boxes.size)
        assertEquals("第二行装完整个词", words.size, boxes[1].clusterEnd)
        assertOk("整词下移", metrics, maxWidth, boxes)
    }

    /**
     * 词比整行还长 ⇒ **不许为了整词白扔本行空间**（真机 S7 第二轮）：
     * 退字后上一行只剩前缀、词还是被拆，等于多切一行 + 一片空白。
     * 正确做法与 StaticLayout 一致：就地填满本行，从词中断开。
     */
    @Test
    fun latinWordWiderThanLine_fillsCurrentLine() {
        val prefix = List(3) { "字" }
        val word = "a".repeat(30)
        val words = prefix + word.map { it.toString() }
        val em = 20f
        val adv = FloatArray(words.size) { i -> if (i < 3) em else 0.55f * em }
        val metrics = FakeMetrics(words, em, adv, (3 until words.size).toSet())
        val maxWidth = 10f * em
        val boxes = LineBreaker(metrics, maxWidth).breakParagraph(0, words.size)
        /* 3 汉字 + 12 字母 = 9.6em 装得下，第 13 个字母 10.15em 装不下 */
        assertEquals("第一行必须填满（3 汉字 + 12 字母）", 15, boxes[0].clusterEnd)
        assertEquals("字符守恒", words.size, boxes.last().clusterEnd)
        /* 剩 18 字母 = 9.9em 一站装完 ⇒ 共 2 行（退字方案会是 3 行：前缀一行 + 词被拆两行） */
        assertEquals("两行装完（退字方案会多切一行）", 2, boxes.size)
        assertOk("超长词填满", metrics, maxWidth, boxes)
    }

    /** 词比整行还长 ⇒ 只能硬拆，但必须保证每行非空、不死循环 */
    @Test
    fun latinWordWiderThanLine_stillBreaks() {
        val word = "a".repeat(60)
        val words = word.map { it.toString() }
        val em = 20f
        val metrics = FakeMetrics(words, em, FloatArray(words.size) { 0.55f * em }, words.indices.toSet())
        val boxes = LineBreaker(metrics, 5f * em).breakParagraph(0, words.size)
        assertTrue("超长词必须至少 2 行", boxes.size >= 2)
        assertOk("超长词", metrics, 5f * em, boxes)
        assertEquals(words.size, boxes.last().clusterEnd)
    }
}
