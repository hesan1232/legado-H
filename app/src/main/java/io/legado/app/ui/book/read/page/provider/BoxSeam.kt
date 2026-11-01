package io.legado.app.ui.book.read.page.provider

/**
 * 盒子背景「上下延伸多少」的纯计算（P4-16 复核抽出）。
 *
 * 抽出来的理由：这两个决策此前内联在 `TextLine.drawParagraphBox` 里，
 * 而绘制层在 JVM 单测里起不来 ⇒ 改动只能靠真机眼看。它们本身是纯算术，
 * 提出来就能钉住行为。
 *
 * ## 背景
 *
 * 一个盒子按**行**绘制（每行画自己那一段矩形），两条延伸机制并存：
 *
 * - **P4-8 `extendTop/extendBottom`**：容器盒子跨段的 padding 空隙，排版层算好挂在帧上；
 * - **P4-14 `boxGapBefore/After`**：行与行之间的实测行距，各分一半。
 *
 * 两者覆盖的是**同一段空隙**（一个从 padding 算、一个从行距算）。
 */
object BoxSeam {

    /** 相邻两行各多吃的叠缝（px）：不透明底色才加，用来压掉浮点/抗锯齿留下的发丝缝。 */
    const val OVERLAP_PX = 0.5f

    /**
     * 本行该不该加叠缝。
     *
     * 🔴 **半透明底色一律不加**：上下两行各吃 `OVERLAP_PX` ⇒ 中间有 `2 × OVERLAP_PX`
     * 被画了两遍。不透明色画两遍看不出来；半透明画两遍是一条更深 1px 的横带 ——
     * 真书里的半透明卡片并不少见：
     *
     * - 《诡秘之主》`.box { background-color: rgba(92,92,73,0.57) }`
     * - 《道诡异仙》`div.zzsm { background-color: rgba(247,250,249,0.8) }`
     * - 《全职高手》`div.v2 { background-color: rgba(...) }`
     *
     * 宁可留一条发丝缝（几乎看不见），也不要每条行界一道深色带（很明显）。
     *
     * @param backgroundColorAlpha 底色 alpha（0..255）；**null = 这一段没有底色**
     *        （可能只有背景图），按不透明处理 —— 背景图一般是实心图，
     *        发丝缝比叠印更碍眼。
     * @param opacity 盒子整体不透明度（`opacity` 属性，0..1）。
     * @param hasBorder 盒子有没有**边框**（任一边宽度 > 0）。
     *
     * 🔴 `hasBorder` 这一条是 P4-22 补的，也是「愚者途径那种卡片每行之间一道亮线」
     * 的真凶之一：半透明底色此前**一律不加叠缝**（怕叠印出深带），于是相邻两行
     * 的矩形在抗锯齿下留下一条 1px 的缝 —— 底色只有 0.8 的卡片，缝里透出的是
     * 页面背景图（深色背景上的亮斑），肉眼看就是一道亮线，比深带更扎眼。
     *
     * 有边框的卡片必须看起来是**一整块**（边框本身就是「一个整体」的视觉承诺），
     * 所以这种盒子仍然吃 `OVERLAP_PX`：重叠区只有 1px、alpha 从 0.8 叠到 0.96，
     * 在 1px 高度上几乎看不出来；而缝是每行一条、横向贯穿，非常明显。
     * 纯底色盒子（`div.zzsm` 这种没有边框的）保持不加 —— 那里叠印更容易被看出来。
     */
    fun overlapPx(backgroundColorAlpha: Int?, opacity: Float, hasBorder: Boolean = false): Float {
        val opaqueColor = (backgroundColorAlpha ?: 0xFF) >= 0xFF
        if (opaqueColor && opacity >= 1f) return OVERLAP_PX
        return if (hasBorder) OVERLAP_PX else 0f
    }

    /**
     * 🔴 **「没有邻居」用负数，不要用 0。**
     *
     * 0 是一个真实、且很常见的行距：行紧挨着（`next.lineTop == line.lineBottom`）。
     * 而 `0` 同时被拿去表示「那一侧根本没有同背景的邻居」——两种语义撞车，
     * 于是 `gap <= 0f` 这个分支**把 [seam] 整个丢掉**：
     *
     * > 偏偏「行紧挨着」是抗锯齿发丝缝最明显的场景：两个矩形精确相接，
     * > 各自的边缘在抗锯齿下都是半透明，叠出来就是一条贯穿整行的亮线
     * > —— 这正是「愚者途径那一页每一行之间还有白线」的真凶。
     * >
     * > P4-22 只修好了 `overlapPx`（让半透明+有边框的卡片也能拿到 seam），
     * > 但 seam 在这里被丢掉了 ⇒ 真机上依然每行一道线。
     *
     * 见 [io.legado.app.ui.book.read.page.entities.TextPage.adjacentGap]。
     */
    const val NO_NEIGHBOR = -1f

    /**
     * 本行向一侧延伸多少。
     *
     * 🔴 用 `maxOf` 而不是**相加**：[extend]（P4-8，从 padding 算）与
     * [gap]（P4-14，从实测行距算）指向同一段空隙，相加会让上下两行在交界处
     * 再叠一层 —— 半透明底色上又是一条深带。
     *
     * `maxOf` 的语义是「够长即可」：谁覆盖得多用谁。
     *
     * @param extend 排版层给的固定延伸（padding 折算，px）
     * @param gap 与相邻行的净空（px）；**≥ 0 表示那一侧有同背景的邻居**
     *        （0 = 紧挨着），[NO_NEIGHBOR] 表示没有邻居 —— 只有后者不吃 [seam]。
     * @param seam [overlapPx] 的结果
     */
    fun extendPx(extend: Float, gap: Float, seam: Float): Float {
        /* 只有「真没有邻居」才退回 extend：那一侧是盒子的真实边界，
         * 往外多吃 0.5px 会让上下边框/圆角整体偏出去。 */
        if (gap < 0f) return extend.coerceAtLeast(0f)
        return maxOf(extend, gap * 0.5f + seam)
    }
}
