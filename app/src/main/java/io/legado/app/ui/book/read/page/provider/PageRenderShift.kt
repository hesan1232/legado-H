package io.legado.app.ui.book.read.page.provider

/**
 * 整页录制器的坐标映射（P4-34）。
 *
 * ## 为什么需要它
 *
 * 页面录制（[io.legado.app.ui.book.read.page.entities.TextPage.render]）把「正文坐标」
 * 录进一张尺寸有限的图片（`Picture` / `RenderNode`），绘制时再把这张图贴回页面。
 * 中间有**两次平移**，符号很容易搞反 —— 反了不会崩，只会静默地把内容裁掉：
 * `Picture.beginRecording(w, h)` 的裁剪矩形是 `[0,w] × [0,h]`，
 * **画到负 y 或超出 h 的内容会被 Skia 直接剔除**（原版代码里那句
 * 「高度留余，避免图片过高时被截断」就是这个意思）。
 *
 * 出血图（`duokan-bleed:…top…`）与全屏图的 `lineTop` 是 `-contentTopInset`
 * —— 在正文坐标里是**负数**，正好落在裁剪矩形外面。
 *
 * ## 推导（这是唯一需要记住的三行）
 *
 * 设 `contentY` 为正文坐标，`S` = 录制侧平移量，`P` = 贴图侧平移量：
 *
 * ```
 * 图片坐标(画的时候) = contentY + S      ← 必须落在 [0, 图高] 内，否则被剔除
 * 页面坐标(贴的时候) = 图片坐标 + P
 * ⇒ contentY → contentY + S + P          ← 这必须是恒等（相对 relativeOffset），
 *                                          否则整页会整体上下漂
 * ```
 *
 * 两个约束一起解：
 *
 * - 要求「正文坐标 `-renderTop` 落到图片 `0`」（出血图顶部刚好在图内）
 *   ⇒ `-renderTop + S = 0` ⇒ **`S = +renderTop`**
 * - 要求「`contentY = 0` 落在页面 `relativeOffset`」（文案位置不变）
 *   ⇒ `S + P = relativeOffset` ⇒ **`P = relativeOffset - renderTop`**
 *
 * 🔴 P4-32 第一版把录制侧的符号写成了 `-renderTop`，于是图片坐标变成
 * `contentY - renderTop`、页面坐标再减一次 ⇒ 出血图顶部被剔掉 **两倍**
 * 页眉高度，而且整页还会上移 `2 × renderTop`。真机表现是「出血图顶部缺一大块、
 * 正文贴着页眉」。所以这两个值必须由同一处产出，别再手写符号。
 */
internal object PageRenderShift {

    /**
     * 录制侧平移量 S。
     *
     * 正的：把正文坐标**往下**推 [renderTop] 那么多，让负 y 的出血内容落进图片内。
     */
    fun recordDy(renderTop: Int): Float = renderTop.toFloat()

    /**
     * 贴图侧平移量 P。
     *
     * 负的（当 [renderTop] > 0）：图片顶上那 [renderTop] 是出血区，贴回去时要往
     * 页面顶部之外挪同样距离，正文才回到原位。
     */
    fun drawDy(renderTop: Int, relativeOffset: Float): Float = relativeOffset - renderTop

    /**
     * 录制图片应有的高度：出血区 + 正文区 + 余量。
     *
     * 少算了就把页面底部（下划线、下出血图）剔掉，多算只是浪费一点内存。
     */
    fun pictureHeight(renderTop: Int, renderHeight: Int, slackPx: Int): Int =
        renderTop + renderHeight + slackPx

    /**
     * 把正文坐标换算成最终页面坐标（仅供单测核对映射是恒等的，运行期不调用）。
     */
    fun contentToPage(contentY: Float, renderTop: Int, relativeOffset: Float): Float =
        contentY + recordDy(renderTop) + drawDy(renderTop, relativeOffset)
}
