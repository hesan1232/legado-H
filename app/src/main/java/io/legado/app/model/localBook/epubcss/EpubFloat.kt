package io.legado.app.model.localBook.epubcss

/**
 * 段落内的绕排障碍（P4-3）。
 *
 * ## 为什么这是一个独立概念
 *
 * `float` 与 P4-1 的盒子**语义不同**：盒子只改「这一段的可用宽度（常量）」，
 * 绕排改的是「**逐行**的可用宽度 + 逐行的起点」。所以它不能挂在 [EpubBox] 上，
 * 也不该塞进 [EpubParagraph.box] —— 那个字段的语义是「整段一个矩形框」。
 *
 * 两类载体共用同一个模型：
 * 1. **图片绕排**（`<img style="float:left">`、`duokan-float-left`）：宽高来自图片；
 * 2. **首字下沉**（`::first-letter{float:left;font-size:3em}`、`duokan-drop-caps-style`）：
 *    宽高来自「首字大字」与行数。
 *
 * ## 与文本的关系（🔴 守恒关键）
 *
 * 首字下沉的字符在 [EpubParagraph.text] 里**已被摘掉**，放在 [letter] 里 ——
 * 否则断行会把它当普通字符排进第一行，与左侧大字重叠成双字。
 * 「文档全文」由 [EpubParagraph.text] + 本类的 [letter] 共同表达，
 * 守恒对账与搜索偏移都必须用后者（见 [EpubParagraph.fullText]）。
 *
 * 图片绕排不动文本，只额外产出一张要画的图。
 */
data class EpubFloat(
    val side: EpubFloatSide = EpubFloatSide.Left,
    /** 图片绕排的 href（EPUB 内相对路径已绝对化）；null = 非图片 */
    val imageSrc: String? = null,
    /** 首字下沉的字符（**单个码点**）；null = 非首字下沉 */
    val letter: String? = null,
    /** 首字字号 px（0 = 与段字号相同）；决定首字宽 */
    val letterSizePx: Float = 0f,
    /** 首字占几个正文行高（1..4）；图片绕排为 0（高度由图片自身决定） */
    val letterRows: Int = 0,
    /** 障碍的固定宽度 px（作者 `width` 声明折算，0 = 由内容决定） */
    val widthPx: Float = 0f,
    /** 障碍的固定高度 px（作者 `height` 声明折算，0 = 由内容决定） */
    val heightPx: Float = 0f,
    /**
     * 障碍宽度占版心的比例（0..1，0 = 未指定）。
     *
     * 「按内容定宽」需要先量图，而量图要 IO（`ImageProvider.getImageSize`）——
     * builder 是纯同步函数，量不了。所以作者写了 `width:50%` 时优先用它，
     * 只有完全没写宽度才走「排版期量图」。
     */
    val widthPercent: Float = 0f
) {
    val isLetter: Boolean get() = !letter.isNullOrEmpty()

    /** 有没有可画的东西（图片 href 或首字字符） */
    val isDrawable: Boolean get() = !imageSrc.isNullOrEmpty() || isLetter
}

enum class EpubFloatSide {
    None,
    Left,
    Right;

    val isLeft: Boolean get() = this == Left
    val isRight: Boolean get() = this == Right
}

/**
 * 排版期解出的绕排几何（一段文字的若干行共享同一个 float 实例）。
 *
 * 坐标系与 [EpubBoxFrame] 一致：`left` / `right` 相对**版心左边缘**，
 * `top` 相对**段落第一行的顶部**，由排版层在生成首个 TextLine 时换算成屏幕坐标。
 *
 * @param rows 绕排覆盖的行数（含第 0 行）。断行时前 `rows` 行的可用宽度要扣掉 [width]。
 */
data class EpubFloatFrame(
    val float: EpubFloat,
    val side: EpubFloatSide,
    /** 障碍左边缘（相对版心左缘） */
    val left: Float,
    /** 障碍宽度 */
    val width: Float,
    /** 障碍高度（已按整行对齐） */
    val height: Float,
    /** 占几个正文行 */
    val rows: Int,
    /**
     * 首字下沉的**实际**字号（px）；0 = 非首字。
     *
     * 排版层推出来的值（`letterSizePx` 没写时由行数反推），绘制层必须用它而不是
     * 再拿 [EpubFloat.letterSizePx] —— 后者可能是 0（「占 2 行」的声明形态）。
     */
    val letterSizePx: Float = 0f
) {
    val right: Float get() = left + width
}
