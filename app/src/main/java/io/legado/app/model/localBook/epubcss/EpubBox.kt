package io.legado.app.model.localBook.epubcss

/**
 * 段落盒子（P4-1）。
 *
 * ## 为什么需要这一层
 *
 * [EpubComputedStyle] 已经算出 41 个属性，其中 `background` / `background-color` /
 * `border` / `border-radius` / `padding` / `opacity` 属于**盒子**而不是**行**。
 * 但下游的 `TextLine` 是一串字符加行高，没有任何盒子字段 ⇒ 这些属性算出来之后
 * 无人消费，表现为「书里写了背景图/边框，阅读器完全没反应」。
 *
 * 这正是多看系书籍最容易露馅的地方：`duokan-bleed` 卷首图、`video-bg` 整页底图、
 * 引用块边框、首字下沉色块全靠盒子表达。Reeden 用自研 BoxScope 补的就是这一层
 * （其字符串池有 `boxScopeId` / `boxScopeDepthLimitExceeded` / `nested writing-mode transition`）。
 *
 * ## 与行绘制的分工
 *
 * 盒子是**段落级**的，一行只是盒子的一段。绘制时每行各自画自己覆盖到的那部分：
 * - 首行画上边框 + 上圆角，末行画下边框 + 下圆角，中间行画左右边框、直角
 * - 背景在每行的 `[boxLeft, boxRight] × [0, height]` 里画，多行拼起来就是完整矩形
 *
 * 这是用「逐行拼贴」模拟块级盒子。它画不出跨行圆角的连续弧线（首末行各自的角是
 * 独立的），也画不了 `box-shadow`。对中文书排版这些都是可接受的取舍 —— 真正需要
 * 连续弧线的场景（圆角卡片）在 EPUB 里极少。
 *
 * ## 不做什么（明确边界）
 *
 * - `float` 绕排：需要改行宽与起始 x，属 P4-3，本层只留字段不消费
 * - `box-shadow`、`outline`、`background-clip`：不进白名单
 * - `opacity` 不做真图层混合（`saveLayer` 代价高），只折进背景色/边框色的 alpha
 */
data class EpubBox(
    /** `background-color`（ARGB）；null = 未指定 */
    val backgroundColor: Int? = null,
    /** `background-image` 及配套 repeat/size/position */
    val background: EpubBackground = EpubBackground.None,
    val border: EpubBorderValue = EpubBorderValue.None,
    val borderRadius: EpubBorderRadius = EpubBorderRadius.Zero,
    /** `padding`：盒子内边距，背景与边框画在这里面 */
    val padding: EpubEdgeValue = EpubEdgeValue.Zero,
    /** `margin`：盒子外边距，行宽要扣掉两侧 */
    val margin: EpubEdgeValue = EpubEdgeValue.Zero,
    /** 0..1，[Float.NaN] 表示未指定（跟随 1.0） */
    val opacity: Float = 1f
) {

    /**
     * 有没有**可见效果**。
     *
     * 只有三种情况需要在画布上落笔：有背景色、有背景图、有边框。
     * 单独的 `border-radius` 什么也不画（没有可裁剪的底色），
     * 单独 `padding` 只影响排版不画东西。
     *
     * 🔴 用它做短路：绝大多数段落没有盒子，`TextLine.draw` 里
     * `box != null` 之外再加一道这个判断，免得每行都进绘制分支。
     */
    val isVisible: Boolean
        get() = backgroundColor != null ||
            !background.imageHref.isNullOrEmpty() ||
            border.widthPx > 0f

    /**
     * 有没有需要排版层配合的几何。
     *
     * 只有**水平**方向的 margin/padding 需要排版层配合（收缩可用行宽）；
     * 垂直方向已经由 [EpubParagraph.spaceBeforeEm] / [spaceAfterEm] 消费掉了
     * （见 `EpubParagraphBuilder` 用 `margin.topPx / paraFontSize` 算段距）。
     * 这里再算一遍垂直就是双重计入，段落间距会翻倍。
     */
    val hasGeometry: Boolean
        get() = padding.horizontalPx > 0f || margin.horizontalPx > 0f ||
            border.widthPx > 0f

    /**
     * 水平方向总共吃掉多少可用宽度（margin + padding + 边框两侧）。
     *
     * 与 [verticalInsetPx] 的不对称是刻意的，见 [hasGeometry]。
     */
    val horizontalInsetPx: Float
        get() = margin.horizontalPx + padding.horizontalPx + border.widthPx * 2f

    /**
     * 垂直方向吃掉多少高度 —— **只含 border**。
     *
     * margin 已折进段距；padding 垂直部分在 builder 里同样折进段距
     * （那里拿得到 `paraFontSize` 才能换算 em）。所以这里剩下的是纯边框宽度，
     * 它不属于「段距」而属于「盒子本身高出来的那一点」。
     */
    val verticalInsetPx: Float
        get() = border.widthPx * 2f

    companion object {
        val Empty = EpubBox()

        /**
         * 从计算样式提取盒子。没有可见效果、也没有几何影响时返回 null。
         *
         * 返回 null 而不是 [Empty] 的理由：`EpubParagraph.box` 为 null 时
         * 落盘不写 `B|` 行、绘制不进分支 —— 这两处都用「null 就是没有」做短路，
         * 造一个空对象反而要处处判断。
         */
        fun of(
            style: EpubComputedStyle,
            scale: Float = 1f,
            borderColorOf: (EpubComputedStyle) -> Int? = { it.color }
        ): EpubBox? {
            val border = style.border
            val borderVisible = border.widthPx > 0f
            /* CSS 只写 `border-width` 不写颜色时，浏览器用**文字色**画边框
             * （`border-color` 初始值就是 `currentColor`）。这里补同一条规则，
             * 否则 `border: 1px solid` 这种写法会退化成「看不出有边框」。 */
            val borderValue = if (borderVisible && border.color == null) {
                EpubBorderValue(borderColorOf(style) ?: 0xFF000000.toInt(), border.widthPx)
            } else {
                border
            }
            val background = style.background
            val hasImage = !background.imageHref.isNullOrEmpty()
            val box = EpubBox(
                backgroundColor = style.backgroundColor,
                background = if (hasImage) background else EpubBackground.None,
                border = borderValue,
                borderRadius = style.borderRadius,
                /* `em` 已经在 compute 阶段折算成 px（相对本段字号），这里只做
                 * `sizeScale` 的兜底缩放 —— 有些书 `.quote{font-size:0.9em;padding:1em}`
                 * 的 padding 是按缩放后的字号算的，builder 传进来的 scale 就是它。 */
                padding = style.padding.scaled(scale),
                margin = style.margin.scaled(scale),
                opacity = style.opacity.coerceIn(0f, 1f)
            )
            return if (box.isVisible || box.hasGeometry) box else null
        }
    }
}

/** 四边值按比例缩放（`sizeScale` 用于 `em` 单位在字号缩放后的重折算） */
internal fun EpubEdgeValue.scaled(scale: Float): EpubEdgeValue {
    if (scale == 1f || this == EpubEdgeValue.Zero) return this
    return EpubEdgeValue(
        leftPx = leftPx * scale,
        topPx = topPx * scale,
        rightPx = rightPx * scale,
        bottomPx = bottomPx * scale
    )
}

/**
 * 盒子在某一行上的绘制形态。
 *
 * 由排版层（`TextChapterLayout`）根据「这一行是盒子的第几行」生成，
 * 交给 `TextLine` 持有。**跨页/跨行共享同一个 [EpubBox] 实例**，
 * 只 [firstLine] / [lastLine] 不同 —— 这样背景图解码缓存可以按 box 实例命中。
 */
data class EpubBoxFrame(
    val box: EpubBox,
    /** 盒子相对版心左边缘的 x（已含 margin） */
    val left: Float,
    /** 盒子右边缘 x（已含 margin） */
    val right: Float,
    /** 本行是否为盒子首行（决定画上边框与上圆角） */
    val firstLine: Boolean,
    /** 本行是否为盒子末行（决定画下边框与下圆角） */
    val lastLine: Boolean,
    /**
     * 本行向上延伸的背景高度 px（P4-8）。
     *
     * 容器盒子（`div.intro-box` 这类横跨多段的块）的背景/左右边框此前**按行拼贴**，
     * 段与段之间的段距（spaceBefore/After）不在任何一行的覆盖范围内 ——
     * 真机表现就是「序列途径列表每一行背后一条白条，行间露出深色底」。
     * 排版层把「本行上方/下方到相邻段落之间的空隙」记在这里，
     * 绘制层把背景与左右边框延伸进这块空隙，拼出来的才是连续面板。
     *
     * 只有背景、左右边框延伸；上下边框/圆角仍严格按 [firstLine] / [lastLine]。
     */
    val extendTop: Float = 0f,
    /** 本行向下延伸的背景高度 px（P4-8，语义同 [extendTop]） */
    val extendBottom: Float = 0f
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
}
