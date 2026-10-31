package io.legado.app.model.localBook.epubcss

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 一章结构化解析的**全部产物**：段落列表 + 章节级的页面背景（P4-7b）。
 *
 * ## 为什么必须有这么一层
 *
 * 页面背景（`body.qmp00{background-image:url(...)}`）是**整章一层**的，不是某一
 * 段的属性。道诡异仙的「内容简介」「第壹卷」页就是 `<h1 style="display:none">`
 * 加一个 `&nbsp;` 段落 —— **段落数为 0**，但整页的底图就是这一章的全部内容。
 * 把背景挂在「首段」上，空章就一个段落都没有，背景随之消失，用户看见的是白页。
 *
 * ## 为什么让它实现 [List]
 *
 * 落盘格式原来返回的是 `List<EpubParagraph>`，几十处调用与测试都按列表用。
 * 实现 [List] 并委托给 [paragraphs] 之后，`.single()` / `[0]` / `isEmpty()` /
 * `forEach` 全部照旧，只有真正需要背景的地方才去点 [pageBackground]。
 *
 * 🔴 [equals] / [hashCode] 必须**委托给段落列表**，不能用 data class 生成：
 * `assertEquals(listOf(...), decoded)` 这类断言按 `List` 语义逐元素比较，
 * data class 会把 `pageBackground` 也算进去，于是「内容一样但一个有背景」
 * 就被判成不相等。
 */
class StructuredChapter(
    val paragraphs: List<EpubParagraph>,
    val pageBackground: EpubPageBackground? = null
) : List<EpubParagraph> by paragraphs {

    override fun equals(other: Any?): Boolean = paragraphs == other

    override fun hashCode(): Int = paragraphs.hashCode()

    override fun toString(): String = paragraphs.toString()
}

/**
 * 结构化章节的落盘编码（P2-3）。
 *
 * ## 为什么不直接缓存「未压平的 HTML」
 *
 * 排版时再跑一遍 `collectRules` + `compute` 需要**同时**拿到 zip 里的 CSS 资源
 * 与阅读器当前字号 —— 前者要求 `EpubFile` 实例还活着（活动章节切换后经常不是），
 * 后者会随用户调字号变化。把已算好的 [EpubParagraph] 落盘，排版侧就只剩反序列化，
 * 不依赖 zip、不依赖 CSS 引擎，也不会因为换字号而反复重解析章节。
 *
 * ## 格式（行式，纯文本，可 grep）
 *
 * ```
 * #EPUBP2
 * #base=20.0
 * P|BODY|0|2.0|J|0.0|0.5|1.0|0|0|duokan-note||PLAIN|0|0.0|BODY_TEXT
 * 正文第一段
 * R|3|5|1|0|1.2||0|
 * P|HEADING|1|0.0|C|0.8|0.4|2.0|0|||PLAIN|0|0.0|BODY_TEXT
 * 第一章
 * ```
 *
 * - `P` 行是段落元数据；**紧随其后的一行固定是该段正文**（不靠前缀识别，正文里出现
 *   `R|` 也不会被误读）；再往后若干 `R` 行是该段的行内样式。
 * - 正文行不加任何转义 —— 它是给人看、给 `grep` 用的（验收判据就是「缓存里能 grep 到
 *   `duokan-` 与 class 值」）。前提是正文里没有换行，而 [EpubParagraphBuilder] 已经
 *   把一切空白折叠掉了。
 * - `cls`/`img`/`link` 三个自由文本字段做 URL 编码，避免 `|` 与换行破坏结构。
 *
 * 🔴 版本号在 [HEADER] 里。**改动段落语义（缩进/对齐/run 含义）必须升版本**，
 * 否则老缓存会被新代码按新语义解读，表现为「改了代码但真机没变」。
 * P2-7 新增 `kind|bleed|widthPct|role` 四个字段 ⇒ 版本 `#EPUBP1` → `#EPUBP2`
 * （老缓存直接读不出来 = 命中不到，自动重算，正是我们要的）。
 * P4-1 新增可选的 `B|` 行（段落盒子）⇒ 版本 `#EPUBP2` → `#EPUBP3`。
 * P4-3 新增可选的 `F|` 行（绕排障碍 / 首字下沉）⇒ 版本 `#EPUBP3` → `#EPUBP4`。
 * P4-5 新增可选的 `I|` 行（行内图 src，与正文占位字符一一对应）⇒ `#EPUBP4` → `#EPUBP5`。
 * P4-6 新增可选的 `C|` 行（图片点击动作 / 脚注）⇒ `#EPUBP5` → `#EPUBP6`。
 * P4-7 新增可选的 `K|` 行（容器盒子）与 `PGB|` 行（页面背景）⇒ `#EPUBP6` → `#EPUBP7`。
 * P4-7b 新增可选的 `FN|` 行（内嵌字体路径）⇒ `#EPUBP7` → `#EPUBP8`。
 * P4-7c `PGB|` 行从「首段组尾部」移到「章节头部」⇒ `#EPUBP8` → `#EPUBP9`。
 *   （不升版的后果：老缓存里 `PGB|` 在段落组尾部，会被新代码当成「未知行跳过」，
 *    背景静默消失，且因为能 decode 成功而**不会重新生成** —— 正是最难查的那种。）
 * P4-8 `P|` 行尾部追加 `lineHeightEm` 字段 ⇒ `#EPUBP9` → `#EPUBP10`。
 *   （追加在尾部而不是插中间：老字段的下标一个都不动，解析按 `size > 16` 容错。）
 */
object EpubStructuredContent {

    const val HEADER = "#EPUBP10"

    private const val KIND_META = "P"
    private const val KIND_RUN = "R"

    /**
     * 段落盒子行，紧跟在若干 `R` 行之后。
     *
     * 🔴 **独立成行而不是塞进 `P` 行**的理由：绝大多数段落没有盒子，
     * 塞进 `P` 行要占 20 个空字段（每段多 40 字节，一本 300 章的书能多出几百 KB），
     * 而且 `P` 行的字段顺序一旦变动，所有老字段的下标都会漂移。
     * 独立行只在有盒子时出现，老格式读起来也还是原样。
     */
    private const val KIND_BOX = "B"

    /**
     * 绕排障碍行（P4-3），紧跟 `B|` 行之后，一段可以有多行（左 float + 右 float）。
     *
     * 字段：`F|side|img|letter|letterSizePx|letterRows|widthPx|heightPx|widthPercent`
     */
    private const val KIND_FLOAT = "F"

    /**
     * 行内图行（P4-5），紧跟 `F|` 行之后，**一段最多一行**。
     *
     * 字段：`I|src1|src2|...`（每个 src 单独 URL 编码），顺序与正文里的占位字符一致。
     *
     * 为什么合成一行而不是一图一行：一段里的行内图通常 1~3 个（图标），
     * 一条 `I|` 行只多 3 字节，比每图一行省得多；而且"顺序"本身就是全部语义，
     * 拆行反而要额外记先后。
     */
    private const val KIND_INLINE_IMG = "I"

    /**
     * 图片点击动作行（P4-6），紧跟在 `I|` 行之后，**一段最多一行**。
     *
     * 字段：`C|click1|click2|...`，每个 click 单独 URL 编码，与 [EpubParagraph.imageSrcs]
     * 等长同序；**空位就是一段连续的 `||`**，表示「这一张没有点击动作」。
     *
     * 🔴 这一行不能合并进 `I|`：`I|` 已经有稳定格式（一个字段一个 src），
     * 混进来要改老字段的解析口径。而「等长同序 + 空串占位」这件事，独立一行表达得更直白。
     *
     * 🔴 解码时**不能**用 `mapNotNull { it.dec() }`（`I|` 行的写法）：空串会被过滤掉，
     * 后面所有 click 的下标整体前移，表现为「点第 2 个脚注弹出第 3 个的内容」。
     * 必须 `map { it.dec().orEmpty() }` 保住空位。
     *
     * 目前唯一的载荷是脚注（`footnote:注释文字`，见 [EpubFootnote]）：文字直接编进
     * click 而不是存 id，理由见 [EpubFootnote] 的类注释（锚点是同文件片段，配对在本章内完成）。
     */
    private const val KIND_CLICK = "C"

    /**
     * 容器盒子行（P4-7），紧跟 `C|` 行之后，**一段最多一行**。
     *
     * 字段：`K|first|last|` + 与 `B|` 完全相同的 23 个盒子字段。
     *
     * 复用 `B|` 的字段顺序（而不是另立一套）是刻意的：容器盒子与段落盒子是同一个
     * [EpubBox]，任何一方加字段都要两边同步，共用 [boxFields] / [parseBox] 就没有
     * 「改了一边忘了另一边」的可能。
     */
    private const val KIND_CONTAINER = "K"

    /**
     * 页面背景行（P4-7），**整章最多一行**，紧跟在 `#base=` 之后、第一个 `P|` 之前。
     *
     * 字段：`PGB|color|img|repeat|sizeType|sizeW|sizeH|posX|posY`
     *
     * 🔴 **必须写在章节头部、不能挂在段落上**：页面背景是 `<body>` 的计算样式，
     * 与段落无关。P4-7 最初把它挂在「章节首段」的组尾部，结果**空章（0 段）没有
     * 地方可挂** —— 而多看系制书里「整页只有一张底图」的章节恰恰就是 0 段
     * （正文只有一个 `display:none` 的隐藏标题）。表现为「简介页/卷首页背景丢失」。
     *
     * 放在头部还有个好处：解码时它是**固定位置**的第 3 行，不需要扫全文。
     */
    private const val KIND_PAGE_BG = "PGB"

    /**
     * 内嵌字体行（P4-7b），**一段最多一行**，只在该段有内嵌字体时出现。
     *
     * 字段：`FN|本机字体文件绝对路径`（URL 编码）。
     *
     * 存路径而不是族名：绘制阶段既拿不到 zip 也拿不到 CSS，只有这里落的字符串可信。
     */
    private const val KIND_FONT = "FN"

    /** 编码后的第一行之后必须跟一行 `#base=`，用于诊断「缓存是不是按另一个字号算的」 */
    private const val BASE_PREFIX = "#base="

    /**
     * 只有段落、没有章节级页面背景时用（测试与旧调用点）。
     *
     * 🔴 不能与 [encodeChapter] 同名：`StructuredChapter` 本身就是一个
     * `List<EpubParagraph>`，两个同名的 `encode` 会重载冲突（`Overload resolution
     * ambiguity`），连 `encode(built, size)` 这种明确的调用都编不过。
     */
    fun encode(paragraphs: List<EpubParagraph>, baseTextSizePx: Float): String =
        encodeChapter(StructuredChapter(paragraphs), baseTextSizePx)

    fun encodeChapter(chapter: StructuredChapter, baseTextSizePx: Float): String {
        val paragraphs = chapter.paragraphs
        val sb = StringBuilder(paragraphs.size * 48)
        sb.append(HEADER).append('\n')
        sb.append(BASE_PREFIX).append(baseTextSizePx).append('\n')
        /* P4-7b：页面背景写在章节头部（理由见 [KIND_PAGE_BG]）。
         * 即便 `paragraphs` 为空也要写 —— 空章正是最需要背景的那种章节。 */
        chapter.pageBackground?.let { bg ->
            sb.append(KIND_PAGE_BG).append('|')
                .append(bg.color?.toString().orEmpty()).append('|')
                .append(bg.background.imageHref.enc()).append('|')
                .append(bg.background.repeat.name).append('|')
                .append(bg.background.size.encType()).append('|')
                .append(bg.background.size.widthOrAuto().encSize()).append('|')
                .append(bg.background.size.heightOrAuto().encSize()).append('|')
                .append(bg.background.position.xPercent.num()).append('|')
                .append(bg.background.position.yPercent.num())
                .append('\n')
        }
        paragraphs.forEach { paragraph ->
            sb.append(KIND_META).append('|')
                .append(paragraph.type.name).append('|')
                .append(paragraph.level).append('|')
                .append(paragraph.indentEm.num()).append('|')
                .append(paragraph.align.name).append('|')
                .append(paragraph.spaceBeforeEm.num()).append('|')
                .append(paragraph.spaceAfterEm.num()).append('|')
                .append(paragraph.sizeScale.num()).append('|')
                .append(paragraph.color?.toString().orEmpty()).append('|')
                .append(if (paragraph.hardBreak) '1' else '0').append('|')
                .append(paragraph.className.enc()).append('|')
                .append(paragraph.imageSrc.enc()).append('|')
                // P2-7：图片块语义 / 出血边 / 宽度比例 / 段落角色
                .append(paragraph.imageKind.name).append('|')
                .append(paragraph.bleedEdges).append('|')
                .append(paragraph.widthPercent.num()).append('|')
                .append(paragraph.role.name)
                // P4-8：书籍行距（em）。追加在尾部，老字段下标不动。
                .append('|').append(paragraph.lineHeightEm.num())
                .append('\n')
            // 正文里的换行在 builder 阶段已被折叠掉；这里兜一道，避免破坏行式结构
            sb.append(paragraph.text.replace('\n', ' ').replace('\r', ' ')).append('\n')
            paragraph.runs.forEach { run ->
                sb.append(KIND_RUN).append('|')
                    .append(run.start).append('|')
                    .append(run.end).append('|')
                    .append(if (run.bold) '1' else '0').append('|')
                    .append(if (run.italic) '1' else '0').append('|')
                    .append(run.sizeScale.num()).append('|')
                    .append(run.color?.toString().orEmpty()).append('|')
                    .append(if (run.underline) '1' else '0').append('|')
                    .append(run.link.enc())
                    .append('\n')
            }
            paragraph.box?.let { box ->
                sb.append(KIND_BOX).append('|').append(boxFields(box)).append('\n')
            }
            /* P4-7：容器盒子。字段与 `B|` 完全相同（复用 [boxFields]），
             * 只在最前面多 `first|last` 两个标记 —— 它们决定上下边框和圆角画在哪一段。 */
            paragraph.containerBox?.let { box ->
                sb.append(KIND_CONTAINER).append('|')
                    .append(if (paragraph.containerFirst) '1' else '0').append('|')
                    .append(if (paragraph.containerLast) '1' else '0').append('|')
                    .append(boxFields(box)).append('\n')
            }
            paragraph.floats.forEach { float ->
                sb.append(KIND_FLOAT).append('|')
                    .append(float.side.name).append('|')
                    .append(float.imageSrc.enc()).append('|')
                    .append(float.letter.enc()).append('|')
                    .append(float.letterSizePx.num()).append('|')
                    .append(float.letterRows).append('|')
                    .append(float.widthPx.num()).append('|')
                    .append(float.heightPx.num()).append('|')
                    .append(float.widthPercent.num())
                    .append('\n')
            }
            /* P4-5：行内图。整个列表合成一行，`src` 各自编码。 */
            if (paragraph.imageSrcs.isNotEmpty()) {
                sb.append(KIND_INLINE_IMG)
                paragraph.imageSrcs.forEach { src ->
                    sb.append('|').append(src.enc())
                }
                sb.append('\n')
            }
            /* P4-6：点击动作（脚注）。空位写成空字段，位置本身就是语义。 */
            if (paragraph.imageClicks.any { it.isNotEmpty() }) {
                sb.append(KIND_CLICK)
                paragraph.imageClicks.forEach { click ->
                    sb.append('|').append(click.enc())
                }
                sb.append('\n')
            }
            /* P4-7b：内嵌字体。 */
            paragraph.fontPath?.takeIf { it.isNotBlank() }?.let { path ->
                sb.append(KIND_FONT).append('|').append(path.enc()).append('\n')
            }
        }
        return sb.toString()
    }

    /** `B|` / `K|` 共用的盒子字段串（不含行首标记） */
    private fun boxFields(box: EpubBox): String = StringBuilder(96)
        .append(box.backgroundColor?.toString().orEmpty()).append('|')
        .append(box.background.imageHref.enc()).append('|')
        .append(box.background.repeat.name).append('|')
        .append(box.background.size.encType()).append('|')
        .append(box.background.size.widthOrAuto().encSize()).append('|')
        .append(box.background.size.heightOrAuto().encSize()).append('|')
        .append(box.background.position.xPercent.num()).append('|')
        .append(box.background.position.yPercent.num()).append('|')
        .append(box.border.color?.toString().orEmpty()).append('|')
        .append(box.border.widthPx.num()).append('|')
        .append(box.borderRadius.topLeftPx.num()).append('|')
        .append(box.borderRadius.topRightPx.num()).append('|')
        .append(box.borderRadius.bottomRightPx.num()).append('|')
        .append(box.borderRadius.bottomLeftPx.num()).append('|')
        .append(box.padding.leftPx.num()).append('|')
        .append(box.padding.topPx.num()).append('|')
        .append(box.padding.rightPx.num()).append('|')
        .append(box.padding.bottomPx.num()).append('|')
        .append(box.margin.leftPx.num()).append('|')
        .append(box.margin.topPx.num()).append('|')
        .append(box.margin.rightPx.num()).append('|')
        .append(box.margin.bottomPx.num()).append('|')
        .append(box.opacity.num())
        .toString()

    /**
     * 反序列化。**对坏数据必须容错到「能读多少读多少」** ——
     * 缓存文件可能被旧版本写入、可能被用户手动改过、也可能写到一半被 kill，
     * 抛异常会让整章打不开（连降级回静态排版的机会都没有）。
     */
    fun decode(raw: String): StructuredChapter {
        // BOM / CRLF 防御：缓存文件可能被用户拷到 Windows 上编辑过（工具链、备份恢复）
        val normalized = raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        if (!normalized.startsWith(HEADER)) return StructuredChapter(emptyList())
        val lines = normalized.split('\n')
        val result = ArrayList<EpubParagraph>()
        var i = 1
        // 跳过 #base= 之类的元信息行
        while (i < lines.size && lines[i].startsWith('#')) i++
        /* P4-7b：页面背景是章节头部的一行（见 [KIND_PAGE_BG]）。必须在进入段落
         * 循环**之前**读走 —— 否则它会被下面的「不是 P| 行就跳过」逻辑吞掉，
         * 而且空章（0 段）时循环一次都不进，背景就永远取不到。 */
        var pageBackground: EpubPageBackground? = null
        if (i < lines.size && lines[i].startsWith("$KIND_PAGE_BG|")) {
            pageBackground = parsePageBackground(lines[i])
            i++
        }
        while (i < lines.size) {
            val line = lines[i]
            if (!line.startsWith("$KIND_META|")) {
                i++
                continue
            }
            val fields = line.split('|')
            i++
            if (i >= lines.size) break
            val text = lines[i]
            i++
            val runs = ArrayList<EpubRun>()
            while (i < lines.size && lines[i].startsWith("$KIND_RUN|")) {
                parseRun(lines[i])?.let { runs += it }
                i++
            }
            // P4-1：盒子行可选，且只出现在 R 行之后（位置固定，不需要前缀扫描）
            val box = if (i < lines.size && lines[i].startsWith("$KIND_BOX|")) {
                parseBox(lines[i]).also { i++ }
            } else {
                null
            }
            // P4-7：容器盒子（`K|first|last|` + 盒子字段）。**紧跟 B 行**，
            // 与 encode 的顺序严格一致 —— 顺序错开会让后面的 `F|` 行整段读不到。
            var containerBox: EpubBox? = null
            var containerFirst = false
            var containerLast = false
            if (i < lines.size && lines[i].startsWith("$KIND_CONTAINER|")) {
                val f = lines[i].split('|')
                if (f.size >= 3) {
                    containerFirst = f[1] == "1"
                    containerLast = f[2] == "1"
                    containerBox = parseBox(lines[i], offset = 2)
                }
                i++
            }
            // P4-3：绕排行可选、可多条，紧随盒子行
            val floats = ArrayList<EpubFloat>(1)
            while (i < lines.size && lines[i].startsWith("$KIND_FLOAT|")) {
                parseFloat(lines[i])?.let { floats += it }
                i++
            }
            // P4-5：行内图，最多一行（顺序即语义）
            var imageSrcs: List<String> = emptyList()
            if (i < lines.size && lines[i].startsWith("$KIND_INLINE_IMG|")) {
                imageSrcs = lines[i].split('|').drop(1)
                    .mapNotNull { it.dec() }
                    .filter { it.isNotEmpty() }
                i++
            }
            // P4-6：点击动作。🔴 空位必须保留（见 [KIND_CLICK]），不能用 mapNotNull
            var imageClicks: List<String> = emptyList()
            if (i < lines.size && lines[i].startsWith("$KIND_CLICK|")) {
                imageClicks = lines[i].split('|').drop(1).map { it.dec().orEmpty() }
                i++
            }
            // P4-7b：内嵌字体
            var fontPath: String? = null
            if (i < lines.size && lines[i].startsWith("$KIND_FONT|")) {
                fontPath = lines[i].substringAfter('|').dec()
                i++
            }
            parseParagraph(
                fields, text, runs, box, floats, imageSrcs, imageClicks,
                containerBox, containerFirst, containerLast, fontPath
            )?.let { result += it }
        }
        return StructuredChapter(result, pageBackground)
    }

    private fun parseParagraph(
        fields: List<String>,
        text: String,
        runs: List<EpubRun>,
        box: EpubBox?,
        floats: List<EpubFloat>,
        imageSrcs: List<String> = emptyList(),
        imageClicks: List<String> = emptyList(),
        containerBox: EpubBox? = null,
        containerFirst: Boolean = false,
        containerLast: Boolean = false,
        fontPath: String? = null
    ): EpubParagraph? {
        // fields[0] == "P"，之后 11 个字段（P2-7 起 15 个）
        if (fields.size < 16) return null
        return runCatching {
            EpubParagraph(
                type = EpubParaType.valueOf(fields[1]),
                level = fields[2].toIntOrNull() ?: 0,
                indentEm = fields[3].toFloatOrNull() ?: 0f,
                /* 🔴 align 无效**不能丢整段**：丢段等于丢正文（守恒直接破坏）。
                 * 枚举名一旦改名/加值，老缓存里的对齐字段就会失效 —— 那种情况该退化成
                 * 默认对齐继续显示，而不是让整章少几段。`type` 则必须严格：它决定绘制路径，
                 * 猜错了会画出错误的行（图片段当文本画、HR 段当正文画），宁可丢这一段。 */
                align = runCatching { EpubParaAlign.valueOf(fields[4]) }
                    .getOrDefault(EpubParaAlign.JUSTIFY),
                spaceBeforeEm = fields[5].toFloatOrNull() ?: 0f,
                spaceAfterEm = fields[6].toFloatOrNull() ?: 0f,
                sizeScale = fields[7].toFloatOrNull() ?: 1f,
                color = fields[8].toIntOrNull(),
                hardBreak = fields[9] == "1",
                className = fields[10].dec(),
                imageSrc = fields[11].dec(),
                /* 与 align 同理：`kind` 只影响「怎么画这张图」，无效值退化成普通图，
                 * `role` 只影响留白方向。**不能丢段** —— 一张图丢了就是丢内容。 */
                imageKind = runCatching { EpubImageKind.valueOf(fields[12]) }
                    .getOrDefault(EpubImageKind.PLAIN),
                bleedEdges = fields[13].toIntOrNull() ?: 0,
                widthPercent = fields[14].toFloatOrNull() ?: 0f,
                role = runCatching { EpubParaRole.valueOf(fields[15]) }
                    .getOrDefault(EpubParaRole.BODY_TEXT),
                // P4-8：行距（追加字段，老缓存没有 ⇒ 0 = 跟随阅读器行距）
                lineHeightEm = if (fields.size > 16) {
                    fields[16].toFloatOrNull()?.coerceIn(0f, 8f) ?: 0f
                } else {
                    0f
                },
                text = text,
                runs = runs,
                box = box,
                floats = floats,
                imageSrcs = imageSrcs,
                imageClicks = imageClicks,
                containerBox = containerBox,
                containerFirst = containerFirst,
                containerLast = containerLast,
                fontPath = fontPath
            )
        }.getOrNull()
    }

    /**
     * 解析 `F|` 绕排行。
     *
     * 与 [parseBox] 同一个容错口径：坏数据返回 null（= 没有绕排），
     * 丢绕排只影响观感，丢段落才是丢正文。
     */
    private fun parseFloat(line: String): EpubFloat? {
        val f = line.split('|')
        if (f.size < 9) return null
        return runCatching {
            EpubFloat(
                side = runCatching { EpubFloatSide.valueOf(f[1]) }
                    .getOrDefault(EpubFloatSide.Left),
                imageSrc = f[2].dec(),
                letter = f[3].dec(),
                letterSizePx = f[4].toFloatOrNull() ?: 0f,
                letterRows = f[5].toIntOrNull() ?: 0,
                widthPx = f[6].toFloatOrNull() ?: 0f,
                heightPx = f[7].toFloatOrNull() ?: 0f,
                widthPercent = f[8].toFloatOrNull() ?: 0f
            )
        }.getOrNull()
    }

    /**
     * 解析 `B|` 盒子行。
     *
     * **坏数据一律返回 null**（= 这一段没有盒子），不抛异常：
     * 丢盒子只影响观感，丢段落才是丢内容。字段少一个就整体放弃，
     * 不做「读一半」——半个盒子（有底色没边框）比没有盒子更难排查。
     */
    private fun parseBox(line: String, offset: Int = 0): EpubBox? {
        val f = line.split('|')
        if (f.size < 24 + offset) return null
        return runCatching {
            EpubBox(
                backgroundColor = f[1 + offset].toIntOrNull(),
                background = EpubBackground(
                    imageHref = f[2 + offset].dec(),
                    repeat = runCatching { EpubBackgroundRepeat.valueOf(f[3 + offset]) }
                        .getOrDefault(EpubBackgroundRepeat.Repeat),
                    size = decBgSize(f[4 + offset], f[5 + offset], f[6 + offset]),
                    position = EpubBackgroundPosition(
                        xPercent = f[7 + offset].toFloatOrNull() ?: 0.5f,
                        yPercent = f[8 + offset].toFloatOrNull() ?: 0.5f
                    )
                ),
                border = EpubBorderValue(
                    color = f[9 + offset].toIntOrNull(),
                    widthPx = f[10 + offset].toFloatOrNull() ?: 0f
                ),
                borderRadius = EpubBorderRadius(
                    topLeftPx = f[11 + offset].toFloatOrNull() ?: 0f,
                    topRightPx = f[12 + offset].toFloatOrNull() ?: 0f,
                    bottomRightPx = f[13 + offset].toFloatOrNull() ?: 0f,
                    bottomLeftPx = f[14 + offset].toFloatOrNull() ?: 0f
                ),
                padding = EpubEdgeValue(
                    leftPx = f[15 + offset].toFloatOrNull() ?: 0f,
                    topPx = f[16 + offset].toFloatOrNull() ?: 0f,
                    rightPx = f[17 + offset].toFloatOrNull() ?: 0f,
                    bottomPx = f[18 + offset].toFloatOrNull() ?: 0f
                ),
                margin = EpubEdgeValue(
                    leftPx = f[19 + offset].toFloatOrNull() ?: 0f,
                    topPx = f[20 + offset].toFloatOrNull() ?: 0f,
                    rightPx = f[21 + offset].toFloatOrNull() ?: 0f,
                    bottomPx = f[22 + offset].toFloatOrNull() ?: 0f
                ),
                opacity = f[23 + offset].toFloatOrNull() ?: 1f
            )
        }.getOrNull()
    }

    /**
     * 解析 `PGB|` 页面背景行。
     *
     * 容错口径同 [parseBox]：坏数据返回 null（= 没有页面背景），不丢段落。
     */
    private fun parsePageBackground(line: String): EpubPageBackground? {
        val f = line.split('|')
        if (f.size < 9) return null
        return runCatching {
            EpubPageBackground(
                color = f[1].toIntOrNull(),
                background = EpubBackground(
                    imageHref = f[2].dec(),
                    repeat = runCatching { EpubBackgroundRepeat.valueOf(f[3]) }
                        .getOrDefault(EpubBackgroundRepeat.Repeat),
                    size = decBgSize(f[4], f[5], f[6]),
                    position = EpubBackgroundPosition(
                        xPercent = f[7].toFloatOrNull() ?: 0.5f,
                        yPercent = f[8].toFloatOrNull() ?: 0.5f
                    )
                )
            )
        }.getOrNull()
    }

    private fun decBgSize(type: String, w: String, h: String): EpubBackgroundSize =
        when (type) {
            "cover" -> EpubBackgroundSize.Cover
            "contain" -> EpubBackgroundSize.Contain
            "explicit" -> EpubBackgroundSize.Explicit(w.decSize(), h.decSize())
            else -> EpubBackgroundSize.Auto
        }

    private fun parseRun(line: String): EpubRun? {
        val f = line.split('|')
        if (f.size < 9) return null
        return runCatching {
            EpubRun(
                start = f[1].toInt(),
                end = f[2].toInt(),
                bold = f[3] == "1",
                italic = f[4] == "1",
                sizeScale = f[5].toFloatOrNull() ?: 1f,
                color = f[6].toIntOrNull(),
                underline = f[7] == "1",
                link = f[8].dec()
            )
        }.getOrNull()
    }

    /**
     * 章节纯文本（用于守恒断言与搜索/朗读降级）。
     *
     * 语义与 `BookContent.textList.joinToString("")` 一致：段间不加分隔符 ——
     * 因为排版时每段末尾本来就吃掉一个 `\n`（`isParagraphEnd`），
     * 这里再加分隔符会让两边对不上。
     *
     * 🔴 行内图的占位字符（P4-5）在返回前剥掉：它只是排版用的「一个字符宽的位置」，
     * 不是正文。留着会让搜索「袮」命中图片、TTS 念出一个不存在的字。
     */
    fun joinText(paragraphs: List<EpubParagraph>): String =
        paragraphs.joinToString("") { it.fullText }
            .replace(EpubParagraph.INLINE_IMAGE_PLACEHOLDER, "")

    /**
     * 缓存文件名后缀。
     *
     * 四个维度都必须进 key：
     * - **字号**：书里若用绝对 `px` 字号，`sizeScale` 与 `indentEm` 的折算基准会变；
     * - **样式来源**（[EpubLayoutSource.cacheTag]）：三态产出的 `indentEm`/`align`/
     *   `sizeScale` 互不兼容，共用缓存会出现「切了开关但排版不变」；
     * - **缩进**：`SETTINGS` 态的 `indentEm` 直接来自阅读器缩进设置，改设置不换桶
     *   就是读到旧缩进（用户视角 = 设置失效）；
     * - **对齐**：`SETTINGS` 态同理（两端对齐开关切到 `START` 也必须重新生成）。
     *
     * `BOOK`/`MIXED` 态缩进对齐来自书籍，值为常量，桶不会因此增多。
     * 字号取整到 px，避免小数抖动造出无数个桶。
     */
    fun cacheSuffix(
        baseTextSizePx: Float,
        source: EpubLayoutSource,
        defaultIndentEm: Float = 2f,
        defaultAlign: EpubParaAlign = EpubParaAlign.JUSTIFY,
        /**
         * 「删除注音」开关（`Book.getDelTag(Book.rubyTag)`）。
         *
         * 它直接改 builder 的输入（`<rt>/<rp>` 删不删），产出文本不同 ⇒ 必须进桶，
         * 否则用户关掉「删除注音」后仍读到删过注音的缓存，症状是「设置了没反应」。
         * 默认 false 时**不改变既有桶名**（老缓存的格式和当时一致，可继续命中）。
         */
        delRuby: Boolean = false
    ): String =
        "s${baseTextSizePx.toInt()}${source.cacheTag}" +
            "i${defaultIndentEm.toInt()}${defaultAlign.name.first()}" +
            (if (delRuby) "r" else "")

    /** 稳定输出：去掉浮点尾巴（`2.0` 而不是 `2.0000001`），也让缓存 diff 更可读 */
    private fun Float.num(): String {
        val rounded = Math.round(this * 1000f) / 1000f
        return if (rounded == rounded.toLong().toFloat()) {
            rounded.toLong().toString() + ".0"
        } else {
            rounded.toString()
        }
    }

    private fun String?.enc(): String {
        if (this.isNullOrEmpty()) return ""
        return URLEncoder.encode(this, "UTF-8")
    }

    private fun String.dec(): String? {
        if (isEmpty()) return null
        return runCatching { URLDecoder.decode(this, "UTF-8") }.getOrDefault(this)
    }

    /* ---------------- 背景尺寸的编解码 ---------------- */

    /** `EpubBackgroundSize` 是 sealed interface（没有 `name`），得自己映射类型串 */
    private fun EpubBackgroundSize.encType(): String = when (this) {
        EpubBackgroundSize.Auto -> "auto"
        EpubBackgroundSize.Cover -> "cover"
        EpubBackgroundSize.Contain -> "contain"
        is EpubBackgroundSize.Explicit -> "explicit"
    }

    private fun EpubBackgroundSize.widthOrAuto(): EpubSizeValue =
        (this as? EpubBackgroundSize.Explicit)?.width ?: EpubSizeValue.Auto

    private fun EpubBackgroundSize.heightOrAuto(): EpubSizeValue =
        (this as? EpubBackgroundSize.Explicit)?.height ?: EpubSizeValue.Auto

    /** 单字符前缀 + 数值：`a`=auto / `p12.5`=px / `q0.6`=百分比（存 0..1） */
    private fun EpubSizeValue.encSize(): String = when (this) {
        EpubSizeValue.Auto -> "a"
        is EpubSizeValue.Px -> "p" + value.num()
        is EpubSizeValue.Percent -> "q" + value.num()
    }

    private fun String.decSize(): EpubSizeValue = when (firstOrNull()) {
        'p' -> EpubSizeValue.Px(substring(1).toFloatOrNull() ?: 0f)
        'q' -> EpubSizeValue.Percent(substring(1).toFloatOrNull() ?: 0f)
        else -> EpubSizeValue.Auto
    }
}
