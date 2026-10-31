package io.legado.app.model.localBook.epubcss

import org.jsoup.nodes.Element

/**
 * 脚注（P4-6，多看 `duokan-footnote`）。
 *
 * ## 书里的两种形态
 *
 * ```html
 * <!-- 正文锚点：小喇叭图标（多看制书惯例），href 指向章尾内容 -->
 * <a class="duokan-footnote" href="#ref_xxx_end_1" id="ref_xxx_start_1">
 *   <img src="../Images/note.png"/>
 * </a>
 *
 * <!-- 章尾内容：ol 容器 + li 条目，id 与锚点 href 配对 -->
 * <ol class="duokan-footnote-content">
 *   <li class="duokan-footnote-item" id="ref_xxx_end_1"><p>注释文字</p></li>
 * </ol>
 * ```
 *
 * ## 为什么把文字直接编进点击动作，而不是「记 id、弹窗时查表」
 *
 * 锚点 href 是**纯片段**（`#id`，不带文件名）⇒ 目标只可能在同一章 XHTML 里。
 * 所以配对在 [EpubParagraphBuilder] 内、按章就能完成，**不需要全书扫描建表**，
 * 也不需要把 id→内容 的映射跨章节持久化。既然配对时文字已经在手上，直接塞进
 * click 字符串（`footnote:注释文字`）比「弹窗时再查一次」少一次 IO、少一个失败点。
 *
 * 🔴 代价：click 会随 `TextLine` 驻留内存、随结构化缓存落盘。脚注的量级是
 * 「一章几个到几十个、每个几十字」，可接受；不适用于整本几百条长注释的书。
 *
 * ## 明确不做的
 *
 * - **跨文件锚点**（`href="notes.xhtml#id"`）：查不到内容就不加 click，
 *   退化成「看得见、点不动」，与改造前行为一致，不会出错。
 * - **章尾内容按多看语义隐藏**（P4-10 改口径）：多看/掌上书苑的 `ol.duokan-footnote-content`
 *   是给「点小喇叭弹出」用的数据源，正文里不显示那一排注释。此前与 Reeden 同策略
 *   保留在章尾，真机上就是「正文末尾突然多出一段『注释 1 …』」—— 用户反馈要求与多看一致。
 *
 *   🔴 **必须在 [collectTexts] 之后**再 [stripContent]：摘掉节点后锚点就查不到文字了，
 *   `click` 弹层会变成空白。顺序错了不会崩，只会「点了没反应」——最难查的那种。
 */
object EpubFootnote {

    /**
     * 点击动作前缀。
     *
     * 🔴 不能用裸文字做 click：`ImageColumn.click` 的另一类值是**书源脚本**
     * （`@js:` / `@put:` 之类），ContentTextView 会把不以本前缀开头的值交给
     * `callBack.clickImg`。加前缀是为了让两套语义在同一字段里不打架。
     */
    const val CLICK_PREFIX = "footnote:"

    /** 生成点击动作（把注释文字编进去） */
    fun clickOf(text: String): String = CLICK_PREFIX + text

    /** click 是否是脚注动作 */
    fun isFootnoteClick(click: String?): Boolean =
        click != null && click.length > CLICK_PREFIX.length && click.startsWith(CLICK_PREFIX)

    /** 从 click 里取回注释文字；不是脚注动作时返回 null */
    fun textOfClick(click: String?): String? =
        if (isFootnoteClick(click)) click!!.substring(CLICK_PREFIX.length) else null

    /**
     * P4-10：把章尾脚注正文从 DOM 里摘掉（多看语义：正文只留标记，点开才弹）。
     *
     * 两条路都要走：
     * 1. **容器整块删** —— `ol.duokan-footnote-content` 是最常见的形态，
     *    整块删比逐条删快，也不会留下空的 `<ol>` 在页面上占一行；
     * 2. **散落条目** —— 有些书把每条注释做成带 `epub:type="footnote"` 的独立 `<aside>`，
     *    没有共同容器，只能按条目特征逐个删。
     *
     * 🔴 调用顺序：[collectTexts] 在前、本方法在后。反了会让锚点查不到注释文字，
     * 点小喇叭弹出空白（不崩、不报错，只是「点了没反应」）。
     */
    fun stripContent(root: Element) {
        root.select(".duokan-footnote-content, .epub-footnotes, .footnotes").remove()
        val loose = root.getAllElements().filter { el ->
            el !== root && (
                el.attr("epub:type").equals("footnote", ignoreCase = true) ||
                    el.hasClass("duokan-footnote-item") ||
                    el.hasClass("epub-footnote")
                )
        }
        loose.forEach { it.remove() }
    }

    /**
     * 扫出本章的「内容 id → 注释文字」表。
     *
     * 只认**有 id 的内容元素**：锚点靠 id 配对，没有 id 的条目配不上任何人。
     * 返回空 Map 表示本章没有脚注（绝大多数章节如此，此时 [resolveText] 立刻返回）。
     */
    fun collectTexts(root: Element): Map<String, String> {
        var map: MutableMap<String, String>? = null
        for (element in root.getAllElements()) {
            if (!isContentElement(element)) continue
            val id = element.id()
            if (id.isEmpty()) continue
            val text = contentText(element)
            if (text.isEmpty()) continue
            if (map == null) map = LinkedHashMap()
            map[id] = text
        }
        return map ?: emptyMap()
    }

    /**
     * 锚点 `href` → 注释文字。
     *
     * 配对顺序：精确 id → `_start_N`/`_end_N` 互换。
     * 后者是多看制书的成对命名（锚点 id 带 `_start_`、内容 id 带 `_end_`），
     * 而 href 通常直接写内容的 id，所以精确匹配先走一遍再看变形。
     */
    fun resolveText(href: String?, texts: Map<String, String>): String? {
        if (href.isNullOrEmpty() || texts.isEmpty()) return null
        // 只认片段：带文件名的是跨文件锚点，本期不解析（见类注释）
        if (href.length < 2 || href[0] != '#') return null
        val id = href.substring(1)
        texts[id]?.let { return it }
        START_END_PAIRS.forEach { (from, to) ->
            if (id.contains(from)) {
                texts[id.replace(from, to)]?.let { return it }
            }
        }
        return null
    }

    private val START_END_PAIRS = listOf("_start_" to "_end_", "_end_" to "_start_")

    /**
     * 是否「脚注内容」元素。
     *
     * 判据三条，任一命中：
     * - `epub:type="footnote"`（标准 EPUB 语义）
     * - class 含 `duokan-footnote-item` / `epub-footnote`（多看 / 通用制书惯例）
     * - 父容器是 `duokan-footnote-content` / `epub-footnotes` 的直接子条目
     *
     * 🔴 不接受**任意带 id 的元素**：整章正文几乎每个 `p` 都可能带 id（锚点目标），
     * 那样 `collectTexts` 会把整章正文都收进表里，内存翻倍且配对时可能命中错的东西。
     */
    private fun isContentElement(element: Element): Boolean {
        val tag = element.normalName()
        // 只可能是这些标签承载脚注正文；`span`/`a` 是锚点自己，不能当内容
        if (tag != "li" && tag != "p" && tag != "div" && tag != "aside" && tag != "section") {
            return false
        }
        if (element.attr("epub:type").equals("footnote", ignoreCase = true)) return true
        if (element.hasClass("duokan-footnote-item")) return true
        if (element.hasClass("epub-footnote")) return true
        val parent = element.parent() ?: return false
        return parent.hasClass("duokan-footnote-content") ||
            parent.hasClass("epub-footnotes") ||
            parent.hasClass("footnotes")
    }

    /**
     * 取注释文字：克隆后先删掉「回跳引用」再取 text。
     *
     * 回跳引用（`a.footnote-backref`，正文里显示成 `↩`）是导航符号，不是注释内容；
     * 留在弹窗里就是每一条注释结尾都挂一个箭头。
     */
    private fun contentText(element: Element): String {
        val copy = element.clone()
        /* 只删回跳引用。**不能**顺手删掉所有 `a[href^=#]`：注释正文里的交叉引用
         * （`<a href="#ch3">第三章</a>`）是有价值的文字，删掉就少一截。 */
        copy.select("a.footnote-backref, a[class*=backref]").remove()
        return copy.text().trim()
    }
}
