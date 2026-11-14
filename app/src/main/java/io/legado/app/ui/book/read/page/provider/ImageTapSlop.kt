package io.legado.app.ui.book.read.page.provider

/**
 * P4-40：行内小图（段评气泡、脚注喇叭、章末图标）的**竖直命中容差**。
 *
 * ## 为什么需要它
 *
 * 这些图标是行内元素：图列只占一个「文字宽」（44×44 的 SVG 缩成 72×72），
 * 画在 86px 高的行里，而 `TextLine.isTouch` 只认 `lineTop..lineBottom` 这 86px。
 * 手指落在气泡正下方几十像素（拇指接触面重心天生偏低）就**连行都命中不了**，
 * `click()` 返回 false ⇒ 穿透到九宫格 ⇒ 用户看到的是「点段评弹出了进度同步」。
 *
 * 10082 真机取证：6 次点同一个气泡，x 每次都准（全在图列区间内），
 * y 则全部落在行带下沿外 48~77px。
 *
 * ## 为什么不对称
 *
 * - **向下**给满一行：拇指偏低是物理事实，且气泡下面通常是段间距/空白，抢不到别的东西。
 * - **向上**只给 0.4 行：上一行的正文就在那里，放太松会把「点上一行文字」变成「点这个气泡」。
 *
 * 纯函数：所有量都是 px，不碰 Android API，便于单测。
 */
object ImageTapSlop {

    /**
     * 手指到行带的竖直距离（在带内 = 0）。
     */
    fun verticalDistance(lineTop: Float, lineBottom: Float, y: Float): Float = when {
        y < lineTop -> lineTop - y
        y > lineBottom -> y - lineBottom
        else -> 0f
    }

    /**
     * @param upFactor 向上容差 = 行高 × 该系数
     * @param downFactor 向下容差 = 行高 × 该系数（[minTargetPx] 要求更大时按目标反推）
     * @param minTargetPx 最小触摸目标（48dp 折算的 px）—— 小字号时行高只有几十像素，
     *   光按行高成比例放大还是会点不中，所以「带内 + 向下」的总高度不足它时补齐。
     *   大口径：`down = max(height × downFactor, minTargetPx − height)`
     *   （不是直接拿 [minTargetPx] 当容差 —— 那会让 86px 高的行向下多吃 144px，
     *   把下一行的正文也吞掉）。
     */
    fun accept(
        lineTop: Float,
        lineBottom: Float,
        y: Float,
        upFactor: Float,
        downFactor: Float,
        minTargetPx: Float
    ): Boolean {
        val height = lineBottom - lineTop
        if (height <= 0f) return false
        val dy = verticalDistance(lineTop, lineBottom, y)
        if (dy == 0f) return true
        return if (y < lineTop) {
            dy <= height * upFactor
        } else {
            dy <= maxOf(height * downFactor, minTargetPx - height)
        }
    }
}
