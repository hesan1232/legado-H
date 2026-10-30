package io.legado.app.model.localBook.epubcss

/**
 * 元素的计算样式（CSS 层输出，**不含任何绘制决策**）。
 *
 * 来源：移植自 legado-Archive-main `epubcore/style/EpubComputedStyle.kt`（201 行），原样。
 *
 * 设计约束（P2 施工时必须守住）：
 * 1. 本层只把 CSS 文本变成**带单位的数值**（px 一律按 `baseTextSizePx` 折算完），
 *    不决定「这段要不要缩进」「这行怎么对齐全」—— 那是 P2-2 `ParagraphBuilder` 的事。
 * 2. [rawDeclarations] 保留全部原始声明（含 [EpubCss] 白名单里尚未消费的
 *    `duokan-bleed` / `duokan-wavyline`），P2-7 消费多看类名时不必回头改解析层。
 * 3. `text-indent` **不继承**（CSS 规定），所以 [textIndentPx] 缺省为 0 而不是父级值；
 *    其余可继承属性（`color`/`font-*`/`line-height`/`text-align`/`white-space`）
 *    在缺省时回落父级。
 */
data class EpubComputedStyle(
    val rawDeclarations: Map<String, EpubStyleValue> = emptyMap(),
    val display: EpubDisplay = EpubDisplay.Block,
    val position: EpubPosition = EpubPosition.Static,
    /**
     * `float`（P4-3）。
     *
     * 不继承（CSS 该属性不可继承），缺省 [EpubFloatSide.None]。
     * 白名单里一直有 `float`，但直到 P4-3 才真正读出值 —— 在此之前它被解析进
     * [rawDeclarations] 后无人消费，表现为「书里写了绕排，阅读器当没写」。
     */
    val floatValue: EpubFloatSide = EpubFloatSide.None,
    val width: EpubSizeValue = EpubSizeValue.Auto,
    val height: EpubSizeValue = EpubSizeValue.Auto,
    val minWidth: EpubSizeValue = EpubSizeValue.Auto,
    val maxWidth: EpubSizeValue = EpubSizeValue.Auto,
    val minHeight: EpubSizeValue = EpubSizeValue.Auto,
    val maxHeight: EpubSizeValue = EpubSizeValue.Auto,
    val margin: EpubEdgeValue = EpubEdgeValue.Zero,
    val padding: EpubEdgeValue = EpubEdgeValue.Zero,
    val border: EpubBorderValue = EpubBorderValue.None,
    val borderRadius: EpubBorderRadius = EpubBorderRadius.Zero,
    val fontFamily: String? = null,
    val fontSizePx: Float? = null,
    val fontWeight: Int? = null,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val lineHeightPx: Float? = null,
    val color: Int? = null,
    val backgroundColor: Int? = null,
    val background: EpubBackground = EpubBackground.None,
    val opacity: Float = 1f,
    val letterSpacingPx: Float = 0f,
    val wordSpacingPx: Float = 0f,
    val textTransform: EpubTextTransform = EpubTextTransform.None,
    val verticalAlign: EpubVerticalAlign = EpubVerticalAlign.Baseline,
    val textAlign: EpubTextAlign = EpubTextAlign.Start,
    val textIndentPx: Float = 0f,
    val whiteSpace: EpubWhiteSpace = EpubWhiteSpace.Normal,
    val listStyle: EpubListStyle = EpubListStyle.Default,
    val pageBreakBefore: EpubBreak = EpubBreak.Auto,
    val pageBreakAfter: EpubBreak = EpubBreak.Auto,
    val pageBreakInside: EpubBreakInside = EpubBreakInside.Auto
) {

    /** 便捷判据：需要独立成块（不参与行内混排）。P2-2 分块阶段用。 */
    val isBlockLevel: Boolean
        get() = display != EpubDisplay.Inline && display != EpubDisplay.None

    /**
     * `font-family` 的完整 fallback 链（按作者书写顺序）。
     *
     * 多看书常写 `DK-SONGTI, 方正宋三, serif`：首个是平台内置别名（本机多半没有），
     * 后面才是可用的方正字与通用族。**必须按顺序逐个尝试**，只试第一个会静默回退默认字。
     */
    val fontFamilyList: List<String>
        get() = fontFamily
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()

    /** 便捷判据：`display:none` 的子树整棵跳过。 */
    val isHidden: Boolean
        get() = display == EpubDisplay.None

    /**
     * 便捷判据：这个元素要不要绕排。
     *
     * `float` 只对**块级/行内块**之外的元素有意义 —— 但 CSS 规定 `float` 会把
     * `display:inline` 强制变成 `block`，所以这里不去判 display，只看 float 值本身。
     * `display:none` 的元素已经被 [isHidden] 挡在外面了。
     */
    val isFloating: Boolean
        get() = floatValue != EpubFloatSide.None && !isHidden

    /** 便捷判据：分页前必须换页（多看/calibre 的 `page-break-before`）。 */
    val breaksBefore: Boolean
        get() = pageBreakBefore == EpubBreak.Always
}

enum class EpubDisplay {
    None,
    Block,
    Inline,
    InlineBlock,
    Flex,
    Table,
    TableRow,
    TableCell,
    ListItem
}

enum class EpubPosition {
    Static,
    Relative,
    Absolute,
    Fixed
}

enum class EpubTextAlign {
    Start,
    Center,
    End,
    Justify
}

enum class EpubWhiteSpace {
    Normal,
    Pre,
    PreWrap
}

enum class EpubTextTransform {
    None,
    Uppercase,
    Lowercase,
    Capitalize
}

enum class EpubVerticalAlign {
    Baseline,
    Sub,
    Super,
    Top,
    Middle,
    Bottom
}

enum class EpubBreak {
    Auto,
    Always,
    Avoid
}

enum class EpubBreakInside {
    Auto,
    Avoid
}

sealed interface EpubSizeValue {
    data object Auto : EpubSizeValue
    data class Px(val value: Float) : EpubSizeValue
    data class Percent(val value: Float) : EpubSizeValue
}

data class EpubEdgeValue(
    val leftPx: Float = 0f,
    val topPx: Float = 0f,
    val rightPx: Float = 0f,
    val bottomPx: Float = 0f
) {
    val horizontalPx: Float get() = leftPx + rightPx
    val verticalPx: Float get() = topPx + bottomPx

    companion object {
        val Zero = EpubEdgeValue()
    }
}

data class EpubBorderValue(
    val color: Int? = null,
    val widthPx: Float = 0f
) {
    companion object {
        val None = EpubBorderValue()
    }
}

data class EpubBorderRadius(
    val topLeftPx: Float = 0f,
    val topRightPx: Float = 0f,
    val bottomRightPx: Float = 0f,
    val bottomLeftPx: Float = 0f
) {
    val maxPx: Float
        get() = maxOf(topLeftPx, topRightPx, bottomRightPx, bottomLeftPx)

    companion object {
        val Zero = EpubBorderRadius()
    }
}

data class EpubBackground(
    val imageHref: String? = null,
    val repeat: EpubBackgroundRepeat = EpubBackgroundRepeat.Repeat,
    val size: EpubBackgroundSize = EpubBackgroundSize.Auto,
    val position: EpubBackgroundPosition = EpubBackgroundPosition.Center
) {
    companion object {
        val None = EpubBackground()
    }
}

enum class EpubBackgroundRepeat {
    Repeat,
    NoRepeat,
    RepeatX,
    RepeatY
}

sealed interface EpubBackgroundSize {
    data object Auto : EpubBackgroundSize
    data object Cover : EpubBackgroundSize
    data object Contain : EpubBackgroundSize
    data class Explicit(
        val width: EpubSizeValue,
        val height: EpubSizeValue = EpubSizeValue.Auto
    ) : EpubBackgroundSize
}

data class EpubBackgroundPosition(
    val xPercent: Float,
    val yPercent: Float
) {
    companion object {
        val Center = EpubBackgroundPosition(0.5f, 0.5f)
    }
}

data class EpubListStyle(
    val type: EpubListStyleType = EpubListStyleType.Inherit,
    val position: EpubListStylePosition = EpubListStylePosition.Outside
) {
    companion object {
        val Default = EpubListStyle()
    }
}

enum class EpubListStyleType {
    Inherit,
    None,
    Disc,
    Circle,
    Square,
    Decimal,
    LowerAlpha,
    UpperAlpha,
    LowerRoman,
    UpperRoman
}

enum class EpubListStylePosition {
    Outside,
    Inside
}
