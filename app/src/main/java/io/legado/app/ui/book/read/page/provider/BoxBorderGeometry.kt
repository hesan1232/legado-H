package io.legado.app.ui.book.read.page.provider

import kotlin.math.max

/**
 * 盒子边框的绘制几何：四条直线 + 四个圆角弧（P4-42）。
 *
 * ## 为什么单独抽出来
 *
 * 真机 bug 是「卡片里面是圆角，外面还挂着一小截直角边线」（《道诡异仙》的制作说明）。
 * 成因纯几何：四条边此前都按**整宽/整高**画，直线端头一路顶到角尖，之后补的 90° 圆弧
 * 是向内拐的 —— 直线的两个端点在弧的**外侧**相交，四个角各留下一个 L 形直角。
 *
 * 这类错位在截图里只有几像素，靠肉眼看代码几乎发现不了；抽成纯函数以后可以用
 * 单测把「直线端点必须落在圆角圆心」这条不变量钉死（见 `BoxBorderGeometryTest`）。
 *
 * ## 口径
 *
 * - 坐标是**盒子矩形**的边界（不是描边中线）。直线在内部按半线宽收进，弧按半线宽内缩，
 *   两者中线在端点重合 —— 否则圆角处会有半个线宽的错台。
 * - 某条边宽度为 0 时不存在，相邻边也不为它让位（没有那条边就没有弧，
 *   让出去反而在角上留一个缺口）。
         * - 圆弧只在**构成这个角的两条边都存在**时才有。
         * - 没有圆角时端点必须退回「半线宽内缩」的老位置：上/下边线不能画到盒子边界
         *   之外（描边是居中于中线的，越界的那半个线宽会盖住相邻卡片的留白）。
         */
    data class BoxBorderGeometry(
    val left: Segment?,
    val right: Segment?,
    val top: Segment?,
    val bottom: Segment?,
    val corners: List<Corner>
) {

    /** 一条描边直线（中线坐标）。 */
    data class Segment(val x1: Float, val y1: Float, val x2: Float, val y2: Float)

    /**
     * 一个圆角弧。
     *
     * @param cx/cy 圆心（= 盒子矩形角点向内 `radius`）
     * @param radius 盒子矩形的圆角半径；实际描边中线半径是 `radius - strokeWidth / 2`
     * @param startAngle 起始角度，固定扫 90°（Android 角度：0° 在 3 点方向，顺时针）
     * @param upper true = 这个角由上边收口（颜色取 `border-top-color`），
     *              false = 由下边收口
     */
    data class Corner(
        val cx: Float,
        val cy: Float,
        val radius: Float,
        val strokeWidth: Float,
        val startAngle: Float,
        val upper: Boolean
    )

    companion object {

        /**
         * @param firstLine 这一段是不是盒子的**首行**（上边框与上圆角只在首行画）
         * @param lastLine 是不是盒子的**末行**（下边框与下圆角只在末行画）
         */
        @Suppress("LongParameterList")
        fun of(
            left: Float,
            right: Float,
            top: Float,
            bottom: Float,
            leftWidth: Float,
            rightWidth: Float,
            topWidth: Float,
            bottomWidth: Float,
            rTL: Float,
            rTR: Float,
            rBL: Float,
            rBR: Float,
            firstLine: Boolean,
            lastLine: Boolean
        ): BoxBorderGeometry {
            val hasTop = topWidth > 0f && firstLine
            val hasBottom = bottomWidth > 0f && lastLine
            val hasLeft = leftWidth > 0f
            val hasRight = rightWidth > 0f
            /* 端点缩进：有圆角时到圆心（`radius`），无圆角时退回半线宽。
             * 两者取大 —— 半径 0 的直角卡片必须与 P4-42 之前画得一模一样。 */
            val tlX = max(rTL, leftWidth / 2f)
            val trX = max(rTR, rightWidth / 2f)
            val tlY = max(rTL, topWidth / 2f)
            val trY = max(rTR, topWidth / 2f)
            val blY = max(rBL, bottomWidth / 2f)
            val brY = max(rBR, bottomWidth / 2f)

            val leftSeg = if (hasLeft) {
                val x = left + leftWidth / 2f
                val y1 = top + if (hasTop) tlY else 0f
                val y2 = bottom - if (hasBottom) blY else 0f
                Segment(x, y1, x, max(y1, y2))
            } else null

            val rightSeg = if (hasRight) {
                val x = right - rightWidth / 2f
                val y1 = top + if (hasTop) trY else 0f
                val y2 = bottom - if (hasBottom) brY else 0f
                Segment(x, y1, x, max(y1, y2))
            } else null

            val topSeg = if (hasTop) {
                val y = top + topWidth / 2f
                val x1 = left + if (hasLeft) tlX else 0f
                val x2 = right - if (hasRight) trX else 0f
                Segment(x1, y, max(x1, x2), y)
            } else null

            val bottomSeg = if (hasBottom) {
                val y = bottom - bottomWidth / 2f
                val x1 = left + if (hasLeft) max(rBL, leftWidth / 2f) else 0f
                val x2 = right - if (hasRight) max(rBR, rightWidth / 2f) else 0f
                Segment(x1, y, max(x1, x2), y)
            } else null

            val corners = ArrayList<Corner>(4)
            if (firstLine) {
                /* 半径小到画不出弧（直径不超过线宽）时干脆不补 —— 补了也是个比线宽还小的碎点 */
                if (hasTop && hasLeft && rTL > 0f && rTL * 2f > max(leftWidth, topWidth)) {
                    corners += Corner(
                        cx = left + rTL,
                        cy = top + rTL,
                        radius = rTL,
                        strokeWidth = max(leftWidth, topWidth),
                        startAngle = 180f,
                        upper = true
                    )
                }
                if (hasTop && hasRight && rTR > 0f && rTR * 2f > max(rightWidth, topWidth)) {
                    corners += Corner(
                        cx = right - rTR,
                        cy = top + rTR,
                        radius = rTR,
                        strokeWidth = max(rightWidth, topWidth),
                        startAngle = 270f,
                        upper = true
                    )
                }
            }
            if (lastLine) {
                if (hasBottom && hasLeft && rBL > 0f && rBL * 2f > max(leftWidth, bottomWidth)) {
                    corners += Corner(
                        cx = left + rBL,
                        cy = bottom - rBL,
                        radius = rBL,
                        strokeWidth = max(leftWidth, bottomWidth),
                        startAngle = 90f,
                        upper = false
                    )
                }
                if (hasBottom && hasRight && rBR > 0f && rBR * 2f > max(rightWidth, bottomWidth)) {
                    corners += Corner(
                        cx = right - rBR,
                        cy = bottom - rBR,
                        radius = rBR,
                        strokeWidth = max(rightWidth, bottomWidth),
                        startAngle = 0f,
                        upper = false
                    )
                }
            }
            return BoxBorderGeometry(leftSeg, rightSeg, topSeg, bottomSeg, corners)
        }
    }
}
