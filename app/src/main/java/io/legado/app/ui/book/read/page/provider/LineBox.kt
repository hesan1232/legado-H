package io.legado.app.ui.book.read.page.provider

/**
 * 一行断行结果（A3）—— **不继承 `android.text.Layout`**。
 *
 * 上游（以及 A2 之前的 `ZhLayout`）把断行结果塞进 `Layout` 的三个平行数组
 * （`lineStart` 字符偏移 / `lineWidth` / `lineCompress`），再由调用方拿字符偏移
 * **重新切一遍簇**（`measureTextSplit(lineText, widthsArray, lineStart)`）。这条链路有三个坑：
 * 1. 字符偏移 → 簇下标的换算每次都要重算，§8.1.1 那个"回扫下限混用单位"的 bug 就出在这；
 * 2. 三个数组靠下标隐式对齐，压缩量数组长度和该行簇数是否一致**没有类型保证**
 *    （A2 只能靠 `takeIf { it.size == words.size }` 运行时兜）；
 * 3. `Layout` 的抽象方法里 `getLineTop/Descent/Directions` 全是假实现（返回 0/null），
 *    任何误用都是静默错位。
 *
 * [LineBox] 用**簇下标**（不是字符偏移）表达区间，压缩量与簇数在构造时就绑定成一个对象：
 * - `compress == null` ⇒ 该行零压缩（绝大多数行）
 * - `compress.size == clusterCount` 恒成立 ⇒ 消费方不必再校验
 *
 * 🔴 `charStart/charEnd` 与簇区间同时保存是刻意的：`chapterPosition`/选择/搜索要的是字符偏移，
 * 而断行与绘制只认簇；两者在构造时一次算清，避免调用方各自 prefix-sum 出偏差。
 */
internal class LineBox(
    /** 行首簇下标（含） */
    val clusterStart: Int,
    /** 行末簇下标（不含） */
    val clusterEnd: Int,
    /** 行首字符偏移（含） */
    val charStart: Int,
    /** 行末字符偏移（不含） */
    val charEnd: Int,
    /** 自然排版宽度（各簇 advance 之和，未减压缩量） */
    val naturalWidth: Float,
    /** 每簇压缩量，下标 = `cluster - clusterStart`；null = 未压缩 */
    val compress: FloatArray?,
) {
    val clusterCount: Int get() = clusterEnd - clusterStart

    val compressSum: Float get() = compress?.sum() ?: 0f

    /** 有效宽度（压缩后），绘制层真正占的横向空间 */
    val width: Float get() = naturalWidth - compressSum

    val isCompressed: Boolean get() = compress != null

    /**
     * 行中折叠（非末簇的压缩 > 0）⇒ 列距不再等距 ⇒ `fastDraw`（整行一次 drawText）必须让路。
     * 只压末簇（行尾收进）不动字形原点，不影响等距，保快路径。
     */
    val hasInnerCompress: Boolean
        get() {
            val c = compress ?: return false
            for (k in 1 until c.size) if (c[k] > 0f) return true
            return false
        }

    fun compressAt(cluster: Int): Float = compress?.getOrNull(cluster - clusterStart) ?: 0f

    override fun toString(): String =
        "LineBox[$clusterStart,$clusterEnd) chars[$charStart,$charEnd) " +
            "w=${width}/${naturalWidth} compress=${compress?.contentToString()}"
}

/**
 * 断行结果的不变式自检（A3 验收 + 后续 A5 切换时的 DEBUG tripwire）。
 *
 * 四条不变式（任一违规都会让进度漂移 / 选择错位 / 文字丢失）：
 *  1. **完整铺满**：首行从 `clusterStart` 起，末行到 `clusterEnd` 止，行间首尾相接；
 *  2. **不空行**：每行至少一簇（空行会让 `calcTextLinePosition` 的记账跳一格）；
 *  3. **宽度有界**：`width <= maxWidth + 0.5em`（0.5em = 收进 0.25 + 余量 0.25 的理论残余上限）。
 *     两种豁免都是物理极限、不是算法放水：单簇本身宽过 maxWidth（图片占位符塞不进任何一行）；
 *     行尾禁首标点被硬塞且残余 ≤ 1em（见 [stuffedTail]）；
 *  4. **压缩合法**：`compress.size == clusterCount`、每项 ≥ 0 且 ≤ 该簇 advance 的 3/4
 *     （半角标点的 advance 只有十几 px，不设限会算出负列宽）。
 *
 * 只收集违规、不抛异常：调用方决定是断言（单测）还是打日志（DEBUG 探针）。
 */
internal object LineBoxInvariants {

    /** 单簇压缩上限比例，与 [LineCompressor] 一致 */
    private const val CLUSTER_CAP_RATIO = 0.75f

    private const val EPS = 0.01f

    /**
     * 超宽的唯一合法情形：**行尾禁首标点被硬塞（CPS）**，且超出量不超过一个全角字。
     *
     * 为什么这条要放行：压缩三档是贪心吸收（有多少预算吃多少），所以"有效宽度仍超 maxWidth"
     * ⇔ 三档已经吃尽。而对 `？` `！` `）` `》` 这类**墨迹贴右缘**的标点，行尾收进量 ≈ 0
     * （`tailReclaim` 量的是 advance − 墨迹右界，这些字几乎没有右边空白），只能靠 0.25em 余量兜；
     * 硬塞一个整字（≈1em）进来必然剩 0.5em 以上 —— 这是物理极限，不是断行 bug。
     *
     * 🔴 上限锁在"一个全角字"：连续两个簇被塞进来、或压缩压根没生效，都会超这个数 ⇒ 照样报错。
     * 真解是 A4 的中西间距 + 全量折叠（把这些标点的左侧间隙也收掉），A3 不越界改观感。
     */
    private fun stuffedTail(box: LineBox, metrics: LineMetrics, residual: Float): Boolean {
        if (residual > metrics.em + EPS) return false
        return metrics.isPostPanc(box.clusterEnd - 1)
    }

    fun check(
        boxes: List<LineBox>,
        clusterStart: Int,
        clusterEnd: Int,
        maxWidth: Float,
        metrics: LineMetrics,
        out: MutableList<String> = ArrayList(),
    ): List<String> {
        if (clusterStart == clusterEnd) {
            if (boxes.isNotEmpty()) out.add("空区间却有 ${boxes.size} 行")
            return out
        }
        if (boxes.isEmpty()) {
            out.add("区间 [$clusterStart,$clusterEnd) 没有任何行")
            return out
        }
        if (boxes.first().clusterStart != clusterStart) {
            out.add("首行起点 ${boxes.first().clusterStart} != $clusterStart")
        }
        if (boxes.last().clusterEnd != clusterEnd) {
            out.add("末行终点 ${boxes.last().clusterEnd} != $clusterEnd")
        }
        boxes.forEachIndexed { i, box ->
            if (box.clusterEnd <= box.clusterStart) {
                out.add("第 $i 行为空/倒序 [${box.clusterStart},${box.clusterEnd})")
            }
            if (i > 0) {
                val prev = boxes[i - 1]
                if (box.clusterStart != prev.clusterEnd) {
                    out.add("第 $i 行接不上：prev.end=${prev.clusterEnd} cur.start=${box.clusterStart}")
                }
            }
            /* 宽度上界 */
            var sum = 0f
            var widest = 0f
            for (c in box.clusterStart until box.clusterEnd) {
                val a = metrics.advance(c)
                sum += a
                if (a > widest) widest = a
            }
            if (kotlin.math.abs(sum - box.naturalWidth) > EPS) {
                out.add("第 $i 行 naturalWidth=${box.naturalWidth} != 各簇 advance 之和 $sum")
            }
            val singleTooWide = box.clusterCount == 1 && widest > maxWidth
            val residual = box.width - maxWidth
            if (!singleTooWide && residual > 0.5f * metrics.em + EPS && !stuffedTail(box, metrics, residual)) {
                out.add(
                    "第 $i 行超宽 ${box.width} > maxWidth=$maxWidth + 0.5em=${0.5f * metrics.em} " +
                        "box=$box"
                )
            }
            /* 压缩合法性 */
            val c = box.compress
            if (c != null) {
                if (c.size != box.clusterCount) {
                    out.add("第 $i 行压缩量簇数 ${c.size} != ${box.clusterCount}")
                } else {
                    for (k in c.indices) {
                        if (c[k] < -EPS) out.add("第 $i 行第 $k 簇压缩量为负 ${c[k]}")
                        val cap = metrics.advance(box.clusterStart + k) * CLUSTER_CAP_RATIO + EPS
                        if (c[k] > cap) {
                            out.add("第 $i 行第 $k 簇压缩量 ${c[k]} 超上限 $cap")
                        }
                    }
                }
            }
            /* 字符区间一致性（选择/搜索靠它） */
            if (box.charStart != metrics.charStart(box.clusterStart)) {
                out.add("第 $i 行 charStart=${box.charStart} != ${metrics.charStart(box.clusterStart)}")
            }
            if (box.charEnd != metrics.charEnd(box.clusterEnd - 1)) {
                out.add("第 $i 行 charEnd=${box.charEnd} != ${metrics.charEnd(box.clusterEnd - 1)}")
            }
        }
        return out
    }
}
