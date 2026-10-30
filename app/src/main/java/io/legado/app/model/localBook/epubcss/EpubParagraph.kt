package io.legado.app.model.localBook.epubcss

/**
 * 结构化段落模型（P2-2 输出，P2-4 消费）。
 *
 * 定位：夹在「CSS 计算样式」与「精排断行」之间的一层**中间表示**。
 * - 向下：不碰 Paint、不碰行宽，纯数据结构 ⇒ 能在 JVM 单测里逐字段断言；
 * - 向上：只描述「这一段该长什么样」（缩进/对齐/段距/行内强调），
 *   不决定「这一行断在哪」（那是 `LineBreaker` 的事）。
 *
 * 🔴 **字符守恒（P0-4 前提）**：本层输出的 `text` 是**纯正文**，不含排版产物。
 * 全角缩进空格、列表圆点一律由 P2-4 在排版时拼接，**不进 [text]**。
 * 否则 `TextLine.text` 会带上不存在的字符，搜索定位与 TTS 偏移全部错位。
 */
data class EpubParagraph(
    val type: EpubParaType,
    /**
     * 纯正文（已折叠空白、已裁剪首尾）。不含缩进空格。
     *
     * 🔴 唯一的例外是 P4-5 的行内图：正文里会有一个
     * [INLINE_IMAGE_PLACEHOLDER] 字符占位（它必须是**真实字符**，否则排版层的
     * 等距列模型给不出宽度，图片无法参与断行）。对应的 href 在 [imageSrcs] 里，
     * 两者等长同序。
     *
     * 需要「给用户看的正文」时剥掉占位符 —— 见 [EpubStructuredContent.joinText]；
     * 需要「含首字下沉字符的全文」时用 [fullText]。
     */
    val text: String,
    /** 标题级别 1..6；非标题为 0 */
    val level: Int = 0,
    /** 首行缩进（em，相对本段字号）。0 = 不缩进 */
    val indentEm: Float = 0f,
    val align: EpubParaAlign = EpubParaAlign.JUSTIFY,
    /** 段前距（em，相对本段字号） */
    val spaceBeforeEm: Float = 0f,
    /** 段后距（em，相对本段字号） */
    val spaceAfterEm: Float = 0f,
    /** 本段主字号相对基准字号的缩放（h1=2.0、正文=1.0） */
    val sizeScale: Float = 1f,
    /** 段级文字色（ARGB）；null = 跟随阅读主题色。只有作者显式指定且与正文不同时才非空 */
    val color: Int? = null,
    /** 行内样式区间（相对 [text] 的 UTF-16 偏移，已升序、无重叠、无空区间） */
    val runs: List<EpubRun> = emptyList(),
    /** [EpubParaType.IMAGE] 专用：图片 href（EPUB 内相对路径已解析为绝对路径） */
    val imageSrc: String? = null,
    /** [EpubParaType.IMAGE] 专用：多看类名 → 图片块语义（P2-7） */
    val imageKind: EpubImageKind = EpubImageKind.PLAIN,
    /** [EpubParaType.IMAGE] 专用：出血边掩码（[EpubDuokanCompat.EDGE_LEFT] 等），0 = 不出血 */
    val bleedEdges: Int = 0,
    /** [EpubParaType.IMAGE] 专用：作者指定的宽度占版心比例（1..100），0 = 未指定 */
    val widthPercent: Float = 0f,
    /** 段落角色（P2-7）：图题/图注要居中、零缩进，排版层据此给额外留白 */
    val role: EpubParaRole = EpubParaRole.BODY_TEXT,
    /** 来源元素的 class 原值（P2-7 多看类名映射要用，也是「结构化是否生效」的可观测点） */
    val className: String? = null,
    /**
     * 是否是 `<br>` 造成的硬换行段。
     *
     * 语义差别只有一条：**段后不再额外加段距**（否则诗句每行都会拉开一个段间距）。
     */
    val hardBreak: Boolean = false,
    /**
     * 段落盒子（P4-1）：背景色/背景图/边框/圆角/内边距/外边距/透明度。
     *
     * null = 这一段没有可见盒子和几何影响（绝大多数正文段都是 null）。
     * 有值时排版层要为它收缩行宽、绘制层要在文字之前画底与边框。
     *
     * 🔴 垂直方向的 margin / padding **不在**这里参与几何计算 ——
     * 它们已经折进 [spaceBeforeEm] / [spaceAfterEm]，见 [EpubBox.hasGeometry]。
     */
    val box: EpubBox? = null,
    /**
     * 绕排障碍（P4-3）：图片绕排 / 首字下沉。
     *
     * 与 [box] 的分工：box 改「整段一个宽度」，floats 改「**前 N 行**各自的可用宽度与起点」。
     * 两者可以同时存在（带边框的图文混排卡片）。
     *
     * 🔴 首字下沉的字符**已经从 [text] 里摘掉**，放在 [EpubFloat.letter] 里。
     * 需要「文档全文」时用 [fullText]，不要用 [text] —— 否则搜索/守恒会少一个字。
     */
    val floats: List<EpubFloat> = emptyList(),
    /**
     * 行内图（P4-5）：本段 `text` 里每一个 [INLINE_IMAGE_PLACEHOLDER] 对应的图片 href。
     *
     * 顺序与占位符出现顺序**严格一致** —— 排版层是「遇到占位符就从队头取一个」，
     * 顺序错了会让两张图标互相换位置（且不会有任何报错）。
     *
     * 与 [EpubParaType.IMAGE] 的分工：
     * - 独立图（`<div><img></div>`、`<figure><img><figcaption>`）走 `IMAGE` 段，独占一行；
     * - **夹在文字中间**的图（`<p>文字<img>文字</p>`）走这里，占据一个字符位随文字断行。
     */
    val imageSrcs: List<String> = emptyList(),
    /**
     * 图片的点击动作（P4-6）：与「本段的图片」一一对应，顺序与 [imageSrcs] 一致。
     *
     * 🔴 对 [EpubParaType.IMAGE] 段而言它只可能有一个元素，对应 [imageSrc]；
     * 对正文段则是与 [imageSrcs] 等长同序，空串表示「这一张没有点击动作」。
     * 用空串而不是 null：保持与 [imageSrcs] 的下标对位，`getOrNull(i)` 就能用，
     * 插入 null 会让 `List<String>` 变 `List<String?>` 并传染到落盘编码。
     *
     * 目前唯一的取值是脚注（`footnote:注释文字`，见 [EpubFootnote]）；
     * 书源的行内图点击（`@js:` 之类）走的是另一条通路，这里刻意不混。
     */
    val imageClicks: List<String> = emptyList()
) {

    /** 本段被摘出来单独绘制的前置字符（目前只有首字下沉，按顺序拼接） */
    val leadingLetter: String
        get() = if (floats.isEmpty()) "" else buildString {
            floats.forEach { append(it.letter.orEmpty()) }
        }

    /**
     * 文档全文 = 摘出的首字 + 剩余正文。
     *
     * 守恒对账、字数统计、搜索偏移都必须用这个值；[text] 是**排版用文本**（不含首字）。
     */
    val fullText: String
        get() = if (floats.isEmpty()) text else leadingLetter + text

    val hasFloat: Boolean get() = floats.isNotEmpty()


    val isImage: Boolean get() = type == EpubParaType.IMAGE
    val isBlank: Boolean get() = text.isBlank() && !isImage
    val isEmptyLine: Boolean get() = type == EpubParaType.HR

    /** 标题段（需要走标题绘制路径） */
    val isHeading: Boolean get() = type == EpubParaType.HEADING

    /** 出血图（P2-7）：排版时越过页边距，按 [bleedEdges] 决定越哪几边 */
    val isBleed: Boolean get() = isImage && bleedEdges != 0

    /** 必须独占一页的图（图集单元 / 全屏页 / 出血图） */
    val needsOwnPage: Boolean
        get() = isImage && (imageKind.needsOwnPage || isBleed)

    /** 图题/图注（跟随图片，不参与正文段距） */
    val isCaption: Boolean get() = role != EpubParaRole.BODY_TEXT

    /** 本段是否含行内图（排版层据此把 `srcList` 传下去） */
    val hasInlineImage: Boolean get() = imageSrcs.isNotEmpty()

    companion object {
        /**
         * 行内图占位字符（U+88AE「袮」）。
         *
         * 排版层的「一行」是等距列模型，行内图必须有**宽度**才能参与断行 ⇒ 只能往正文里
         * 塞一个占位字符，再由 `addCharToLine` 把它换成 `ImageColumn`。
         *
         * 🔴 必须与 UI 层 `ChapterProvider.srcReplaceStr` 完全一致：压平路径用它做同一件事，
         * 而 `CharClass.CjkSpacing` 靠这个码点跳过中西文间距（给占位符加 0.25em 会让
         * 图片列宽与真实绘制宽度差出一截）。单测 `EpubInlineImageTest` 里有一条断言锁这个等式。
         *
         * 选 U+88AE 的理由是它**不存在于任何常用汉字表**，正文里几乎不可能自然出现 ——
         * 「正文里本来就有这个字」是这套方案唯一的已知假阳性。
         */
        const val INLINE_IMAGE_PLACEHOLDER = "\u88AE"

        /** 同上，字符形态（逐字符比较用，避免每次都建 String） */
        const val INLINE_IMAGE_PLACEHOLDER_CHAR = '\u88AE'
    }
}

/**
 * 图片块语义（P2-7 输出，P2-4/P2-8 排版时消费）。
 *
 * 判据来自《多看兼容机制规格与迁移映射.md》§1.1/§1.2 的类名表，**不是**随意细分：
 * 每个值都对应一种排版行为，无法在排版层由「尺寸 + 阅读器图片样式」推出来。
 */
enum class EpubImageKind {
    /** 普通插图：按阅读器的图片样式（自然尺寸 / 撑宽 / 独占页）画 */
    PLAIN,

    /** `duokan-image-single`：单图独占一页，竖直居中 */
    SINGLE,

    /** `duokan-image-gallery-cell`：图集单元，等同单图（多看侧是轮播/分页单位） */
    GALLERY_CELL,

    /** `duokan-page-fullscreen`（含 spread 变体）：整页插图，撑满版心高度 */
    FULLSCREEN,

    /** `duokan-bleed`：出血图，越过页边距画到屏幕物理边缘 */
    BLEED;

    /** 是否必须从新页开始（且之后也换页）—— 出血图与全屏页同属「版面被这一张图占掉」 */
    val needsOwnPage: Boolean
        get() = this == SINGLE || this == GALLERY_CELL || this == FULLSCREEN
}

/**
 * 段落角色（P2-7）。只区分排版层**无法**从样式推出来的三种：
 * 图题的段后距要紧跟图片（0.2em），图注的段前距要紧跟图片 —— 两者都由图片与文字的
 * 相邻关系决定，与「这是第几段」无关。
 */
enum class EpubParaRole {
    BODY_TEXT,

    /** `duokan-image-maintitle`：图**上**的标题 */
    IMAGE_MAINTITLE,

    /** `duokan-image-subtitle`：图**下**的说明 */
    IMAGE_SUBTITLE
}

/**
 * 段落类型。刻意只留 7 类 —— 分得越细，P2-4 的绘制分支越多，
 * 而多看的实际用法就这几种（正文/标题/引文/列表/原样块/图/分隔线）。
 */
enum class EpubParaType {
    /** 普通正文段（`p` / `div` / 裸文本） */
    BODY,

    /** 标题（`h1`..`h6`） */
    HEADING,

    /** 引文（`blockquote`） */
    QUOTE,

    /** 列表项（`li`） */
    LIST_ITEM,

    /** 原样块（`pre`，不折叠空白） */
    PRE,

    /** 独立图片块 */
    IMAGE,

    /** 分隔线（`hr`） */
    HR
}

enum class EpubParaAlign {
    /** 左对齐（不撑满，不两端对齐） */
    START,
    CENTER,
    /** 右对齐 */
    END,

    /** 两端对齐（中文正文默认） */
    JUSTIFY
}

/**
 * 一段内连续同一样式的字符区间。
 *
 * `start`/`end` 是 `text` 上的 UTF-16 偏移，语义与 `Spannable` 区间一致，
 * 所以 P2-4 可以直接映射成 `setSpan(start, end, ...)` 而不用再换算。
 */
data class EpubRun(
    val start: Int,
    val end: Int,
    val bold: Boolean = false,
    val italic: Boolean = false,
    /** 相对**本段字号**的缩放（段内 `font-size:1.2em` ⇒ 1.2） */
    val sizeScale: Float = 1f,
    /** ARGB；null = 跟随主题正文色 */
    val color: Int? = null,
    val underline: Boolean = false,
    /** 超链接目标（`a[href]`），null = 非链接 */
    val link: String? = null
) {

    val isStyled: Boolean
        get() = bold || italic || underline || link != null ||
            color != null || kotlin.math.abs(sizeScale - 1f) > 0.001f

    val length: Int get() = end - start
}
