package io.legado.app.ui.book.read.page.entities.column

import androidx.annotation.Keep
import io.legado.app.model.localBook.epubcss.EpubRun

/**
 * 一列（一个字）的行内样式（P4-12 / #51）。
 *
 * ## 为什么不让列直接持有 `EpubRun`
 *
 * [EpubRun] 带 `start`/`end`（段落内偏移），那是**解析层**的坐标；
 * 列是排版产物，偏移已经变成「第几个列」。留着偏移会让人误以为可以拿它去反查文本，
 * 而实际上下标口径不同（列里还有缩进列、行内图占位列）。这里只留绘制需要的六个布尔/数值。
 *
 * ## 为什么不改 `TextLine` 级的 paint
 *
 * 一行里可以同时有「加粗的引用 + 红色批注 + 上标数字」，共用一个 paint 是画不出来的。
 * 有样式的行退出快绘制（[io.legado.app.ui.book.read.page.entities.TextLine.checkFastDraw]），
 * 逐列各自染色 —— 没有样式的行（绝大多数）仍然走一次 `drawText`。
 *
 * @param sizeScale 相对**本段字号**的缩放（段内 `font-size:1.2em` ⇒ 1.2）。
 *   🔴 它已经参与断行度量（排版层按缩放后的字宽算行宽），否则会「字按原宽占位、
 *   按放大后的尺寸绘制」——相邻两字直接叠在一起。
 * @param color ARGB；null = 跟随主题正文色（夜间/护眼模式要能跟着变）
 * @param link 超链接目标（`a[href]`），null = 非链接。点击时按「外链开确认页、
 *   `#锚点` 忽略」处理，与压平路径的 `TextHtmlColumn.linkUrl` 同一套出口。
 */
@Keep
data class RunStyle(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val sizeScale: Float = 1f,
    val color: Int? = null,
    val underline: Boolean = false,
    val link: String? = null,
    /** 0 = 基线，1 = 上标，2 = 下标（与 `EpubRun.script` 同值域） */
    val script: Int = 0
) {

    /** 是否真的需要换 paint —— 全 false 的 run 不该让整行退出快绘制 */
    val isStyled: Boolean
        get() = bold || italic || underline || link != null || color != null ||
            script != 0 || kotlin.math.abs(sizeScale - 1f) > 0.001f

    /**
     * 是否**看得见**的样式（不含 [link]）。
     *
     * 🔴 链接单独算一类：`<a href="#fn1">` 在多看/浏览器里与正文同色同粗细，
     * 画法完全一样，只是可点。若把它算进 [isStyled]，全书每一处脚注锚点所在的
     * **整行**都会退出快绘制 —— 白掉性能，画出来还一模一样。
     * 所以：点击看 [link]，绘制看本属性。
     */
    val needsOwnPaint: Boolean
        get() = bold || italic || underline || color != null || script != 0 ||
            kotlin.math.abs(sizeScale - 1f) > 0.001f

    companion object {

        /**
         * 解析层 → 绘制层。
         *
         * 返回 null 表示「这段 run 没有可见样式」：`<span>` 套了一层但什么都没改的写法
         * 在真实书里极多（多看模板几乎每个词都套 span），给它们建对象只是白占内存。
         */
        fun of(run: EpubRun): RunStyle? {
            if (!run.isStyled) return null
            return RunStyle(
                bold = run.bold,
                italic = run.italic,
                sizeScale = if (run.sizeScale > 0f) run.sizeScale else 1f,
                color = run.color,
                underline = run.underline,
                link = run.link,
                script = run.script
            )
        }
    }
}
