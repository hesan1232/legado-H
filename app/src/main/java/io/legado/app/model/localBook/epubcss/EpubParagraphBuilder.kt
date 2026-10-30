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
    private val layoutSource: EpubLayoutSource = EpubLayoutSource.BOOK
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
        val dropCap: DropCapSpec? = null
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
        val link: String?
    ) {
        fun toRun(start: Int, end: Int, paraFontSizePx: Float): EpubRun = EpubRun(
            start = start,
            end = end,
            bold = bold,
            italic = italic,
            sizeScale = if (paraFontSizePx > 0f) fontSizePx / paraFontSizePx else 1f,
            color = color,
            underline = underline,
            link = link
        )

        fun isStyled(paraFontSizePx: Float): Boolean =
            bold || italic || underline || link != null || color != null ||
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

    /** 全书 `::first-letter` 规则（[EpubStyleComputer.matchRules] 会跳过它们，这里单独用） */
    private var firstLetterRules: List<EpubCss.Rule> = emptyList()

    private lateinit var computer: EpubStyleComputer
    private lateinit var matched: IdentityHashMap<Element, MutableList<EpubCss.Rule>>
    private lateinit var baseHref: String
    private lateinit var rootStyle: EpubComputedStyle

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

        val rules = computer.collectRules(root, baseHref)
        firstLetterRules = rules.filter { it.firstLetter }
        verticalWriting = rules.any { rule ->
            rule.declarations.any { d ->
                d.name.endsWith("writing-mode") && d.value.trim().startsWith("vertical", true)
            }
        }
        matched = computer.matchRules(root, rules)
        // 根样式：不继承任何外部样式，字号锚在 baseTextSizePx
        val parentStyle = EpubComputedStyle(fontSizePx = baseTextSizePx)
        rootStyle = computer.compute(root, parentStyle, rulesOf(root), baseHref)
        if (!rootStyle.isHidden) {
            // 链接靠参数下传而非栈：`<a><span>x</span></a>` 的 span 上没有 href
            walk(root, parentStyle, null)
        }
        flush()
        /* 到这里还有没被任何段落领走的浮动图 ⇒ 本章在浮动图之后**再没有正文**了。
         * 此时它确实没有绕排对象，退化成普通图片段（图必须显示，丢图比不绕排严重得多）。
         * 位置也正好：它后面本来就没有内容。 */
        flushFloatsAsImage()
        return result
    }

    private fun rulesOf(element: Element): List<EpubCss.Rule> = matched[element] ?: emptyList()

    private fun walk(element: Element, parentStyle: EpubComputedStyle, link: String?) {
        val style = computer.compute(element, parentStyle, rulesOf(element), baseHref)
        if (style.isHidden) return

        val tag = element.normalName()
        when (tag) {
            // 这些标签里的东西不是正文，且 `getBody` 只删了 script/style，保险起见再挡一次
            "script", "style", "title", "head", "link", "meta" -> return
            "br" -> {
                // 硬换行：结束当前段，且该段不追加段后距
                flush(hardBreak = true)
                return
            }
            "img" -> {
                /* P4-6：脚注锚点。`<a class="duokan-footnote" href="#id"><img note.png></a>`
                 * 读到 img 时 `link` 就是那个 `#id`，本章表里能查到内容才算脚注。
                 * 查不到（跨文件锚点 / 不是脚注只是普通内链）就给 null，行为与改造前一致。 */
                val footnote = EpubFootnote.resolveText(link, footnoteTexts)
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
        }

        val childLink = when {
            tag == "a" && element.hasAttr("href") -> element.attr("href").trim().ifBlank { link }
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
        if (isBlock) {
            // 父块里已经累积的文本先落地（它属于父块的样式）
            flush()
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
                    dropCap = dropCapOf(element, style)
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
            imageSrc = src,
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
            v.endsWith("px") -> number("px") ?: 0f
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
        inlineImages += src
        /* 🔴 无条件 push（无动作时是空串）：两个列表必须等长，下标才对得上。 */
        inlineImageClicks += footnote?.let { EpubFootnote.clickOf(it) }.orEmpty()
        appendText(EpubParagraph.INLINE_IMAGE_PLACEHOLDER, style, link)
    }

    private fun addImage(element: Element, style: EpubComputedStyle, footnote: String? = null) {
        val src = element.attr("src").trim()
        if (src.isEmpty()) return
        // 图片块：上下留白各 0.3em；图注紧随其后时会由图注自己的段前距接管
        val classChain = classChainOf(element)
        val bleedEdges = EpubDuokanCompat.bleedEdgesOfStyles(style)
            .takeIf { it != 0 }
            ?: (stack.reversed().firstNotNullOfOrNull { it.bleedEdges.takeIf { e -> e != 0 } } ?: 0)
        val kind = EpubDuokanCompat.imageKindOf(classChain, bleedEdges)
        val align = when (style.textAlign) {
            EpubTextAlign.Center -> EpubParaAlign.CENTER
            EpubTextAlign.End -> EpubParaAlign.END
            EpubTextAlign.Start -> EpubParaAlign.CENTER // 图片默认居中（多看/Reeden 一致）
            EpubTextAlign.Justify -> EpubParaAlign.JUSTIFY
        }
        result += EpubParagraph(
            type = EpubParaType.IMAGE,
            text = "",
            align = align,
            spaceBeforeEm = if (kind == EpubImageKind.BLEED) 0f else 0.3f,
            spaceAfterEm = if (kind == EpubImageKind.BLEED) 0f else 0.3f,
            imageSrc = src,
            imageKind = kind,
            bleedEdges = bleedEdges,
            widthPercent = EpubDuokanCompat.widthPercentOf(style),
            className = element.className().ifBlank { null },
            /* P4-1：图片容器也可能有底色（`.duokan-image-gallery{background:#f5f5f5}`），
             * 图集和整页底图就靠它。盒子画在这个图片段的整行范围上。 */
            box = EpubBox.of(style),
            /* P4-6：`<p><a href="#fn"><img note.png></a></p>` 这种孤立图标走的是
             * 独立图片段（没有相邻文字），点击动作同样要带上。 */
            imageClicks = if (footnote == null) emptyList() else listOf(EpubFootnote.clickOf(footnote))
        )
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
            link = link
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
        val align = if (!layoutSource.useBookFlow) {
            defaultAlign
        } else when (style.textAlign) {
            EpubTextAlign.Center -> EpubParaAlign.CENTER
            EpubTextAlign.End -> EpubParaAlign.END
            EpubTextAlign.Justify -> EpubParaAlign.JUSTIFY
            // `start`/`left` 走阅读器的两端对齐偏好（中文正文的既定行为）
            EpubTextAlign.Start -> defaultAlign
        }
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
            color = style.color?.takeIf { it != baseTextColor },
            runs = runs,
            className = ctx?.className,
            hardBreak = hardBreak,
            role = role,
            /* P4-1：盒子。`padding` 的 em 在 compute 阶段已按本段字号折成 px，
             * 这里不再乘 `sizeScale`（乘了会二次缩放，块边距比书里写的大一圈）。 */
            box = EpubBox.of(style),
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
            }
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
    private fun normalize(paraFontSize: Float): Pair<String, List<EpubRun>> {
        val src = chars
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
                    pendingStyle = charStyles[i]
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
            styles.add(if (i < charStyles.size) charStyles[i] else null)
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
