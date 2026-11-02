package io.legado.app.model.localBook.epubcss

/**
 * 页面级背景（P4-7）。
 *
 * ## 为什么必须有这一层
 *
 * 多看系制书把「这一页长什么样」几乎全部表达在 `<body class="…">` 的背景上：
 *
 * | 写法 | 用途 |
 * |---|---|
 * | `body.zzsm{background-image:url(back2.jpg)}` | 制作说明页的底纹 |
 * | `body.desc{background:url(dao.png) no-repeat bottom right}` | 简介页 |
 * | `body.qmp00{background-image:url(back4.jpg);background-size:cover}` | 卷首插页 |
 * | `body.volume-bg{background-color:#030706}` | 整卷的深色底（配合卷首出血图） |
 *
 * 而 [EpubBox] 只挂在**段落**上 —— `body` 不是段落，它的背景从来没有落笔的地方。
 * 真机上的表现就是「制作说明/简介/卷首一片白，只有几行黑字」。
 *
 * 这一层把 `body` 的计算样式单独取出来，交给绘制层铺满整个内容视图。
 *
 * ## 与盒子层的分工
 *
 * - 页面背景：铺满 `[0,0,w,h]`，**在最底层**，正文与所有盒子都画在它上面；
 * - 盒子背景（[EpubBox]）：段落/容器自己的底色、边框、圆角。
 *
 * 两者可以同时存在（`.zzsm` 就是 body 底图 + div 半透明圆角卡片）。
 *
 * ## 不做什么
 *
 * `background-attachment:fixed` 与 `background-clip` 忽略：阅读器是分页绘制，
 * 每一页本来就等价于 `fixed`（背景相对页面固定，不随内容滚动）。
 */
data class EpubPageBackground(
    /** `background-color`（ARGB）；null = 未指定 */
    val color: Int? = null,
    /** `background-image` 及 repeat/size/position */
    val background: EpubBackground = EpubBackground.None
) {
    val hasImage: Boolean get() = !background.imageHref.isNullOrEmpty()

    /** 有没有可见效果（没有就整层不画，省掉每页一次 drawRect） */
    val isVisible: Boolean get() = color != null || hasImage

    companion object {
        /**
         * 从 `body` 的计算样式提取。
         *
         * 🔴 只认 [EpubComputedStyle] 上已经算好的字段，**不重新解析 CSS** ——
         * `background` 简写在 compute 阶段已经拆成 color/image/repeat/size/position
         * （见 `EpubStyleComputer`），这里再解析一遍必然与盒子层口径不一致。
         *
         * P4-8：`root` 是 `<body>` 元素本身。老制书工具喜欢写
         * `<body bgcolor="#CC9966">` / `<body background="x.jpg">` ——
         * HTML 表现属性**不进** CSS 计算样式，只读 style 会整个漏掉
         * （诡秘之主简介页的土黄底就是 `bgcolor`）。属性只作兜底：
         * CSS 里写过的以 CSS 为准。
         */
        fun of(
            style: EpubComputedStyle,
            root: org.jsoup.nodes.Element? = null,
            /** 章节 xhtml 的 zip 内路径，用于解析 `background` 属性的相对地址 */
            baseHref: String? = null
        ): EpubPageBackground? {
            val background = style.background
            val hasImage = !background.imageHref.isNullOrEmpty()
            var color = style.backgroundColor
            var bg = if (hasImage) background else EpubBackground.None
            if (root != null) {
                if (color == null) {
                    color = root.attr("bgcolor").trim()
                        .takeIf { it.isNotEmpty() }
                        ?.let { EpubColor.parse(it) }
                }
                if (bg.imageHref.isNullOrEmpty()) {
                    val attr = root.attr("background").trim()
                    if (attr.isNotEmpty() && baseHref != null) {
                        // HTML 属性里的相对路径与 CSS url() 同一套解析
                        bg = bg.copy(imageHref = EpubPath.resolve(baseHref, attr))
                    }
                }
            }
            val result = EpubPageBackground(color = color, background = bg)
            return if (result.isVisible) result else null
        }
    }
}

/**
 * P4-30：一章内的**一段**页面背景，从第 [startParagraph] 段（0-based）开始生效，
 * 直到下一个区间的起点为止。
 *
 * 出现的场景：一章由多个 xhtml 拼成（目录只标了部分文件，中间那些被并进来），
 * 各文件 `<body>` 的背景不同 —— 《诡秘之主》「制作说明」章就是
 * `illustration.xhtml`（`.box-bg` 白底）+ `introduction.xhtml`（`bgcolor` 土黄底）。
 *
 * 🔴 为什么不是「每段记背景」：`<body>` 背景在一章里只随**文件**变化，
 * 几百个段落各存一份既浪费落盘空间，也让「同页不切换」的语义无处表达。
 */
data class EpubChapterBackground(
    /** 本区间的起始段落下标（0-based） */
    val startParagraph: Int,
    val background: EpubPageBackground
) {
    companion object {
        /**
         * 按「页首段号」选这一页该用的背景（P4-30）。
         *
         * @param paragraphNum 页首行的段号，**1-based**（`TextLine.paragraphNum` 的口径）；
         *   0 或负数（章节标题行 / 空页）时退回 [fallback]。
         * @param fallback 章节默认背景（= 第一个文件的背景），区间表为空时就是它。
         *
         * 取「最后一个起点不超过该段号」的区间 —— 区间按起点升序排列，
         * 所以顺序扫描即可，遇到第一个越界的就停。
         *
         * 🔴 在**页**这一级选而不是在段落级：同页内不换背景。浏览器里这些文件
         * 本来就是各自独立的页，跨文件的分界必然发生在页边界上（排版层遇到新文件
         * 不会从半页接着排 —— 这一点由段号单调保证，不依赖排版细节）。
         */
        fun pick(
            backgrounds: List<EpubChapterBackground>,
            fallback: EpubPageBackground?,
            paragraphNum: Int
        ): EpubPageBackground? {
            /* 没有区间表 = 整章一个版面，`fallback` 就是全部答案（绝大多数正文章）。 */
            if (backgrounds.isEmpty()) return fallback
            if (paragraphNum <= 0) return fallback
            /* 🔴 一个区间都没命中时返回 **null**，不是 fallback：
             * 第一个文件可能压根没有背景（`<body>` 干净），第二个才有 ——
             * 此时 `fallback` 存的是「第一个**有**背景的文件」的背景（非空），
             * 拿它兜底会把第二个文件的土黄涂到第一个文件的页上。
             * 段号落在第一个区间之前 = 第一页确实没有背景。 */
            var picked: EpubPageBackground? = null
            for (seg in backgrounds) {
                if (seg.startParagraph + 1 <= paragraphNum) {
                    picked = seg.background
                } else {
                    break
                }
            }
            return picked
        }
    }
}
