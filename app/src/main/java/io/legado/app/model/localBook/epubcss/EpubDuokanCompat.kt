package io.legado.app.model.localBook.epubcss

/**
 * 多看（`duokan-*` / `legado-*`）标记的识别与归一（P2-7）。
 *
 * 依据《多看兼容机制规格与迁移映射.md》§一（识别总表）、§三（出血图专章）、§五（三档分类）：
 *
 * | 档 | 例子 | 本层怎么处理 |
 * |---|---|---|
 * | 一档：渲染器注册类 | `duokan-image-single` / `-gallery-cell` / `-page-fullscreen` | **映射成块语义**（[EpubImageKind]），排版层据此决定分页与出血 |
 * | 二档：制书惯例类 | `duokan-note` / `duokan-olist` / `duokan-float-left` | 不单独实现，只保证标准 CSS 支持面覆盖（P2-1 白名单已补） |
 * | 三档：私有属性 | `duokan-bleed` / `duokan-text-indent` / `duokan-drop-caps-style` | `bleed` 在这里解析成边掩码；`text-indent` 在 P2-1 做别名；`drop-caps` 丢弃 |
 *
 * ## 为什么用「合成样式表」而不是在 builder 里 if 判断类名
 *
 * 多看模板的图注/图题需要的不只是「居中」，还要**压过书里 `p{text-indent:2em}` 这类泛规则**，
 * 又要**输给书里专门写 `.duokan-image-subtitle{...}` 的规则**。这正好是 CSS 特异度能表达的
 * 关系（10 压 1、11 压 10），所以把映射写成一段最小样式表交给 [EpubCss.parseRules]，
 * 用现成的级联机器算 —— 比手写 `if (cls.contains(...))` 更接近多看系 的真实行为，
 * 也不会在 builder 里长出一堆特例分支。
 *
 * 🔴 **合成规则必须排在作者规则之前**（[EpubStyleComputer.collectRules] 负责），
 * 这样同特异度时作者胜出；同时它的特异度又高于 `p{}` 这类标签规则。
 *
 * ## 已知取舍
 *
 * - 图注字号给 `0.9em`：多看模板里是 14px（正文 18px ≈ 0.78）。取 0.9 是因为
 *   Legado 用户的字号设置分布更宽，0.78 在极小字号下会糊成一团；书里若自己写了
 *   `font-size`（几乎都会写）以书的为准。
 * - 不给 `duokan-note`/`duokan-float-left` 等二档类合成任何样式：它们靠标准 CSS 生效，
 *   强行补样式反而会把用户的排版改坏。
 */
object EpubDuokanCompat {

    /* ---------------- 出血边掩码 ---------------- */

    const val EDGE_LEFT = 1
    const val EDGE_TOP = 2
    const val EDGE_RIGHT = 4
    const val EDGE_BOTTOM = 8

    /** 四边全出血（`duokan-bleed: all` 或取值里出现全部四个方向） */
    const val EDGE_ALL = EDGE_LEFT or EDGE_TOP or EDGE_RIGHT or EDGE_BOTTOM

    /* ---------------- 跨页大图的半边（D-05） ---------------- */

    /** 跨页图左半（`duokan-page-fullscreen-spread-left`） */
    const val SPREAD_LEFT = 1

    /** 跨页图右半（`duokan-page-fullscreen-spread-right`） */
    const val SPREAD_RIGHT = 2

    /**
     * 合成样式表：只写「多看类名 → 标准声明」的必要映射。
     *
     * 🔴 图注/图题**必须 `text-indent:0`**：书里通常有 `p{text-indent:2em}`，
     * 图注继承到就会缩进两个字，而图注居中 —— 缩进让整行右移一个字（真机可见）。
     */
    private const val SYNTHETIC_CSS = """
        .duokan-image-single, .legado-image-single { text-align: center; text-indent: 0; }
        .duokan-image-gallery, .legado-image-gallery { text-align: center; text-indent: 0; }
        .duokan-image-gallery-cell, .legado-image-gallery-cell { text-align: center; text-indent: 0; }
        .duokan-image-maintitle, .duokan-image-main-title,
        .legado-image-main-title { text-align: center; text-indent: 0 }
        .duokan-image-subtitle, .legado-image-subtitle { text-align: center; text-indent: 0; font-size: 0.9em }
        .duokan-page-fullscreen, .legado-page-fullscreen { text-align: center; text-indent: 0; }
        .duokan-page-fullscreen-spread, .duokan-page-fullscreen-spread-left,
        .duokan-page-fullscreen-spread-right { text-align: center; text-indent: 0; }
        .duokan-image, .duokan-image-note, .duokan-gallery-image, .duokan-gallery-cell { text-align: center; text-indent: 0 }
    """

    /** 解析结果缓存：`parseRules` 有正则与括号匹配，每章重建是白花钱 */
    private val syntheticRules: List<EpubCss.Rule> by lazy {
        runCatching { EpubCss.parseRules(SYNTHETIC_CSS) }.getOrDefault(emptyList())
    }

    /**
     * 合成规则表（**未分配 order**，由 [EpubStyleComputer.collectRules] 统一编号后前置）。
     *
     * 返回不可变列表的副本语义：调用方只读，不要就地改 `order`。
     */
    fun rules(): List<EpubCss.Rule> = syntheticRules

    /**
     * `duokan-bleed` / `legado-bleed` → 边掩码。
     *
     * 取值是**方向拼接串**（多看的私有语法）：`lefttopright` / `lefttop` / `all` / `left top`。
     * 解析必须容忍空格、逗号与大小写，因为不同制书工具写出来的形态不一样；
     * 认不出来的值返回 0（退化成普通图片块，见规格文档 §3.5 第 4 步的兜底要求）。
     */
    fun bleedEdgesOf(value: String?): Int {
        val raw = value?.trim()?.lowercase() ?: return 0
        if (raw.isEmpty()) return 0
        if (raw == "none" || raw == "0") return 0
        if (raw.contains("all")) return EDGE_ALL
        /* 🔴 多看的取值是**方向词直接拼接**（`lefttopright`），不是空格分隔的列表，
         * 所以不能 `split` 后逐个比对 —— 那样 `lefttopright` 会被当成一个未知词，
         * 整张出血图退化成普通图（正是「卷首图不出边」的症状）。
         * 这里按前缀扫描：命中方向词就前进对应长度，其余字符当分隔符跳过。 */
        var edges = 0
        var i = 0
        while (i < raw.length) {
            when {
                raw.startsWith("left", i) -> { edges = edges or EDGE_LEFT; i += 4 }
                raw.startsWith("top", i) -> { edges = edges or EDGE_TOP; i += 3 }
                raw.startsWith("right", i) -> { edges = edges or EDGE_RIGHT; i += 5 }
                raw.startsWith("bottom", i) -> { edges = edges or EDGE_BOTTOM; i += 6 }
                else -> i++
            }
        }
        return edges
    }

    /**
     * 从计算样式里取出血边（自身 → 祖先依次找）。
     *
     * 与 [bleedEdgesOf] 分开命名而不是重载：`bleedEdgesOf(null)` 在 `String?` 与
     * `vararg EpubComputedStyle?` 之间无法消歧（Kotlin 会把单个 null 匹配到 vararg 版本）。
     *
     * 🔴 出血声明在**容器**上（`.intro-pic{duokan-bleed:lefttopright}` + `.intro-pic img{width:100%}`），
     * 而我们要画的是容器里的 `<img>`。只看 img 自身永远查不到 ⇒ 必须沿祖先链找。
     * 顺序按「最近的祖先优先」：内层容器覆盖外层。
     */
    fun bleedEdgesOfStyles(vararg styles: EpubComputedStyle?): Int {
        styles.forEach { style ->
            if (style == null) return@forEach
            val value = style.rawDeclarations["duokan-bleed"]?.value
                ?: style.rawDeclarations["legado-bleed"]?.value
            val edges = bleedEdgesOf(value)
            if (edges != 0) return edges
        }
        return 0
    }

    /**
     * 类名 → 图片块语义。
     *
     * @param classNames 元素**及其祖先**的 class 拼接（图集/全屏标记都写在容器上）
     * @param bleedEdges [bleedEdgesOf] 的结果，非 0 时直接判出血（语义最强）
     */
    fun imageKindOf(classNames: String?, bleedEdges: Int): EpubImageKind {
        if (bleedEdges != 0) return EpubImageKind.BLEED
        val cls = classNames?.lowercase().orEmpty()
        if (cls.isEmpty()) return EpubImageKind.PLAIN
        return when {
            hasAny(cls, FULLSCREEN_MARKERS) -> EpubImageKind.FULLSCREEN
            hasAny(cls, GALLERY_CELL_MARKERS) -> EpubImageKind.GALLERY_CELL
            hasAny(cls, SINGLE_MARKERS) -> EpubImageKind.SINGLE
            else -> EpubImageKind.PLAIN
        }
    }

    /**
     * 跨页大图的「半边」（D-05）。返回 0 / [SPREAD_LEFT] / [SPREAD_RIGHT]。
     *
     * 多看把一张跨两页的大图切成两个 `<img>`：`page-fullscreen-spread-left` 与
     * `-right`。单页阅读时它们是两个独立整页（各占一屏，本来就是这样看），
     * **双页阅读时必须在同一次版面里并排画出来**，否则左半永远在左页、右半在下一页，
     * 读者要翻一次页才能拼出整幅图。
     *
     * 🔴 判据用「整 token 相等」而不是 `contains`：
     * `"duokan-page-fullscreen-spread-left".contains("...-right")` 为 false 没问题，
     * 但反过来 `contains("spread")` 会把左边也判成右边 —— 图集那次教训（P4-11）。
     */
    fun spreadSideOf(classNames: String?): Int {
        val raw = classNames?.lowercase()?.trim().orEmpty()
        if (raw.isEmpty()) return 0
        val tokens = raw.split(' ', '\t', '\n', '\r').filter { it.isNotEmpty() }
        for (token in tokens) {
            when (token) {
                "duokan-page-fullscreen-spread-left",
                "legado-page-fullscreen-spread-left",
                "duokan-page-fullscreen-spread-left-image" -> return SPREAD_LEFT

                "duokan-page-fullscreen-spread-right",
                "legado-page-fullscreen-spread-right",
                "duokan-page-fullscreen-spread-right-image" -> return SPREAD_RIGHT
            }
        }
        return 0
    }

    /**
     * 类名 → 段落角色（图题 / 图注）。
     *
     * 只看**自身** class：图题/图注是 `<p class="duokan-image-subtitle">` 这样的叶子元素，
     * 若把祖先也算进来，图集容器里的普通正文也会被当成图注（字号被压小）。
     */
    fun paraRoleOf(classNames: String?): EpubParaRole {
        val cls = classNames?.lowercase().orEmpty()
        if (cls.isEmpty()) return EpubParaRole.BODY_TEXT
        return when {
            hasAny(cls, MAINTITLE_MARKERS) -> EpubParaRole.IMAGE_MAINTITLE
            hasAny(cls, SUBTITLE_MARKERS) -> EpubParaRole.IMAGE_SUBTITLE
            else -> EpubParaRole.BODY_TEXT
        }
    }

    /**
     * 图片宽度占版心的比例（0 = 作者没指定，交给排版层按图片样式决定）。
     *
     * 多看模板常写 `.intro-pic img{width:100%}`，出血图更是靠它把图撑满。
     * 只认百分比：`width:300px` 这类绝对值在小屏上会把版心撑破，
     * 交给排版层按「不超过版心」的规则处理更安全。
     */
    fun widthPercentOf(style: EpubComputedStyle?): Float {
        val width = style?.width as? EpubSizeValue.Percent ?: return 0f
        // [EpubSizeValue.Percent] 内部存 0..1 的比例（`60%` ⇒ 0.6），对外统一成百分数
        return (width.value * 100f).coerceIn(0f, 100f)
    }

    private fun hasAny(cls: String, markers: List<String>): Boolean =
        markers.any { cls.contains(it) }

    // 用列表而不是散落的 `contains` 串：多看系的双类名写法（`legado-image-main-title`）
    // 与新老拼写（`maintitle` vs `main-title`）都在这里对齐一次。
    private val SINGLE_MARKERS = listOf("duokan-image-single", "legado-image-single")
    private val GALLERY_CELL_MARKERS =
        listOf("duokan-image-gallery-cell", "legado-image-gallery-cell")
    private val FULLSCREEN_MARKERS = listOf(
        "duokan-page-fullscreen", "legado-page-fullscreen",
        "duokan-page-fullscreen-spread", "legado-page-fullscreen-spread"
    )
    private val MAINTITLE_MARKERS =
        listOf(
            "duokan-image-maintitle", "duokan-image-main-title", "legado-image-main-title"
        )
    private val SUBTITLE_MARKERS = listOf("duokan-image-subtitle", "legado-image-subtitle")
}
