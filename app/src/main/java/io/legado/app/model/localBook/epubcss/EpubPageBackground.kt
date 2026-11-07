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
         * 第 [index] 段（**0-based 段落下标**）属于哪个背景区间（P4-30b）。
         *
         * 取「最后一个起点不超过 `index` 的区间」；一个都没有命中时返回 **null** ——
         * 不是「章节默认背景」：第一个文件可能压根没有背景（`<body>` 干净），
         * 第二个才有，拿默认背景兜底会把第二个文件的土黄涂到第一页上。
         *
         * 🔴 参数是段落**下标**，不是 `TextLine.paragraphNum`。
         * 图片段不产生文本行（`setTypeStructured` 的 IMAGE 分支），`paragraphNum`
         * 因此会比下标小 —— 一章几张图就偏几位，按它取背景会整体滞后一页
         * （真机症状：简介页分两页，第二页底色对、第一页还是上一页的白）。
         */
        fun at(
            backgrounds: List<EpubChapterBackground>,
            index: Int
        ): EpubPageBackground? {
            var picked: EpubPageBackground? = null
            for (seg in backgrounds) {
                if (seg.startParagraph <= index) {
                    picked = seg.background
                } else {
                    break
                }
            }
            return picked
        }
    }
}
