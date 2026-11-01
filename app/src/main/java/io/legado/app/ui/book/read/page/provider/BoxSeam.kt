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
     */
    fun overlapPx(backgroundColorAlpha: Int?, opacity: Float): Float {
        val opaqueColor = (backgroundColorAlpha ?: 0xFF) >= 0xFF
        return if (opaqueColor && opacity >= 1f) OVERLAP_PX else 0f
    }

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
     * @param gap 与相邻行的净空（px）；**0 表示那一侧没有同背景的邻居**，
     *        此时只能用 [extend]。
     * @param seam [overlapPx] 的结果
     */
    fun extendPx(extend: Float, gap: Float, seam: Float): Float {
        if (gap <= 0f) return extend.coerceAtLeast(0f)
        return maxOf(extend, gap * 0.5f + seam)
    }
}
