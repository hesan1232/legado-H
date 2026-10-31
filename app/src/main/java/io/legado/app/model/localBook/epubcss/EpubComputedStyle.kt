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

/**
 * 边框的**单边**（P4-10）。
 *
 * `border-left: 2px solid gray` 这种写法在中文精排书里极常见 —— 凡人修仙传的
 * 引用段 `p.cr{border-left:…}` 就是靠一条左侧竖线表达「这是信札/题记」。
 * 旧模型只有「四边同宽」，单边声明要么被忽略（宣言里有的一侧和没有的一侧分不开），
 * 真机表现就是「那条竖线的位置空了一块」。
 */
data class EpubBorderSide(
    val widthPx: Float = 0f,
    val color: Int? = null
) {
    companion object {
        val None = EpubBorderSide()
    }
}

/**
 * 四边边框。
 *
 * [color] / [widthPx] 是**统一值**（`border: 1px solid` 展开后就是这个）；
 * [left]/[top]/[right]/[bottom] 只在作者**显式**写了某一侧时才非 null，
 * 语义是「这一侧说了算」，没写的回退到统一值。
 *
 * 🔴 为什么是「Nullable 覆盖」而不是「四个必填字段」：绝大多数元素四边一致，
 * 四份重复字段会让 `equals`/落盘/`generateFixtures` 到处出现同值拷贝，
 * 而 null 天然表达「作者没单独声明」。
 */
data class EpubBorderValue(
    val color: Int? = null,
    val widthPx: Float = 0f,
    /** 左边（P4-10）；null = 跟随 [widthPx] / [color] */
    val left: EpubBorderSide? = null,
    val top: EpubBorderSide? = null,
    val right: EpubBorderSide? = null,
    val bottom: EpubBorderSide? = null
) {
    val leftWidthPx: Float get() = left?.widthPx ?: widthPx
    val topWidthPx: Float get() = top?.widthPx ?: widthPx
    val rightWidthPx: Float get() = right?.widthPx ?: widthPx
    val bottomWidthPx: Float get() = bottom?.widthPx ?: widthPx

    val leftColor: Int? get() = left?.color ?: color
    val topColor: Int? get() = top?.color ?: color
    val rightColor: Int? get() = right?.color ?: color
    val bottomColor: Int? get() = bottom?.color ?: color

    /** 四边里有任何一条可见吗（用于「有没有边框」的短路判断） */
    val hasAnySide: Boolean
        get() = widthPx > 0f ||
            left?.widthPx ?: 0f > 0f ||
            top?.widthPx ?: 0f > 0f ||
            right?.widthPx ?: 0f > 0f ||
            bottom?.widthPx ?: 0f > 0f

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
