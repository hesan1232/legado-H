package io.legado.app.ui.book.read.page.provider

import org.junit.Test
import java.io.File

/**
 * 真机反馈复现（诊断用，非断言测试）：S1 / S7 / S13 三段。
 *
 * 参数取自用户设备：版心 2080px、em 44px（正文 47 字/行左右）。
 * 只跑纯算术部分（断行 + 对齐规划），不需要 Paint。
 *
 * 输出 `build/tmp/real_sample.txt`。
 */
class RealSampleDiagnostic {

    private val EM = 44f
    private val MAX_WIDTH = 2080f

    private class M(
        val words: List<String>,
        val widths: List<Float>,
        override val em: Float,
        /** 关掉标点判据 = 模拟系统断行 */
        private val punct: Boolean = true,
    ) : LineMetrics {
        override val clusterCount: Int get() = words.size
        override fun advance(cluster: Int): Float = widths[cluster]
        override fun tailReclaim(cluster: Int): Float = 0f
        override fun gapBetween(left: Int, right: Int): Float = 0f
        override fun isPostPanc(cluster: Int): Boolean =
            punct && PunctSets.isPost(words[cluster])

        override fun isPrePanc(cluster: Int): Boolean =
            punct && PunctSets.isPre(words[cluster])

        /** 全角标点墨迹占左侧约 0.55em（`。`/`，`/`」` 的真机 inkRight 实测近似） */
        fun inkRight(cluster: Int): Float {
            val w = words[cluster]
            val fullWidth = widths[cluster] >= em && w.isNotEmpty() && w[0].code >= 0x80
            return if (fullWidth && (PunctSets.isPost(w) || PunctSets.isPre(w))) em * 0.55f
            else widths[cluster]
        }

        /** 行尾墨迹贴齐量 = 末簇右侧空白（精排才压满；模拟"压缩前"就返回 0） */
        override fun tailFlush(cluster: Int): Float =
            if (punct && PunctSets.isPost(words[cluster])) {
                (widths[cluster] - inkRight(cluster)).coerceIn(0f, em * 0.5f)
            } else 0f

        override fun charStart(cluster: Int): Int = cluster
        override fun charEnd(cluster: Int): Int = cluster + 1
    }

    private fun mk(text: String, punct: Boolean = true): M {
        val ws = text.map { it.toString() }
        /* 全角字 1em、半角 0.5em、空格 0.5em：够近似，只用来比"行尾是谁"与"对齐后到哪" */
        val wd = ws.map {
            when {
                it == " " -> EM * 0.5f
                it[0].code < 0x80 -> EM * 0.5f
                else -> EM
            }
        }
        return M(ws, wd, EM, punct)
    }

    @Test
    fun diagnose() {
        val sb = StringBuilder()
        sb.appendLine("=== 参数：版心 ${MAX_WIDTH.toInt()}px / em ${EM.toInt()}px ===")

        /* ---------- S1 ---------- */
        val s1 = "【S1】他来了。她走了。风停了。雨落了。天亮了。夜深了。门开了。灯灭了。" +
            "人散了。茶凉了。话说完了。故事结束了。第一件事结束了。第二件也跟着完了。" +
            "第三件拖了很久。第四件终于收尾。第五件还没开始。第六件已经没人记得了。"
        sb.appendLine()
        sb.appendLine("---------- S1（句号密集）----------")
        report(sb, "精排", s1, punct = true)
        report(sb, "系统", s1, punct = false)

        /* ---------- S7 ---------- */
        sb.appendLine()
        sb.appendLine("---------- S7（长单词）----------")
        val s7 = "【S7】pneumonoultramicroscopicsilicovolcanoconiosis"
        report(sb, "精排", s7, punct = true)

        /* ---------- S13 簇切分（模拟 Android 对 ZWJ 序列的测量结果）----------
           👨‍👩‍👧‍👦 = U+1F468 ZWJ U+1F469 ZWJ U+1F467 ZWJ U+1F466
           Android getTextWidths 逐 char 返回：每个 emoji 码点 2em、ZWJ 0 */
        sb.appendLine()
        sb.appendLine("---------- S13（emoji ZWJ 序列簇切分）----------")
        val fam = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66"
        val zoomText = "然后$fam 和 🇨🇳"
        val chars = zoomText.map { it.toString() }.toMutableList()
        val w = FloatArray(chars.size) { i ->
            val c = chars[i][0]
            when {
                c.code == 0x200D -> 0f                       // ZWJ
                Character.isLowSurrogate(c) -> 0f            // 代理对低位
                Character.isHighSurrogate(c) -> EM * 2f      // emoji 主码点：2em
                c.code == 0x20 -> EM * 0.5f
                else -> EM
            }
        }
        val (ws2, wd2) = measureTextSplit(zoomText, w)
        sb.appendLine("簇数 ${ws2.size}：")
        ws2.forEachIndexed { i, s ->
            sb.appendLine(
                "  [$i] " + s.map { ch -> "U+%04X".format(ch.code) }.joinToString(" ") +
                    "  width=${"%.1f".format(wd2[i])}" +
                    if (wd2[i] <= 0f) "   ← 🔴 零宽簇（绘制宽度 = 实际字形宽，会压住后面的字）" else ""
            )
        }

        val out = File("build/tmp/real_sample.txt")
        out.parentFile?.mkdirs()
        out.writeText(sb.toString())
        println(sb)
    }

    private fun report(sb: StringBuilder, tag: String, text: String, punct: Boolean) {
        val m = mk(text, punct)
        val boxes = LineBreaker(
            metrics = m,
            maxWidth = MAX_WIDTH,
            foldAlways = true,
        ).breakAll()
        val em = m.em
        sb.appendLine("[$tag] ${boxes.size} 行")
        boxes.forEachIndexed { i, b ->
            /* 复刻 addCharsToLineMiddle 的对齐规划 */
            val compressSum = b.compressSum
            val residual = MAX_WIDTH - b.naturalWidth + compressSum
            val plan = Justify.plan(
                gapCount = b.clusterCount - 1,
                stretchable = { k -> (b.compress?.getOrNull(k) ?: 0f) <= 0f },
                residual = residual,
                em = em
            )
            val endX = b.width + plan.total
            val lastIdx = b.clusterEnd - 1
            /* 墨迹右缘 = 对齐后的列右缘 − 末簇压缩后的 advance + 末簇墨迹宽 */
            val lastAdv = m.widths[lastIdx] -
                (b.compress?.getOrNull(lastIdx - b.clusterStart) ?: 0f)
            val inkEnd = endX - lastAdv + m.inkRight(lastIdx)
            val inkGap = MAX_WIDTH - inkEnd
            val tail = m.words[lastIdx]
            val flag = when {
                kotlin.math.abs(endX - MAX_WIDTH) <= 1f -> "齐"
                endX < MAX_WIDTH -> "短 ${"%.0f".format(MAX_WIDTH - endX)}px"
                else -> "超 ${"%.0f".format(endX - MAX_WIDTH)}px"
            }
            if (i < 14) {
                sb.appendLine(
                    "  行${i + 1}: 尾「$tail」 natural=${"%.0f".format(b.naturalWidth)} " +
                        "compress=${"%.0f".format(compressSum)} 有效=${"%.0f".format(b.width)} " +
                        "residual=${"%.0f".format(residual)} 对齐=${if (plan.leftAligned) "左对齐" else "两端"} " +
                        "行末=$flag 墨迹距右缘=${"%.0f".format(inkGap)}px"
                )
            }
        }
        val tails = boxes.map { m.words[it.clusterEnd - 1] }
        val punctTail = tails.count { PunctSets.isPost(it) }
        sb.appendLine("  行尾是标点：$punctTail/${boxes.size} 行")
        sb.appendLine(
            "  行尾字符分布：" + tails.groupingBy { it }.eachCount()
                .entries.sortedByDescending { it.value }.take(6)
                .joinToString("  ") { "「${it.key}」×${it.value}" }
        )
    }
}
