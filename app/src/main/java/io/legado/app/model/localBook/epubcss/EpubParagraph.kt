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
    /** 纯正文（已折叠空白、已裁剪首尾）。不含缩进空格。 */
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
    /** 来源元素的 class 原值（P2-7 多看类名映射要用，也是「结构化是否生效」的可观测点） */
    val className: String? = null,
    /**
     * 是否是 `<br>` 造成的硬换行段。
     *
     * 语义差别只有一条：**段后不再额外加段距**（否则诗句每行都会拉开一个段间距）。
     */
    val hardBreak: Boolean = false
) {

    val isImage: Boolean get() = type == EpubParaType.IMAGE
    val isBlank: Boolean get() = text.isBlank() && !isImage
    val isEmptyLine: Boolean get() = type == EpubParaType.HR

    /** 标题段（需要走标题绘制路径） */
    val isHeading: Boolean get() = type == EpubParaType.HEADING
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
