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
    val pageBackground: EpubPageBackground? = null,
    /**
     * P4-30：一章跨多个 xhtml 时**每个文件各自的**页面背景。
     *
     * 原先只留第一个文件的 `<body>` 背景（[pageBackground]），理由是「后面的文件背景
     * 各不相同，取哪一个都会让翻页时背景乱跳」。但真实书里最常见的情况恰恰相反：
     * 目录项只标了部分文件，中间那些**不在目录里**的文件被并进前一章 ——
     * 《诡秘之主》的「制作说明」（`illustration.xhtml`，`body.box-bg` 白底）后面紧跟着
     * `introduction.xhtml`（`<body bgcolor="#CC9966">` 土黄底，「蒸汽与机械的浪潮中」），
     * 两页并成一章 ⇒ 白底先占位 ⇒ 简介页的土黄被整个丢掉，用户看到的是纯白。
     *
     * 所以按「段落区间」分段记：每个文件一个起点（0-based 段落下标）+ 它自己的背景。
     * 绘制时按**当前页首段的段号**选，页内不切换（浏览器里它们本来就是两页）。
     */
    val backgrounds: List<EpubChapterBackground> = emptyList()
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
 * P4-10 `B|`/`K|` 行尾部追加 `widthPx|widthPercent` 与四边边框字段 ⇒ `#EPUBP10` → `#EPUBP11`。
 *   （同样是**追加**：宽度不消费 ⇒ 窄标题撑满版心；单边边框不消费 ⇒
 *   `p.cr{border-left:…}` 那种引用竖线整段丢失 —— 两者都静默，必须升版让缓存重算。）
 * P4-11 新增可选的 `GAL|`（图集帧，一段多行）与 `MED|`（音视频块，一段一行）
 *   ⇒ `#EPUBP11` → `#EPUBP12`。
 *   （不升版的后果最典型：老缓存里图集被拆成 23 个图片段，新代码看到的是
 *   「23 张图各占一页」，**不会**去猜「它们本来是一个画廊」—— 而且能 decode 成功，
 *    于是永远不重算。）
 * P4-18 脚注摘除判据放宽（短版权页不再被当成纯脚注章）⇒ `#EPUBP12` → `#EPUBP13`。
 *   （格式一个字节都没变，但**解析结果变了**：老缓存里版权页那段制作说明已经被
 *    当成正文编进段落了，不升版就永远留着 —— 这是「格式没变也必须升版」的典型。）
 * P4-20 百分比 margin/padding 改存**比例**（`B|`/`K|` 尾部 8 格）⇒ `#EPUBP13` → `#EPUBP14`。
 *   （老缓存里百分比已经被按字号折成 px 落盘，25% 存成 5.5px 这种数 —— 新代码看到
 *    `marginRatio` 全是 0，不会去猜「这个 5.5 本来是 25%」，必须重解析。）
 * P4-23 图片宽度读取**多了一条来源**：HTML 属性 `width="85%"`（原先只读 CSS）
 *   ⇒ `#EPUBP14` → `#EPUBP15`。
 *   （格式仍未变 —— `P|` 里的 `widthPct` 还在，但**值会变**：老缓存里《龙族》作者简介
 *    那张 85% 的照片存的是 0（作者没写 CSS 宽度），新代码看到 0 只会按默认撑满版心，
 *    不会去猜「这个 0 本来是 85%」，必须重解析。）
 * P4-23b `R|` 行的 `sizeScale` 语义变更（脚注徽标补偿回正文字号）+ 继承字号
 *   改为**先折成 px**（`EpubStyleComputer.inheritFontSize`）⇒ 同上，必须重解析。
 *   （老缓存里作者名是 1.44em、脚注徽标是 0.5625em，这些错值已经被固化成
 *    sizeScale 落盘了 —— 新代码只会把它当既成事实画出来。）
 * P4-28 CSS 绝对长度（`px`/`pt`/`thin`…）开始按 `baseTextSizePx / 16` 缩放
 *   ⇒ `#EPUBP16` → `#EPUBP17`。
 *   （格式没变，但**所有 px 值都变了**：`.box{padding:3px}` 从 3 变 13、
 *   `h1.volume-title{width:35px}` 从 35 变 156。老缓存里存的是没缩放的小值，
 *   读出来只会当既成事实画 —— 真机症状「卷首白条只有发丝宽、字全溢出」不会自愈。）
 * P4-30 新增可选的 `PG2|` 行（一章内按段落区间分的页面背景，可多行）
 *   ⇒ `#EPUBP17` → `#EPUBP18`。
 *   （不升版 = 老缓存只有第一段起的那一个背景，《诡秘之主》「制作说明」章里
 *    `introduction.xhtml` 的 `bgcolor` 土黄永远不会出现，且 decode 成功不会重算。）
 * P4-31 封面页不再被 `<img src="cover.jpeg">` 兜底顶替（正文里的 `<svg>` 现在真的会被解析）
 *   ⇒ `#EPUBP18` → `#EPUBP19`。
 *   （不升版 = 老缓存里封面还是那张没有尺寸声明的 `<img>`，`imageKind=PLAIN`
 *   永远不会重新变成 `FULLSCREEN`，真机「封面还是不全屏」不会自愈。）
 * P4-31b 图片 src 按 [EpubPath.resolve] 绝对化（相对路径 `../Images/x.jpg` → zip 内完整路径）
 *   ⇒ `#EPUBP19` → `#EPUBP20`。
 *   （不升版 = 老缓存里 imageSrc 还是相对路径，`getByHref` 匹配不到 → 感叹号占位图
 *   永不消失。这本书所有图都是相对路径：卷首图 / 脚注 note.png / 图集 / 封面。）
 * P4-31c 图片 src 改为**幂等**解析 [EpubPath.resolveIfRelative]
 *   ⇒ `#EPUBP20` → `#EPUBP21`。
 *   🔴 P4-31b 无条件 resolve 与 `getBody` 已有的 `URI.resolve` 叠加，正文图的
 *   imageSrc 被拼成 `OEBPS/Text/OEBPS/Images/...` 双前缀 ⇒ `getByHref` 找不到
 *   ⇒ 真机「封面好了、正文插图整片感叹号」。不升版 = 老缓存里全是双前缀坏路径，
 *   decode 成功、永不重算，正文图永远不会自愈。
 * P4-33 图集段开始消费容器 `margin-top`（`spaceBeforeEm` 从 0 变成 `8em`）
 *   ⇒ `#EPUBP21` → `#EPUBP22`。
 *   字段本身早就在落盘格式里，只是老缓存里图集段的 `spaceBeforeEm` 全是 0 ——
 *   不升版 = 已有缓存不会重算，图集依旧贴着页眉。
 * P4-35 书源图片的 `click`（`<img src="url,{'click':…}">`）不再丢失，写进 `C|` 行
 *   ⇒ `#EPUBP22` → `#EPUBP23`。
 *   不升版 = 老缓存里书源正文的 [EpubParagraph.imageClicks] 全是空 ⇒ 段评气泡
 *   「看得见、点不动」永远不会自愈（用户报的就是这个）。EPUB 侧此值一直来自脚注，
 *   格式没变，只是书源这条路第一次真的往里写东西。
 * P4-36 采集层在 jsoup **之前**搬家选项串，并抢救旧版本采坏的 `.rh`
 *   ⇒ `#EPUBP23` → `#EPUBP24`。
 *   P4-35 只改了读侧，但老 `.rh` 在**采集时**就被 jsoup 把选项串里的引号吞了
 *   （`chapter,"para","1"` → `chapter," para,1`），读侧 JSON 解析必然失败。
 *   不升版 = 老缓存继续按「无 click」解析，用户实测仍然点不动。
 * P4-43 `applyContainerBox` 的 `first/last` 标记改认「**真正被认领的段**」
 *   （区间端点可能因为「自己有可见盒子」被规则 2 跳过），段距同步落到认领段上
 *   ⇒ `#EPUBP24` → `#EPUBP25`。
 *   格式没变、**语义变了**：老缓存里那一章的 `K|` 行可能整章没有 `first`/`last`
 *   （两个端点都被跳过时），也可能落在没被认领的段上。不升版 = 这些章节永远
 *   画成「开口的卡片」（有底色，没有上下边框/圆角，也没有容器 padding 那截留白）。
 * P4-49 容器内「自带可见盒子」的段落（`p.fg` 那条 `border-top`）把容器的
 *   margin+border+padding 折进自己的水平 margin（[EpubBox.nestedIn]）
 *   ⇒ `#EPUBP25` → `#EPUBP26`。
 *   不升版 = 老缓存里这些段的 `B|` 行左右边界还是「版心左/右」，分隔线伸出卡片，
 *   且与容器行差 1em ⇒ 整张卡片退回逐行绘制（真机：制作说明变成一条条横带）。
 * P4-52 空元素但自带可见盒子的段落（`<p class="fg"></p>` 的 `border-top` 分隔线）
 *   开始产出段落 ⇒ `#EPUBP26` → `#EPUBP27`。
 *   不升版 = 老缓存里根本没有这些段，分隔线永远不出现（用户报「版权声明上下两条线
 *   一直没显示」）。段落集合变了，不是字段语义变了 —— 但同样必须重算。
 * P4-54 边框按 `border-style` 关掉的那一侧宽度归零（`.fg{border-width:1px;
 *   border-top-style:solid}` 只剩上边）⇒ `#EPUBP27` → `#EPUBP28`。
 *   不升版 = 老缓存的 `B|` 里四边宽度都还是 1px，分隔线永远被画成空心白框
 *   （用户报「多了两个白框」）。**宽度值变了**，必须重算。
 */
object EpubStructuredContent {

    const val HEADER = "#EPUBP28"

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
     * 分区间页面背景（P4-30），**一章可多行**，紧跟 `PGB|` 之后、第一个 `P|` 之前。
     *
     * 字段：`PG2|startParagraph|color|img|repeat|sizeType|sizeW|sizeH|posX|posY`
     * （与 `PGB|` 只差第 2 格的起始段落下标。）
     *
     * 🔴 为什么另起一个行名而**不改** `PGB|`：`PGB|` 是解码时的**固定第 3 行**，
     * 一旦允许它出现多行，这个「固定位置」假设就破了，得改成扫头部；
     * 更重要的是老缓存里 `PGB|` 只有 8 格，新代码无法把它和 9 格的新格式区分开
     * （虽然能按格数判断，但两套语义混在一行里，将来谁都不敢动）。
     */
    private const val KIND_PAGE_BG_SEG = "PG2"

    /** 单元格式（P4-10），紧跟 `I|`/`C|` 行之后，**一段最多一行**：
     * `TB|start0|end0|widthPx|padEndPx|align|sizeScale|…下一格…`（一格 6 个字段） */
    private const val KIND_TABLE = "TB"

    /** 单元格内的行内样式（P4-10），`TR|cellStart|runStart|runEnd|…`（余下字段同 `R|`） */
    private const val KIND_CELL_RUN = "TR"

    /**
     * 内嵌字体行（P4-7b），**一段最多一行**，只在该段有内嵌字体时出现。
     *
     * 字段：`FN|本机字体文件绝对路径`（URL 编码）。
     *
     * 存路径而不是族名：绘制阶段既拿不到 zip 也拿不到 CSS，只有这里落的字符串可信。
     */
    private const val KIND_FONT = "FN"

    /**
     * 图集帧行（P4-11），**一段多行**，顺序即帧序。
     *
     * 字段：`GAL|src|title|subtitle`（三者都 URL 编码）。
     *
     * 为什么一帧一行而不是塞进 `P|` 行：23 帧的 `|` 串会有 70 多个字段，
     * 一个 `src` 里混进 `|`（转义漏了）就会让后面所有帧错位；一帧一行时坏数据
     * 只丢那一帧，其余照常显示。
     */
    private const val KIND_GALLERY = "GAL"

    /**
     * 音视频行（P4-11），**一段最多一行**。
     *
     * 字段：`MED|kind|src|poster|label`
     */
    private const val KIND_MEDIA = "MED"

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

    /** `PGB|` / `PG2|` 两种页面背景行的公共编码（区别只在有没有起始段落下标一格）。 */
    private fun encodePageBg(
        kind: String,
        startParagraph: Int?,
        bg: EpubPageBackground
    ): String = StringBuilder(96).apply {
        append(kind).append('|')
        if (startParagraph != null) append(startParagraph).append('|')
        append(bg.color?.toString().orEmpty()).append('|')
        append(bg.background.imageHref.enc()).append('|')
        append(bg.background.repeat.name).append('|')
        append(bg.background.size.encType()).append('|')
        append(bg.background.size.widthOrAuto().encSize()).append('|')
        append(bg.background.size.heightOrAuto().encSize()).append('|')
        append(bg.background.position.xPercent.num()).append('|')
        append(bg.background.position.yPercent.num())
        append('\n')
    }.toString()

    fun encodeChapter(chapter: StructuredChapter, baseTextSizePx: Float): String {
        val paragraphs = chapter.paragraphs
        val sb = StringBuilder(paragraphs.size * 48)
        sb.append(HEADER).append('\n')
        sb.append(BASE_PREFIX).append(baseTextSizePx).append('\n')
        /* P4-7b：页面背景写在章节头部（理由见 [KIND_PAGE_BG]）。
         * 即便 `paragraphs` 为空也要写 —— 空章正是最需要背景的那种章节。 */
        chapter.pageBackground?.let { bg -> sb.append(encodePageBg(KIND_PAGE_BG, null, bg)) }
        /* P4-30：一章多文件时每个文件自己的背景。**紧跟在 `PGB` 之后**、第一个 `P|` 之前，
         * 解码时按「头部连续行」扫描（见 [decodeChapter]）。 */
        chapter.backgrounds.forEach { bg ->
            sb.append(encodePageBg(KIND_PAGE_BG_SEG, bg.startParagraph, bg.background))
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
                // P4-12：分页控制位掩码（老缓存没有这一格 ⇒ 读侧按 0）
                .append('|').append(paragraph.pageBreak)
                // P4-14：逐段字间距（px，追加字段；0 = 没写，跟随阅读器设置）
                .append('|').append(paragraph.letterSpacingPx.num())
                // P4-14：文字阴影（追加字段；空 = 没有）
                .append('|').append(paragraph.textShadow?.encode().orEmpty())
                // P4-14：::first-line 首行样式（追加字段；空 = 没写）
                .append('|').append(paragraph.firstLineStyle?.encode().orEmpty())
                // P4-16：逐段词间距（px，追加字段；0 = 没写，只对空格生效）
                .append('|').append(paragraph.wordSpacingPx.num())
                // P4-26b：HTML 属性写死的图片宽（px，追加字段；0 = 未指定）
                .append('|').append(paragraph.attrWidthPx.num())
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
                    // P4-12：上下标。**追加在尾部**，老缓存没有这一段，读侧按 0 处理
                    .append('|').append(run.script)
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
            /* P4-10：表格列模型。一行 `TB|`（每格 6 字段）+ 若干 `TR|`（格内行内样式）。 */
            if (paragraph.cells.isNotEmpty()) {
                sb.append(KIND_TABLE)
                var cursor = 0
                paragraph.cells.forEach { cell ->
                    sb.append('|').append(cursor)
                        .append('|').append(cell.widthPx.num())
                        .append('|').append(cell.padEndPx.num())
                        .append('|').append(cell.align.name)
                        .append('|').append(cell.sizeScale.num())
                        .append('|').append(cell.text.length)
                    cursor += cell.text.length
                }
                sb.append('\n')
                /* 格内行内样式，区间相对**本格**起点。多数表格一格一整段同样式 ⇒
                 * 通常一行 `TR|` 都不写，与 `R|` 行一样走「有才写」。 */
                var cellOffset = 0
                paragraph.cells.forEach { cell ->
                    cell.runs.forEach { run ->
                        sb.append(KIND_CELL_RUN).append('|')
                            .append(cellOffset).append('|')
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
                    cellOffset += cell.text.length
                }
            }
            /* P4-7b：内嵌字体。 */
            paragraph.fontPath?.takeIf { it.isNotBlank() }?.let { path ->
                sb.append(KIND_FONT).append('|').append(path.enc()).append('\n')
            }
            /* P4-11：图集帧（一帧一行，顺序即帧序）。 */
            paragraph.gallery?.frames?.forEach { frame ->
                sb.append(KIND_GALLERY).append('|')
                    .append(frame.src.enc()).append('|')
                    .append(frame.title.enc()).append('|')
                    .append(frame.subtitle.enc())
                    .append('\n')
            }
            /* P4-11：音视频块。 */
            paragraph.media?.let { media ->
                sb.append(KIND_MEDIA).append('|')
                    .append(media.kind.name).append('|')
                    .append(media.src.enc()).append('|')
                    .append(media.poster.enc()).append('|')
                    .append(media.label.enc())
                    .append('\n')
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
        // P4-10：显式宽度与四边边框。追加在尾部 —— 老字段下标一个都不动。
        .append('|').append(box.widthPx.num())
        .append('|').append(box.widthPercent.num())
        .append('|').append(box.border.left?.widthPx?.num().orEmpty())
        .append('|').append(box.border.left?.color?.toString().orEmpty())
        .append('|').append(box.border.top?.widthPx?.num().orEmpty())
        .append('|').append(box.border.top?.color?.toString().orEmpty())
        .append('|').append(box.border.right?.widthPx?.num().orEmpty())
        .append('|').append(box.border.right?.color?.toString().orEmpty())
        .append('|')        .append(box.border.bottom?.widthPx?.num().orEmpty())
        .append('|').append(box.border.bottom?.color?.toString().orEmpty())
        // P4-15：盒子阴影。追加在尾部 —— 老字段下标一个都不动，
        // 老缓存取不到这一格就当「没写阴影」（见 [parseBox] 的 getOrNull）。
        .append('|').append(box.shadow?.encode().orEmpty())
        // P4-20：百分比 margin/padding（比例，0.5 = 50%）。同样追加在尾部。
        // 🔴 不落盘就会被「解析一次、排版多次」的流程吃掉：排版层每次都要
        // 按当前版心宽重算，而版心宽会随字号/边距/横竖屏变化。
        .append('|').append(box.marginRatio.left.num())
        .append('|').append(box.marginRatio.top.num())
        .append('|').append(box.marginRatio.right.num())
        .append('|').append(box.marginRatio.bottom.num())
        .append('|').append(box.paddingRatio.left.num())
        .append('|').append(box.paddingRatio.top.num())
        .append('|').append(box.paddingRatio.right.num())
        .append('|').append(box.paddingRatio.bottom.num())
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
        /* P4-30：分区间背景，紧跟在 `PGB|` 之后、第一个 `P|` 之前，可 0~N 行。 */
        val backgrounds = ArrayList<EpubChapterBackground>()
        while (i < lines.size && lines[i].startsWith("$KIND_PAGE_BG_SEG|")) {
            val f = lines[i].split('|')
            val start = f.getOrNull(1)?.toIntOrNull()
            val bg = parsePageBackground(lines[i], offset = 1)
            if (start != null && bg != null) backgrounds += EpubChapterBackground(start, bg)
            i++
        }
        /* P4-50：容器盒子的**实例复用**（同一容器的 N 段共用同一个 `EpubBox`）。
         *
         * `K|` 行是每段各写一份的（一个 `div` 覆盖 N 段就有 N 行）。老 decode 每行都
         * `parseBox` 出一个**新实例** ⇒ 落盘还原后「同一个容器」变成 N 个值相等、
         * 身份（`===`）不同的盒子。而下游大量判据是按身份写的：
         *
         * - `BoxGroup.closingRows` 按身份找连续段 ⇒ 每段都被当成独立盒子，**每段各收一次口**
         *   （每段都带 `lastLine`）⇒ 每段各画一次整盒，真机表现就是制作说明卡片变成
         *   「一条条横带」（2026-11-17 用户反馈）；
         * - `BoxGroup.plan` 的 `boxKey` 分组同理，一张卡片被切成 N 块。
         *
         * 身份按**容器端点标记**重建：`containerFirst` 开新实例、中间段复用、
         * `containerLast` 关闭。不能只按字段串缓存 —— 两张 CSS 完全相同但相互独立的
         * 卡片（`<div class="box">A</div><div class="box">B</div>`）字段串一样，
         * 合并后中间那道边框就没了。字段串只在「标记丢了」时做兜底比对。
         */
        var openContainerBox: EpubBox? = null
        var openContainerKey: String? = null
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
                val raw = lines[i]
                val f = raw.split('|')
                if (f.size >= 3) {
                    containerFirst = f[1] == "1"
                    containerLast = f[2] == "1"
                    /* P4-50：同一容器的多段必须共享同一个 EpubBox 实例（见循环外的说明） */
                    val key = f.drop(3).joinToString("|")
                    val reusable = openContainerBox
                    containerBox = if (!containerFirst && reusable != null &&
                        openContainerKey == key
                    ) {
                        reusable
                    } else {
                        parseBox(raw, offset = 2)?.also {
                            openContainerBox = it
                            openContainerKey = key
                        }
                    }
                    if (containerLast) {
                        openContainerBox = null
                        openContainerKey = null
                    }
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
            /* P4-10：表格列模型。`TB|` 一行 + 若干 `TR|`（格内行内样式）。
             * 位置在 `C|` 之后、`FN|` 之前 —— 与 encode 的顺序严格一致。 */
            var cells: List<EpubTableCell> = emptyList()
            if (i < lines.size && lines[i].startsWith("$KIND_TABLE|")) {
                val parsed = parseCells(lines[i], text)
                i++
                /* `TR|cellStart|runStart|runEnd|…`：按「格起点」分桶，
                 * 挑一个 doing：同一个格的多条 run 必须按出现顺序保持有序，
                 * HashMap + ArrayList 天然保序。 */
                val runsByCell = HashMap<Int, ArrayList<EpubRun>>()
                while (i < lines.size && lines[i].startsWith("$KIND_CELL_RUN|")) {
                    parseCellRun(lines[i])?.let { (cellStart, run) ->
                        runsByCell.getOrPut(cellStart) { ArrayList() } += run
                    }
                    i++
                }
                cells = parsed.map { (start, cell) ->
                    runsByCell[start]?.let { cell.copy(runs = it) } ?: cell
                }
            }
            // P4-7b：内嵌字体
            var fontPath: String? = null
            if (i < lines.size && lines[i].startsWith("$KIND_FONT|")) {
                fontPath = lines[i].substringAfter('|').dec()
                i++
            }
            /* P4-11：图集帧（一帧一行）。位置在 `FN|` 之后 —— 与 encode 严格一致。 */
            var gallery: EpubGallery? = null
            if (i < lines.size && lines[i].startsWith("$KIND_GALLERY|")) {
                val frames = ArrayList<EpubGalleryFrame>()
                while (i < lines.size && lines[i].startsWith("$KIND_GALLERY|")) {
                    parseGalleryFrame(lines[i])?.let { frames += it }
                    i++
                }
                if (frames.isNotEmpty()) gallery = EpubGallery(frames)
            }
            // P4-11：音视频块
            var media: EpubMedia? = null
            if (i < lines.size && lines[i].startsWith("$KIND_MEDIA|")) {
                media = parseMedia(lines[i])
                i++
            }
            parseParagraph(
                fields, text, runs, box, floats, imageSrcs, imageClicks,
                containerBox, containerFirst, containerLast, fontPath, cells,
                gallery, media
            )?.let { result += it }
        }
        return StructuredChapter(result, pageBackground, backgrounds)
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
        fontPath: String? = null,
        /** P4-10：表格列模型。空 = 普通段落；非空 ⇒ 这一段是一条表格行 */
        cells: List<EpubTableCell> = emptyList(),
        /** P4-11：图集（独占页 + 页内翻帧） */
        gallery: EpubGallery? = null,
        /** P4-11：音视频块 */
        media: EpubMedia? = null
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
                // P4-12：分页控制位掩码（追加字段，老缓存没有 ⇒ 0 = 不控制分页）
                pageBreak = if (fields.size > 17) fields[17].toIntOrNull() ?: 0 else 0,
                // P4-14：逐段字间距（追加字段，老缓存没有 ⇒ 0 = 跟随阅读器设置）
                letterSpacingPx = if (fields.size > 18) {
                    fields[18].toFloatOrNull()?.coerceIn(-20f, 100f) ?: 0f
                } else {
                    0f
                },
                // P4-14：文字阴影（追加字段，老缓存没有 ⇒ null）
                textShadow = EpubTextShadow.decode(fields.getOrNull(19)),
                // P4-14：::first-line（追加字段，老缓存没有 ⇒ null）
                firstLineStyle = EpubFirstLineStyle.decode(fields.getOrNull(20)),
                // P4-16：逐段词间距（追加字段，老缓存没有 ⇒ 0 = 跟随阅读器）
                wordSpacingPx = fields.getOrNull(21)?.toFloatOrNull()?.coerceIn(-20f, 100f) ?: 0f,
                // P4-26b：HTML 属性写死的图片宽（px，追加字段，老缓存没有 ⇒ 0 = 未指定）
                attrWidthPx = fields.getOrNull(22)?.toFloatOrNull()?.coerceIn(0f, 10000f) ?: 0f,
                text = text,
                runs = runs,
                box = box,
                floats = floats,
                imageSrcs = imageSrcs,
                imageClicks = imageClicks,
                containerBox = containerBox,
                containerFirst = containerFirst,
                containerLast = containerLast,
                fontPath = fontPath,
                // P4-10：表格列模型
                cells = cells,
                // P4-11：图集 / 音视频
                gallery = gallery,
                media = media
            )
        }.getOrNull()
    }

    /** P4-11：`GAL|src|title|subtitle` → 一帧。坏数据返回 null（丢一帧，不丢整段） */
    private fun parseGalleryFrame(line: String): EpubGalleryFrame? {
        val f = line.split('|')
        if (f.size < 2) return null
        val src = f[1].dec()?.takeIf { it.isNotEmpty() } ?: return null
        return EpubGalleryFrame(
            src = src,
            title = f.getOrNull(2)?.dec()?.takeIf { it.isNotEmpty() },
            subtitle = f.getOrNull(3)?.dec()?.takeIf { it.isNotEmpty() }
        )
    }

    /**
     * P4-11：`MED|kind|src|poster|label` → 音视频块。
     *
     * `kind` 认不出时**按音频**处理：音频播放器对 mp4 只是没有画面（不会崩），
     * 而视频播放器去开一个 mp3 会黑屏 + 报错，观感更差。
     */
    private fun parseMedia(line: String): EpubMedia? {
        val f = line.split('|')
        if (f.size < 3) return null
        val src = f[2].dec()?.takeIf { it.isNotEmpty() } ?: return null
        return EpubMedia(
            kind = runCatching { EpubMedia.Kind.valueOf(f[1]) }
                .getOrDefault(EpubMedia.Kind.AUDIO),
            src = src,
            poster = f.getOrNull(3)?.dec()?.takeIf { it.isNotEmpty() },
            label = f.getOrNull(4)?.dec()?.takeIf { it.isNotEmpty() }
        )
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
                    widthPx = f[10 + offset].toFloatOrNull() ?: 0f,
                    /* P4-10：单边宽/色。字段存在且有值才算「作者单独声明过」——
                     * `f[26]` 为空串（没写左边）保留为 null，不要臆造成 0px。 */
                    left = parseBorderSide(f, 26 + offset),
                    top = parseBorderSide(f, 28 + offset),
                    right = parseBorderSide(f, 30 + offset),
                    bottom = parseBorderSide(f, 32 + offset)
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
                opacity = f[23 + offset].toFloatOrNull() ?: 1f,
                /* P4-10：追加字段。宽容读法 —— 老缓存（P10 及更早）没有这几项，
                 * 取不到就当「作者没写」，而不是把整段盒子作废。 */
                widthPx = f.getOrNull(24 + offset)?.toFloatOrNull() ?: 0f,
                widthPercent = f.getOrNull(25 + offset)?.toFloatOrNull() ?: 0f,
                /* P4-15：盒子阴影（第 34 格，紧跟 bottom.color 之后）。
                 * 同样是宽容读 —— 老缓存没有这一格 ⇒ null。
                 * 🔴 下标错了会读到 `bottom.border.color`（一个 Int 串），
                 * `EpubBoxShadow.decode` 会因为 split 不出 5 段返回 null ⇒ 静默失效。 */
                shadow = EpubBoxShadow.decode(f.getOrNull(34 + offset)),
                /* P4-20：百分比 margin/padding（第 35~42 格）。宽容读 ——
                 * 老缓存没有这几格 ⇒ 全是 0，行为与 P4-20 之前一致。 */
                marginRatio = EpubEdgeRatio(
                    left = f.getOrNull(35 + offset)?.toFloatOrNull() ?: 0f,
                    top = f.getOrNull(36 + offset)?.toFloatOrNull() ?: 0f,
                    right = f.getOrNull(37 + offset)?.toFloatOrNull() ?: 0f,
                    bottom = f.getOrNull(38 + offset)?.toFloatOrNull() ?: 0f
                ),
                paddingRatio = EpubEdgeRatio(
                    left = f.getOrNull(39 + offset)?.toFloatOrNull() ?: 0f,
                    top = f.getOrNull(40 + offset)?.toFloatOrNull() ?: 0f,
                    right = f.getOrNull(41 + offset)?.toFloatOrNull() ?: 0f,
                    bottom = f.getOrNull(42 + offset)?.toFloatOrNull() ?: 0f
                )
            )
        }.getOrNull()
    }

    /**
     * P4-10：解析 `TB|` 行 → 若干单元格。
     *
     * 每格 6 个字段：`start|widthPx|padEndPx|align|sizeScale|len`。
     * 文本不从 `TB` 行取 —— 它在段落正文行里，`start/len` 只是下标。
     * 坏数据（越界下标）直接丢这一格：少一格还能接着排，整段变成 null 才是丢内容。
     */
    private fun parseCells(line: String, text: String): List<Pair<Int, EpubTableCell>> {
        val f = line.split('|')
        val out = ArrayList<Pair<Int, EpubTableCell>>(4)
        var k = 1
        while (k + 5 < f.size) {
            val start = f[k].toIntOrNull() ?: break
            val widthPx = f[k + 1].toFloatOrNull() ?: break
            val padEndPx = f[k + 2].toFloatOrNull() ?: break
            val align = runCatching { EpubParaAlign.valueOf(f[k + 3]) }
                .getOrDefault(EpubParaAlign.START)
            val sizeScale = f[k + 4].toFloatOrNull() ?: break
            val len = f[k + 5].toIntOrNull() ?: break
            if (start >= 0 && len > 0 && start + len <= text.length) {
                out += start to EpubTableCell(
                    text = text.substring(start, start + len),
                    align = align,
                    widthPx = widthPx,
                    sizeScale = sizeScale,
                    padEndPx = padEndPx
                )
            }
            k += 6
        }
        return out
    }

    /** P4-10：`TR|cellStart|runStart|runEnd|bold|italic|sizeScale|color|underline|link` */
    private fun parseCellRun(line: String): Pair<Int, EpubRun>? {
        val f = line.split('|')
        if (f.size < 10) return null
        val cellStart = f[1].toIntOrNull() ?: return null
        val start = f[2].toIntOrNull() ?: return null
        val end = f[3].toIntOrNull() ?: return null
        if (start !in 0 until end) return null
        return cellStart to EpubRun(
            start = start,
            end = end,
            bold = f[4] == "1",
            italic = f[5] == "1",
            sizeScale = f[6].toFloatOrNull() ?: 1f,
            color = f[7].toIntOrNull(),
            underline = f[8] == "1",
            link = f[9].dec()?.takeIf { it.isNotEmpty() }
        )
    }

    /**
     * P4-10：读一条边框边（`width|color` 两连字段）。
     *
     * @return null = 这一侧没有单独声明（跟随统一值），**不是**「宽度为 0」——
     * 两者的语义刚好相反：`parseBox` 收到 null 会回退到 [EpubBorderValue.widthPx]。
     */
    private fun parseBorderSide(f: List<String>, at: Int): EpubBorderSide? {
        if (f.size <= at) return null
        val width = f[at].toFloatOrNull() ?: return null
        return EpubBorderSide(widthPx = width, color = f.getOrNull(at + 1)?.toIntOrNull())
    }

    /**
     * 解析 `PGB|` 页面背景行。
     *
     * 容错口径同 [parseBox]：坏数据返回 null（= 没有页面背景），不丢段落。
     */
    private fun parsePageBackground(line: String, offset: Int = 0): EpubPageBackground? {
        val f = line.split('|')
        if (f.size < 9 + offset) return null
        fun at(i: Int): String = f.getOrNull(i + offset).orEmpty()
        return runCatching {
            EpubPageBackground(
                color = at(1).toIntOrNull(),
                background = EpubBackground(
                    imageHref = at(2).dec(),
                    repeat = runCatching { EpubBackgroundRepeat.valueOf(at(3)) }
                        .getOrDefault(EpubBackgroundRepeat.Repeat),
                    size = decBgSize(at(4), at(5), at(6)),
                    position = EpubBackgroundPosition(
                        xPercent = at(7).toFloatOrNull() ?: 0.5f,
                        yPercent = at(8).toFloatOrNull() ?: 0.5f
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
                link = f[8].dec(),
                /* P4-12：第 10 个字段才出现 ⇒ 老缓存（9 段）读不到就是 0（基线）。
                 * 这里**不做严格校验**：多一个字段不影响老数据的语义。 */
                script = f.getOrNull(9)?.toIntOrNull() ?: EpubRun.SCRIPT_NONE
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
