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
    /**
     * 书籍 CSS 的 `line-height`（em，相对本段字号）（P4-8）。
     *
     * 多看系制书几乎都在样式表里写 `body{line-height:1.5em}`、
     * `.box-note{line-height:1.35em}` —— 没有这个字段的年代，排版层的行进距
     * 只能用 `textHeight * 阅读器行距`，书籍声明的行距被整个丢掉，
     * 真机表现就是「制作说明的小字行行叠在一起」。
     *
     * 0 = 书里没写（绝大多数网络小说转的 EPUB），排版层回退阅读器行距设置。
     */
    val lineHeightEm: Float = 0f,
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
    /**
     * [EpubParaType.IMAGE] 专用：HTML 属性写死的展示宽度 px（P4-26b），0 = 未指定。
     *
     * `<img src="logo.png" width="120"/>` 的老派写法里，无单位数字是 **CSS px 展示宽**
     * （HTML presentational hint ≈ `width:120px`），不是坐标、更不是比例。
     * 《龙族Ⅰ》序幕的 `logo.png` 自然尺寸 1500×1500，只认 `%` 的旧判据把它当
     * 「作者没指定」→ 按自然尺寸缩到版心宽 → 一张满屏的方块图把章节标题顶走
     * （多看按 120px 显示一个小 logo）。
     *
     * 存**原始 CSS px**，density 折算放在排版层（本类要进 JVM 单测，
     * `Resources.getSystem()` 起不来）。SVG 的 `<image width="600">` 是 viewBox
     * 坐标，builder 侧不下这个字段。
     */
    val attrWidthPx: Float = 0f,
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
     * 分页控制（P4-12）：`page-break-before/after/inside` 的位掩码。
     *
     * | 位 | 常量 | CSS | 排版行为 |
     * |---|---|---|---|
     * | 1 | [BREAK_BEFORE] | `page-break-before: always` | 本段之前换页 |
     * | 2 | [BREAK_AFTER] | `page-break-after: always` | 本段之后换页 |
     * | 4 | [KEEP_TOGETHER] | `page-break-inside: avoid` | 整段不许被页边界切开 |
     *
     * 🔴 这三个值此前**解析了但零消费**（`EpubComputedStyle` 里有字段、没人读），
     * 而`page-break-inside: avoid` 正是书籍作者对「块原子性」的**显式要求**，
     * 比 P4-12 靠「有边框就猜它是个卡片」可靠得多。多看制书的卷首/扉页几乎都写它。
     */
    val pageBreak: Int = 0,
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
    val imageClicks: List<String> = emptyList(),
    /**
     * 容器盒子（P4-7）：**祖先块级元素**的可见盒子，多个段落共享同一个实例。
     *
     * 典型场景是多看的制作说明页：
     * ```
     * div.zzsm { background:rgba(247,250,249,.8); border:1px solid; border-radius:28px; padding:1em }
     *   ├── h2.zzsm1  制作说明
     *   ├── p.zzsm1   道诡异仙
     *   └── p.zzsm2   狐尾的笔·著 …
     * ```
     * 旧实现只把 `box` 挂在段落上，`<div>` 自己不是段落 ⇒ 整块底色、圆角边框**全丢**，
     * 真机上只剩几行没有任何装饰的黑字。
     *
     * ## 与 [box] 的分工
     *
     * | | [box] | [containerBox] |
     * |---|---|---|
     * | 来源 | 本段自身的样式 | 最近一层有可见盒子的块级祖先 |
     * | 行宽 | 收缩本段可用宽度 | 同样收缩（容器 padding 必须让出，否则文字压边） |
     * | 绘制 | 本段所有行 | 容器涉及的所有段落的行，拼成一个大矩形 |
     * | 边框/圆角 | 段自身首末行 | 容器首段首行 / 末段末行 |
     *
     * 两者都有时行宽按 [box] 算（更内层更具体），绘制按 [containerBox]
     * （外层底色要铺满，内层若也有底色，那一层由 [box] 继续画在其上）。
     */
    val containerBox: EpubBox? = null,
    /** 本段是不是 [containerBox] 覆盖的**第一段**（决定上边框与上圆角） */
    val containerFirst: Boolean = false,
    /** 本段是不是 [containerBox] 覆盖的**最后一段**（决定下边框与下圆角） */
    val containerLast: Boolean = false,
    /**
     * 表格列模型（P4-10）：非空 = 这一段是一条**表格行**（`<tr>`）。
     *
     * 各格的纯文本顺序拼接成本段的 [text]（**不加任何填充字符**），每一格的
     * 边界/列宽/对齐记在这里，由排版层按「绝对 x 起点」逐格绘制。
     *
     * 🔴 这取代了 P4-7d 的「补全角空格」旧方案：空格进正文会污染 [text]
     * （字数统计、搜索高亮、TTS 偏移全部多出几个不存在的全角空格），
     * 而「另一列从哪个 x 开始」本来就是排版层的坐标问题，不该用字符表达。
     */
    val cells: List<EpubTableCell> = emptyList(),
    /**
     * 图集块（P4-11）：非空 = 这一段是**一整个画廊**。
     *
     * 与「23 个 [EpubParaType.IMAGE] 段」的分工：多看把 `div.duokan-image-gallery`
     * 当**单页块 + 页内横向翻帧**，一帧一屏；逐张出图会变成 23 屏长的竖排长卷
     * （真机表现：翻 20 多页全是图，且每张图下面各带一段图题）。
     *
     * 有了这个字段，排版层只需为它开一页、绘制层画当前帧，帧的切换与圆点全在
     * 那一页内部完成 —— 逐帧成段的老做法做不到「一帧一屏」。
     */
    val gallery: EpubGallery? = null,
    /**
     * 音视频块（P4-11）：非空 = 这一段是一个可点击播放的媒体块。
     *
     * 多看/EPUB3 的 `<audio>` / `<video>` / `a.duokan-audio` 在压平路径里会被整段
     * 丢掉（不是已知标签 ⇒ 递归子节点 ⇒ 只剩 `<source>` 里没有正文）——
     * 用户看到的是「这一页什么都没有」。这里把它变成一个居中的可点块。
     */
    val media: EpubMedia? = null,
    /**
     * 本段该用哪个内嵌字体文件的本机绝对路径（P4-7）。
     *
     * 来自 `@font-face` + `font-family` 的字体回退匹配，文件在生成结构化数据时
     * 已由 `EpubFontStore` 从 zip 解压到缓存目录 —— 这里存**路径**而不是族名，
     * 是因为排版/绘制阶段拿不到 zip（也拿不到 CSS），只有落盘缓存里的字符串可信。
     *
     * null = 用阅读器设置的正文字体（绝大多数网络小说）。
     */
    val fontPath: String? = null,

    /**
     * 作者显式写的 `letter-spacing`（px，P4-14）。**0 = 没写**。
     *
     * 与阅读器的全局「字间距」是两件事：全局那份压在 `contentPaint` 上、
     * 作用于**所有**文本；这一份只作用于**这一段**，且叠加在全局之上
     * —— 书的排版意图（题注、封面副标题拉宽）不能被用户设置抹掉。
     */
    val letterSpacingPx: Float = 0f,

    /**
     * 作者显式写的 `word-spacing`（px，P4-16）。**0 = 没写**。
     *
     * 与 [letterSpacingPx] 的区别是**作用对象**：`letter-spacing` 加在每个字之间，
     * `word-spacing` 只加在**空格**（U+0020）上。中文正文没有空格 ⇒ 对中文几乎无效，
     * 它是西文书（尤其制书模板里 `word-spacing:0.1em` 拉宽排版）才用得上的属性。
     *
     * 🔴 与两端对齐的「词间距拉伸」不是一回事：那是排版算出来的余量分配
     * （`TextLine.wordSpacing`），这里存的是**作者意图**，两者在绘制时相加。
     */
    val wordSpacingPx: Float = 0f,

    /**
     * P4-14：整段的 `text-shadow`。null = 没有。
     *
     * 放在段落而不是 [runs] 上，是因为这条声明绝大多数写在块级元素上
     * （标题、题注），没必要为了它给每个字符都建一个 run 对象。
     */
    val textShadow: EpubTextShadow? = null,

    /**
     * P4-14：`::first-line` 的首行样式。null = 作者没写。
     *
     * 只在**本段真正渲染出来的第一行**生效；跨页时被分页切开的下半段
     * 不再算首行（CSS 语义如此，浏览器也不会给它的第一行套 `::first-line`）。
     */
    val firstLineStyle: EpubFirstLineStyle? = null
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
    val isGallery: Boolean get() = gallery != null && gallery.frames.isNotEmpty()
    val isMedia: Boolean get() = media != null
    val isBlank: Boolean get() = text.isBlank() && !isImage
    val isEmptyLine: Boolean get() = type == EpubParaType.HR

    /** 标题段（需要走标题绘制路径） */
    val isHeading: Boolean get() = type == EpubParaType.HEADING

    /** 出血图（P2-7）：排版时越过页边距，按 [bleedEdges] 决定越哪几边 */
    val isBleed: Boolean get() = isImage && bleedEdges != 0

    /**
     * 必须独占一页的图（图集单元 / 全屏页）。
     *
     * 🔴 **不含出血图**（P4-7 修正）：出血只决定「画到屏幕边缘」，不决定「占掉整页」。
     * 多看制书几乎每章开头都有一条 `div.logo{duokan-bleed:lefttopright}` 的窄装饰条，
     * 把它算成独占页就会「排完一小条图就换页」。真正占满整页的出血大图不需要这条规则 ——
     * 它的高度等于可用高度，下一段自然排不下。
     */
    val needsOwnPage: Boolean
        get() = isImage && imageKind.needsOwnPage

    /** 图题/图注（跟随图片，不参与正文段距） */
    val isCaption: Boolean get() = role != EpubParaRole.BODY_TEXT

    /** 本段是否含行内图（排版层据此把 `srcList` 传下去） */
    val hasInlineImage: Boolean get() = imageSrcs.isNotEmpty()

    /** 本段是一条表格行（P4-10）—— 排版层走列模型，不走普通断行 */
    val isTableRow: Boolean get() = cells.isNotEmpty()

    companion object {
        /** `page-break-before: always`（[pageBreak] 位 1） */
        const val BREAK_BEFORE = 1

        /** `page-break-after: always`（[pageBreak] 位 2） */
        const val BREAK_AFTER = 2

        /** `page-break-inside: avoid`（[pageBreak] 位 4） */
        const val KEEP_TOGETHER = 4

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

        /**
         * 图片点击动作的属性名（P4-35）。
         *
         * 书源正文的写法是 `<img src="url,{'click':'fqTap(...)','style':'text'}">`
         * —— 选项串挤在 `src` 里，这是压平路径的历史约定（`AppPattern.imgPattern`
         * + `paramPattern` 拆）。EPUB 侧没有这套东西，所以结构化路径复用的
         * [EpubParagraphBuilder] 只认纯 `src` + `<a href>`：书源走精排后
         * **点击动作整条丢失**，段评气泡看得见、点不动。
         *
         * 解法是**在入口处搬家**：[io.legado.app.help.book.ContentImgOptions] 用字符串级
         * 正则（与压平路径同构，能容忍属性值里的 `"`）把选项串拆成 `data-img-*` 属性，
         * builder 再读这里 → [imageClicks]。
         *
         * 🔴 必须在 `Jsoup.parse` **之前**做：`src="…"para"…"` 这种写法按 HTML 规范
         * 属性在第一个 `"` 就结束了，jsoup 会把后半截当成别的属性 —— 等拿到 DOM 再拆
         * 已经来不及，地址早被砍断。
         */
        const val IMG_CLICK_ATTR = "data-img-click"

        /** 书源选项串里的 `width`（同 [IMG_CLICK_ATTR] 的搬家通道） */
        const val IMG_WIDTH_ATTR = "data-img-width"

        /** 书源选项串里的 `style`（`text` = 行内，其余 = 独立图；本层只作记录） */
        const val IMG_STYLE_ATTR = "data-img-style"
    }
}

/**
 * 表格的一个单元格（P4-10）。
 *
 * 只带「排版层无法凭.fragment猜出来」的信息：文本、行内样式、列宽、对齐、字号。
 * 其余（颜色/加粗）已经在 [runs] 里，跟着 [text] 一起走。
 *
 * @param widthPx 该格的列宽 px。**由 builder 在整表范围内取每列最大值后写定**
 *   —— 排版层逐段排版，看不到同一列的其它行，不可能自己算出列宽。
 * @param align 本格自身的 `text-align`（`td.role{text-align:center}` 那种）
 * @param padEndPx 本格之后到下一列之间的留白（不写字），让列之间有点呼吸感
 */
data class EpubTableCell(
    val text: String,
    /** 行内样式区间，偏移相对**本格的 [text]**（不是整段的 [EpubParagraph.text]） */
    val runs: List<EpubRun> = emptyList(),
    val align: EpubParaAlign = EpubParaAlign.START,
    val widthPx: Float = 0f,
    val sizeScale: Float = 1f,
    val padEndPx: Float = 0f
) {
    val length: Int get() = text.length
}

/**
 * 图集块（P4-11）。
 *
 * 来源是多看的 `div.duokan-image-gallery`（参考实现 用 `-legado-image-gallery`），
 * 里面一串 `div.duokan-image-gallery-cell`，每格 = 一张图 + 图题 + 图注。
 *
 * ## 为什么整体建模，而不是复用「一张图一段」
 *
 * 看 `gallery.xhtml` 的真身就明白了（诡秘之主插图版，23 格）：
 * ```
 * <div class="duokan-image-gallery gallery-pic">
 *   <div class="duokan-image-gallery-cell">
 *     <img src="../Images/00.jpg"/>
 *     <p class="duokan-image-maintitle">22全途径魔药徽章UI设计</p>
 *   </div>
 *   … 另 22 格
 * </div>
 * ```
 * 逐格成段 = 23 张图的竖排长卷：每张都要占满一页（`gallery-cell` 有独占页语义），
 * 图题被排到下一张图的后面，翻二十多页才走完一处插图集。多看侧是**一帧一屏、
 * 左右滑动翻帧、下方圆点**，所以这里必须先把「23 帧」作为一个整体收下来。
 */
data class EpubGallery(
    val frames: List<EpubGalleryFrame>
) {

    val size: Int get() = frames.size

    val isEmpty: Boolean get() = frames.isEmpty()
}

/**
 * 画廊里的一帧。
 *
 * @param src 图片 href（已按章节所在资源绝对化，与 [EpubParagraph.imageSrc] 同一口径）
 * @param title `duokan-image-maintitle`，通常在图**下方**显示
 * @param subtitle `duokan-image-subtitle`，图注，比标题小一号
 */
data class EpubGalleryFrame(
    val src: String,
    val title: String? = null,
    val subtitle: String? = null
)

/**
 * 音视频块（P4-11）。
 *
 * @param kind 音频 / 视频 —— 决定播放器（`MediaPlayer` vs `VideoView`）
 * @param src 媒体文件 href（已绝对化），运行时由 `EpubMediaFile` 从 zip 解到缓存目录
 * @param poster `<video poster="…">` 封面图，可空。有就画在块里，没有就只画图标
 * @param label 给用户看的标题：`title` 属性 → 链接文字 → 文件名
 */
data class EpubMedia(
    val kind: Kind,
    val src: String,
    val poster: String? = null,
    val label: String? = null
) {

    enum class Kind { AUDIO, VIDEO }

    val isVideo: Boolean get() = kind == Kind.VIDEO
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

    /**
     * 是否必须从新页开始（且之后也换页）。
     *
     * 🔴 `BLEED` 不在其中（P4-7）：出血只说明「越过页边距画到屏幕物理边缘」，
     * 与「这一页被这张图占掉」是两件事。出血图后面紧接正文是正常版面。
     */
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

    /** 图集块（P4-11）：独占一页 + 页内横向翻帧，见 [EpubParagraph.gallery] */
    GALLERY,

    /** 音视频块（P4-11）：居中可点播放，见 [EpubParagraph.media] */
    MEDIA,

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
    val link: String? = null,
    /**
     * 上下标（P4-12）：[SCRIPT_NONE] / [SCRIPT_SUPER] / [SCRIPT_SUB]。
     *
     * 为什么单独一个字段而不是并进 `sizeScale`：缩字号只让字变小，**基线不动** ——
     * 脚注标记 `[1]` 会压在「字腰」上，看起来像加粗的正文。浏览器是「缩到 0.75 +
     * 基线上移」两件事一起做，所以这里也必须两件都有。
     *
     * 落盘兼容：`R|` 行第 10 个字段，老缓存读不到就按 0 处理（见 `EpubStructuredContent`），
     * **不需要升 HEADER** —— 加在尾部、读侧宽容，正是当初设计行格式时的约定。
     */
    val script: Int = SCRIPT_NONE
) {

    val isStyled: Boolean
        get() = bold || italic || underline || link != null ||
            color != null || script != SCRIPT_NONE ||
            kotlin.math.abs(sizeScale - 1f) > 0.001f

    val length: Int get() = end - start

    companion object {
        const val SCRIPT_NONE = 0
        const val SCRIPT_SUPER = 1
        const val SCRIPT_SUB = 2
    }
}
