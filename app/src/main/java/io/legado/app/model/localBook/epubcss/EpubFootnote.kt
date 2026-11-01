package io.legado.app.model.localBook.epubcss

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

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
 *   是给「点小喇叭弹出」用的数据源，正文里不显示那一排注释。此前与参考实现同策略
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
        /* D-08：**独立的脚注文件**不摘。
         *
         * `notes.xhtml` 这种整章就是注释的章节，摘完就剩一个空章 —— 读者翻到那儿是一片空白，
         * 而正文里的锚点又指向它（跨文件脚注）。判据见 [isPureFootnoteFile]，
         * 正常章节（章尾挂几条注释）依然摘掉，P4-10 的语义不受影响。 */
        if (isPureFootnoteFile(root)) return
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
     * 本章是不是**纯脚注章**（D-08）。
     *
     * ## 三层判据（2026-11-01 加了第三层）
     *
     * 1. 全章文字 ≥ 40 字（更短的页面谈不上「一整章注释」）；
     * 2. 带 id 的脚注条目文字量 ≥ 全章文字的 **75%**
     *    —— 为什么不是「有没有 `duokan-footnote-content`」：正常章节的章尾也有这个容器，
     *    按容器判会把每一章的注释都留在正文里（P4-10 用户反馈的正是这个）。
     *    为什么是 75% 而不是 100%：注解文件通常还有「注释」标题、页码、`<hr>` 这些
     *    边角文字，要求 100% 会把它们判成普通章节。
     * 3. **确认这页自己没有内容**：标题命中注释词表，**或**除脚注外的文字 < [OWN_TEXT_MIN]。
     *
     * ## 第 3 层是哪来的（真书取证）
     *
     * 《诡秘之主》插图版 `OEBPS/Text/copyright.xhtml`（制作说明/版权页）：
     * 全章 179 字，其中 `ol.duokan-footnote-content` 里的制作说明占 157 字 = **88%**。
     * 只按前两层判，这一页被当成「纯脚注章」⇒ 不摘 ⇒ 书里那段
     * 「网文现象级作品…PS：本书文本来源于知轩藏书…」直接印在版权页上
     * （用户 2026-11-01 报的「duokan-footnote-content 正文仍渲染在页面上」）。
     *
     * 但这一页明明有自己的内容（书名、作者、制作、官网链接），只是**太短**，
     * 被一段长注释压过了 75% 的线。所以真正的判据是「这一页是不是专门放注释的」：
     * - 标题写着「注释 / 注解 / Notes」⇒ 是；
     * - 标题不是，但除注释外一句话都没有（< [OWN_TEXT_MIN] 字）⇒ 也是；
     * - 其余情况都当普通章节 —— 短版权页属于这一类，注释照 P4-10 摘掉。
     *
     * 🔴 [OWN_TEXT_MIN] 取值不能大：注释放进目录的「注释」页有时只有 2~3 条、
     * 加一行前言，除注释外的文字也就十几字。20 是「两三个短句」，再大就会
     * 把带前言的真注释页判成普通章节（那一页翻过去就只剩前言）。
     */
    fun isPureFootnoteFile(root: Element): Boolean {
        val total = root.text().trim().length
        if (total < 40) return false
        var footnote = 0
        for (element in root.getAllElements()) {
            if (element === root) continue
            if (!isContentElement(element)) continue
            if (element.id().isEmpty()) continue
            footnote += contentText(element).length
        }
        if (footnote * 4 < total * 3) return false
        if (titleLooksLikeNotes(root)) return true
        return total - footnote < OWN_TEXT_MIN
    }

    /** 除注释外至少这么多字，就算「这页有自己的内容」，不是纯注释页 */
    private const val OWN_TEXT_MIN = 20

    /** 注释页标题常见写法（中英日） */
    private val NOTE_TITLE_HINTS = arrayOf(
        "注释", "注解", "注记", "脚注", "尾注", "注釈", "注释页",
        "note", "notes", "footnote", "endnote"
    )

    /**
     * 本章标题（`<title>` 与开头几个 `h1..h6`）是否在注释词表里。
     *
     * 只看**开头三个**标题元素：正文中段的 `h3` 写成「注释」是章节小节名，
     * 不代表整页是注释页。
     */
    private fun titleLooksLikeNotes(root: Element): Boolean {
        val candidates = ArrayList<String>(4)
        root.ownerDocument()?.selectFirst("title")?.text()?.let { candidates.add(it) }
        root.select("h1, h2, h3, h4, h5, h6").take(3).forEach { candidates.add(it.text()) }
        return candidates.any { text ->
            val t = text.trim().lowercase()
            t.isNotEmpty() && NOTE_TITLE_HINTS.any { t.contains(it) }
        }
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
        // 只认片段：带文件名的是跨文件锚点，走 [EpubFootnoteResolver]
        if (href.length < 2 || href[0] != '#') return null
        return resolveById(href.substring(1), texts)
    }

    /** id → 注释文字（精确匹配 → `_start_`/`_end_` 互换） */
    fun resolveById(id: String, texts: Map<String, String>): String? {
        if (id.isEmpty() || texts.isEmpty()) return null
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

/**
 * 脚注解析器（D-08）：本章锚点 + **跨文件锚点**。
 *
 * ## 为什么不是「全书扫描建表」
 *
 * 任务表把 D-08 描述成「全书扫描建 `footnoteId → {contentXhtml, chapterIndex}` 表」。
 * 真书里脚注文件的形态很集中（`notes.xhtml` / `footnotes.xhtml`，几十 KB），
 * 而**开书时全书扫描**意味着几百个 xhtml 全部解压 + 解析 —— 冷启动多几百毫秒，
 * 换来的只是「点之前就知道有哪些脚注」，用户感知不到。
 *
 * 改成**按需解析**：锚点写成 `notes.xhtml#n1` 时，第一次点到才读那个文件，解析出的
 * id→文字 表按文件缓存（一本书通常只有 1~2 个脚注文件，命中率极高）。
 *
 * ## 失败行为
 *
 * 任何一步失败都返回 null ⇒ 该锚点不加 click，退化成「看得见、点不动」，
 * 与 D-08 之前的跨文件表现完全一致。**不抛异常**：脚注是锦上添花，
 * 不能因为一本坏书把整章结构化拖垮。
 *
 * @param loader zip 内路径 → xhtml 文本。注入而不是直接读 zip，保持解析层纯 JVM（可单测）。
 * @param baseHref 当前章节的 zip 内路径，用于把 `notes.xhtml` 解析成绝对路径
 */
class EpubFootnoteResolver(
    private val loader: ((path: String) -> String?)?,
    private val baseHref: String
) {

    /** 文件路径 → （id → 文字）。空 Map 也缓存 —— 坏文件不必每次都重试 */
    private val files = HashMap<String, Map<String, String>>()

    fun resolve(href: String?, sameChapter: Map<String, String>): String? {
        /* 已经是「编好的脚注动作」（builder 给文字锚点写的就是这个形态）：
         * 图片锚点要能从同一个 `link` 里再取回注释文字，靠的就是这一条。 */
        EpubFootnote.textOfClick(href)?.let { return it }
        EpubFootnote.resolveText(href, sameChapter)?.let { return it }
        if (href == null || loader == null) return null
        val hash = href.indexOf('#')
        /* 没有文件部分（`#id`）说明「本章里查不到」就是查不到，不再猜：
         * 让 `#id` 去试别的文件只会命中同名 id，弹出**错误**的注释。 */
        if (hash <= 0) return null
        val file = href.substring(0, hash).trim()
        val id = href.substring(hash + 1).trim()
        if (file.isEmpty() || id.isEmpty()) return null
        /* 只对「像脚注引用」的目标开文件：跨章内链（`ch3.xhtml#top`）很常见，
         * 为它们每次都解压 + 解析一整章 XHTML 是纯亏（一章几十上百个内链）。 */
        if (!looksLikeFootnoteRef(file, id)) return null
        val path = EpubPath.resolve(baseHref, file)
        val texts = files.getOrPut(path) { load(path) }
        return EpubFootnote.resolveById(id, texts)
    }

    /**
     * 目标像不像「脚注文件里的一条」。
     *
     * 文件名命中 `note/foot/fn/comment/注释/注解`，或片段 id 以 `fn`/`note`/`ref_` 开头。
     * 宁可漏（锚点退化成点不动），也不要为普通内链解析整章 —— 一章节几十个内链，
     * 每个都解压解析一遍会让翻章卡顿 200ms 以上。
     */
    private fun looksLikeFootnoteRef(file: String, id: String): Boolean {
        val name = file.lowercase()
        if (FOOTNOTE_FILE_HINTS.any { name.contains(it) }) return true
        val fragment = id.lowercase()
        return fragment.startsWith("fn") || fragment.startsWith("note") ||
            fragment.startsWith("ref_") || fragment.startsWith("footnote")
    }

    private fun load(path: String): Map<String, String> {
        val html = runCatching { loader?.invoke(path) }.getOrNull()
        if (html.isNullOrBlank()) return emptyMap()
        val texts = runCatching {
            /* XML 解析器：脚注文件是 XHTML，用 HTML 解析器会把 `epub:type` 之类的
             * 带冒号属性名吃掉，而 `epub:type="footnote"` 正是内容元素的主要判据之一。 */
            val doc = Jsoup.parse(html, "", Parser.xmlParser())
            EpubFootnote.collectTexts(doc)
        }.getOrNull()
        return texts ?: emptyMap()
    }

    private companion object {
        /** 文件名里出现这些词就算「脚注文件」（小写比较） */
        val FOOTNOTE_FILE_HINTS = listOf("note", "foot", "fn", "comment", "注释", "注解")
    }
}
