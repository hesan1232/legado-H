package io.legado.app.ui.book.read.page.provider

import org.junit.Test
import java.io.File

/**
 * 精排效果量化诊断（**不是断言测试，是出数字的诊断工具**）。
 *
 * 为什么需要它：探针只在"发现问题"时打日志（0 不打），所以真机上看不到任何日志时
 * 无法区分「全绿」和「压根没跑」。这个工具用与线上**完全相同**的 [LineBreaker] /
 * [LineCompressor] / [PunctSets]，在给定版心参数下把两种断行各跑一遍，直接打印差异量级。
 *
 * 两组对照（同一份度量、同一版心）：
 * - `PRECISE` = 精排（禁则开 + 折叠开）
 * - `GREEDY`  = 关掉禁则判据的贪心断行 ≈ `StaticLayout` 对 CJK 的行为（系统断行不做中文禁则）
 *
 * 输出：`app/build/tmp/layout_diff.txt`
 */
class LayoutDiffDiagnostic {

    private class Metrics(
        private val words: List<String>,
        override val em: Float,
        private val adv: FloatArray,
        /** false = 标点分类全部关掉 ⇒ 纯贪心断行（模拟系统断行） */
        private val withPunct: Boolean,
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
            if (!withPunct) 0f
            else (adv[cluster] - inkRight[cluster] - GAP_EM * em).coerceIn(0f, 0.25f * em)

        override fun gapBetween(left: Int, right: Int): Float {
            if (!withPunct || right != left + 1) return 0f
            return ((adv[left] - inkRight[left]) + inkLeft[right]).coerceAtLeast(0f)
        }

        override fun isPostPanc(cluster: Int): Boolean =
            withPunct && PunctSets.isPost(words[cluster])

        override fun isPrePanc(cluster: Int): Boolean =
            withPunct && PunctSets.isPre(words[cluster])

        override fun charStart(cluster: Int): Int = starts[cluster]
        override fun charEnd(cluster: Int): Int = starts[cluster + 1]

        fun word(cluster: Int): String = words[cluster]
    }

    companion object {
        private const val GAP_EM = 0.0785f

        /** 全角字/标点的墨迹界（近似真实字体：句号在左下、开引号在右上） */
        private val INK = mapOf(
            "。" to (0.10f to 0.45f),
            "，" to (0.15f to 0.55f),
            "、" to (0.15f to 0.55f),
            "！" to (0.30f to 0.72f),
            "？" to (0.15f to 0.85f),
            "：" to (0.45f to 0.58f),
            "；" to (0.15f to 0.58f),
            "」" to (0.15f to 0.85f),
            "』" to (0.15f to 0.85f),
            "）" to (0.15f to 0.85f),
            "「" to (0.15f to 0.85f),
            "『" to (0.15f to 0.85f),
            "（" to (0.15f to 0.85f),
        )

        private fun inkOf(w: String): Pair<Float, Float> = INK[w] ?: (0.06f to 0.94f)

        /** 用户设备 MatePad：2200×1440 @ density 2.0 ⇒ 1100dp 宽，字号 22sp */
        private const val EM = 44f
        private const val MAX_WIDTH = 2120f

        private val PARAGRAPHS = listOf(
            "他推开门，风从走廊尽头灌进来，吹得桌上的纸页一页页翻过去；像有人从很远的地方一路小跑着回来，又停在了门口——没有进来。她抬起头问：「谁？」没有人回答。窗外的雨下得更密了，檐角的水线连成一片，把灯光割成细碎的条；他忽然想起很多年前的一个傍晚，也是这样的雨，也是这样的灯，只是那时候门口站着的人，还没有走。",
            "第一件「事」发生了，接着第二件「事」也发生了，然后第三件「事」跟着来，最后第四件「事」收尾；中间夹着一个小小的例外（没有人注意），它悄悄改变了后面所有的结局——包括那个被反复提起的「如果」。",
            "他来了。她走了。风停了。雨落了。天亮了。夜深了。门开了。灯灭了。人散了。茶凉了。话说完了。故事结束了。第一件事结束了。第二件也跟着完了。第三件拖了很久。第四件终于收尾。第五件还没开始。第六件已经没人记得了。",
            "「好。」「行。」「可以。」「知道了。」「那就这样。」「嗯。」「再见。」「保重。」他说：「『明天』？哪个明天？」她答：「『后天』。」于是他笑了。",
            "第二天早晨，他把那本旧书从书架上抽出来，吹掉封面的灰，翻到夹着书签的那一页；书签是一片干枯的叶子，叶脉已经看不清了，只剩下一个模糊的轮廓。他记得这是她给的，但记不清是哪一年。",
        )
    }

    @Test
    fun diagnose() {        val sb = StringBuilder()
        sb.appendLine("版心 ${MAX_WIDTH.toInt()}px / em ${EM.toInt()}px  ⇒ 理论 ${(MAX_WIDTH / EM).toInt()} 字/行")
        sb.appendLine()

        var totalStaticLines = 0
        var totalPreciseLines = 0
        var totalStaticBad = 0
        var totalPreciseBad = 0
        var totalCompressLines = 0
        var totalCompressPx = 0f

        PARAGRAPHS.forEachIndexed { pi, raw ->
            val text = "　　$raw"
            val words = text.map { it.toString() }
            val adv = FloatArray(words.size) { EM }

            val greedy = LineBreaker(
                Metrics(words, EM, adv, withPunct = false), MAX_WIDTH,
                foldAlways = false, hangLimitEm = 0f
            ).breakAll()

            val precise = LineBreaker(
                Metrics(words, EM, adv, withPunct = true), MAX_WIDTH,
                foldAlways = true, hangLimitEm = LineCompressor.HANG_EM
            ).breakAll()

            fun badStart(boxes: List<LineBox>, m: Metrics) = boxes.count { b ->
                m.isPostPanc(b.clusterStart) || m.isPrePanc(b.clusterStart)
            }

            val mG = Metrics(words, EM, adv, withPunct = false)
            val mP = Metrics(words, EM, adv, withPunct = true)

            val badG = badStart(greedy, mG)
            val badP = badStart(precise, mP)
            val compLines = precise.count { it.compress != null }
            val compSum = precise.sumOf { box ->
                box.compress?.sum()?.toDouble() ?: 0.0
            }.toFloat()

            totalStaticLines += greedy.size
            totalPreciseLines += precise.size
            totalStaticBad += badG
            totalPreciseBad += badP
            totalCompressLines += compLines
            totalCompressPx += compSum

            sb.appendLine("── 段 $pi (${words.size} 簇 / ${raw.length} 字) ──")
            sb.appendLine("  贪心(≈系统断行): ${greedy.size} 行, 行首标点 $badG 行")
            sb.appendLine("  精排          : ${precise.size} 行, 行首标点 $badP 行, 有压缩 $compLines 行, 压缩合计 ${compSum.toInt()}px")

            // 逐行对照：只有行数相同才逐行比
            if (greedy.size == precise.size) {
                for (i in greedy.indices) {
                    val a = greedy[i]
                    val b = precise[i]
                    val same = a.clusterStart == b.clusterStart && a.clusterEnd == b.clusterEnd
                    val mark = if (same) "  " else "≠ "
                    sb.appendLine(
                        "  ${mark}行$i 贪心[${a.clusterStart},${a.clusterEnd}) 精排[${b.clusterStart},${b.clusterEnd})" +
                            " 尾字='${text.getOrNull(b.charEnd - 1)}'"
                    )
                }
            } else {
                sb.appendLine("  ⚠ 行数不同：${greedy.size} vs ${precise.size}")
            }
            sb.appendLine()
        }

        sb.appendLine("══ 合计 ══")
        sb.appendLine("行数: 贪心 $totalStaticLines / 精排 $totalPreciseLines  (差 ${totalPreciseLines - totalStaticLines})")
        sb.appendLine("行首标点: 贪心 $totalStaticBad 行 / 精排 $totalPreciseBad 行")
        sb.appendLine("有压缩的行: $totalCompressLines / $totalPreciseLines")
        sb.appendLine("压缩总量: ${totalCompressPx.toInt()}px  ⇒ 平均每行 ${(totalCompressPx / totalPreciseLines.coerceAtLeast(1)).toInt()}px = ${"%.2f".format(totalCompressPx / totalPreciseLines.coerceAtLeast(1) / EM)}em")
        sb.appendLine("单行占比: ${"%.2f".format((totalCompressPx / totalPreciseLines.coerceAtLeast(1)) / MAX_WIDTH * 100)}% of 版心宽")

        val out = File("build/tmp/layout_diff.txt")
        out.parentFile?.mkdirs()
        out.writeText(sb.toString())
        println(sb)
    }

    /**
     * 频率统计：固定文本 × 漂移版心宽度（模拟不同字号/边距/设备），回答三个问题：
     * 1. 系统断行（贪心）到底会不会把标点丢到行首？概率多大？
     * 2. 精排的行首标点是否真的归零？
     * 3. 压缩量的量级（用户能不能看见）？
     */
    @Test
    fun statistics() {
        val sb = StringBuilder()
        var gLines = 0
        var pLines = 0
        var gBad = 0
        var pBad = 0
        var gBadPre = 0
        var pBadPre = 0
        var pTailPunct = 0
        var compLines = 0
        var compTotal = 0f
        var compMax = 0f

        val widths = (2050..2170 step 7).map { it.toFloat() }

        val samples = ArrayList<String>()

        PARAGRAPHS.forEach { raw ->
            val text = "　　$raw"
            val words = text.map { it.toString() }
            val adv = FloatArray(words.size) { EM }
            val mG = Metrics(words, EM, adv, withPunct = false)
            val mP = Metrics(words, EM, adv, withPunct = true)

            widths.forEach { w ->
                val greedy = LineBreaker(mG, w, foldAlways = false, hangLimitEm = 0f).breakAll()
                val precise = LineBreaker(mP, w, foldAlways = true, hangLimitEm = LineCompressor.HANG_EM)
                    .breakAll()

                gLines += greedy.size
                pLines += precise.size
                /* 🔴 判定必须用 mP（真实标点分类）：mG 的 isPostPanc 恒 false，拿它判会永远 0 */
                gBadPre += greedy.count { mP.isPrePanc(it.clusterStart) }
                gBad += greedy.count { mP.isPostPanc(it.clusterStart) }
                pBad += precise.count { mP.isPostPanc(it.clusterStart) }
                pBadPre += precise.count { mP.isPrePanc(it.clusterStart) }

                /* 采样：精排里"行首是闭标点"的行，带上文，判断是不是"硬塞后下一簇仍是标点" */
                precise.forEachIndexed { li, box ->
                    if (mP.isPostPanc(box.clusterStart) && samples.size < 6) {
                        val cs = box.charStart
                        val prev = if (li > 0) precise[li - 1].charEnd else 0
                        val ctx = text.substring((cs - 8).coerceAtLeast(0), (cs + 6).coerceAtMost(text.length))
                        val prevLineEnd = if (li > 0) precise[li - 1].let {
                            text.substring(it.charEnd - 1, it.charEnd)
                        } else ""
                        samples.add(
                            "  行首='${text[cs]}' 上行末='$prevLineEnd' 段内行$li 宽${w.toInt()} 上下文…$ctx…"
                        )
                    }
                }
                pTailPunct += precise.count { mP.isPostPanc(it.clusterEnd - 1) }
                precise.forEach { box ->
                    val c = box.compress?.sum() ?: 0f
                    if (c > 0.01f) {
                        compLines++
                        compTotal += c
                        if (c > compMax) compMax = c
                    }
                }
            }
        }

        sb.appendLine("固定 ${PARAGRAPHS.size} 段 × ${widths.size} 种版心宽（${widths.first().toInt()}~${widths.last().toInt()}px）")
        sb.appendLine()
        sb.appendLine("总行数      : 贪心 $gLines / 精排 $pLines  (精排少 ${gLines - pLines} 行 = ${"%.1f".format((gLines - pLines) * 100.0 / gLines)}%)")
        sb.appendLine("行首闭标点  : 贪心 $gBad 行 (${"%.1f".format(gBad * 100.0 / gLines)}%) / 精排 $pBad 行 (${"%.1f".format(pBad * 100.0 / pLines)}%)  ← 这才是禁则违规")
        sb.appendLine("行首开标点  : 贪心 $gBadPre 行 / 精排 $pBadPre 行  ← 开引号在行首不算错")
        sb.appendLine("行尾是禁首标点(精排): $pTailPunct 行 (${"%.1f".format(pTailPunct * 100.0 / pLines)}%) ← 收进生效的行")
        sb.appendLine("有压缩的行  : $compLines / $pLines (${"%.1f".format(compLines * 100.0 / pLines)}%)")
        sb.appendLine("平均压缩    : ${(compTotal / compLines.coerceAtLeast(1)).toInt()}px = ${"%.2f".format(compTotal / compLines.coerceAtLeast(1) / EM)}em")
        sb.appendLine("最大单行压缩: ${compMax.toInt()}px = ${"%.2f".format(compMax / EM)}em")
        sb.appendLine("压缩/版心   : ${"%.2f".format(compTotal / compLines.coerceAtLeast(1) / MAX_WIDTH * 100)}%")
        sb.appendLine()
        sb.appendLine("行首闭标点样本:")
        samples.forEach { sb.appendLine(it) }

        val out = File("build/tmp/layout_stats.txt")
        out.parentFile?.mkdirs()
        out.writeText(sb.toString())
        println(sb)
    }

    /**
     * 「压缩参与断行」原型实验（`preShrink = true`）。
     *
     * 对比三组，同一份度量、同一版心：
     * - 贪心（≈系统断行）
     * - 精排（现状：压缩只事后吸收）
     * - 精排+预收紧（压缩参与断行：先试装再决定断不断）
     */
    @Test
    fun shrinkExperiment() {
        var greedyLines = 0
        var normalLines = 0
        var shrinkLines = 0
        var normalBad = 0
        var shrinkBad = 0
        var normalComp = 0f
        var shrinkComp = 0f
        var normalCompLines = 0
        var shrinkCompLines = 0
        var shrinkCompMax = 0f
        var clusters = 0

        val widths = (2050..2170 step 7).map { it.toFloat() }

        PARAGRAPHS.forEach { raw ->
            val text = "　　$raw"
            val words = text.map { it.toString() }
            val adv = FloatArray(words.size) { EM }
            val mP = Metrics(words, EM, adv, withPunct = true)
            val mG = Metrics(words, EM, adv, withPunct = false)
            clusters += words.size * widths.size

            widths.forEach { w ->
                val greedy = LineBreaker(mG, w, foldAlways = false, hangLimitEm = 0f).breakAll()
                val normal = LineBreaker(mP, w, foldAlways = true).breakAll()
                val shrink = LineBreaker(mP, w, foldAlways = true, preShrink = true).breakAll()

                greedyLines += greedy.size
                normalLines += normal.size
                shrinkLines += shrink.size
                normalBad += normal.count { mP.isPostPanc(it.clusterStart) }
                shrinkBad += shrink.count { mP.isPostPanc(it.clusterStart) }
                normal.forEach { if (it.compressSum > 0f) { normalCompLines++; normalComp += it.compressSum } }
                shrink.forEach {
                    if (it.compressSum > 0f) { shrinkCompLines++; shrinkComp += it.compressSum }
                    if (it.compressSum > shrinkCompMax) shrinkCompMax = it.compressSum
                }
            }
        }

        val sb = StringBuilder()
        sb.appendLine("=== 压缩参与断行：原型实验（${PARAGRAPHS.size} 段 × ${widths.size} 版心宽）===")
        sb.appendLine()
        sb.appendLine("                 行数   行首违规  有压缩行   平均压缩/行   最大压缩")
        sb.appendLine("贪心(系统断行)   $greedyLines        -          -            -          -")
        sb.appendLine("精排(现状)       $normalLines     $normalBad      $normalCompLines        ${(normalComp / normalCompLines.coerceAtLeast(1)).toInt()}px      -")
        sb.appendLine("精排+预收紧      $shrinkLines     $shrinkBad      $shrinkCompLines        ${(shrinkComp / shrinkCompLines.coerceAtLeast(1)).toInt()}px   ${shrinkCompMax.toInt()}px")
        sb.appendLine()
        sb.appendLine("页码影响: 现状 ${"%.1f".format((greedyLines - normalLines) * 100.0 / greedyLines)}% 页数减少" +
            " → 预收紧 ${"%.1f".format((greedyLines - shrinkLines) * 100.0 / greedyLines)}% 页数减少")
        sb.appendLine("每行字数: 贪心 ${"%.2f".format(clusters.toDouble() / greedyLines)}" +
            " / 现状 ${"%.2f".format(clusters.toDouble() / normalLines)}" +
            " / 预收紧 ${"%.2f".format(clusters.toDouble() / shrinkLines)}")
        sb.appendLine("压缩强度: 现状 ${(normalComp / normalCompLines.coerceAtLeast(1)).toInt()}px/行" +
            " → 预收紧 ${(shrinkComp / shrinkCompLines.coerceAtLeast(1)).toInt()}px/行" +
            "（em=${EM.toInt()}px，即 ${"%.2f".format(shrinkComp / shrinkCompLines.coerceAtLeast(1) / EM)}字宽）")

        val out = File("build/tmp/layout_shrink.txt")
        out.parentFile?.mkdirs()
        out.writeText(sb.toString())
        println(sb)
    }
}
