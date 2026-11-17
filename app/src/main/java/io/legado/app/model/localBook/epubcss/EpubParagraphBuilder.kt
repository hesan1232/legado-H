package io.legado.app.model.localBook.epubcss

import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import java.util.IdentityHashMap
import java.util.Locale
import kotlin.math.abs

/**
 * DOM → [EpubParagraph] 列表（P2-2）。
 *
 * 输入是**未压平的**章节 DOM（P2-3 从 `EpubFile` 旁路取出），所以 `class`/`<style>`/
 * 嵌套结构都还在；输出是纯数据，不含任何绘制决策。
 *
 * ## 与现状（`HtmlFormatter.formatKeepImg` 压平）的三处刻意差异
 *
 * | 场景 | 现状压平 | 本层 | 为什么 |
 * |---|---|---|---|
 * | `<p>` 内的裸换行 | 变成段界（多切一段） | 折叠成空白 | 裸换行是源码缩进，不是段落边界；把 `\n` 当段界会让一段正文变两段 |
 * | `<br>` | 段界（且照常加段距） | 段界 + **不加段后距** | 诗句/地址每行都拉一个段间距会散架 |
 * | `class`/`style`/`<style>` | 全部丢弃 | 全部保留并参与计算 | 这是精排的唯一信息源 |
 *
 * 三处差异都朝「更接近多看官方渲染」的方向，且**不影响字符守恒**：[EpubParagraph.text]
 * 只含正文，缩进/项目符号由 P2-4 拼。
 *
 * ## 调用约定
 *
 * [build] 内部按文档顺序自顶向下 `compute`（继承要求如此），所以**一次一章、不要跨章复用实例**。
 */
class EpubParagraphBuilder(
    /** 正文字号（px）。`em`/`rem` 折算的锚点，也是 `sizeScale` 的分母。 */
    private val baseTextSizePx: Float,
    /** 作者没写 `text-indent` 时正文段的默认首行缩进（em）。中文惯例 2 字符。 */
    private val defaultIndentEm: Float = 2f,
    /** 作者没写 `text-align` 时的正文对齐（受阅读器「两端对齐」开关控制）。 */
    private val defaultAlign: EpubParaAlign = EpubParaAlign.JUSTIFY,
    /** 段前/段后距上限（em）。有些书 `h1{margin:3em 0}`，不设上限会整页只有一个标题。 */
    private val maxSpaceEm: Float = 3f,
    /**
     * 正文基准色，**必须与传给 [EpubStyleComputer] 的 `baseTextColor` 同一个值**。
     * 用它判断「作者是否显式指定了不同的颜色」：相同就记 null（跟随主题），
     * 否则每个段落都会钉死一个颜色，夜间模式/换主题时正文不变色。
     */
    private val baseTextColor: Int = 0xFF000000.toInt(),
    /**
     * 书籍样式的优先来源（P2-6）。
     *
     * 🔴 它在**这里**生效而不是在排版层：三态改的是「段落该长什么样」，
     * 让排版层去分辨「这个 indentEm 是书里的还是设置里的」是不可能的
     * （两者都是 `Float`）。产出的 [EpubParagraph] 已经带上了三态的结果，
     * 排版层只需要看 `spaceBefore/AfterEm` 是否为 0 决定要不要用全局段距。
     */
    private val layoutSource: EpubLayoutSource = EpubLayoutSource.BOOK,
    /**
     * 本章可用的 `@font-face` 表（P4-7）：归一后的族名 → zip 内字体文件绝对路径。
     *
     * 来自 [EpubStyleComputer.collectFontFaces]，空表表示「这本书没有内嵌字体」
     * （绝大多数网络小说），此时段落全部回退系统字体，与改造前一致。
     */
    private val fontFaces: Map<String, String> = emptyMap(),
    /**
     * 字体文件落地器：输入 zip 内路径，输出**本机可读的绝对路径**（解压到缓存目录）。
     *
     * 注入而不是在 builder 里直接读 zip/写文件：这一层是纯 JVM 单测的重点对象，
     * 一旦 import `android.*` 或 `appCtx` 就再也测不了。null = 不加载字体。
     */
    private val fontLoader: ((String) -> String?)? = null,
    /**
     * D-08：zip 内路径 → xhtml 文本。跨文件脚注（`notes.xhtml#n1`）按需读目标文件用。
     *
     * 同样注入而不是直接读 zip：这一层要保持**纯 JVM**（单测可以喂一段字符串当整个文件）。
     * null = 不解析跨文件脚注（锚点退化成「看得见、点不动」）。
     */
    private val resourceLoader: ((String) -> String?)? = null
) {

    /** 一个块级上下文：决定「这段叫什么、什么样式、class 是什么」 */
    private class BlockCtx(
        val style: EpubComputedStyle,
        val type: EpubParaType,
        val level: Int,
        val className: String?,
        /** P2-7：图题/图注角色（决定留白方向），普通正文为 [EpubParaRole.BODY_TEXT] */
        val role: EpubParaRole = EpubParaRole.BODY_TEXT,
        /** P2-7：本块（含祖先块）声明的出血边，图片块继承它 */
        val bleedEdges: Int = 0,
        /** P4-3：本块若命中 `::first-letter` / `duokan-drop-caps-style`，这里是首字下沉参数 */
        val dropCap: DropCapSpec? = null,
        /**
         * P4-9：本块声明的 `width` 百分比（0 = 没写）。
         *
         * 宽度是**相对父块**的，而图片常常只写 `width:100%` 靠父容器收口：
         * 凡人修仙传制作说明页是 `div.intor{width:35%}` 包 `img.intor{width:100%}`
         * —— 只认图片自身的 100%，那张封面缩略图会被撑满整个版心
         * （真机反馈「制作说明页面的封面图片大小不对」）。
         */
        val widthPercent: Float = 0f,
        /**
         * P4-14：`::first-line` 折出来的首行样式（绝大多数块为 null）。
         *
         * 与 [dropCap] 同一套路：在 `walk()` 里拿「本块自己的 element」算好塞进来，
         * 因为 `flush()` 只知道计算样式、不知道是哪个元素。
         */
        val firstLine: EpubFirstLineStyle? = null
    )

    /**
     * 首字下沉参数（P4-3，[BlockCtx] 内部用）。
     *
     * 只描述「多大、占几行」，**不含字符** —— 字符要等段落文本落地才知道是哪个字
     * （段首可能是引号、可能被空白折叠掉）。
     *
     * @param rows 占几个正文行（2/3 来自 `duokan-two/three-line-caps`）；0 = 由字号推算
     * @param sizePx 首字字号 px；0 = 由行数推算
     */
    private class DropCapSpec(val rows: Int, val sizePx: Float)

    /**
     * 单字符的样式快照。空白折叠会改变字符下标，所以必须**按字符**记录，
     * 不能按「进入/退出行内元素」记区间 —— 后者遇到折叠就错位。
     */
    private data class RunStyle(
        val bold: Boolean,
        val italic: Boolean,
        val fontSizePx: Float,
        val color: Int?,
        val underline: Boolean,
        val link: String?,
        /** 0 = 基线，1 = 上标（`<sup>`），2 = 下标（`<sub>`） */
        val script: Int = 0
    ) {
        fun toRun(start: Int, end: Int, paraFontSizePx: Float): EpubRun = EpubRun(
            start = start,
            end = end,
            bold = bold,
            italic = italic,
            sizeScale = if (paraFontSizePx > 0f) fontSizePx / paraFontSizePx else 1f,
            color = color,
            underline = underline,
            link = link,
            script = script
        )

        fun isStyled(paraFontSizePx: Float): Boolean =
            bold || italic || underline || link != null || color != null || script != 0 ||
                abs(fontSizePx - paraFontSizePx) > 0.01f
    }

    private val result = ArrayList<EpubParagraph>()
    private val chars = StringBuilder()
    private val charStyles = ArrayList<RunStyle?>()
    private val stack = ArrayDeque<BlockCtx>()

    /**
     * 待挂到下一段落的绕排障碍（P4-3）。
     *
     * `float` 在 CSS 里**不产生段落边界**：`<p>文字<img style="float:left">更多文字</p>`
     * 仍然是一段。所以遇到浮动图片时不能 `flush()`，只能记下来，等这段真正落地时
     * 挂到 [EpubParagraph.floats] 上。
     */
    private val pendingFloats = ArrayList<EpubFloat>()

    /**
     * 当前正在累积的段落里，行内图的 href（P4-5），顺序 = 占位符出现顺序。
     *
     * 与 [chars] 同步：往 `chars` 塞一个 [EpubParagraph.INLINE_IMAGE_PLACEHOLDER]，
     * 这里就 `add` 一个 src。[flush] 时整体交给段落并清空。
     */
    private val inlineImages = ArrayList<String>()

    /**
     * 与 [inlineImages] **等长同序**的点击动作（P4-6），空串表示无动作。
     *
     * 🔴 必须成对维护：`inlineImages` 加一个就这里加一个，清一个就这里清一个。
     * 只清一边会让下一段的第一个占位符取到上一段的 click —— 点了会弹出**别的**脚注。
     */
    private val inlineImageClicks = ArrayList<String>()

    /** 本章「脚注内容 id → 注释文字」表（P4-6）；空 Map = 本章没有脚注 */
    private var footnoteTexts: Map<String, String> = emptyMap()

    /** D-08：脚注解析器（本章 + 跨文件）。[build] 里按当前 baseHref 重建 */
    private var footnoteResolver: EpubFootnoteResolver =
        EpubFootnoteResolver(null, "")

    /** 全书 `::first-letter` 规则（[EpubStyleComputer.matchRules] 会跳过它们，这里单独用） */
    private var firstLetterRules: List<EpubCss.Rule> = emptyList()
    /** P4-14：`::first-line` 规则（同样被 `matchRules` 跳过，这里单独消费） */
    private var firstLineRules: List<EpubCss.Rule> = emptyList()

    private lateinit var computer: EpubStyleComputer
    private lateinit var matched: IdentityHashMap<Element, MutableList<EpubCss.Rule>>
    private lateinit var baseHref: String
    private lateinit var rootStyle: EpubComputedStyle

    /** 本章根元素（`<body>`）。用来排除「body 背景被下放成容器盒子」，见 [walk]。 */
    private lateinit var rootElement: Element

    /**
     * 正在走表格单元格（P4-7d）。
     *
     * 为 true 时 [flush] 变成空操作：一行表格的多个单元格要被**拼成同一个段落**，
     * 中间任何 `flush()`（`<td>` 自己是块级、单元格里的 `<p>` 也是块级）都会把
     * 一行拆成好几段，真机表现就是「序列9：」「占卜家」各占一行、表格彻底散架。
     */
    private var inTableCell = false

    /**
     * 本书是否声明了竖排（`writing-mode: vertical-*` / `-epub-writing-mode`）。
     *
     * 🔴 竖排**排不出来**（版心、断行、绘制全按横排写的），只能横排显示并提示用户一次。
     * 检测放在规则表而不是逐元素计算样式上：`writing-mode` 不在可继承表里
     * （[EpubStyleComputer.inheritableProperties]），只看单个元素会漏掉写在 `html`/`body`
     * 选择器上的情况；而「样式表里出现过 vertical」对判断「这本书是竖排书」已经够用。
     */
    var verticalWriting: Boolean = false
        private set

    fun build(
        root: Element,
        computer: EpubStyleComputer,
        baseHref: String
    ): List<EpubParagraph> {
        this.computer = computer
        this.baseHref = baseHref
        result.clear()
        chars.setLength(0)
        charStyles.clear()
        stack.clear()
        pendingFloats.clear()
        inlineImages.clear()
        inlineImageClicks.clear()
        /* P4-6：脚注内容表必须先于 walk 建好 —— 锚点（`<a href="#id">`）在读到时
         * 就要能立刻查出注释文字，而内容列表通常在章尾，walk 到那里时正文早已排完。 */
        footnoteTexts = EpubFootnote.collectTexts(root)
        /* D-08：跨文件锚点（`notes.xhtml#n1`）按需解析 —— 本章查不到时读目标文件。 */
        footnoteResolver = EpubFootnoteResolver(resourceLoader, baseHref)
        /* P4-10：摘掉章尾脚注正文（多看语义）。**必须在 collectTexts 之后**：
         * 反了会让锚点查不到注释文字，点击弹出空白 —— 不崩不报错，只是「点了没反应」。 */
        EpubFootnote.stripContent(root)

        val rules = computer.collectRules(root, baseHref)
        firstLetterRules = rules.filter { it.firstLetter }
        firstLineRules = rules.filter { it.firstLine }
        verticalWriting = rules.any { rule ->
            rule.declarations.any { d ->
                d.name.endsWith("writing-mode") && d.value.trim().startsWith("vertical", true)
            }
        }
        matched = computer.matchRules(root, rules)
        // 根样式：不继承任何外部样式，字号锚在 baseTextSizePx
        val parentStyle = EpubComputedStyle(fontSizePx = baseTextSizePx)
        rootStyle = computer.compute(root, parentStyle, rulesOf(root), baseHref)
        rootElement = root
        if (!rootStyle.isHidden) {
            // 链接靠参数下传而非栈：`<a><span>x</span></a>` 的 span 上没有 href
            walk(root, parentStyle, null)
        }
        flush()
        /* 到这里还有没被任何段落领走的浮动图 ⇒ 本章在浮动图之后**再没有正文**了。
         * 此时它确实没有绕排对象，退化成普通图片段（图必须显示，丢图比不绕排严重得多）。
         * 位置也正好：它后面本来就没有内容。 */
        flushFloatsAsImage()
        /* P4-7c：页面背景是**章节级**产物，由 [pageBackground] 单独带出，不再挂在首段上。
         * `rootStyle` 就是 `<body>` 的计算样式 —— 多看系制书的整页底图/底色全在这里。
         *
         * 🔴 挂在首段上的写法在**空章**上必然失败：道诡异仙的「内容简介」「第壹卷」
         * 只有 `<h1 style="display:none">` + `<p>&nbsp;</p>`，段落数为 0，
         * 没有首段可挂 ⇒ 背景丢失 ⇒ 用户看到白页。而这类「整页就一张底图」的章节
         * 恰恰是最依赖背景的。
         *
         * P4-8：`<body bgcolor="#CC9966">` 这种 **HTML 属性**写法不进 CSS 计算样式
         * （诡秘之主的简介页就是它），只读计算样式会漏 —— 把根元素一并交给
         * [EpubPageBackground.of]，属性作为 CSS 之后的兜底。 */
        pageBackground = EpubPageBackground.of(rootStyle, rootElement, baseHref)
        return result
    }

    /**
     * 本章的页面级背景（`<body>` 的背景色 / 背景图），[build] 之后可读。
     *
     * 与返回的段落列表**平级**：整章一层，不随段落走。
     */
    var pageBackground: EpubPageBackground? = null
        private set

    private fun rulesOf(element: Element): List<EpubCss.Rule> = matched[element] ?: emptyList()

    /** `font-family` 原值 → 已落地的字体文件路径（null = 用系统默认）。按段缓存，避免每段重扫列表。 */
    private val fontPathCache = HashMap<String, String?>()

    /**
     * 本段该用哪个内嵌字体（P4-7）。
     *
     * 按 `font-family` 的**列表顺序**找第一个能在 [fontFaces] 里命中的族名 ——
     * 这正是 CSS 的字体回退语义：`font-family:"zdy7","宋体",serif` 里
     * 只有 `zdy7` 是书里带的，命中它；它不存在就继续往下找，最后回退系统字体。
     *
     * 🔴 结果按**原始 `font-family` 串**缓存：一本书里上千段落往往只有三五种字体声明，
     * 每段都重新 split + 归一化 + 查表是白费；而 `fontLoader` 涉及解压与写文件，
     * 更不能每段都调一次。
     */
    private fun resolveFontPath(style: EpubComputedStyle): String? {
        if (fontFaces.isEmpty() || fontLoader == null) return null
        val raw = style.fontFamily ?: return null
        if (fontPathCache.containsKey(raw)) return fontPathCache[raw]
        val path = style.fontFamilyList.asSequence()
            .map { EpubCss.normalizeFontFamily(it) }
            .mapNotNull { fontFaces[it] }
            .firstOrNull()
            ?.let { href -> runCatching { fontLoader?.invoke(href) }.getOrNull() }
        fontPathCache[raw] = path
        return path
    }

    /**
     * 图集容器的 `margin-top` 折成 em（P4-33，见图集段构造处的注释）。
     *
     * `style.margin.topPx` 已经是「按 baseTextSizePx 把 em/rem/pt 折好的像素」，
     * 这里反算回 em 存进 [EpubParagraph.spaceBeforeEm]，运行期再乘当前字号 ——
     * 读者改字号时图集顶距跟着缩放，而不是永远停在解析那一刻的 8 行。
     *
     * 只认 `margin-top`：`.gallery-pic{margin:8em 0 .5em}` 的下边距写在
     * `margin-bottom`，图集画完就换页，那 0.5em 落在页面之外，不必消费。
     */
    private fun gallerySpaceBeforeEm(style: EpubComputedStyle): Float {
        val top = style.margin.topPx
        if (top <= 0f || baseTextSizePx <= 0f) return 0f
        return top / baseTextSizePx
    }

    private fun walk(element: Element, parentStyle: EpubComputedStyle, link: String?) {
        val style = computer.compute(element, parentStyle, rulesOf(element), baseHref)
        if (style.isHidden) return

        val tag = element.normalName()
        /* P4-11：图集与音视频是**块级语义**，必须在普通标签分派之前拦下来 ——
         * 否则图集会被拆成「图片段 + 图题段」逐帧排成长卷（23 帧 = 23 屏），
         * 播放控件则整段消失（`<audio>` 落到「未知标签 ⇒ 递归子节点」，
         * 子节点只有 `<source>`，没有任何正文可收）。
         *
         * 两者都**不递归子节点**：图题/图注已经搬进 [EpubGalleryFrame]，
         * 再往下走会把它们当成正文追加一遍。 */
        EpubGalleryParser.of(element, baseHref)?.let { gallery ->
            flush()
            result += EpubParagraph(
                type = EpubParaType.GALLERY,
                text = "",
                align = EpubParaAlign.CENTER,
                /* P4-33：图集容器自己的 `margin-top` 要留下来。
                 *
                 * `.duokan-image-gallery{gallery-pic; margin:8em 0 .5em}` —— 这段边距写在
                 * **容器**上，而容器本身不产段（图集整块被收成一个段落），于是 8em 无处安放：
                 * 图集强制从新页开始，`imageTop` 只有固定的 `0.2 行` ⇒ 真机上图集紧贴页眉、
                 * 与上文（上一页末行）之间完全没有间隔（未做项 #4）。
                 *
                 * 折成 **em** 而不是 px：解析期的 px 是按当时的 `baseTextSizePx` 算的，
                 * 读者改字号后要等比缩放，只有 em 能做到（同 [EpubParagraph.spaceBeforeEm]
                 * 的口径）。图集段不进 [flush] 的段距夹持，所以 8em 不会被压成 1em。 */
                spaceBeforeEm = gallerySpaceBeforeEm(style),
                gallery = gallery,
                className = element.className().ifBlank { null }
            )
            return
        }
        EpubMediaParser.of(element, baseHref)?.let { media ->
            flush()
            result += EpubParagraph(
                type = EpubParaType.MEDIA,
                text = "",
                align = EpubParaAlign.CENTER,
                spaceBeforeEm = 0.3f,
                spaceAfterEm = 0.3f,
                media = media,
                className = element.className().ifBlank { null }
            )
            return
        }
        when (tag) {
            // 这些标签里的东西不是正文，且 `getBody` 只删了 script/style，保险起见再挡一次
            "script", "style", "title", "head", "link", "meta" -> return
            "br" -> {
                // 硬换行：结束当前段，且该段不追加段后距
                flush(hardBreak = true)
                return
            }
            "img" -> {
                /* P4-7 兜底：SVG 里的图。jsoup 的 HTML 解析器把 `<image>` 改名成 `<img>`
                 * 之后，如果 `<svg>` 层被拆开（或解析器没保留 svg 元素），这里就是唯一入口。
                 * 判据只看「祖先里有 svg」—— 正文里的普通插图不会有这个祖先。 */
                if (element.parents().any { it.normalName() == "svg" }) {
                    val href = svgImageHref(element) ?: element.attr("src").trim()
                    if (href.isNotEmpty()) {
                        flush()
                        addImage(
                            element, style, null,
                            srcOverride = href,
                            kindOverride = EpubImageKind.FULLSCREEN
                        )
                    }
                    return
                }
                /* P4-6：脚注锚点。`<a class="duokan-footnote" href="#id"><img note.png></a>`
                 * 读到 img 时 `link` 就是那个 `#id`，本章表里能查到内容才算脚注。
                 * D-08：本章查不到时，解析器还会去 `link` 指向的**另一个文件**里找
                 * （`notes.xhtml#n1`）—— 查不到为止，行为与改造前一致。 */
                val footnote = footnoteResolver.resolve(link, footnoteTexts)
                /* P4-3：浮动图片**不打断段落**。它是一段文字旁边的障碍物，
                 * 归属「正在累积的这一段」（若此刻没有累积文本，就顺延到下一段）。 */
                if (style.isFloating) {
                    floatOfImage(element, style)?.let { pendingFloats += it }
                    return
                }
                /* P4-5：**行内图**同理不打断段落，而是占一个字符位随文字断行。
                 * 判据见 [isInlineImage]：前后任一侧有正文 ⇒ 行内；孤立成块 ⇒ 走 IMAGE 段。 */
                /* 🔴 脚注锚点**强制**走行内：它是「句末的一个上标标记」，不能因为
                 * 恰好位于段尾（`<p>正文<a href="#fn"><img note.png></a></p>`）
                 * 就被 [isInlineImage] 判成独立块 —— 那会让一个 16px 的小喇叭
                 * 独占一整行并带 0.3em 上下留白。 */
                if (footnote != null || isInlineImage(element, style)) {
                    addInlineImage(element, style, link, footnote)
                    return
                }
                flush()
                addImage(element, style, footnote)
                return
            }
            "hr" -> {
                flush()
                result += EpubParagraph(
                    type = EpubParaType.HR,
                    text = "",
                    spaceBeforeEm = 0.8f,
                    spaceAfterEm = 0.8f,
                    className = element.className().ifBlank { null }
                )
                return
            }
            /* P4-7d：表格。**一行 = 一个段落**。
             *
             * 原来的走法把 `td` 当普通块：`<td>序列9：</td><td>占卜家</td>` 变成两段，
             * 整张表竖着排下来（真机上「序列途径」页就是这样散掉的）。阅读器的排版层
             * 只有「行 → 字符列」，没有列模型，所以这里用「补全角空格对齐列」还原表格观感：
             * 先扫一遍每列的最大字数，再逐格补空格。CJK 里 1 个全角空格 = 1 个字宽，
             * 对齐结果与多看一致；西文列会有半字宽误差，可接受。
             *
             * 不处理：`colspan`/`rowspan`、单元格边框。 */
            "table" -> {
                if (inTableCell) return // 嵌套表格按普通块走，避免递归把行拼错
                flush()
                val tableBox = EpubBox.of(
                    style,
                    widthPercent = boxWidthPercent(style),
                    baseTextSizePx = baseTextSizePx
                )
                    ?.takeIf { it.isVisible }
                val start = result.size
                stack.addLast(
                    BlockCtx(
                        style = style,
                        type = EpubParaType.BODY,
                        level = 0,
                        className = element.className().ifBlank { null },
                        widthPercent = EpubDuokanCompat.widthPercentOf(style)
                    )
                )
                walkTable(element, style)
                stack.removeLast()
                flush()
                if (tableBox != null) {
                    applyContainerBox(start, result.size, tableBox)
                }
                return
            }
            /* P4-7：**SVG 内嵌图片**。多看/掌上书苑的封面页几乎都是这种写法：
             *
             * ```
             * <div><svg width="100%" height="100%" viewBox="0 0 600 806">
             *   <image width="600" height="806" xlink:href="../Images/cover.jpg"/>
             * </svg></div>
             * ```
             *
             * 旧实现只认 `<img>`，`<svg>` 落到「未知标签」分支按块级元素递归 ——
             * 里面的 `<image>` 又不是 `img`，于是整页**一个段落都没有**。
             * 真机上看到的就是「封面页一片空白，怎么也不是全屏图」。
             *
             * 处理方式：整棵 `<svg>` 当一个全屏图段产出，**不递归子节点**
             * （svg 里除了 image 只有绘制指令，没有正文可收）。
             * 顺带覆盖独立的 `<image>`（非 svg 包裹的少数写法）。 */
            "svg", "image" -> {
                val href = svgImageHref(element)
                if (href != null) {
                    flush()
                    addImage(
                        element, style, null,
                        srcOverride = href,
                        kindOverride = EpubImageKind.FULLSCREEN
                    )
                }
                return
            }
        }

        val childLink = when {
            tag == "a" && element.hasAttr("href") -> {
                val href = element.attr("href").trim()
                /* D-08：**文字锚点**（`<sup><a href="#fn1">[1]</a></sup>`）没有
                 * `imageClicks` 那条通道，把注释文字直接编进 link（`footnote:` 前缀），
                 * 由 `TextColumn` 的点击分支弹窗。图片锚点不受影响：
                 * `EpubFootnoteResolver.resolve` 认得这个前缀并还原文字，
                 * 仍然走 `inlineImageClicks`（两条路互不覆盖）。 */
                val footnote = footnoteResolver.resolve(href, footnoteTexts)
                when {
                    footnote != null -> EpubFootnote.clickOf(footnote)
                    else -> href.ifBlank { link }
                }
            }
            else -> link
        }

        val isBlock = isBlockElement(element, style)
        /* P4-3：**浮动容器**（`.duokan-float-left{float:left}` 包一个 `<img>`）。
         *
         * 多看的绕排模板几乎都是这种写法：float 声明在容器上，图在里面。
         * 只在 `<img>` 上判 float 会漏掉它们，表现为「class 在、css 也在，就是不绕排」。
         *
         * 只在「容器里只有一个 img 且没有正文」时才吃掉整棵子树 —— 容器里还有文字时
         * 按普通块处理（宁可少绕排一次，也不能把文字吞了）。
         */
        if (isBlock && style.isFloating) {
            val onlyImage = floatContainerImage(element)
            if (onlyImage != null) {
                floatOfImage(onlyImage, style)?.let { pendingFloats += it }
                return
            }
        }
        /* P4-7：本块（若是块级）覆盖的段落区间与它的可见盒子。非块级时保持 -1/null。 */
        var containerStart = -1
        var containerBox: EpubBox? = null
        /* P4-52：本块开始时的段落数。块结束时若一个段落都没产出、而块自己带着
         * 可见盒子，就说明这是一条「只有边框、没有文字」的元素（见 [emitEmptyBoxParagraph]）。 */
        var blockStart = -1
        if (isBlock) {
            // 父块里已经累积的文本先落地（它属于父块的样式）
            flush()
            blockStart = result.size
            /* P4-7：容器的可见盒子（背景色/背景图/边框/圆角）先记下位置，
             * 等子树走完再回填到它覆盖的段落上（见 [applyContainerBox]）。
             *
             * 必须是**局部变量**：walk 是递归的，内层 div 退出时不能把外层的
             * 起始下标改掉（那会让外层盒子只覆盖到最后一小段）。
             *
             * 🔴 **根元素（`<body>`）不算容器**：它的背景是整页的（[EpubPageBackground]），
             * 一旦也下放到每段，`background-size:cover` 会被按「每段的宽高」重复缩放，
             * 表现为正文每一段下面都糊着一张底图 —— 比不画还糟。 */
            if (element !== rootElement) {
                containerStart = result.size
                containerBox = EpubBox.of(
                    style,
                    widthPercent = boxWidthPercent(style),
                    baseTextSizePx = baseTextSizePx
                )
                    ?.takeIf { it.isVisible }
            }
            stack.addLast(
                BlockCtx(
                    style = style,
                    type = typeOf(tag),
                    level = levelOf(tag),
                    className = element.className().ifBlank { null },
                    role = EpubDuokanCompat.paraRoleOf(element.className()),
                    /* 出血声明写在**容器**上（`.intro-pic{duokan-bleed:…}`），
                     * 继承给它的子块与里面的 `<img>`；内层容器可覆盖外层。 */
                    bleedEdges = EpubDuokanCompat.bleedEdgesOfStyles(style)
                        .takeIf { it != 0 }
                        ?: (stack.lastOrNull()?.bleedEdges ?: 0),
                    /* P4-3：首字下沉只认「本块自己被选中」的规则，
                     * 不从父块继承 —— `body::first-letter` 这种写法在 EPUB 里不存在，
                     * 而继承会让整本书每一段都长一个大字。 */
                    dropCap = dropCapOf(element, style),
                    /* P4-14：与 dropCap 同理只认本块命中的规则（`body::first-line`
                     * 会让每一段首行都变样，那不是作者要的）。 */
                    firstLine = firstLineStyleOf(element, style),
                    widthPercent = EpubDuokanCompat.widthPercentOf(style)
                )
            )
        }
        for (child in element.childNodes()) {
            when (child) {
                is TextNode -> appendText(child.text(), style, childLink)
                is Element -> walk(child, style, childLink)
                else -> Unit
            }
        }
        if (isBlock) {
            flush()
            stack.removeLast()
            /* P4-52：空块但自带可见盒子 ⇒ 它是一条分隔线（`<p class="fg"></p>`）。
             * 必须在 [applyContainerBox] **之前**产出：那一步会把容器的
             * margin/border/padding 折进子盒子的水平 margin（`p.fg` 的线要落在
             * 卡片内容区里，不能顶到版心边）。 */
            if (containerBox != null && result.size == blockStart) {
                emitEmptyBoxParagraph(element, style, containerBox!!)
            }
            if (containerBox != null) {
                applyContainerBox(containerStart, result.size, containerBox!!)
            }
        }
    }

    /**
     * P4-52：空元素但**自带可见盒子**的段落（`<p class="fg"></p>`）。
     *
     * ## 为什么要为「空」产段
     *
     * 多看制书的版权页/制作说明页用空段落画分隔线：
     *
     * ```html
     * <p class="fg"></p>   <!-- .fg{border-top:1px solid #000; margin:1em 0 .5em auto} -->
     * ```
     *
     * 这类元素的**全部视觉内容就是它自己的边框** —— 没有文字。而 [flush] 遇到
     * 空文本一律丢弃（那是必须的：源码缩进 `</div>\n<p>` 之间会冒出无数空白段），
     * 于是这条分隔线从来没被画出来过（用户真机反馈「版权声明上下两条线一直不显示」）。
     *
     * ## 判据
     *
     * 只认「块内**一个段落都没产出**」+ 「本块自己有可见盒子」：
     * - 有子块时由子块自己产段，父块不掺和（否则 `div.zzsm` 这种卡片会在每段前
     *   多出几条空行）；
     * - 盒子不可见（只有 margin/padding）时也不产 —— 那就是普通的空段落。
     *
     * ## 间距口径
     *
     * 这里的 `spaceBefore/AfterEm` **不看** [layoutSource] 的「使用书籍段落间距」：
     * 它不是段落间距，是盒子几何 —— 是这条线唯一的高度来源。若被清成 0，
     * 线上下的留白（`margin:1em 0 .5em`）就整块消失，几个元素的线会挤在一起。
     */
    private fun emitEmptyBoxParagraph(
        element: Element,
        style: EpubComputedStyle,
        box: EpubBox
    ) {
        val fontPx = style.fontSizePx ?: baseTextSizePx
        if (fontPx <= 0f) return
        result += EpubParagraph(
            type = typeOf(element.normalName()),
            text = "",
            align = alignOf(style),
            spaceBeforeEm = ((style.margin.topPx + style.padding.topPx) / fontPx)
                .coerceIn(0f, maxSpaceEm),
            spaceAfterEm = ((style.margin.bottomPx + style.padding.bottomPx) / fontPx)
                .coerceIn(0f, maxSpaceEm),
            box = box,
            className = element.className().ifBlank { null }
        )
    }

    /**
     * 表格 → 若干「一行一段」的段落（P4-7d）。
     *
     * 三步：收集行与格 → 算每列最大字数 → 逐格走 DOM 并补全角空格对齐。
     *
     * 🔴 用 `cell.text().length` 估列宽，而不是走一遍 DOM 数可见字符：表格里出现
     * 行内图/注音的情况极少，而「先走一遍再走一遍」会让 `compute` 调用次数翻倍
     * （一章上千节点时这是可见的开销）。空格补齐只是观感修正，差一两个字符无妨。
     */
    /**
     * 表格 → 若干「一行一段」的段落，**带列模型**（P4-10）。
     *
     * 三步：
     * 1. 逐行走一遍 DOM，把每个 `<td>/<th>` 渲染成 [EpubTableCell]（文本 + 行内样式 + 宽度）；
     * 2. 按列取「指定宽度 vs 内容估宽」的最大值，得到每列的最终宽度；
     * 3. 把一行的各格文本顺序拼成一个段落（**不插任何填充字符**）。
     *
     * ## 为什么不再补全角空格（P4-7d 的旧方案）
     *
     * 补的空格会进 `EpubParagraph.text`，于是字数统计、搜索高亮、TTS 偏移
     * 全部多出几个正文里不存在的字符 —— 违反字符守恒。而「下一列从哪个 x 开始」
     * 是排版坐标，本来就该由排版层回答。
     *
     * ## 单元格重入
     *
     * [renderCell] 借用 builder 自己的累积缓冲（`chars` / `charStyles`），
     * 走完一个 `<td>` 再把这段承载能力原样回滚 —— 这样表里的 `<b>`/`<a>`/`<br>`
     * 与正文走完全同一条样式链路，不需要另写一份行内遍历。
     *
     * 不处理：`colspan`/`rowspan`、单元格边框、嵌套表格（按普通块退化）。
     */
    private fun walkTable(table: Element, tableStyle: EpubComputedStyle) {
        val rows = table.select("tr").filter { row ->
            // 只取本表的行：嵌套表格的行归属于它自己的 `<table>` 祖先
            row.parents().none { p -> p !== table && p.normalName() == "table" }
        }
        if (rows.isEmpty()) return
        val cellTag = setOf("td", "th")
        val rendered = rows.mapNotNull { row ->
            val cells = row.children().filter { it.normalName() in cellTag }
                .mapNotNull { renderCell(it, tableStyle) }
            if (cells.isEmpty()) null else cells
        }
        if (rendered.isEmpty()) return
        val columns = rendered.maxOf { it.size }
        /* 🔴 P4-29：`table{margin:… auto}` 的表格是 **shrink-to-fit + 水平居中** 的
         * （`table.role{margin:0.5em auto}` 就是《诡秘之主》序列页那张表）。
         *
         * 表格行的 `align` 此前硬写 START，于是「序列9：占卜家」这种八格宽的小表
         * 整块贴着版心左边画，右边空出一大片 —— 真机反馈的「愚者途径 文字没有居中」
         * 就是它。`auto` 在 [EpubStyleComputer.edgeValue] 里被折成 0（没法进 px），
         * 所以这里直接读原始声明判断，把居中意图转成段落对齐；真正的居中量由排版层
         * 按「版心宽 - 表格总宽」现算（解析期没有版心宽）。 */
        val autoLeft = tableStyle.rawDeclarations["margin-left"]?.value
            ?.trim()?.lowercase(Locale.ROOT) == "auto"
        val autoRight = tableStyle.rawDeclarations["margin-right"]?.value
            ?.trim()?.lowercase(Locale.ROOT) == "auto"
        val tableAlign = if (autoLeft && autoRight) EpubParaAlign.CENTER else EpubParaAlign.START

        /* 列宽：每列 = max(作者指定宽, 各格估宽) + 列间距。
         * 估宽没有 Paint（解析层不碰画布），按 CJK=1em / 西文≈0.55em 折算，
         * 与实际相差通常 <10% —— 表格列本来就不要求像素级。 */
        val colWidth = FloatArray(columns)
        val colPad = FloatArray(columns)
        rendered.forEach { cells ->
            cells.forEachIndexed { index, cell ->
                if (index >= columns) return@forEachIndexed
                colWidth[index] = maxOf(colWidth[index], cell.widthPx)
                colPad[index] = maxOf(colPad[index], cell.padEndPx)
            }
        }

        rendered.forEach { cells ->
            val built = ArrayList<EpubTableCell>(cells.size)
            val sb = StringBuilder()
            val allRuns = ArrayList<EpubRun>()
            cells.forEachIndexed { index, cell ->
                if (index < columns) {
                    built += cell.copy(widthPx = colWidth[index], padEndPx = colPad[index])
                }
                val offset = sb.length
                sb.append(cell.text)
                cell.runs.forEach { r ->
                    allRuns += r.copy(start = r.start + offset, end = r.end + offset)
                }
            }
            if (sb.isEmpty()) return@forEach
            result += EpubParagraph(
                type = EpubParaType.BODY,
                text = sb.toString(),
                runs = allRuns,
                align = tableAlign,
                /* 表格行的行距：CSS 里 `td{padding:0 0 5px 0}` 那种行下距，
                 * 这里统一给一个很小的值 —— 表格本来就该挤在一起，间距大了就不像表。 */
                spaceBeforeEm = 0f,
                spaceAfterEm = 0.1f,
                sizeScale = cells.firstOrNull()?.sizeScale ?: 1f,
                className = table.className().ifBlank { null },
                lineHeightEm = tableStyle.lineHeightPx
                    ?.takeIf { it > 0f }
                    ?.let { (it / (tableStyle.fontSizePx ?: baseTextSizePx)).coerceIn(0.5f, 6f) }
                    ?: 0f,
                cells = built
            )
        }
    }

    /**
     * 把容器盒子回填到它覆盖的段落上（P4-7）。
     *
     * ## 判定规则
     *
     * 1. 区间内**只要有段落已经被更内层的容器认领**，就整块放弃 ——
     *    逐段认领会让「外层盒子的首段」落在内层盒子的中间，上圆角画在半腰上；
     * 2. 只认领「自己没有**可见**段落盒子」的段落（P4-9 修正口径）：
     *    `p.zzsm1` 若自己写了底色/边框，它自己的 `box` 更具体，不该被容器盖掉。
     *    🔴 判据必须是 [EpubBox.isVisible] 而不是 `box != null`：
     *    绝大多数段落的 `box` 只是 padding/margin（`EpubBox.of` 为「影响排版」而保留，
     *    `isVisible=false`）。诡秘之主的制作说明页就是 `div.box`（深灰圆角卡片）里
     *    的 `h1.box-title` / `p.box-txt` 各自只有 padding —— 按 `!= null` 跳过，
     *    整张卡片的背景只在 `<hr>` 那一段画了一条，真机上就是「背景怪、文字色看不清」。
     * 3. 首段补上容器 `margin-top + padding-top`、末段补 `margin-bottom + padding-bottom`
     *    折算的段距 —— 否则文字紧贴容器边框（`.zzsm{padding:1em}` 白写了）。
     *
     * 🔴 容器 `margin` 的**水平**部分不在这里处理：它由排版层按盒子缩进消耗。
     */
    private fun applyContainerBox(start: Int, end: Int, box: EpubBox) {
        if (start < 0 || end <= start) return
        // 规则 1
        for (i in start until end) {
            if (result[i].containerBox != null) return
        }
        // 规则 2（P4-9：只有自己真的画了东西才让位给段落盒）
        val claimedIdx = ArrayList<Int>(end - start)
        for (i in start until end) {
            val para = result[i]
            val own = para.box
            if (own?.isVisible == true) {
                /* 🔴 P4-49：「不被认领」只影响**绘制归属**，不影响**几何**。
                 * 这一段仍然在容器内容区里，它的 box 必须把容器的 margin+border+padding
                 * 折进自己的水平 margin —— 否则 boxLeft 回到版心左边缘，分隔线伸出
                 * 卡片外，而且左右边界与容器行差 1em ⇒ 整张卡片退回逐行绘制
                 * （《道诡异仙》`p.fg` 那条 border-top 就是这样把卡片打成横带的）。 */
                result[i] = para.copy(box = own.nestedIn(box))
                continue
            }
            claimedIdx.add(i)
            result[i] = para.copy(
                containerBox = box,
                containerFirst = false,
                containerLast = false
            )
        }
        /* 🔴 P4-43：首末标记认**真正被认领的段**，不认区间端点。
         *
         * 原来写的是 `containerFirst = (i == start)` / `containerLast = (i == end - 1)`。
         * 只要区间首段或末段「自己有可见盒子」被规则 2 跳过（真书里极常见：
         * `div.card > p.line{border-top:1px}` 这种首末行自带分隔线的卡片），
         * 就**没有任何一段带 containerFirst / containerLast** ⇒ 容器盒的上边/下边
         * 与上下 padding 全部消失，卡片像一个开口的袋子 —— 视觉上就是
         * 「卡片少了下面一截 / 下面的文字掉到白底上」（用户报的「制作说明显示不全」）。
         *
         * 认领列表为空时整块放弃。P4-29 的理由仍然成立：`h1.volume-title{background:…;
         * border:…;padding:10px}` 这种「元素自己就是盒子」的写法也会走进本函数、
         * 区间恰好是它自己，规则 2 因「自己画了东西」跳过认领；若照旧加段距，
         * 段前距就变成 2 × padding-top（真机取证：盒子顶到第一个字空出 1.6 字高）。 */
        if (claimedIdx.isEmpty()) return
        val firstIdx = claimedIdx.first()
        val lastIdx = claimedIdx.last()
        result[firstIdx] = result[firstIdx].copy(containerFirst = true)
        result[lastIdx] = result[lastIdx].copy(containerLast = true)
        // 规则 3：垂直 padding/margin 折算成首末段的段距
        val fontPx = baseTextSizePx * result[start].sizeScale.coerceAtLeast(0.01f)
        if (fontPx <= 0f) return
        val beforeEm = ((box.margin.topPx + box.padding.topPx) / fontPx)
            .coerceIn(0f, maxSpaceEm)
        val afterEm = ((box.margin.bottomPx + box.padding.bottomPx) / fontPx)
            .coerceIn(0f, maxSpaceEm)
        if (beforeEm > 0f) {
            val para = result[firstIdx]
            result[firstIdx] = para.copy(spaceBeforeEm = para.spaceBeforeEm + beforeEm)
        }
        if (afterEm > 0f) {
            val para = result[lastIdx]
            result[lastIdx] = para.copy(spaceAfterEm = para.spaceAfterEm + afterEm)
        }
    }

    /**
     * 块级判据。
     *
     * 优先信作者/标签默认里**显式**写出的 `display`；没有显式声明时按 UA 表判。
     * 🔴 不能直接用 [EpubComputedStyle.isBlockLevel]：`String?.toDisplay()` 的兜底是 Block，
     * 任何没写 display 的元素都会被当成块级 —— 见 [EpubInlineTags] 的说明。
     */
    private fun isBlockElement(element: Element, style: EpubComputedStyle): Boolean {
        val explicit = style.rawDeclarations["display"]?.value?.trim()?.lowercase(Locale.ROOT)
        if (explicit != null) {
            return when (explicit) {
                "inline", "inline-block", "none" -> false
                else -> true
            }
        }
        return element.normalName() !in EpubInlineTags.names
    }

    private fun typeOf(tag: String): EpubParaType = when {
        tag.length == 2 && tag[0] == 'h' && tag[1] in '1'..'6' -> EpubParaType.HEADING
        tag == "blockquote" -> EpubParaType.QUOTE
        tag == "li" -> EpubParaType.LIST_ITEM
        tag == "pre" -> EpubParaType.PRE
        else -> EpubParaType.BODY
    }

    private fun levelOf(tag: String): Int =
        if (tag.length == 2 && tag[0] == 'h' && tag[1] in '1'..'6') tag[1] - '0' else 0

    /**
     * 浮动图片 → 绕排障碍（P4-3）。
     *
     * 只取「作者写了宽度」的两种形态：绝对 px 与版心百分比。
     * 都没写时留 0，交给排版层量图 —— 量图要读文件，不能在 builder（纯同步）里做。
     */
    private fun floatOfImage(element: Element, style: EpubComputedStyle): EpubFloat? {
        val src = element.attr("src").trim()
        if (src.isEmpty()) return null
        /* P4-31c：同 [addImage]，幂等解析。`attr("src")` 已被 getBody 绝对化，
         * 这里再无条件 resolve 会拼出双前缀让浮动图整片变感叹号。 */
        val absoluteSrc = EpubPath.resolveIfRelative(baseHref, src)
        val side = style.floatValue
        if (side == EpubFloatSide.None) return null
        val (wPx, wPct) = when (val w = style.width) {
            is EpubSizeValue.Px -> w.value to 0f
            // 🔴 [EpubSizeValue.Percent] 内部就是 0..1 的比例（`45%` ⇒ 0.45），
            // 别再除 100 —— 除了会得到 0.0045，排版层按版心一乘就成了「一条竖线」。
            is EpubSizeValue.Percent -> 0f to w.value.coerceIn(0f, 1f)
            else -> 0f to 0f
        }
        val hPx = (style.height as? EpubSizeValue.Px)?.value ?: 0f
        return EpubFloat(
            side = side,
            imageSrc = absoluteSrc,
            widthPx = wPx,
            heightPx = hPx,
            widthPercent = wPct
        )
    }

    /**
     * 浮动容器里唯一的那张图（没有就别当浮动容器处理）。
     *
     * 判据刻意窄：**只有一个 `<img>`、没有可见正文**。多看的 `.duokan-float-left`
     * 就是「div > img」，而带图注的容器（div > img + p）会走到这里返回 null，
     * 退化成普通块 —— 宁可少绕排，也不能把图注吞掉。
     */
    private fun floatContainerImage(element: Element): Element? {
        if (element.text().isNotBlank()) return null
        val images = element.select("img")
        return images.singleOrNull()
    }

    /**
     * 首字下沉识别（P4-3）。
     *
     * 两条来源，**多看私有属性优先**（它就是为这件事发明的）：
     * 1. `duokan-drop-caps-style: duokan-two-line-caps / duokan-three-line-caps`
     *    —— 只给行数，字号由排版层按行高反推；
     * 2. 标准 `::first-letter{float:left;font-size:3em}` —— 给字号，行数由字号反推。
     *
     * 只认 `float:left/right`：没有浮动的 `::first-letter{color:red}` 是纯着色，
     * 不属于绕排，交给 run 样式那条路（暂不支持，也不该在这里造一个障碍物）。
     */
    private fun dropCapOf(element: Element, style: EpubComputedStyle): DropCapSpec? {
        val duokan = style.rawDeclarations["duokan-drop-caps-style"]
            ?.value?.trim()?.lowercase(Locale.ROOT)
        if (!duokan.isNullOrEmpty()) {
            val rows = when {
                duokan.contains("three") -> 3
                duokan.contains("two") -> 2
                duokan.contains("one") -> 1
                else -> 0
            }
            if (rows > 0) return DropCapSpec(rows = rows, sizePx = 0f)
        }
        if (firstLetterRules.isEmpty()) return null
        val paraFont = style.fontSizePx ?: baseTextSizePx
        val hit = firstLetterRules
            .filter { rule -> runCatching { element.`is`(rule.selector) }.getOrDefault(false) }
            .maxWithOrNull(compareBy({ it.specificity }, { it.order }))
            ?: return null
        var side = EpubFloatSide.None
        var sizePx = 0f
        hit.declarations.forEach { declaration ->
            when (declaration.name) {
                "float" -> side = when (declaration.value.trim().lowercase(Locale.ROOT)) {
                    "left", "inline-start", "start" -> EpubFloatSide.Left
                    "right", "inline-end", "end" -> EpubFloatSide.Right
                    else -> EpubFloatSide.None
                }
                "font-size" -> sizePx = resolveFontPx(declaration.value, paraFont)
            }
        }
        if (side == EpubFloatSide.None) return null
        /* 字号写了就按字号定高（行数交排版层算）；只写 float 不写字号 ⇒ 按浏览器默认
         * 「首字 ≈ 3 行」处理 —— 首字与正文同号的「浮动首字」没有视觉意义。 */
        return DropCapSpec(rows = if (sizePx > 0f) 0 else 3, sizePx = sizePx)
    }

    /** `font-size` 值 → px。只处理 EPUB 里会出现的单位，其余返回 0（= 未指定）。 */
    private fun resolveFontPx(raw: String, paraFontPx: Float): Float {
        val v = raw.trim().lowercase(Locale.ROOT)
        fun number(suffix: String): Float? =
            v.removeSuffix(suffix).trim().toFloatOrNull()?.takeIf { it > 0f }
        return when {
            v.endsWith("rem") -> number("rem")?.times(baseTextSizePx) ?: 0f
            v.endsWith("em") -> number("em")?.times(paraFontPx) ?: 0f
            v.endsWith("%") -> number("%")?.let { paraFontPx * it / 100f } ?: 0f
            /* P4-28：绝对 px 与样式表同一个系数（见 [EpubCss.cssPxScale]） */
            v.endsWith("px") -> number("px")?.times(EpubCss.cssPxScale(baseTextSizePx)) ?: 0f
            else -> 0f
        }
    }

    /**
     * run 偏移整体左移（摘掉首字后用）。
     *
     * 与首字重叠的 run 被截断到 0 起 —— 首字自己的样式由排版层的「大字」绘制接管，
     * 不需要再保留一个零长 run（零长 run 会让 `applyRuns` 造出空段）。
     */
    private fun shiftRuns(runs: List<EpubRun>, offset: Int): List<EpubRun> =
        runs.mapNotNull { run ->
            val end = run.end - offset
            if (end <= 0) null else run.copy(start = (run.start - offset).coerceAtLeast(0), end = end)
        }

    /**
     * 图片块（P2-7 + P2-8）。
     *
     * 三件事必须在这里定，排版层拿不到原始 DOM 就再也算不出来了：
     * 1. **块语义**（[EpubImageKind]）：单图 / 图集单元 / 全屏页 / 出血图 —— 决定要不要独占一页、要不要越过页边距；
     * 2. **出血边**：声明在容器上，`<img>` 自身查不到，必须沿块栈向上找；
     * 3. **宽度比例**：`.intro-pic img{width:100%}` 这类作者意图，排版时按版心折算。
     *
     * 图注/图题的居中与零缩进不在这里做 —— 那是 [EpubDuokanCompat] 的合成样式负责的，
     * 于是「书里自己写了 `.duokan-image-subtitle{font-size:14px}`」时仍以书为准。
     */
    /**
     * 行内图判定（P4-5）。
     *
     * ## 为什么不能「非浮动即独立图」
     *
     * `<p>她说<img src="note.png">然后走了</p>` 在多看书里是**图标嵌在句中**的写法
     * （音乐符号、装饰符、脚注小喇叭）。原实现把它断成「文字段 + IMAGE 段 + 文字段」，
     * 表现是句子里多出一整行图片，读起来像断句错误。
     *
     * ## 判据（宁可少判，不可错判）
     *
     * 1. 作者显式给了**非行内**的 `display`（`block`/`flex`/`grid`…）⇒ 尊重作者，独立图；
     * 2. 本段已累积正文 ⇒ 行内（图在文字中间）；
     * 3. 图在段首，但同一父节点里后面还有正文 ⇒ 行内（`<p><img>文字</p>`）；
     * 4. 其余（只有图、后面是块级元素或什么都没有）⇒ 独立图。
     *
     * 🔴 第 3 条只看**同一父节点内**的后续兄弟：`<figure><img><figcaption>说明</figcaption></figure>`
     * 里 figcaption 是块级元素，会在这里被挡掉 ⇒ 图仍是独立图 + 图注，不会把插图缩成图标。
     */
    /**
     * `::first-line` 落地（P4-14）。
     *
     * 命中规则里只有**真会改变观感**的声明才产出对象 —— 空的 `::first-line{}`
     * 不该让排版层为它多断一次行。
     *
     * 🔴 颜色只认十六进制写法（`#rgb` / `#rrggbb`）：正确答案是 `currentColor`
     * 或颜色关键字，而这里拿不到最终文字色，拍一个默认色上去会出现
     * 「书本来没阴影、现在黑乎乎一片」。认不出来就当没写。
     */
    private fun firstLineStyleOf(element: Element, style: EpubComputedStyle): EpubFirstLineStyle? {
        if (firstLineRules.isEmpty()) return null
        val hit = firstLineRules
            .filter { rule -> runCatching { element.`is`(rule.selector) }.getOrDefault(false) }
            .maxWithOrNull(compareBy({ it.specificity }, { it.order }))
            ?: return null
        val paraFont = style.fontSizePx ?: baseTextSizePx
        var sizePx = 0f
        var bold = false
        var italic = false
        var underline = false
        var color: Int? = null
        var letterSpacing = 0f
        hit.declarations.forEach { declaration ->
            when (declaration.name) {
                "font-size" -> sizePx = resolveFontPx(declaration.value, paraFont)
                "font-weight" -> bold = declaration.value.isBoldWeight()
                "font-style" -> italic = declaration.value.isItalicStyle()
                "text-decoration", "text-decoration-line" ->
                    underline = declaration.value.contains("underline", ignoreCase = true)
                /* 🔴 复用 `EpubColor.parse`，不要 `androidx.core.graphics.toColorInt`：
                 * 后者走 `android.graphics.Color`，在 JVM 单测里是 stub（永远失败），
                 * 会让这条声明在真机生效、在单测里静默失效。 */
                "color" -> color = EpubColor.parse(declaration.value)
                "letter-spacing" -> letterSpacing =
                    declaration.value.lengthOrSpacingPx(paraFont)
            }
        }
        val hasSize = sizePx > 0f && abs(sizePx / paraFont - 1f) > 0.01f
        if (!hasSize && !bold && !italic && !underline &&
            color == null && letterSpacing == 0f
        ) {
            return null
        }
        return EpubFirstLineStyle(
            sizeScale = if (hasSize) sizePx / paraFont else 1f,
            bold = bold,
            italic = italic,
            underline = underline,
            color = color,
            letterSpacingPx = letterSpacing
        )
    }

    /** 长度单位换算（px / em / rem / pt），给 `letter-spacing` 用 */
    private fun String.lengthOrSpacingPx(fontPx: Float): Float {
        val v = trim().lowercase(Locale.ROOT)
        val px = EpubCss.cssPxScale(baseTextSizePx)
        return when {
            /* P4-28：与样式表同一个系数 —— 否则首行字距与其余行不一致 */
            v.endsWith("px") -> v.dropLast(2).toFloatOrNull()?.times(px)
            v.endsWith("rem") -> v.dropLast(3).toFloatOrNull()?.let { it * baseTextSizePx }
            v.endsWith("em") -> v.dropLast(2).toFloatOrNull()?.let { it * fontPx }
            v.endsWith("pt") -> v.dropLast(2).toFloatOrNull()?.let { it * 4f / 3f * px }
            else -> v.toFloatOrNull()?.times(px)
        } ?: 0f
    }

    private fun String.isBoldWeight(): Boolean {
        val v = trim().lowercase(Locale.ROOT)
        return v == "bold" || v == "bolder" || v.toIntOrNull()?.let { it >= 600 } == true
    }

    private fun String.isItalicStyle(): Boolean {
        val v = trim().lowercase(Locale.ROOT)
        return v == "italic" || v == "oblique"
    }

    private fun isInlineImage(element: Element, style: EpubComputedStyle): Boolean {
        val display = style.rawDeclarations["display"]?.value?.trim()?.lowercase(Locale.ROOT)
        if (display != null && display !in inlineDisplays) return false
        if (chars.isNotBlank()) return true
        return hasTextAfter(element)
    }

    /**
     * 同一父节点内、本元素之后是否还有**行内**正文。
     *
     * 遇到块级元素就停：块级兄弟意味着这个图自成一块（图注、下一段），
     * 再往后的文字不该被算作「同一行里的文本」。
     */
    private fun hasTextAfter(element: Element): Boolean {
        var node = element.nextSibling() ?: return false
        while (true) {
            when (node) {
                is TextNode -> if (node.text().isNotBlank()) return true
                is Element -> {
                    if (node.normalName() !in EpubInlineTags.names) return false
                    if (node.text().isNotBlank()) return true
                }
                else -> Unit
            }
            node = node.nextSibling() ?: return false
        }
    }

    /**
     * 行内图：往正文塞一个占位字符，把 src 记进 [inlineImages]。
     *
     * 🔴 两件事必须**成对**：少了字符，图会无声消失（排版层只认字符）；
     * 少了 src，那个占位符会被当成一个汉字排出来（真的多一个字）。
     * 所以先判 src 再一起提交，任何一步失败就两步都不做。
     */
    private fun addInlineImage(
        element: Element,
        style: EpubComputedStyle,
        link: String?,
        footnote: String?
    ) {
        val src = element.attr("src").trim()
        if (src.isEmpty()) return
        /* P4-31c：同 [addImage]，幂等解析（脚注 note.png 等行内图走这条路）。 */
        inlineImages += EpubPath.resolveIfRelative(baseHref, src)
        /* 🔴 无条件 push（无动作时是空串）：两个列表必须等长，下标才对得上。
         *
         * P4-35：`click` 属性（书源 `src,{options}` 拆出来的）**优先于**脚注 ——
         * 书源里「点开段评」的气泡图不带脚注语义，带的是脚本。两者同时存在时
         * 脚本更具体（脚注是 EPUB 的出版惯例，脚本是这本书的交互），所以先脚本。 */
        inlineImageClicks += (imgClickOf(element) ?: footnote?.let { EpubFootnote.clickOf(it) }).orEmpty()
        appendText(EpubParagraph.INLINE_IMAGE_PLACEHOLDER, markerStyleOf(style, footnote), link)
    }

    /**
     * 图片的点击动作（P4-35）。
     *
     * 只有书源正文需要它：压平路径把 `src,{options}` 里的 `click` 直接取出来用，
     * 结构化路径走的是 [EpubParagraph.IMG_CLICK_ATTR]（由
     * [io.legado.app.help.book.SourceStructuredLoader] 在入口处搬进去）。
     * EPUB 永远为空 —— 书里没有「点图跑脚本」这种概念。
     */
    private fun imgClickOf(element: Element): String? =
        element.attr(EpubParagraph.IMG_CLICK_ATTR).trim().ifEmpty { null }

    /**
     * 脚注标记（`.duokan-footnote img`）的字号补偿（P4-23b）。
     *
     * ## 为什么只给「有脚注动作的图」补
     *
     * 真书里脚注标记一律写成 `<sup><a class="duokan-footnote"><img src="note.png"/></a></sup>`，
     * `note.png` 是一枚 200×200 的圆形徽标（深底白「注」）。[EpubStyleComputer] 给
     * `<sup>` 的 UA 默认是 `font-size:.75em` + `vertical-align:super` —— 对文字是对的，
     * 因为徽标的**边长等于占位符的字宽**，缩成 0.75em 后直径只剩正文的 3/4，
     * 真机上是一枚「比句号大不了多少」的小点（多看约 0.9em，对比截图差一倍）。
     *
     * 补齐口径：**吃回所在块的字号**，让徽标直径 ≈ 一个汉字高。
     * - 只吃回、不放大：块的 `fontSizePx` 比自身小（例如缩到 0.5em 的图注）时原样返回；
     * - `verticalAlign` 保留 —— 基线上移（上标）是 `<sup>` 的本意，补偿的是尺寸不是位置；
     * - 普通行内图（`footnote == null`）不动：`<p>正文<img>正文</p>` 里那张图的大小
     *   该由作者 CSS 说了算，抵掉 `<sup>` 的缩放反而会破坏作者意图。
     */
    private fun markerStyleOf(
        style: EpubComputedStyle,
        footnote: String?
    ): EpubComputedStyle {
        if (footnote == null) return style
        val blockSize = stack.lastOrNull()?.style?.fontSizePx ?: baseTextSizePx
        val ownSize = style.fontSizePx ?: blockSize
        if (blockSize <= 0f || ownSize <= 0f || blockSize <= ownSize + 0.5f) return style
        return style.copy(fontSizePx = blockSize)
    }

    private fun addImage(
        element: Element,
        style: EpubComputedStyle,
        footnote: String? = null,
        /** 覆盖 src（SVG 的图在 `xlink:href` 上，不在 `src` 上） */
        srcOverride: String? = null,
        /** 覆盖图片语义（SVG 封面固定按全屏页处理） */
        kindOverride: EpubImageKind? = null
    ) {
        /* `src` 取不到时回退到 svg 风格的 `href` / `xlink:href` ——
         * jsoup 的 HTML 解析器会把 `<image>` 改名成 `<img>`，图还在 `xlink:href` 上，
         * `src` 是空的。没有这一步，封面图会被后面的 `isEmpty()` 直接丢掉。
         * 🔴 [svgImageHref] 返回 `String?`，`orEmpty()` 是必须的：`?:` 的右侧参与
         * Elvis 的类型推断，缺了它整条表达式是 `String?`，`.trim()` 就编不过。 */
        val src = (srcOverride
            ?: element.attr("src").trim().ifEmpty { svgImageHref(element) }.orEmpty()).trim()
        if (src.isEmpty()) return
        /* P4-31c：只在 src 仍是**相对路径**时绝对化，幂等。
         *
         * [EpubFile.getBody] 已经无条件对每个 `<img src>` 做过
         * `URI(res.href).resolve(src)` ⇒ 正文插图走到这里时 `attr("src")` 本来就是
         * `OEBPS/Images/volume-pic.jpg`。P4-31b 曾在这里无条件 resolve 一次，
         * 结果拼出 `OEBPS/Text/OEBPS/Images/...` 双前缀 ⇒ 正文图整片感叹号。
         *
         * 仍需解析的只有 SVG 封面的 `srcOverride`（`svgImageHref` 读原始
         * `xlink:href` = `../Images/cover.jpg`，`getBody` 没动过这个属性）。
         * `cover.jpeg` 兜底态不含 `.`/`..`，会被原样放行，`getImage` 的特判才生效。 */
        val absoluteSrc = EpubPath.resolveIfRelative(baseHref, src)
        // 图片块：上下留白各 0.3em；图注紧随其后时会由图注自己的段前距接管
        val classChain = classChainOf(element)
        val bleedEdges = EpubDuokanCompat.bleedEdgesOfStyles(style)
            .takeIf { it != 0 }
            ?: (stack.reversed().firstNotNullOfOrNull { it.bleedEdges.takeIf { e -> e != 0 } } ?: 0)
        val kind = kindOverride ?: EpubDuokanCompat.imageKindOf(classChain, bleedEdges)
        val align = when (style.textAlign) {
            EpubTextAlign.Center -> EpubParaAlign.CENTER
            EpubTextAlign.End -> EpubParaAlign.END
            EpubTextAlign.Start -> EpubParaAlign.CENTER // 图片默认居中（多看系 一致）
            EpubTextAlign.Justify -> EpubParaAlign.JUSTIFY
        }
        result += EpubParagraph(
            type = EpubParaType.IMAGE,
            text = "",
            align = align,
            spaceBeforeEm = if (kind == EpubImageKind.BLEED) 0f else 0.3f,
            spaceAfterEm = if (kind == EpubImageKind.BLEED) 0f else 0.3f,
            imageSrc = absoluteSrc,
            imageKind = kind,
            bleedEdges = bleedEdges,
            /* P4-9：宽度按「祖先链累乘」—— 图片只写 `width:100%` 时真正的收口在父容器上。
             * 0 仍然保留「作者没指定」的语义（交给排版层按图片样式定），
             * 只有祖先真的收窄过才用祖先的比例。 */
            widthPercent = imageWidthPercent(style, element),
            /* P4-26b：HTML 属性写死的 px 宽（`<img width="120">`）。SVG 的
             * `<image width="600">` 是 viewBox 坐标，不下这个字段。 */
            attrWidthPx = if (kindOverride == null) attrWidthPxOf(element) else 0f,
            className = element.className().ifBlank { null },
            /* P4-1：图片容器也可能有底色（`.duokan-image-gallery{background:#f5f5f5}`），
             * 图集和整页底图就靠它。盒子画在这个图片段的整行范围上。
             * P4-10：图片的容器若有底色，盒子宽度跟着图片的祖先累乘比例走。 */
            box = EpubBox.of(
                style,
                widthPercent = imageWidthPercent(style, element) / 100f,
                baseTextSizePx = baseTextSizePx
            ),
            /* P4-6：`<p><a href="#fn"><img note.png></a></p>` 这种孤立图标走的是
             * 独立图片段（没有相邻文字），点击动作同样要带上。
             * P4-35：书源的脚本点击（`data-legado-click`）优先于脚注，理由同行内图。 */
            imageClicks = (imgClickOf(element)
                ?: footnote?.let { EpubFootnote.clickOf(it) })
                ?.let { listOf(it) } ?: emptyList()
        )
    }

    /**
     * P4-9：图片的最终宽度百分比 = 自身 `width` × 祖先链上所有 `width` 百分比。
     *
     * CSS 的百分比宽度是**相对父块**的：`div.intor{width:35%}` 里的 `img{width:100%}`
     * 实际占版心 35%。只看图片自身会把缩略图撑满版心。
     *
     * 🔴 P4-23：**HTML 属性 `width="85%"` 与 CSS 同权**。
     *
     * 老派制书工具（多看/掌上书苑的转换链）习惯把宽度写在属性上而不是样式里：
     * 《龙族Ⅰ》作者简介页就是
     * `<img src="../images/writer.png" width="85%"/>` +
     * `<img src="../images/sign_01.png" width="25%"/>`。
     * 只读 CSS 的后果真机可见：85% 的照片被撑满整个版心、25% 的书法签名被撑成
     * 满宽的巨型字，把下面的正文全挤出页外 —— 用户反馈的「龙族正文的图片样式
     * 有点问题」就是这个。
     *
     * 只认带 `%` 的属性值：`<image width="1000">`（SVG 里的像素宽）是坐标，
     * 不是版心比例，误当比例会让封面缩成一个点。
     *
     * @return 0 = 作者没指定任何宽度（仍交排版层按图片样式决定）
     */
    private fun imageWidthPercent(style: EpubComputedStyle, element: Element? = null): Float {
        var chain = 1f
        for (ctx in stack) {
            if (ctx.widthPercent > 0f) chain *= ctx.widthPercent / 100f
        }
        val ownCss = EpubDuokanCompat.widthPercentOf(style)
        val ownAttr = element?.let { attrWidthPercent(it) } ?: 0f
        val own = maxOf(ownCss, ownAttr)
        return when {
            own > 0f -> (own * chain).coerceIn(1f, 100f)
            chain < 1f -> (chain * 100f).coerceIn(1f, 100f)
            else -> 0f
        }
    }

    /** `<img width="85%">` → 85f；不是百分比（或没有属性）→ 0f。 */
    private fun attrWidthPercent(element: Element): Float {
        val raw = element.attr("width").trim()
        if (!raw.endsWith("%")) return 0f
        return raw.dropLast(1).trim().toFloatOrNull()?.coerceIn(1f, 100f) ?: 0f
    }

    /**
     * `<img width="120">` → 120f（P4-26b）。无单位的 HTML `width`/`height` 属性是
     * **CSS px 展示宽**（presentational hint ≈ `width:120px`），不是百分比也不是坐标。
     *
     * 只认普通 `<img>`：SVG 的 `<image width="600">` 是 viewBox 坐标（调用方已用
     * `kindOverride` 分流），百分比走 [attrWidthPercent]，两路互不掺和。
     *
     * 🔴 高度属性不读：排版层只吃「宽度定、高度按图比例推」一个口径，
     * `height="120" width="900"` 的拉伸语义多看自己都不支持，别引入。
     */
    private fun attrWidthPxOf(element: Element): Float {
        /* P4-35：书源选项串里的 `width` 被搬到 `data-img-width`（见
         * [ContentImgOptions]）—— 它和 HTML 原生 `width` 是同一件事的不同来源，
         * 只是用不同名字才能在「拆 src」时不和站点自己的属性混在一起。 */
        val raw = element.attr("width").trim()
            .ifEmpty { element.attr(EpubParagraph.IMG_WIDTH_ATTR).trim() }
        if (raw.isEmpty() || raw.endsWith("%")) return 0f
        val n = raw.toFloatOrNull() ?: return 0f
        return if (n > 0f) n else 0f
    }

    /**
     * `text-align` → [EpubParaAlign]。
     *
     * `start`/`left` 落到 [defaultAlign]（阅读器的两端对齐偏好）—— 中文正文的既定行为；
     * SETTINGS 态一律按阅读器的偏好，不看书里写的。
     */
    private fun alignOf(style: EpubComputedStyle): EpubParaAlign =
        if (!layoutSource.useBookFlow) {
            defaultAlign
        } else when (style.textAlign) {
            EpubTextAlign.Center -> EpubParaAlign.CENTER
            EpubTextAlign.End -> EpubParaAlign.END
            EpubTextAlign.Justify -> EpubParaAlign.JUSTIFY
            EpubTextAlign.Start -> defaultAlign
        }

    /**
     * 渲染一个表格单元格（P4-10）。
     *
     * 借用 builder 自己的累积缓冲：走一遍 `<td>`，把这段时间内新增的字符与样式
     * 取出来 normalize，再把缓冲**原样回滚** —— 这样单元格里的 `<b>`/`<a>`/`<br>`
     * 与正文走完全同一条样式链路，不需要另写一份行内遍历（写了迟早会和正文分叉）。
     *
     * @return null = 空单元格（不占列）
     */
    private fun renderCell(cell: Element, tableStyle: EpubComputedStyle): EpubTableCell? {
        val style = computer.compute(cell, tableStyle, rulesOf(cell), baseHref)
        if (style.isHidden) return null
        val paraFontSize = style.fontSizePx ?: tableStyle.fontSizePx ?: baseTextSizePx
        val savedLen = chars.length
        val savedInline = inlineImages.size
        inTableCell = true
        walk(cell, tableStyle, null)
        inTableCell = false
        val raw = chars.substring(savedLen)
        val rawStyles = charStyles.subList(savedLen, charStyles.size).toList()
        /* 回滚：这一格的内容不能留在缓冲里，
         * 否则它会作为「上一格的下半截」被下一格甚至下一个段落接走。 */
        chars.setLength(savedLen)
        charStyles.subList(savedLen, charStyles.size).clear()
        repeat((inlineImages.size - savedInline).coerceAtLeast(0)) {
            inlineImages.removeAt(inlineImages.lastIndex)
            /* 成对维护，但坏数据（手改过的缓存来源 DOM）可能让两边长度不一致 ——
             * 少一个 click 只是「这张图点不动」，不能在这里抛越界。 */
            if (inlineImageClicks.isNotEmpty()) {
                inlineImageClicks.removeAt(inlineImageClicks.lastIndex)
            }
        }
        if (raw.isBlank()) return null
        val (text, runs) = normalizeChars(raw, rawStyles, paraFontSize)
        if (text.isBlank()) return null
        /* 列宽：作者写了就用作者的（`td.role{width:4em}`），没写按内容估。
         * 解析层没有 Paint，估算只求量级正确 —— 真正的对齐由排版层按同一份列宽做。 */
        val specified = (style.width as? EpubSizeValue.Px)?.value ?: 0f
        return EpubTableCell(
            text = text,
            runs = runs,
            align = alignOf(style),
            widthPx = specified.takeIf { it > 0f } ?: estimateWidthPx(text, paraFontSize),
            sizeScale = paraFontSize / baseTextSizePx.coerceAtLeast(1f),
            /* 列间距：书里写在 `td{padding-right}` 上的那种；没有就给半个字宽，
             * 否则两列文字会黏在一起。 */
            padEndPx = (style.padding.rightPx).takeIf { it > paraFontSize * 0.3f }
                ?: paraFontSize * 0.6f
        )
    }

    /**
     * 估算一段文本占多少 px（P4-10）。
     *
     * CJK 按 1em，西文按 0.55em。够我们用：列宽本来就不追求像素级，
     * 差个百分之几只是列间空隙略宽略窄。
     */
    private fun estimateWidthPx(text: String, fontSizePx: Float): Float {
        var width = 0f
        for (i in text.indices) {
            // CJK 1em、西文 0.55em（与 [isCjk] 同一套判据，别再写一份字符表）
            width += if (isCjk(text[i])) fontSizePx else fontSizePx * 0.55f
        }
        return width
    }

    /**
     * P4-10：盒子的最终百分比宽度 = 自身 `width` 百分比 × 祖先链上所有 `width` 百分比。
     *
     * 与 [imageWidthPercent] 完全同一个口径（CSS 百分比宽度相对父块），只是这次
     * 收口在** block 盒子**上而不是图片上 —— `div.note{width:60%}` 包一段文字时，
     * 段落自己的宽度也需要知道「外面这层把它收窄了多少」。
     *
     * @return 0..1；0 = 作者没写任何百分比宽度（交排版层按可用宽度撑满）
     */
    private fun boxWidthPercent(style: EpubComputedStyle): Float {
        var chain = 1f
        for (ctx in stack) {
            if (ctx.widthPercent > 0f) chain *= ctx.widthPercent / 100f
        }
        val own = (style.width as? EpubSizeValue.Percent)?.value ?: 0f
        return when {
            own > 0f -> (own * chain).coerceIn(0f, 1f)
            chain < 1f -> chain.coerceIn(0f, 1f)
            else -> 0f
        }
    }

    /**
     * 元素自身 + 祖先的 class 拼接（最多 6 层，够到 body 之前）。
     *
     * 🔴 为什么要往上找：多看的全屏/图集标记都挂在**容器**上
     * （`<div class="duokan-image-gallery">` 包 `<div class="…-cell">` 再包 `<img>`），
     * 只看 `<img class="">` 永远识别不到 —— 那正是「图片出边」在旧实现里修不掉的原因。
     */
    private fun classChainOf(element: Element): String {
        val sb = StringBuilder()
        var current: Element? = element
        var depth = 0
        while (current != null && depth++ < 6) {
            val cls = current.className()
            if (cls.isNotBlank()) {
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(cls)
            }
            current = current.parent()
        }
        return sb.toString()
    }

    /**
     * SVG 里的图片地址（P4-7）。
     *
     * 四处坑：
     * 1. 属性名是 **`xlink:href`**，不是 `href` —— 直接 `attr("href")` 拿到空串；
     * 2. jsoup 解析 XHTML 时对 `xlink:` 前缀的处理依版本而异（有的保留前缀、有的折叠成
     *    `href`），所以按「名字以 `href` 结尾」扫一遍属性，两种情况都命中；
     * 3. 地址可能在 `<svg>` 自己身上（少见），也可能在子 `<image>` 上（常见）；
     * 4. 🔴 **HTML5 解析器会把 `<image>` 改名成 `<img>`**（规范里 "in body" 的
     *    image 起手就转 img），而 EPUB 正文是用 `Jsoup.parse`（HTML）读的 ——
     *    所以不能只查 `image` 标签，必须连 `img` 一起查，否则封面永远找不到图。
     */
    private fun svgImageHref(svg: Element): String? {
        /* P4-47：`src` 也要认。`EpubFile.getBody` 现在会把 `<image xlink:href>` 直接
         * 换成 `<img src>`（压平路径的清洗正则只放行 `<img>`），换完之后这里若只找
         * `href`/`xlink:href` 就一个都取不到 ⇒ 封面段落整段消失 ⇒ 空白封面页。
         * 三种写法等价：`xlink:href`（原始 SVG）、`href`（jsoup 折叠前缀）、
         * `src`（getBody 归一后的形态）。 */
        fun pick(el: Element): String? = el.attributes()
            .firstOrNull {
                it.key.equals("href", true) || it.key.endsWith(":href", true) ||
                    it.key.equals("src", true)
            }
            ?.value?.trim()?.ifBlank { null }
        pick(svg)?.let { return it }
        for (tag in arrayOf("image", "img")) {
            for (image in svg.getElementsByTag(tag)) {
                pick(image)?.let { return it }
            }
        }
        return null
    }

    private fun appendText(raw: String, style: EpubComputedStyle, link: String?) {
        if (raw.isEmpty()) return
        val paraStyle = (stack.lastOrNull()?.style ?: rootStyle)
        val paraFontSize = paraStyle.fontSizePx ?: baseTextSizePx
        // 与段级颜色相同就不记 —— 否则每个字符都带一个 color run，P2-4 会造出满页 span
        val color = style.color?.takeIf { it != paraStyle.color }
        val runStyle = RunStyle(
            bold = (style.fontWeight ?: 400) >= 600,
            italic = style.italic,
            fontSizePx = style.fontSizePx ?: paraFontSize,
            color = color,
            underline = style.underline,
            link = link,
            /* P4-12：上下标。`<sup>`/`<sub>` 的 UA 默认已在
             * [EpubStyleComputer.tagDefaultDeclarations] 里给了
             * `vertical-align` 与 `font-size:0.75em`，这里的字号会自动缩；
             * 本字段只负责**基线偏移**（缩字号不改基线，`[1]` 仍会压在字腰上）。 */
            script = when (style.verticalAlign) {
                EpubVerticalAlign.Super -> EpubRun.SCRIPT_SUPER
                EpubVerticalAlign.Sub -> EpubRun.SCRIPT_SUB
                else -> EpubRun.SCRIPT_NONE
            }
        )
        chars.append(raw)
        repeat(raw.length) { charStyles.add(runStyle) }
    }

    /**
     * 把累积的字符落地成一段。
     *
     * @param hardBreak 由 `<br>` 触发：段后距强制 0
     */
    private fun flush(hardBreak: Boolean = false) {
        // 表格单元格内部不落地：一行要拼成一段（见 [inTableCell]）
        if (inTableCell) return
        if (chars.isEmpty()) return
        val ctx = stack.lastOrNull()
        val style = ctx?.style ?: rootStyle
        val paraFontSize = style.fontSizePx ?: baseTextSizePx

        val (rawText, rawRuns) = normalize(paraFontSize)
        chars.setLength(0)
        charStyles.clear()
        // 折叠空白后可能只剩标点外的空白 ⇒ 空段，丢弃（不产生空行）
        if (rawText.isBlank()) {
            /* 🔴 这里**不能**把 [pendingFloats] 退化掉。
             *
             * 走到这一步的「空白段」绝大多数是源码缩进（`</div>\n<p>` 之间那个 `\n`），
             * 而不是「只有浮动图、没有正文」的容器。若在这里就
             * [flushFloatsAsImage]，浮动图会被立刻吃成独立图片段：
             * `<div float:left><img></div>\n<p>正文</p>` 里的图片就再也挂不到那段正文上，
             * 表现正是「css 在、class 在，就是不绕排」。
             *
             * 浮动图只在 [build] 收尾时还没有任何段落可挂，才算真的无处可去。 */
            /* 行内图的 src 必须跟着一起丢：`chars` 已经清空，占位符不在了，
             * 留着 src 会让**下一段**的第一个占位符取到这一段的图（静默错位）。 */
            inlineImages.clear()
            inlineImageClicks.clear()
            return
        }

        /* P4-3：首字下沉 —— 把段首字符摘出来交给绕排层单独绘制。
         * 摘掉后必须同步左移 run 偏移，否则强调/链接区间整体错一位。 */
        var text = rawText
        var runs = rawRuns
        val floats = ArrayList<EpubFloat>(pendingFloats.size + 1)
        val dropCap = ctx?.dropCap
        if (dropCap != null) {
            val firstCp = text.codePointAt(0)
            val letterLen = Character.charCount(firstCp)
            /* 单字段落不摘：摘完就没有正文了，排版层没有可绕排的行，
             * 最后会剩一个「只有大字没有段落」的空壳。
             *
             * 🔴 首字符是行内图占位符时也不摘（P4-5）：占位符不是字，摘出去会被
             * 当成首字放大成一尊巨大的图片。这种段落就当没有首字下沉。 */
            if (text.length > letterLen && firstCp != EpubParagraph.INLINE_IMAGE_PLACEHOLDER_CHAR.code) {
                floats += EpubFloat(
                    side = EpubFloatSide.Left,
                    letter = text.substring(0, letterLen),
                    letterSizePx = dropCap.sizePx,
                    letterRows = dropCap.rows
                )
                text = text.substring(letterLen)
                runs = shiftRuns(runs, letterLen)
            }
        }
        if (pendingFloats.isNotEmpty()) {
            floats += pendingFloats
            pendingFloats.clear()
        }

        val type = ctx?.type ?: EpubParaType.BODY
        val hasIndentDecl = style.rawDeclarations.containsKey("text-indent")
        /* 🔴 居中段必须零缩进：`withIndent` 把全角空格拼进正文，而排版层的居中是
         * `(visibleWidth - desiredWidth) / 2`，desiredWidth 含缩进 ⇒ 文字整体右移 1 字。
         * 许多书在 `body{text-indent:2em}` 里声明缩进，居中的题记/署名会继承到 ——
         * 必须在这里掐掉，不能指望排版层（它看到的是已经折算好的 Float）。 */
        val align = alignOf(style)
        val indentEm = when {
            align == EpubParaAlign.CENTER -> 0f
            /* P4-3：首字下沉段零缩进（书没显式声明时）。大字自己就是行首视觉起点，
             * 再叠 2 字符缩进会把首行文字推到半个大字之后，看图就像「缩进错乱」。 */
            floats.any { it.isLetter } && !hasIndentDecl -> 0f
            // SETTINGS：书籍的缩进一律不看，直接用阅读器缩进
            !layoutSource.useBookFlow -> defaultIndentEm
            // 显式声明优先：`p:first-child{text-indent:0}` 就是靠这条生效
            hasIndentDecl -> (style.textIndentPx / paraFontSize).coerceAtLeast(0f)
            type == EpubParaType.BODY -> defaultIndentEm
            else -> 0f
        }
        // 🔴 标题的默认上下留白：浏览器 UA 样式表给 h1..h6 带 margin，而
        // [EpubStyleComputer] 的标签默认表只给了字号/字重（没有 margin）。不兜底的话
        // 一本书里若没写 `h1{margin:...}`，标题会紧贴上一段正文，看起来像没分段。
        val hasMargin = style.rawDeclarations.keys.any { it.startsWith("margin") }
        val headingFallback = type == EpubParaType.HEADING && !hasMargin
        val spacingFromBook = layoutSource.useBookSpacing
        /* 图题/图注的留白是「贴着图片」的语义，不是普通段距：
         * 图题在上 ⇒ 段后紧、段前松；图注在下 ⇒ 段前紧、段后松。
         * 书里若自己写了 margin（多看模板基本都写）就以书为准。 */
        val role = ctx?.role ?: EpubParaRole.BODY_TEXT
        val captionFallback = role != EpubParaRole.BODY_TEXT && !hasMargin
        result += EpubParagraph(
            type = type,
            text = text,
            level = ctx?.level ?: 0,
            indentEm = indentEm,
            align = align,
            spaceBeforeEm = when {
                !spacingFromBook -> 0f
                headingFallback -> 0.8f
                captionFallback && role == EpubParaRole.IMAGE_SUBTITLE -> 0.1f
                captionFallback && role == EpubParaRole.IMAGE_MAINTITLE -> 0.3f
                /* P4-1：padding 垂直部分也进段距。盒子背景要把 padding 一起涂上，
                 * 如果 padding 不占高度，背景块会和文字一样高 —— 那正是「有底色但看起来
                 * 像没内边距」的原因。margin 早已在这里消费，两者相加不会重复。 */
                else -> ((style.margin.topPx + style.padding.topPx) / paraFontSize)
                    .coerceIn(0f, maxSpaceEm)
            },
            spaceAfterEm = when {
                !spacingFromBook -> 0f
                hardBreak -> 0f
                headingFallback -> 0.4f
                captionFallback && role == EpubParaRole.IMAGE_SUBTITLE -> 0.3f
                captionFallback && role == EpubParaRole.IMAGE_MAINTITLE -> 0.1f
                else -> ((style.margin.bottomPx + style.padding.bottomPx) / paraFontSize)
                    .coerceIn(0f, maxSpaceEm)
            },
            sizeScale = if (layoutSource.useBookFontSize) {
                (paraFontSize / baseTextSizePx).coerceIn(0.4f, 4f)
            } else {
                1f
            },
            /* P4-8：书籍行距（em）。`lineHeightPx` 是 compute 阶段折算的 px 值
             * （可继承，`body{line-height:1.5em}` 会传给每个段落），
             * 换回 em 存 —— 落盘后与字号解耦。0 = 书里没写。 */
            lineHeightEm = style.lineHeightPx
                ?.takeIf { it > 0f && paraFontSize > 0f }
                ?.let { (it / paraFontSize).coerceIn(0.5f, 6f) }
                ?: 0f,
            color = style.color?.takeIf { it != baseTextColor },
            runs = runs,
            className = ctx?.className,
            hardBreak = hardBreak,
            /* P4-12：分页控制。`page-break-*` 此前解析了但**没有任何消费者**，
             * 而 `page-break-inside: avoid` 正是作者对「这段别切开」的显式要求 ——
             * 比「有边框就猜它是卡片」可靠。 */
            pageBreak = (if (style.pageBreakBefore == EpubBreak.Always) {
                EpubParagraph.BREAK_BEFORE
            } else {
                0
            }) or (if (style.pageBreakAfter == EpubBreak.Always) {
                EpubParagraph.BREAK_AFTER
            } else {
                0
            }) or (if (style.pageBreakInside == EpubBreakInside.Avoid) {
                EpubParagraph.KEEP_TOGETHER
            } else {
                0
            }),
            role = role,
            /* P4-1：盒子。`padding` 的 em 在 compute 阶段已按本段字号折成 px，
             * 这里不再乘 `sizeScale`（乘了会二次缩放，块边距比书里写的大一圈）。
             * P4-10：宽度按祖先链累乘（见 [boxWidthPercent]）。 */
            box = EpubBox.of(
                style,
                widthPercent = boxWidthPercent(style),
                baseTextSizePx = baseTextSizePx
            ),
            /* P4-3：绕排障碍（图片绕排 / 首字下沉）。 */
            floats = floats,
            /* P4-5：行内图。（`toList` 而非直接给引用：`inlineImages` 会被复用清空，
             * 直接把同一个 ArrayList 交出去，段落手里的列表会跟着变空。） */
            imageSrcs = if (inlineImages.isEmpty()) emptyList() else inlineImages.toList(),
            /* P4-6：脚注点击动作，与 [imageSrcs] 等长同序（空串 = 这一张无动作）。 */
            imageClicks = if (inlineImageClicks.all { it.isEmpty() }) {
                emptyList()
            } else {
                inlineImageClicks.toList()
            },
            /* P4-7：本段的内嵌字体（已解压到本机）。null = 系统字体。 */
            fontPath = resolveFontPath(style),
            /* P4-14：作者显式写的 `letter-spacing`。0 = 没写，正文的疏密完全交给
             * 阅读器的全局「字间距」设置（那一份已经压在 `contentPaint` 上）。
             *
             * 🔎 「写了 0」与「没写」在这里是**同一个值**：`Float` 字段表达不了
             * 「有没有写」，两者的处理也一致（都不叠加）。想区分得换成
             * `Float?` 或加布尔位 —— 目前没有这个需求，别在注释里假装区分了。 */
            letterSpacingPx = style.letterSpacingPx,
            /* P4-14：文字阴影（继承属性，父层写了 body 的标题也会带上）。 */
            textShadow = style.textShadow,
            /* P4-14：`::first-line` 折出来的首行样式（绝大多数段落为 null）。 */
            firstLineStyle = ctx?.firstLine,
            /* P4-16：作者显式写的 `word-spacing`（同 `letter-spacing`，0 = 没写）。 */
            wordSpacingPx = style.wordSpacingPx
        )
        inlineImages.clear()
        inlineImageClicks.clear()
    }

    /**
     * 没有正文可挂的浮动图片：退化成普通图片段（**只由 [build] 收尾调用**）。
     *
     * `float` 只在**有行内内容**要绕排时有意义。整章到最后都没出现能绕排的段落
     * （例如章末孤零零一张 `.duokan-float-left` 图）时，如果不退化，图片会凭空消失 ——
     * 观感上比「没有绕排」严重得多。
     *
     * 🔴 不能在 [flush] 的空白分支里调用：那里的空白段基本是源码缩进，
     * 一调用就会把本该绕排的图提前吃成独立图片段。
     */
    private fun flushFloatsAsImage() {
        if (pendingFloats.isEmpty()) return
        pendingFloats.forEach { float ->
            val src = float.imageSrc ?: return@forEach
            result += EpubParagraph(
                type = EpubParaType.IMAGE,
                text = "",
                align = EpubParaAlign.CENTER,
                spaceBeforeEm = 0.3f,
                spaceAfterEm = 0.3f,
                imageSrc = src,
                // EpubParagraph 的比例是 1..100，绕排层存的是 0..1
                widthPercent = if (float.widthPercent > 0f) float.widthPercent * 100f else 0f
            )
        }
        pendingFloats.clear()
    }

    /**
     * 空白折叠 + run 生成。
     *
     * 两步合一：折叠时同步搬 `charStyles`，保证 run 下标与最终 `text` 对齐。
     * 规则与浏览器 `white-space: normal` 一致，额外一条中文惯例：
     * **空格两侧都是 CJK 就删掉**（源文件 `</span>\n<span>` 之类的排版换行不该在中文里留缝）。
     */
    private fun normalize(paraFontSize: Float): Pair<String, List<EpubRun>> =
        normalizeChars(chars, charStyles, paraFontSize)

    /**
     * 同上，但源是显式的字符/样式序列（P4-10）。
     *
     * 表格单元格不能累加进 builder 的缓冲再整体 normalize（那会让一格的下半截
     * 混进下一格），必须「走一格、取一段、 normalize 一段」。抽参数而不是复制逻辑 ——
     * 两份折叠/裁剪规则迟早会分叉，而这类分叉是「选定/Search 偏移错位」的经典源头。
     */
    private fun normalizeChars(
        src: CharSequence,
        srcStyles: List<RunStyle?>,
        paraFontSize: Float
    ): Pair<String, List<EpubRun>> {
        val n = src.length
        val text = StringBuilder(n)
        val styles = ArrayList<RunStyle?>(n)
        var i = 0
        var pendingSpace = false
        var pendingStyle: RunStyle? = null
        while (i < n) {
            val c = src[i]
            if (isCollapsibleSpace(c)) {
                if (!pendingSpace) {
                    pendingSpace = true
                    pendingStyle = srcStyles.getOrElse(i) { null }
                }
                i++
                continue
            }
            if (pendingSpace) {
                // 行首不留空格；中文之间不留空格
                if (text.isNotEmpty() && !(isCjk(text[text.length - 1]) && isCjk(c))) {
                    text.append(' ')
                    styles.add(pendingStyle)
                }
                pendingSpace = false
            }
            text.append(c)
            styles.add(srcStyles.getOrElse(i) { null })
            i++
        }
        /* 段首/段尾的全角空格必须裁掉。
         *
         * 大量中文 EPUB 是靠作者手打 `　　` 做首行缩进的（`getBody` 之后这些空格是正文的一部分）。
         * 本层的缩进由 [EpubParagraph.indentEm] 表达，不裁就会与 P2-4 拼的缩进叠加成 4 个字。
         * 现状 `ContentProcessor` 的 `str.trim { it.code <= 0x20 || it == '　' }` 也在做同一件事。
         * 行内/行尾的空格已被上面的 pendingSpace 吃掉，这里只剩全角空格要处理。 */
        var begin = 0
        var end = text.length
        while (begin < end && (text[begin] == '　' || text[begin] == ' ')) begin++
        while (end > begin && (text[end - 1] == '　' || text[end - 1] == ' ')) end--
        val trimmed = if (begin == 0 && end == text.length) {
            text.toString()
        } else {
            text.substring(begin, end)
        }
        val trimmedStyles = if (begin == 0 && end == styles.size) styles else styles.subList(begin, end)
        return trimmed to buildRuns(trimmedStyles, paraFontSize)
    }

    private fun buildRuns(styles: List<RunStyle?>, paraFontSize: Float): List<EpubRun> {
        val runs = ArrayList<EpubRun>()
        var start = -1
        var current: RunStyle? = null
        fun close(end: Int) {
            val c = current ?: return
            if (start in 0 until end && c.isStyled(paraFontSize)) {
                runs += c.toRun(start, end, paraFontSize)
            }
        }

        styles.forEachIndexed { index, style ->
            if (current == null) {
                current = style
                start = index
                return@forEachIndexed
            }
            if (style != current) {
                close(index)
                current = style
                start = index
            }
        }
        close(styles.size)
        return runs
    }

    private fun isCollapsibleSpace(c: Char): Boolean =
        c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000C' || c == '\u000B'

    private fun isCjk(c: Char): Boolean {
        val cp = c.code
        return cp in 0x2E80..0x9FFF ||   // CJK 部首/标点/假名/统一表意
            cp in 0xF900..0xFAFF ||      // CJK 兼容表意
            cp in 0xFE30..0xFE4F ||      // CJK 兼容形式
            cp in 0xFF00..0xFFEF         // 全角/半角形式（含全角标点）
    }

    private companion object {
        /**
         * 仍算「行内」的 `display` 取值（P4-5）。
         *
         * `inline`/`inline-block`/`inline-flex` 之外的一切显式声明都当成块级处理：
         * 作者写 `display:block` 就是要求这张图另起一块，行内化会直接违背意图。
         */
        val inlineDisplays = setOf("inline", "inline-block", "inline-flex")
    }
}
