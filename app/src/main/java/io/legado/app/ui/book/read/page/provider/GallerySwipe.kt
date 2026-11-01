package io.legado.app.ui.book.read.page.provider

/**
 * 图集手势的纯计算（P4-24 抽出）。
 *
 * 抽出的理由与 [BoxSeam] 一样：`GalleryPage` 依赖 `android.graphics.*`，
 * 在 JVM 单测里实例化不了，所以此前「拖动/松手」的行为只能靠真机手滑去试。
 * 而它们本质是纯算术（宽、位移、帧号三个数），提出来就能钉住。
 *
 * ## 术语
 *
 * - `dragOffset`：**当前帧的显示矩形**相对图片区左边缘的水平偏移。
 *   负值 = 当前帧被推往左（用户在往左拖 = 想看后一帧）。
 * - 第 `i` 帧的实际位置 = `(i - frame) * width + dragOffset`。
 *
 * ## 松手（`settle`）为什么必须「先切帧、再反向给位移」
 *
 * 旧实现是直接把 `dragOffset` 归零、帧号跳一格 —— 画面会在松手瞬间**瞬移**
 * 一整格，主观感受就是「不流畅」。
 *
 * 正确的做法是保持视觉连续：既然第 `frame+1` 帧此刻正显示在
 * `width + dragOffset` 处，切帧后它应该显示在 `dragOffset + width` 处 ——
 * **同一个位置**。然后把这个残留位移补间到 0，就是标准的吸附动画。
 * 本对象只负责算出「切到哪一帧」和「补间起点位移」，插值由调用方驱动。
 */
object GallerySwipe {

    /** 拖过这一比例的帧宽就换帧（跟 `GalleryPage.previewFrame` 的口径必须一致）。 */
    const val STEP_RATIO = 0.25f

    /** 可见邻帧的半径：`draw` 只画 `frame-1 .. frame+1`，预热也照这个窗口。 */
    const val WINDOW_RADIUS = 1

    /**
     * 松手后停在哪。
     *
     * @param width 图片区宽度（px）
     * @param dragOffset 当前拖动位移（负 = 往左拖）
     * @param frame 当前帧号
     * @param count 总帧数
     * @return `null` = 什么都不用做（已经停在原位）；否则 `新帧号 to 补间起点位移`。
     */
    fun settle(
        width: Float,
        dragOffset: Float,
        frame: Int,
        count: Int
    ): Pair<Int, Float>? {
        if (width <= 0f || count <= 0) return null
        val threshold = width * STEP_RATIO
        val delta = when {
            dragOffset <= -threshold -> 1
            dragOffset >= threshold -> -1
            else -> 0
        }
        val target = (frame + delta).coerceIn(0, count - 1)
        // 撞到边界时（首帧还要往左、末帧还要往右）不切帧，只把位移收回去。
        val applied = target - frame
        val from = if (applied != 0) dragOffset + applied * width else dragOffset
        if (from == 0f && applied == 0) return null
        return target to from
    }

    /**
     * 拖动中会预览的那一帧 —— 与 [settle] 同源，避免「圆点已经跳到下一帧、
     * 松手却回弹到原帧」这种两处判据漂移。
     */
    fun previewFrame(width: Float, dragOffset: Float, frame: Int, count: Int): Int {
        if (width <= 0f || count <= 0) return frame
        val threshold = width * STEP_RATIO
        return when {
            dragOffset <= -threshold -> (frame + 1).coerceAtMost(count - 1)
            dragOffset >= threshold -> (frame - 1).coerceAtLeast(0)
            else -> frame
        }
    }

    /** 往 [delta] 方向还有没有帧（边界时把手势让给翻页）。 */
    fun canStep(frame: Int, count: Int, delta: Int): Boolean {
        if (count <= 0) return false
        val next = (frame + delta).coerceIn(0, count - 1)
        return next != frame
    }

    /**
     * 需要保持「已解码」状态的帧区间。
     *
     * @param radius 默认 [WINDOW_RADIUS]：绘制只用到当前帧 ±1，多预热一帧就是白占内存。
     */
    fun window(frame: Int, count: Int, radius: Int = WINDOW_RADIUS): IntRange {
        if (count <= 0) return IntRange.EMPTY
        val r = radius.coerceAtLeast(0)
        val from = (frame - r).coerceAtLeast(0)
        val to = (frame + r).coerceAtMost(count - 1)
        if (from > to) return IntRange.EMPTY
        return from..to
    }

    /** 线性补间：调用方给非线性插值器时传入已经算好的 `progress`。 */
    fun offsetAt(from: Float, progress: Float): Float = from * (1f - progress)
}
