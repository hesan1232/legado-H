package io.legado.app.ui.book.read.page.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A4 验收：禁则全表 + 相邻标点折叠 + 中西间距。
 *
 * 三条独立的真值：
 * 1. [PunctSets] 的**条目与分类**（码点集合，锁条数 + 抽查每个新增字符）；
 * 2. [LineBreaker] 在 50 个边界字符串上的**行为不变式**：不许出现"新的"禁首行、
 *    不许出现禁尾行、字符一个不多一个不少；
 * 3. [LineCompressor] 的折叠预算（全量模式 vs 溢出模式、双页零余量）。
 *
 * 🔴 这里刻意**不**断言"绝不出现禁首行"：连续 2 个以上闭标点被硬塞（CPS）后，第二个
 * 一定落在下一行行首 —— 上游同款，真解是 A6 之后的悬挂/追出改造。断言的是"不级联"：
 * 行首闭标点的**前一个**簇必须也是闭标点，否则就是新产生的禁首（回归红灯）。
 */
class PunctRuleTest {

    /* ---------------- 假度量（全部 advance = 1em，便于精确断言） ---------------- */

    private class M(
        private val words: List<String>,
        override val em: Float,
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

        override fun advance(cluster: Int): Float = em

        /** 闭标点墨迹偏左 ⇒ 右侧 0.2em 可收 */
        override fun tailReclaim(cluster: Int): Float =
            if (PunctSets.isPost(words[cluster])) 0.2f * em else 0f

        /** 闭标点之间留整 1em，可折一半 */
        override fun gapBetween(left: Int, right: Int): Float {
            if (right != left + 1) return 0f
            return if (PunctSets.isPost(words[left])) 0.8f * em else 0f
        }

        override fun isPostPanc(cluster: Int): Boolean = PunctSets.isPost(words[cluster])
        override fun isPrePanc(cluster: Int): Boolean = PunctSets.isPre(words[cluster])
        override fun charStart(cluster: Int): Int = starts[cluster]
        override fun charEnd(cluster: Int): Int = starts[cluster + 1]
    }

    private fun metricsOf(text: String, em: Float = 40f): M =
        M(text.map { it.toString() }, em)

    /* ---------------- 1. 表的覆盖度 ---------------- */

    @Test
    fun table_sizes() {
        assertEquals("闭标点应为 35 中文 + 11 ASCII", 46, PunctSets.postSize)
        assertEquals("开标点应为 18 中文 + 4 ASCII", 22, PunctSets.preSize)
    }

    @Test
    fun table_newClosingPunctuation_isForbiddenAtLineStart() {
        /* 上游表缺的这些，是 A4 的主要收益：断在行首极难看 */
        for (s in listOf("…", "‥", "』", "〕", "〉", "»", "›", "％", "‰", "℃", "々", "・", "･", "｡", "､")) {
            assertTrue("闭标点 $s 应禁首", PunctSets.isPost(s))
            assertFalse("闭标点 $s 不应被当成开标点", PunctSets.isPre(s))
        }
    }

    @Test
    fun table_newOpeningPunctuation_isForbiddenAtLineEnd() {
        for (s in listOf("『", "〈", "〔", "｛", "［", "〘", "〚", "｟", "｢", "«", "‹")) {
            assertTrue("开标点 $s 应禁尾", PunctSets.isPre(s))
            assertFalse("开标点 $s 不应被当成闭标点", PunctSets.isPost(s))
        }
    }

    @Test
    fun table_duplicatesAreGone() {
        /* 上游 prePanc 里 "‘" 写了两遍，Set<String> 看不出来；码点集合天然去重，条数即真值 */
        assertEquals(46, PunctSets.postClusters.size)
        assertEquals(22, PunctSets.preClusters.size)
        assertFalse("普通汉字不在任何表里", PunctSets.isPost("字") || PunctSets.isPre("字"))
        assertFalse("拉丁字母不在任何表里", PunctSets.isPost("a") || PunctSets.isPre("a"))
    }

    @Test
    fun table_clusterMayBeMultiCodePoint() {
        /* 组合符簇：判定取"首/末码点"，整串匹配会漏 */
        assertTrue("… 后跟组合符仍应禁首", PunctSets.isPost("…\u20DE"))
        assertTrue("… 前跟组合符仍应禁尾", PunctSets.isPre("「\u20DE"))
    }

    /* ---------------- 2. 50 个边界字符串 ---------------- */

    private companion object {
        /**
         * 边界形态清单（覆盖 A4 新增的每个字符 + 组合形态）。
         * 每组都会在 5 个不同前缀长度下断行（让标点正好落在断点前后），合计 50 次。
         */
        val BOUNDARY = listOf(
            "……", "‥‥", "。。", "，，", "。。", "。』", "。〕", "。〉", "。»", "。℃",
            "。％", "。‰", "。々", "。・", "。」", "。』」", "。」』", "。！？", "、。，",
            "字。「", "字。「『", "字。」『", "（字）。", "「字。」", "『字。』",
            "（……）", "「……」", "……出", "出……", "字。……", "a，字", "字，a",
            "1。字", "字。1", "a。「字", "字」a。", "字々字", "字。⋯", "字。〜",
            "字，。", "字、，。", "字。。。」", "字，，，", "字」』", "字』」",
            "字。（注）", "字。《书》", "字。“引”", "字。‘引’", "字。——",
        )
    }

    @Test
    fun boundary50_noNewForbiddenLineStart_orForbiddenLineEnd() {
        var checked = 0
        for (punct in BOUNDARY) {
            for (prefix in 3..7) {
                val text = "字".repeat(prefix) + punct + "字".repeat(3)
                val em = 40f
                /* 行宽 5em：断点一定落在标点区附近 */
                val maxWidth = 5f * em
                val metrics = metricsOf(text, em)
                val boxes = LineBreaker(metrics, maxWidth, null, foldAlways = true).breakAll()
                val errs = LineBoxInvariants.check(boxes, 0, metrics.clusterCount, maxWidth, metrics)
                assertTrue("[$text] 不变式违规：$errs", errs.isEmpty())

                val words = text.map { it.toString() }
                boxes.forEachIndexed { i, box ->
                    if (i == 0) return@forEachIndexed
                    val head = words[box.clusterStart]
                    if (PunctSets.isPost(head)) {
                        /* 唯一的合法情形：上一行末尾也是闭标点（硬塞的级联），不是新产生的禁首 */
                        val prevWord = words[box.clusterStart - 1]
                        assertTrue(
                            "[$text] 第 $i 行以闭标点「$head」开头，且前一个簇「$prevWord」不是闭标点 ⇒ 新禁首",
                            PunctSets.isPost(prevWord) || PunctSets.isPre(prevWord)
                        )
                    }
                    val tail = words[box.clusterEnd - 1]
                    assertFalse("[$text] 第 $i 行以开标点「$tail」结尾 ⇒ 禁尾", PunctSets.isPre(tail))
                }
                /* 字符守恒：一个不多一个不少（P0-4） */
                val joined = boxes.joinToString("") { text.substring(it.charStart, it.charEnd) }
                assertEquals("[$text] 行拼接必须等于原文", text, joined)
                checked++
            }
        }
        assertEquals("边界字符串清单应固定为 50 条", 50, BOUNDARY.size)
        assertEquals("50 条 × 5 种前缀长度", 250, checked)
    }

    /* ---------------- 3. 折叠预算 ---------------- */

    @Test
    fun fold_alwaysMode_foldsEvenWhenLineFits() {
        val text = "字字。」"
        val metrics = metricsOf(text)
        val r = LineCompressor.compress(metrics, 0, 3, 4 * metrics.em, 4 * metrics.em, foldAlways = true)
        assertTrue("行尾闭标点必须产生压缩", r != null)
        /* 第 3 簇（。」之间）折 0.4em；第 4 簇（」）收进 0.2em */
        assertEquals(0f, r!![0], 0.001f)
        assertEquals(0f, r[1], 0.001f)
        assertEquals(0.4f * metrics.em, r[2], 0.001f)
        assertEquals(0.2f * metrics.em, r[3], 0.001f)
    }

    @Test
    fun fold_alwaysMode_foldsMidLineEvenWhenTailIsNotPunctuation() {
        /* 行尾是普通字：A4 之前这里直接返回 null（整行零压缩），相邻 `。」` 也就不折 */
        val text = "字。」字"
        val metrics = metricsOf(text)
        val r = LineCompressor.compress(metrics, 0, 3, 4 * metrics.em, 4 * metrics.em, foldAlways = true)
        assertTrue("行中相邻标点必须折叠（与行尾无关）", r != null)
        assertEquals(0f, r!![0], 0.001f)
        assertEquals("。」之间的间隙折一半", 0.4f * metrics.em, r[1], 0.001f)
        assertEquals(0f, r[2], 0.001f)
        assertEquals("普通字不做行尾收进", 0f, r[3], 0.001f)
    }

    @Test
    fun fold_overflowMode_keepsOldBehaviour() {
        val text = "字字。」"
        val metrics = metricsOf(text)
        /* 不溢出 ⇒ 不折叠，只有收进 */
        val fit = LineCompressor.compress(metrics, 0, 3, 4 * metrics.em, 4 * metrics.em, foldAlways = false)
        assertEquals(0f, fit!![2], 0.001f)
        assertEquals(0.2f * metrics.em, fit[3], 0.001f)
        /* 溢出 0.6em ⇒ 折叠启动 */
        val over = LineCompressor.compress(metrics, 0, 3, 4 * metrics.em, 3.4f * metrics.em, foldAlways = false)
        assertTrue("溢出时应折叠", over!![2] > 0f)
    }

    @Test
    fun hang_doublePageDisablesBleed() {
        val text = "字字字。"
        val metrics = metricsOf(text)
        /* 溢出 0.5em：余量上限 0.25em */
        val single = LineCompressor.compress(metrics, 0, 3, 4 * metrics.em, 3.5f * metrics.em)
        /* 收进 0.2em + 余量 0.25em = 0.45em（单页可用满余量） */
        assertEquals(0.45f * metrics.em, single!![3], 0.001f)
        /* 双页：余量归零，只剩收进 0.2em */
        val dual = LineCompressor.compress(
            metrics, 0, 3, 4 * metrics.em, 3.5f * metrics.em, hangLimitEm = 0f
        )
        assertEquals(0.2f * metrics.em, dual!![3], 0.001f)
    }

    @Test
    fun fold_perLineCapIsRespected() {
        /* 8 个连续闭标点：全行折叠不超过 1.5em */
        val text = "字" + "。".repeat(8)
        val metrics = metricsOf(text)
        val r = LineCompressor.compress(metrics, 0, 8, 9 * metrics.em, 9 * metrics.em, foldAlways = true)
        val sum = r!!.sum() - r[8] /* 减去最后一簇的收进 */
        assertTrue("全行折叠 ${sum / metrics.em}em 超过 1.5em 上限", sum <= 1.5f * metrics.em + 0.01f)
    }
}
