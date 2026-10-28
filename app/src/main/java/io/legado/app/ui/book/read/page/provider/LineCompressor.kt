package io.legado.app.ui.book.read.page.provider

/**
 * 行内压缩量计算（A3 从 `ZhLayout.computeCompress` 原样提出，语义一字未改）。
 *
 * 为什么要提出来：压缩是**纯预算算术**（只依赖 [LineMetrics]），提出来之后
 * 1. A2 的 `ZhLayout` 与 A3 的 [LineBreaker] 共用同一份数学 —— 不会出现"新断行器压 0.4em、
 *    旧绘制层压 0.25em"的分叉；
 * 2. 模糊测试（JVM 单测）覆盖的就是线上跑的那份预算逻辑，而不是它的复制品。
 *
 * 三档吸收（Reeden §4.2 同构），都只改**声明宽度**，不搬墨迹位置：
 *  1. **相邻标点折叠**：行尾连续禁首标点两两之间折掉一半间隙（每对 ≤0.5em，全行 ≤1.5em），
 *     **只在真的溢出时启用** —— 全量折叠是 A4
 *  2. **行尾收进**：行尾禁首标点的右侧空白压掉（≤0.25em − gap）→ 墨迹贴齐版心右缘，每行都生效
 *  3. **余量**：还差一点时再让 ≤0.25em（声明性出血）
 *
 * 🔴 出血上限 0.25em 是硬约束：`ContentTextView.onDraw` 按 `ChapterProvider.visibleRect` 裁剪，
 * 而 visibleRect 只比版心宽 10px。超过就被切成半个字，比均缩更难看。
 *
 * 🔴 只处理"行尾是禁首标点"的行（`isPostPanc(last)`）；其余行返回 null（零压缩）。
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
     * @return 每簇压缩量（下标 = cluster - first）；null = 该行不压
     */
    fun compress(
        metrics: LineMetrics,
        first: Int,
        last: Int,
        naturalWidth: Float,
        maxWidth: Float,
    ): FloatArray? {
        if (last < first || last >= metrics.clusterCount) return null
        if (!metrics.isPostPanc(last)) return null
        val em = metrics.em
        if (em <= 0f) return null
        val result = FloatArray(last - first + 1)
        var applied = false
        var budget = naturalWidth - maxWidth

        /* 1) 相邻标点折叠：溢出时才折，从行尾往左数连续禁首标点，折掉两两之间一半间隙 */
        if (budget > 0f) {
            var runStart = last
            while (runStart - 1 >= first && metrics.isPostPanc(runStart - 1)) runStart--
            var folded = 0f
            for (j in runStart until last) {
                if (budget <= 0f || folded >= FOLD_LINE_MAX_EM * em) break
                val gap = metrics.gapBetween(j, j + 1)
                val fold = minOf(
                    gap * 0.5f,
                    FOLD_MAX_EM * em,
                    FOLD_LINE_MAX_EM * em - folded,
                    budget
                )
                if (fold <= 0f) continue
                result[j - first] += fold
                folded += fold
                budget -= fold
                applied = true
            }
        }

        /* 2) 行尾收进：最后一簇的右侧空白，墨迹贴齐版心右缘 */
        val tail = metrics.tailReclaim(last)
        if (tail > 0f) {
            result[last - first] += tail
            budget -= tail
            applied = true
        }

        /* 3) 余量：只改声明的列宽，不动墨迹 */
        if (budget > 0f) {
            val hang = minOf(budget, HANG_EM * em)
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
}
