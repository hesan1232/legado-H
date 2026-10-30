package io.legado.app.ui.book.read.page.provider

/**
 * 行内压缩量计算（A3 从 `ZhLayout.computeCompress` 原样提出，A4 增加"全量折叠"模式）。
 *
 * 为什么独立成类：压缩是**纯预算算术**（只依赖 [LineMetrics]），
 * 1. 旧断行器 `ZhLayout` 与精排 [LineBreaker] 共用同一份数学 —— 不会出现"新断行器压 0.4em、
 *    旧绘制层压 0.25em"的分叉；
 * 2. 模糊测试（JVM 单测）覆盖的就是线上跑的那份预算逻辑，而不是它的复制品。
 *
 * 三档吸收（Reeden §4.2 同构），都只改**声明宽度**，不搬墨迹位置：
 *  1. **相邻标点折叠**：两个相邻标点之间折掉一半间隙（每对 ≤0.5em，全行 ≤1.5em）。
 *     - `foldAlways = false`（旧 `ZhLayout`）：只在**真的溢出**时折 —— A2 的保守策略，保住旧外观；
 *     - `foldAlways = true`（精排）：**每一对都折** —— A4 的规则，标点对之间永远是紧的。
 *  2. **行尾收进**：行尾禁首标点的右侧空白压掉（≤0.25em − gap）→ 墨迹贴齐版心右缘，每行都生效；
 *  3. **余量**：还差一点时再让 ≤0.25em（声明性出血）。
 *
 * 🔴 出血上限 0.25em 是硬约束：单页模式下 `ContentTextView.onDraw` 的裁剪区比版心宽 10px
 * （P4-4 起裁剪放开到整页，但**横向上界仍然是屏幕边缘**，而实际可用的视觉余量还是按
 * `visibleRect` 的 10px 算 —— 超过 10px 的出血会贴着屏幕边缘或压到页边距外面）。
 * 双页模式下右列的右缘就是屏幕中线（`visibleRect` 的 +10px 不足以覆盖），A6 直接把余量降到 0
 * （`hangLimitEm = 0`）—— 宁可少压一点，也不要让标点画进另一栏。
 *
 * 两种调用姿势（决定"零压缩"的边界）：
 * - `foldAlways = true`（精排，A4）：**行中相邻标点一律折叠**（CLREQ §3.1.7），与行尾无关；
 *   行尾收进 / 余量只在行尾确实是禁首标点时才算。
 * - `foldAlways = false`（旧 `ZhLayout`，A2）：只有"行尾被 CPS 硬塞了禁首标点"的行才动 ——
 *   其余行返回 null，保住整行等距（旧观感逐像素不变）。
 *
 * 🔴 收进/余量必须按"行尾是否为禁首标点"门禁：普通字（尤其拉丁字母）的右侧空白属于字距，
 * 压掉会让声明宽度小于墨迹宽 ⇒ 选择高亮、点击命中、两端对齐全部错位。
 */
internal object LineCompressor {

    /** 相邻标点折叠：单对上限 0.5em，全行上限 1.5em（防过度压缩） */
    const val FOLD_MAX_EM = 0.5f
    const val FOLD_LINE_MAX_EM = 1.5f

    /** 行尾"余量"：折叠 + 收进还差一点时的声明性出血上限（见类注释的裁剪约束） */
    const val HANG_EM = 0.25f

    /** 单簇压缩量护栏：不得超过它自己 advance 的 3/4（否则算出负列宽） */
    private const val CLUSTER_CAP_RATIO = 0.75f

    /**
     * @param first 行首簇下标
     * @param last 行末簇下标（含）
     * @param naturalWidth 该行各簇 advance 之和
     * @param maxWidth 版心宽度
     * @param foldAlways 全量折叠（精排）。false = 只在溢出时折（旧 `ZhLayout`，A2 行为）
     * @param hangLimitEm 余量上限（em）。双页传 0（禁用悬挂出血）
     * @return 每簇压缩量（下标 = cluster - first）；null = 该行不压
     */
    fun compress(
        metrics: LineMetrics,
        first: Int,
        last: Int,
        naturalWidth: Float,
        maxWidth: Float,
        foldAlways: Boolean = false,
        hangLimitEm: Float = HANG_EM,
    ): FloatArray? {
        if (last < first || last >= metrics.clusterCount) return null
        /* 行尾是否禁首标点：决定"收进/余量"要不要算；折叠（精排）与它无关 */
        val lastIsPost = metrics.isPostPanc(last)
        /* 旧模式（A2 保守策略）只救"行尾被硬塞了禁首标点"的行，其余行零压缩 ⇒ 保住整行等距快绘制 */
        if (!foldAlways && !lastIsPost) return null
        val em = metrics.em
        if (em <= 0f) return null
        val result = FloatArray(last - first + 1)
        var applied = false
        var budget = naturalWidth - maxWidth

        /* 1) 相邻标点折叠。两种模式共用同一套上限，只有"触发条件"不同。 */
        if (foldAlways || budget > 0f) {
            var folded = 0f
            for (j in first until last) {
                if (folded >= FOLD_LINE_MAX_EM * em) break
                if (!isFoldablePair(metrics, j, j + 1)) continue
                val gap = metrics.gapBetween(j, j + 1)
                val fold = minOf(
                    gap * 0.5f,
                    FOLD_MAX_EM * em,
                    FOLD_LINE_MAX_EM * em - folded,
                    if (foldAlways) Float.MAX_VALUE else budget
                )
                if (fold <= 0f) continue
                result[j - first] += fold
                folded += fold
                budget -= fold
                applied = true
            }
        }

        /* 2) 行尾收进：最后一簇的右侧空白，墨迹贴齐版心右缘。
           🔴 只对禁首标点生效：普通字的右侧空白是字距的一部分（拉丁字母尤甚），
           压掉会让声明宽度小于实际墨迹宽，选择高亮/点击命中跟着错位。 */
        if (lastIsPost) {
            /* 精排（foldAlways）按"墨迹贴齐"压满：末簇 advance 收到 ≈ 墨迹宽，收进量 = 右侧空白
               ⇒ 标点墨迹正好落在版心右缘（行末标点半角化）。这一步是"右缘整齐"的唯一来源：
               少压 0.45em，那一行的墨迹就比版心短 0.45em（真机 S1 的"句号后有空隙、右缘参差"）。
               旧 `ZhLayout` 保留 0.25em 保守上限 —— 那条路径要逐像素不变。 */
            val tail = if (foldAlways) metrics.tailFlush(last) else metrics.tailReclaim(last)
            if (tail > 0f) {
                result[last - first] += tail
                budget -= tail
                applied = true
            }
        }

        /* 3) 余量：只改声明的列宽，不动墨迹 */
        val hangCap = minOf(HANG_EM, hangLimitEm) * em
        if (lastIsPost && budget > 0f && hangCap > 0f) {
            val hang = minOf(budget, hangCap)
            if (hang > 0f) {
                result[last - first] += hang
                applied = true
            }
        }

        for (i in result.indices) {
            val cap = metrics.advance(first + i) * CLUSTER_CAP_RATIO
            if (result[i] > cap) result[i] = cap
        }
        return if (applied) result else null
    }

    /**
     * 这一对相邻标点能不能折叠（CLREQ §3.1.7）：**左侧是闭标点**，右侧是闭标点或开标点。
     *
     * `。」`（闭+闭）、`。」「`（闭+开）都要折；`「，`（开+闭）不折 —— 开标点的右侧空白
     * 朝向正文，折了会让引号贴住后面的字。
     */
    private fun isFoldablePair(metrics: LineMetrics, left: Int, right: Int): Boolean {
        if (!metrics.isPostPanc(left)) return false
        return metrics.isPostPanc(right) || metrics.isPrePanc(right)
    }
}
