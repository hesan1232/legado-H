package io.legado.app.model.localBook

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import android.text.TextUtils
import io.legado.app.BuildConfig
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.FqProbe
import io.legado.app.help.config.AppConfig
import io.legado.app.model.localBook.epubcss.EpubConservation
import io.legado.app.model.localBook.epubcss.EpubChapterBackground
import io.legado.app.model.localBook.epubcss.EpubCss
import io.legado.app.model.localBook.epubcss.EpubFootnote
import io.legado.app.model.localBook.epubcss.EpubGalleryParser
import io.legado.app.model.localBook.epubcss.EpubLayoutSource
import io.legado.app.model.localBook.epubcss.EpubMediaParser
import io.legado.app.model.localBook.epubcss.EpubParaAlign
import io.legado.app.model.localBook.epubcss.EpubParagraph
import io.legado.app.model.localBook.epubcss.EpubParagraphBuilder
import io.legado.app.model.localBook.epubcss.EpubPageBackground
import io.legado.app.model.localBook.epubcss.EpubPath
import io.legado.app.model.localBook.epubcss.EpubStyleComputer
import io.legado.app.model.localBook.epubcss.StructuredChapter
import io.legado.app.utils.FileUtils
import io.legado.app.utils.HtmlFormatter
import io.legado.app.utils.encodeURI
import io.legado.app.utils.isXml
import io.legado.app.utils.printOnDebug
import me.ag2s.epublib.domain.EpubBook
import me.ag2s.epublib.domain.Metadata
import me.ag2s.epublib.domain.Resource
import me.ag2s.epublib.domain.TOCReference
import me.ag2s.epublib.epub.EpubReader
import me.ag2s.epublib.util.zip.AndroidZipFile
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import org.jsoup.select.Elements
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.Charset

class EpubFile(var book: Book) {

    companion object : BaseLocalBookParse {
        /** 字体混淆声明（D-02）。zip 内路径是固定的，OCF 规范写死。 */
        private const val ENCRYPTION_XML = "META-INF/encryption.xml"

        private var eFile: EpubFile? = null

        /**
         * P2-5 对账预算（每进程 3 章）。
         *
         * 🔴 用 `AtomicInteger` 而不是 `var`：结构化生成可能被多个协程并发触发
         * （预读下一页 + 当前章同时开），`var--` 会丢更新，导致 debug 包天天超预算。
         */
        private val conservationBudget = java.util.concurrent.atomic.AtomicInteger(3)

        @Synchronized
        private fun getEFile(book: Book): EpubFile {
            if (eFile == null || eFile?.book?.bookUrl != book.bookUrl) {
                eFile = EpubFile(book)
                //对于Epub文件默认不启用替换
                //io.legado.app.data.entities.Book getUseReplaceRule
                return eFile!!
            }
            eFile?.book = book
            return eFile!!
        }

        @Synchronized
        override fun getChapterList(book: Book): ArrayList<BookChapter> {
            return getEFile(book).getChapterList()
        }

        @Synchronized
        override fun getContent(book: Book, chapter: BookChapter): String? {
            return getEFile(book).getContent(chapter)
        }

        @Synchronized
        override fun getImage(
            book: Book,
            href: String
        ): InputStream? {
            return getEFile(book).getImage(href)
        }

        @Synchronized
        override fun upBookInfo(book: Book) {
            return getEFile(book).upBookInfo()
        }

        /**
         * P4-11：读 zip 内任意资源的原始字节（音视频落地用）。
         *
         * 走 [getEFile] 而不是让调用方自己 new：`EpubFile` 实例缓存在这里，
         * 自己 new 会把整本 epub 重新解析一遍（几百毫秒），点一下播放卡一下。
         */
        @Synchronized
        fun readResource(book: Book, href: String): ByteArray? =
            getEFile(book).readResourceBytes(href)

        /**
         * 结构化章节入口（P2-3）。返回 null 表示「这本书/这一章拿不到结构」，
         * 调用方必须能降级回压平文本 —— 结构化是**可选增强**，不是新的必由之路。
         */
        @Synchronized
        fun getStructuredContent(
            book: Book,
            chapter: BookChapter,
            baseTextSizePx: Float,
            baseTextColor: Int,
            defaultIndentEm: Float,
            defaultAlign: EpubParaAlign,
            layoutSource: EpubLayoutSource
        ): StructuredChapter? {
            return runCatching {
                getEFile(book).buildStructuredContent(
                    chapter, baseTextSizePx, baseTextColor,
                    defaultIndentEm, defaultAlign, layoutSource
                )
            }.onFailure {
                AppLog.put("结构化章节解析失败，降级为压平文本\n${it.localizedMessage}", it)
            }.getOrNull()
        }

        fun clear() {
            eFile = null
        }
    }

    private var mCharset: Charset = Charset.defaultCharset()

    /**
     *持有引用，避免被回收
     */
    private var fileDescriptor: ParcelFileDescriptor? = null
    private var epubBook: EpubBook? = null
        get() {
            if (field == null || fileDescriptor == null) {
                field = readEpub()
            }
            return field
        }
    private var epubBookContents: List<Resource>? = null
        get() {
            if (field == null || fileDescriptor == null) {
                field = epubBook?.contents
            }
            return field
        }

    /** 本次会话里是否见过竖排声明（见 [EpubParagraphBuilder.verticalWriting]） */
    private var verticalWritingSeen = false

    /** 竖排提示是否已经给过（每本书只提示一次，翻章不再弹） */
    private var verticalHinted = false

    init {
        upBookCover(true)
    }

    /**
     * 重写epub文件解析代码，直接读出压缩包文件生成Resources给epublib，这样的好处是可以逐一修改某些文件的格式错误
     */
    private fun readEpub(): EpubBook? {
        return kotlin.runCatching {
            //ContentScheme拷贝到私有文件夹采用懒加载防止OOM
            //val zipFile = BookHelp.getEpubFile(book)
            BookHelp.getBookPFD(book)?.let {
                fileDescriptor = it
                val zipFile = AndroidZipFile(it, book.originName)
                EpubReader().readEpubLazy(zipFile, "utf-8")
            }


        }.onFailure {
            AppLog.put("读取Epub文件失败\n${it.localizedMessage}", it)
            it.printOnDebug()
        }.getOrThrow()
    }

    private fun getContent(chapter: BookChapter): String? {
        /*获取当前章节文本*/
        val contents = epubBookContents ?: return null
        val nextChapterFirstResourceHref = chapter.getVariable("nextUrl").substringBeforeLast("#")
        val currentChapterFirstResourceHref = chapter.url.substringBeforeLast("#")
        val isLastChapter = nextChapterFirstResourceHref.isBlank()
        val startFragmentId = chapter.startFragmentId
        val endFragmentId = chapter.endFragmentId
        val elements = Elements()
        var findChapterFirstSource = false
        val includeNextChapterResource = !endFragmentId.isNullOrBlank()
        /*一些书籍依靠href索引的resource会包含多个章节，需要依靠fragmentId来截取到当前章节的内容*/
        /*注:这里较大增加了内容加载的时间，所以首次获取内容后可存储到本地cache，减少重复加载*/
        for (res in contents) {
            if (!findChapterFirstSource) {
                if (currentChapterFirstResourceHref != res.href) continue
                findChapterFirstSource = true
                // 第一个xhtml文件
                elements.add(
                    getBody(res, startFragmentId, endFragmentId)
                )
                // 不是最后章节 且 已经遍历到下一章节的内容时停止
                if (!isLastChapter && res.href == nextChapterFirstResourceHref) break
                continue
            }
            if (nextChapterFirstResourceHref != res.href) {
                // 其余部分
                elements.add(getBody(res, null, null))
            } else {
                // 下一章节的第一个xhtml
                if (includeNextChapterResource) {
                    //有Fragment 则添加到上一章节
                    elements.add(getBody(res, null, endFragmentId))
                }
                break
            }
        }
        //title标签中的内容不需要显示在正文中，去除
        elements.select("title").remove()
        /* 🔴 内联样式表必须在压平前删掉：`formatKeepImg` 只去标签不去文本，
         * 漏了这一步 `<style>p{margin:0}</style>` 的 CSS 会变成正文里的一句话。
         * 保留到这一步才删，是因为 [getStructuredContent] 还要用它算样式。 */
        elements.select("style").remove()
        elements.select("[style*=display:none]").remove()
        /* P4-10：章尾脚注正文按多看语义不显示（正文只留 ♪ 标记，点开才弹）。
         * 压平路径必须与结构化路径（`EpubParagraphBuilder.build` 里的 stripContent）
         * 同步删，否则 P2-5 对账会把「压平多出一段注释」报成守恒破坏 —— 每天几百条假警报。 */
        elements.forEach { EpubFootnote.stripContent(it) }
        elements.select("img[src=\"cover.jpeg\"]").forEachIndexed { i, it ->
            if (i > 0) it.remove()
        }
        elements.select("img").forEach {
            if (it.attributesSize() <= 1) {
                return@forEach
            }
            val src = it.attr("src")
            it.clearAttributes()
            it.attr("src", src)
        }
        val tag = Book.rubyTag
        if (book.getDelTag(tag)) {
              // merge ruby node with adjacent textNodes to avoid unwanted whitespace
            elements.select("ruby").forEach { ruby ->
                ruby.select("rp, rt").remove()
                val textNode = TextNode(ruby.text())
                ruby.replaceWith(textNode)
                val prev = textNode.previousSibling()
                val next = textNode.nextSibling()
                when {
                    prev is TextNode && next is TextNode -> {
                        prev.text(prev.text() + textNode.text() + next.text())
                        textNode.remove()
                        next.remove()
                    }
                    prev is TextNode -> {
                        prev.text(prev.text() + textNode.text())
                        textNode.remove()
                    }
                    next is TextNode -> {
                        textNode.text(textNode.text() + next.text())
                        next.remove()
                    }
                }
            }
        }
        val html = elements.outerHtml()
        return HtmlFormatter.formatKeepImg(html)
    }

    /**
     * 这段 HTML 里有没有**能画出来**的图（P4-31）。
     *
     * 判据覆盖三种写法：`<svg>`（封面最常用）、`<img src>`、以及 xhtml 里的
     * `<image xlink:href>`（Jsoup 的 HTML 解析器会把它改名成 `img`，但属性名不变）。
     * 只用来决定「封面兜底要不要上场」，不参与正文解析，所以宁可宽松。
     */
    private fun hasRenderableImage(body: Element): Boolean {
        if (body.selectFirst("svg") != null) return true
        return body.select("img, image").any { el ->
            el.attr("src").isNotBlank() ||
                el.attr("xlink:href").isNotBlank() ||
                el.attr("href").isNotBlank()
        }
    }

    private fun getBody(res: Resource, startFragmentId: String?, endFragmentId: String?): Element {
        /**
         * <image width="1038" height="670" xlink:href="..."/>
         * ...titlepage.xhtml
         * 大多数epub文件的封面页都会带有cover，可以一定程度上解决封面读取问题
         *
         * 🔴 P4-31：**只在正文里真的没有图时才用它**。
         *
         * 这个兜底会把整个封面正文换成一句 `<img src="cover.jpeg"/>` —— 老版本
         * 解析器读不出 SVG 封面，只能靠「猜一个叫 cover.jpeg 的图」硬撑。
         * 但 P4-7 起 `<svg>` 是能读的（`svgImageHref` + `EpubImageKind.FULLSCREEN`），
         * 而这行兜底会**先**把真正文丢掉，于是：
         *
         * - 书里写的 `preserveAspectRatio="xMidYMid meet"`、viewBox（1000×1333）
         *   全都读不到，只剩一张没有尺寸声明的 `<img>`；
         * - `imageKind` 退化成 `PLAIN`、`widthPercent` 退化成 0
         *   ⇒ 排版走「自然尺寸、只缩不放」⇒ 封面按 1000×1333 原样贴在页顶，
         *   屏宽 1320 只占 76%，四周留一圈阅读背景色。
         *   真机反馈的「封面还是不全屏」就是这个，跟 `FULLSCREEN` 的算宽逻辑无关。
         * - `properties="duokan-page-fullscreen"` 也随之失传。
         *
         * 所以改成：**先按真实正文解析**，正文里一张图都没有（`<svg>` / `<img src>` /
         * `<image xlink:href>` 全无）才退回猜 `cover.jpeg`。正常制书工具产出的
         * 封面页都有图，兜底就再也不会误伤。
         */
        if (res.href.contains("titlepage.xhtml") || res.href.contains("cover")) {
            val probe = Jsoup.parse(String(res.data, mCharset)).body()
            if (!hasRenderableImage(probe)) {
                return Jsoup.parseBodyFragment("<img src=\"cover.jpeg\" />")
            }
        }

        // Jsoup可能会修复不规范的xhtml文件 解析处理后再获取
        var bodyElement = Jsoup.parse(String(res.data, mCharset)).body()
        /* P4-31：`<svg><image xlink:href="…"/></svg>` 在 HTML 解析器里会变成
         * `<img xlink:href="…">`（没有 `src`）。压平路径的 `HtmlFormatter.formatKeepImg`
         * 只认 `img[src]`，于是封面在「关掉按书籍样式排版」时会被整张丢掉（白页）。
         * 把 href 补成 src 两条路都能用：结构化侧仍优先走 `<svg>` 那份 FULLSCREEN 逻辑。
         *
         * 🔴 P4-47：**`<image>` 也要处理**。jsoup 的 HTML 解析器只在 "in body"
         * 上下文里把 `image` 改名成 `img`；`<svg>` 里的子节点走「foreign content」
         * 规则，标签名原样保留为 `image`。只 `select("img")` 时这种写法**一张图都补不到**，
         * 压平路径照样白页（真机《凡人修仙传》封面就是：只有「封面」两个字）。
         *
         * 对 `image` 不能只补 `src` 属性 —— `formatKeepImg` 的清洗正则只放行 `<img>`，
         * `<image>` 会被整块剥掉。所以直接把元素换成 `<img src>`，让下游两条路都认。 */
        bodyElement.select("img, image").forEach { img ->
            val href = img.attr("xlink:href")
                .ifBlank { img.attr("href") }
                .ifBlank { img.attr("src") }
            if (href.isBlank()) return@forEach
            if (img.normalName() == "image") {
                val replacement = Element("img").attr("src", href)
                // 尺寸声明（SVG 写法里常有）一并带过去，排版层量不到图时用它兜底
                listOf("width", "height", "alt", "class", "style").forEach { attr ->
                    img.attr(attr).takeIf { it.isNotBlank() }?.let { replacement.attr(attr, it) }
                }
                img.replaceWith(replacement)
            } else if (img.attr("src").isBlank()) {
                img.attr("src", href)
            }
        }
        bodyElement.children().run {
            select("script").remove()
            /*
             * 🔴 `<style>` 不能在这里删。
             *
             * 这里以前是 `select("script, style").remove()`。删掉的理由是 `formatKeepImg`
             * 只删标签、**保留标签内的文本**，于是 `<style>p{margin:0}</style>` 会让
             * `p{margin:0}` 变成正文里的一句话。
             *
             * 但 P2-3 的结构化通道需要这些内联样式表才能算 CSS。正确做法是：
             * 正文压平路径（[getContent]）在使用前统一删一次，结构化路径原样保留。
             * 两条路都在自己的出口处保证「CSS 文本不进正文」。
             */
        }
        // 获取body对应的文本
        var bodyString = bodyElement.outerHtml()
        val originBodyString = bodyString
        /**
         * 某些xhtml文件 章节标题和内容不在一个节点或者不是兄弟节点
         * <div>
         *    <a class="mulu1>目录1</a>
         * </div>
         * <p>....</p>
         * <div>
         *    <a class="mulu2>目录2</a>
         * </div>
         * <p>....</p>
         * 先找到FragmentId对应的Element 然后直接截取之间的html
         */
        if (!startFragmentId.isNullOrBlank()) {
            bodyElement.getElementById(startFragmentId)?.outerHtml()?.let {
                val tagStart = it.substringBefore("\n")
                bodyString = tagStart + bodyString.substringAfter(tagStart)
            }
        }
        if (!endFragmentId.isNullOrBlank() && endFragmentId != startFragmentId) {
            bodyElement.getElementById(endFragmentId)?.outerHtml()?.let {
                val tagStart = it.substringBefore("\n")
                bodyString = bodyString.substringBefore(tagStart)
            }
        }
        //截取过再重新解析
        if (bodyString != originBodyString) {
            bodyElement = Jsoup.parse(bodyString).body()
        }
        /*选择去除正文中的H标签，部分书籍标题与阅读标题重复待优化*/
        val tag = Book.hTag
        if (book.getDelTag(tag)) {
            bodyElement.run {
                select("h1, h2, h3, h4, h5, h6").remove()
                //getElementsMatchingOwnText(chapter.title)?.remove()
            }
        }
        /* P4-47：兜底把还剩下的 `<image>` 改名为 `<img>`。
         *
         * 🔴 旧写法 `attr("src", attr("xlink:href"))` 在 jsoup 把 `xlink:` 前缀折叠成
         * `href` 的版本上取到**空串** ⇒ `src=""` ⇒ 下面那条绝对化把空串 resolve 成
         * **本节自己的 xhtml 路径** ⇒ `BitmapFactory` 解不开 ⇒ 真机上就是一个
         * 感叹号占位图（用户报的「封面只有占位图 + 链接文字」）。空串必须当"没有"。 */
        bodyElement.select("image").forEach {
            it.tagName("img", Parser.NamespaceHtml)
            val href = it.attr("xlink:href").ifBlank { it.attr("href") }
            if (href.isNotBlank()) it.attr("src", href)
        }
        bodyElement.select("img").forEach {
            val src = it.attr("src").trim()
            /* P4-47：**没有地址的 `<img>` 直接删掉**。留着它会被绝对化成一个
             * 指向本书 xhtml 的 `src`（`URI(href).resolve("")` 就是 href 自己），
             * 绘制层解码失败后画一个感叹号占位图 —— 比不画更让人费解。 */
            if (src.isEmpty()) {
                it.remove()
                return@forEach
            }
            val encodedSrc = src.encodeURI()
            val href = res.href.encodeURI()
            val resolvedHref = URLDecoder.decode(URI(href).resolve(encodedSrc).toString(), "UTF-8")
            it.attr("src", resolvedHref)
        }
        return bodyElement
    }

    /**
     * 结构化章节（P2-3）：**在压平之前分叉**，产出 [EpubParagraph] 列表。
     *
     * 与 [getContent] 的关系：
     * - 共享同一套「按 fragmentId 截取 + 跨 resource 拼接」的定位逻辑（章节边界只能有一份实现）；
     * - 差别只在出口：前者 `formatKeepImg` 把结构压成一串文本，这里把 DOM 交给
     *   [EpubParagraphBuilder] 变成带样式的段落；
     * - **两者字符必须一致**（P0-4）：段落文本拼接 == 压平文本的数字。所以本方法不做
     *   任何 `trim`/补字，缩进与项目符号由排版层负责。
     *
     * @param defaultAlign 作者没写 `text-align` 时的对齐（阅读器「两端对齐」开关）
     * @param defaultIndentEm 作者没写 `text-indent` 时的缩进（阅读器缩进设置）
     * @param layoutSource 三态样式来源（P2-6）；[EpubLayoutSource.SETTINGS] 会覆盖作者值
     */
    private fun buildStructuredContent(
        chapter: BookChapter,
        baseTextSizePx: Float,
        baseTextColor: Int,
        defaultIndentEm: Float,
        defaultAlign: EpubParaAlign,
        layoutSource: EpubLayoutSource
    ): StructuredChapter? {
        val contents = epubBookContents ?: return null
        val nextChapterFirstResourceHref = chapter.getVariable("nextUrl").substringBeforeLast("#")
        val currentChapterFirstResourceHref = chapter.url.substringBeforeLast("#")
        val isLastChapter = nextChapterFirstResourceHref.isBlank()
        val startFragmentId = chapter.startFragmentId
        val endFragmentId = chapter.endFragmentId
        val includeNextChapterResource = !endFragmentId.isNullOrBlank()

        val result = ArrayList<EpubParagraph>()
        /* 章节级页面背景取**第一个 resource** 的 `<body>` 计算样式，作为「默认背景」。
         *
         * P4-30：但这个默认值**不能代表整章**。目录项只标了部分文件时，中间那些
         * 不在目录里的文件会被并进前一章，各自带着完全不同的 `<body>` 背景 ——
         * 《诡秘之主》「制作说明」章 = `illustration.xhtml`（`.box-bg` 白底）+
         * `introduction.xhtml`（`bgcolor="#CC9966"` 土黄底，「蒸汽与机械的浪潮中」）。
         * 只留第一个 ⇒ 白底占位 ⇒ 简介页土黄丢失，真机整页纯白。
         *
         * 所以额外把「每个文件的起始段落下标 + 它自己的背景」记进 [backgrounds]，
         * 绘制时按当前页首段的段号取。 */
        var pageBackground: EpubPageBackground? = null
        val backgrounds = ArrayList<EpubChapterBackground>()
        /** 上一个文件的背景，用于判断「背景真的变了」才分页（P4-30） */
        var lastBackground: EpubPageBackground? = null
        var findChapterFirstSource = false
        var stop = false
        for (res in contents) {
            if (stop) break
            var body: Element? = null
            if (!findChapterFirstSource) {
                if (currentChapterFirstResourceHref != res.href) continue
                findChapterFirstSource = true
                body = getBody(res, startFragmentId, endFragmentId)
                if (!isLastChapter && res.href == nextChapterFirstResourceHref) stop = true
            } else if (nextChapterFirstResourceHref != res.href) {
                body = getBody(res, null, null)
            } else {
                // 下一章的第一个 resource：只有「本章靠 fragment 结束」时才把它的前半段算进来
                if (includeNextChapterResource) body = getBody(res, null, endFragmentId)
                stop = true
            }
            body ?: continue
            /* P2-5 对账：只在 DEBUG、且本进程预算未用完时做。
             * 压平一遍是 O(章长) 的额外开销，release 版必须为零；默认 3 章 ——
             * 够在真机上抽到问题，又不会把首排拖慢到用户能感知。 */
            val flatHtml = if (BuildConfig.DEBUG && conservationBudget.getAndDecrement() > 0) {
                runCatching {
                    val clone = body.clone()
                    // 必须与压平路径（[getContent]）和结构化路径（[buildParagraphs]）
                    // 删掉同样的东西，否则对账报的全是假差异：
                    // - `formatKeepImg` 只去标签不去文本 ⇒ `<style>`/`<script>`/`<title>`
                    //   的内容会算成「正文」，而结构化侧根本不收它们；
                    // - 开了「删除注音」时两侧都去 `<rt>/<rp>`，克隆里不做这步，
                    //   注音字符会全部算成结构化侧「吞字」。
                    clone.select("style, script, title").remove()
                    // P4-10：结构化侧会摘掉章尾脚注正文（见 EpubFootnote.stripContent），
                    // 对账克隆也必须同样摘，否则每条脚注都被算成「压平多字」。
                    EpubFootnote.stripContent(clone)
                    /* P4-11：图集与音视频在结构化侧被收成**文本为空**的块
                     * （图题/图注/链接文字搬进了 EpubGallery / EpubMedia），
                     * 压平侧却会把它们当正文 ⇒ 不摘就是每条图题都算「结构化丢字」。 */
                    EpubGalleryParser.strip(clone)
                    EpubMediaParser.strip(clone)
                    if (book.getDelTag(Book.rubyTag)) {
                        clone.select("ruby").forEach { it.select("rp, rt").remove() }
                    }
                    HtmlFormatter.formatKeepImg(clone.outerHtml())
                }.getOrNull()
            } else {
                null
            }
            val paragraphs = buildParagraphs(
                body, res.href, baseTextSizePx, baseTextColor,
                defaultIndentEm, defaultAlign, layoutSource
            )
            if (flatHtml != null) verifyConservation(chapter, flatHtml, paragraphs.paragraphs, res.href)
            if (pageBackground == null) pageBackground = paragraphs.pageBackground
            /* P4-30：背景**变了**才记区间并强制分页。
             * - 变了（`.box-bg` 白底 → `bgcolor` 土黄）= 两个不同的版面。EPUB 里它们是
             *   两个独立文档，源生阅读器一定另起一页；不在这里断开，土黄会从**半页**
             *   开始 —— 上半页白底、下半页土黄，比没有背景更难看。
             * - 没变（长章被切分成多个文件）= 同一版面续排，**不能**分页，
             *   否则凭空多出几页空白。
             * 区间起点取加入之前的 `result.size`，就是这个文件的首段下标。 */
            val fileBg = paragraphs.pageBackground
            val bgChanged = fileBg != null && fileBg != lastBackground
            if (bgChanged) backgrounds += EpubChapterBackground(result.size, fileBg!!)
            lastBackground = fileBg
            val startIndex = result.size
            result += paragraphs.paragraphs
            if (bgChanged && startIndex > 0 && startIndex < result.size) {
                val first = result[startIndex]
                result[startIndex] = first.copy(
                    pageBreak = first.pageBreak or EpubParagraph.BREAK_BEFORE
                )
            }
        }
        hintVerticalWritingOnce()
        /* 🔴 不能 `ifEmpty { null }`：空章 + 有底图是合法章节（道诡异仙「第壹卷」整页
         * 就一张底图，正文是 `display:none` 的隐藏标题）。返回 null 会让上层降级走
         * 压平路径 —— 背景丢了，还会插一行阅读器标题压在底图上。 */
        return StructuredChapter(result, pageBackground, backgrounds)
    }

    /**
     * 竖排降级提示（每本书一次）。
     *
     * 竖排（`writing-mode: vertical-rl`）的排版器没有实现，当前只能横排显示 ——
     * 这是**已知降级**，不提示的话用户会以为是渲染坏了（字序/换行全和纸书不一样）。
     * 走 `AppLog.put(toast = true)`：既弹一次 toast，也留一条日志供排查。
     */
    private fun hintVerticalWritingOnce() {
        if (!verticalWritingSeen || verticalHinted) return
        verticalHinted = true
        AppLog.put("《${book.name}》是竖排书，当前按横排显示", toast = true)
    }

    /**
     * P2-5：结构化段落与压平文本的字符对账，结果进日志。
     *
     * 不做任何「自动修正」—— 守恒被破坏时正确做法是**修 builder**，
     * 而不是在这里把字补回去（补回去会让两套文本永久不一致，且掩盖真 bug）。
     */
    private fun verifyConservation(
        chapter: BookChapter,
        flatHtml: String,
        paragraphs: List<EpubParagraph>,
        href: String
    ) {
        val report = runCatching { EpubConservation.compare(paragraphs, flatHtml) }.getOrNull()
            ?: return
        when (report.level) {
            EpubConservation.Level.BROKEN -> AppLog.put(
                "P2-5 守恒破坏《${chapter.title}》$href ${report.summary()}\n${report.firstDiff}"
            )
            // 段数变少有良性来源（`<p>` 内裸换行），文案要说清楚，免得被当成丢字去查
            EpubConservation.Level.NOTICE -> AppLog.put(
                "P2-5 段数减少《${chapter.title}》$href ${report.summary()}（字符一致，非丢字）"
            )
            /* OK 只是心跳：**必须走 putDebug**。曾经用 `AppLog.put`（Level.OK 也进错误列表），
             * 每章一条会把真正的 BROKEN 挤出日志页 —— 而那才是唯一需要人看的信号。 */
            EpubConservation.Level.OK -> AppLog.putDebug(
                "P2-5 守恒 ${report.summary()}《${chapter.title}》$href"
            )
        }
    }

    /**
     * 单个 body 的 DOM → 段落。
     *
     * 🔴 这里**刻意不复用** [getContent] 的清理步骤：
     * - 不删 `[style*=display:none]` —— 那个选择器靠字符串匹配，`style="display:noneX"`
     *   之类会误伤；结构化路径由 builder 按**计算样式**判 `display:none`，更准；
     * - 不清 img 属性 —— 清洗会把 `class` 一起抹掉，而 `class` 正是 P2-7 多看类名映射
     *   与「结构化是否真的生效」的唯一凭据。
     */
    private fun buildParagraphs(
        body: Element,
        baseHref: String,
        baseTextSizePx: Float,
        baseTextColor: Int,
        defaultIndentEm: Float,
        defaultAlign: EpubParaAlign,
        layoutSource: EpubLayoutSource
    ): StructuredChapter {
        body.select("script, title").remove()
        val rubyTag = Book.rubyTag
        if (book.getDelTag(rubyTag)) {
            // 结构化下只去注音文本，保留 <ruby> 元素（P3 要用它的 base 文本做注音排版）
            body.select("ruby").forEach { it.select("rp, rt").remove() }
        }
        val computer = EpubStyleComputer(
            baseTextSizePx = baseTextSizePx,
            baseTextColor = baseTextColor,
            loadCss = ::loadCssResource,
            loadParsedCss = ::loadParsedCss
        )
        val builder = EpubParagraphBuilder(
            baseTextSizePx = baseTextSizePx,
            baseTextColor = baseTextColor,
            defaultIndentEm = defaultIndentEm,
            defaultAlign = defaultAlign,
            layoutSource = layoutSource,
            /* P4-7b：内嵌字体。表来自本章引用的样式表里的 `@font-face`；
             * 落地器把 zip 里的 ttf 解到缓存目录（幂等，已有文件直接返回路径）。
             * 拿不到就返回 null ⇒ 那一段用系统字体，与改造前一致。 */
            fontFaces = computer.collectFontFaces(body, baseHref),
            fontLoader = { href -> EpubFontStore.materialize(this, href) },
            /* D-08：跨文件脚注（`notes.xhtml#n1`）。按需读目标文件，不预扫全书 ——
             * 真书里脚注文件就 1~2 个，冷启动多做几百次解压不值得。 */
            resourceLoader = { path -> loadTextResource(path) }
        )
        val paragraphs = builder.build(body, computer, baseHref)
        if (builder.verticalWriting) verticalWritingSeen = true
        // P4-7c：页面背景与段落平级带出（空章也必须有，见 [EpubParagraphBuilder.pageBackground]）
        return StructuredChapter(paragraphs, builder.pageBackground)
    }

    /** 样式表缓存：一章里多本 css 会被多个元素重复命中，不缓存等于反复解压 zip */
    private val cssResourceCache = HashMap<String, String>()

    /**
     * xhtml 文本缓存（D-08 跨文件脚注用）。
     *
     * 键是**zip 内绝对路径**，值是解码后的文本。上限靠 [loadTextResource] 里的清理：
     * 一本书的脚注文件通常只有 1~2 个，但坏书可能被引用几百个不同文件 —— 无上限就是泄漏。
     */
    private val textResourceCache = HashMap<String, String>()

    private fun loadTextResource(path: String): String? {
        textResourceCache[path]?.let { return it }
        val text = runCatching {
            val decoded = URLDecoder.decode(path.substringBefore('#'), "UTF-8")
            epubBook?.resources?.getByHref(decoded)?.let { String(it.data, mCharset) }
        }.getOrNull() ?: return null
        if (textResourceCache.size >= 4) textResourceCache.clear()
        textResourceCache[path] = text
        return text
    }

    /**
     * **解析后**的规则缓存（按 zip 内路径）。
     *
     * 只有原文缓存（[cssResourceCache]）省的是解压与解码，`EpubCss.parseRules` 每章仍要
     * 重跑一遍正则与括号扫描 —— 一本 500 章的 epubs 就是 500 次同样的解析。
     * 放在实例上而不是全局：`getEFile` 换书时整个实例重建，缓存随之失效，
     * 不会出现「A 书的 style.css 命中 B 书」。
     *
     * 🔴 缓存的是 `order` 尚未重排的原始规则；`collectRules` 末尾会用
     * `copy(order = index)` 生成新表，所以复用不会被上一次的层叠顺序污染。
     */
    private val cssRulesCache = HashMap<String, List<EpubCss.Rule>>()

    private fun loadCssResource(baseHref: String, href: String): String {
        val path = EpubPath.resolve(baseHref, href.substringBefore('#').trim())
        cssResourceCache[path]?.let { return it }
        val css = runCatching {
            epubBook?.resources?.getByHref(path)?.let { String(it.data, mCharset) } ?: ""
        }.getOrDefault("")
        cssResourceCache[path] = css
        return css
    }

    private fun loadParsedCss(baseHref: String, href: String): List<EpubCss.Rule> {
        val path = EpubPath.resolve(baseHref, href.substringBefore('#').trim())
        cssRulesCache[path]?.let { return it }
        val rules = EpubCss.parseRules(loadCssResource(baseHref, href))
        if (rules.isNotEmpty()) cssRulesCache[path] = rules
        return rules
    }

    private fun getImage(href: String): InputStream? {
        if (href == "cover.jpeg") return epubBook?.coverImage?.inputStream
        val abHref = URLDecoder.decode(href, "UTF-8")
        /* 精确匹配优先：原样一次 + 解码后一次（有的书 href 里带 `%20`，有的带真空格）。 */
        epubBook?.resources?.getByHref(abHref)?.inputStream?.let { return it }
        if (abHref != href) epubBook?.resources?.getByHref(href)?.inputStream?.let { return it }
        /* P4-47：**按文件名兜底**。
         *
         * `Resources.getByHref` 在这里是纯 HashMap 精确匹配（本仓库 `Resources.java`
         * 去掉了上游的 `ResourceUtil.normalize`），所以只要路径不一样就是一个感叹号
         * 占位图 —— 而真书里路径写法五花八门：`Images/x.jpg` 与 `OEBPS/Images/x.jpg`
         * 混用、大小写不一致、制书工具把目录名改了却忘了改引用、导入工具重打包后
         * 多一层目录。用户报的《凡人修仙传》封面只有占位图就是这一类。
         *
         * 判据只认**文件名完全相同**（忽略大小写），不做模糊匹配 —— 一本几十兆的
         * 插图本里 `1.jpg`/`2.jpg` 这种短名极多，模糊匹配会把图配错。 */
        val fileName = abHref.trimStart('/').substringAfterLast('/')
        if (fileName.isNotEmpty()) {
            val hit = runCatching {
                epubBook?.resources?.all?.firstOrNull {
                    it.href.trimStart('/').substringAfterLast('/')
                        .equals(fileName, ignoreCase = true)
                }
            }.getOrNull()
            hit?.let {
                FqProbe.log("图片按名兜底 src=$href → ${it.href}")
                return it.inputStream
            }
        }
        /* 封面章节的图实在取不到时，退回 epub 自己声明的封面（OPF `meta name="cover"`）。
         * 只对「名字里带 cover」的引用生效 —— 正文插图不该被顶成封面。 */
        if (fileName.contains("cover", ignoreCase = true)) {
            epubBook?.coverImage?.inputStream?.let {
                FqProbe.log("图片封面兜底 src=$href")
                return it
            }
        }
        FqProbe.log("图片未命中 src=$href")
        return null
    }

    /**
     * 读 zip 内任意资源的原始字节（P4-7b：内嵌字体解压用）。
     *
     * 与 [getImage] 同一条寻址路径，但不做 `cover.jpeg` 特判 —— 字体不可能是封面。
     */
    fun readResourceBytes(href: String): ByteArray? = runCatching {
        val path = URLDecoder.decode(href.substringBefore('#'), "UTF-8")
        epubBook?.resources?.getByHref(path)?.data
    }.getOrNull()

    /**
     * 字体混淆表（D-02）：zip 内路径 → 算法 URI。
     *
     * `META-INF/encryption.xml` 在 epublib 的 `Resources` 里也有（它是 zip 全量条目，
     * 不只 manifest 里声明的那些），所以直接按路径取，不用再开一次 zip。
     * 空表 = 这本书没有混淆字体（绝大多数网文书）。
     */
    private val fontEncryption: Map<String, String> by lazy {
        runCatching {
            val xml = epubBook?.resources?.getByHref(ENCRYPTION_XML)?.data
                ?: return@runCatching emptyMap()
            EpubFontObfuscation.parseEncryptionXml(String(xml, Charsets.UTF_8))
        }.getOrDefault(emptyMap())
    }

    /**
     * 解混淆用的 UID 候选（D-02）。
     *
     * 取 OPF 的 `unique-identifier` 指向的那一个（epublib 已按 `bookId` 标记挑好），
     * 再展开成 [EpubFontObfuscation.uidCandidates] 的几种写法。
     * 拿不到 identifier 时返回空表 —— 那样 [readFontBytes] 会原样返回字节。
     */
    private val obfuscationUid: List<String> by lazy {
        runCatching {
            val metadata = epubBook?.metadata ?: return@runCatching emptyList()
            val ident = me.ag2s.epublib.domain.Identifier.getBookIdIdentifier(metadata.identifiers)
                ?: metadata.identifiers.firstOrNull()
            EpubFontObfuscation.uidCandidates(ident?.value ?: "")
        }.getOrDefault(emptyList())
    }

    /**
     * 读内嵌字体字节，**按需解混淆**（D-02）。
     *
     * 只有 `encryption.xml` 里声明了 IDPF/Adobe 混淆的路径才会走解密；
     * 解不开（算法不认识 / 密钥不对）时返回原始字节 —— 让 `createFromFile` 自己去失败，
     * 比返回 null 更好定位（原字节至少可能是没混淆的字体）。
     */
    fun readFontBytes(href: String): ByteArray? {
        val raw = readResourceBytes(href) ?: return null
        val algorithm = fontEncryption[EpubFontObfuscation.normalize(href)] ?: return raw
        return EpubFontObfuscation.deobfuscate(raw, algorithm, obfuscationUid) ?: raw
    }

    private fun upBookCover(fastCheck: Boolean = false) {
        try {
            epubBook?.let {
                if (book.coverUrl.isNullOrEmpty()) {
                    book.coverUrl = LocalBook.getCoverPath(book)
                }
                if (fastCheck && File(book.coverUrl!!).exists()) {
                    return
                }
                /*部分书籍DRM处理后，封面获取异常，待优化*/
                it.coverImage?.inputStream?.use { input ->
                    val cover = BitmapFactory.decodeStream(input)
                    val out = FileOutputStream(FileUtils.createFileIfNotExist(book.coverUrl!!))
                    cover.compress(Bitmap.CompressFormat.JPEG, 90, out)
                    out.flush()
                    out.close()
                } ?: AppLog.putDebug("Epub: 封面获取为空. path: ${book.bookUrl}")
            }
        } catch (e: Exception) {
            AppLog.put("加载书籍封面失败\n${e.localizedMessage}", e)
            e.printOnDebug()
        }
    }

    private fun upBookInfo() {
        if (epubBook == null) {
            eFile = null
            book.intro = "书籍导入异常"
        } else {
            upBookCover()
            val metadata = epubBook!!.metadata
            book.name = metadata.firstTitle
            if (book.name.isEmpty()) {
                book.name = book.originName.replace(".epub", "")
            }

            val author = resolveAuthor(metadata)
            if (author.isNotEmpty()) {
                book.author = author
            }
            if (metadata.descriptions.isNotEmpty()) {
                val desc = metadata.descriptions[0]
                book.intro = if (desc.isXml()) {
                    Jsoup.parse(metadata.descriptions[0]).text()
                } else {
                    desc
                }
            }
        }
    }

    /**
     * 作者解析：OPF 元数据优先，元数据完全没作者时读前几页正文兜底。
     *
     * 多看/自制书经常整份 `metadata` 里连一个 `dc:creator` 都没有（道诡异仙就是），
     * 作者只写在版权页正文（`<p>狐尾的笔·著</p>`），以前这种书在书架上只剩书名。
     *
     * 返回空串表示两路都没找到 —— 由调用方保留文件名分析出来的作者。
     */
    private fun resolveAuthor(metadata: Metadata): String {
        val candidates = ArrayList<String?>(8)
        metadata.authors.forEach { candidates.add(it.toString()) }
        metadata.contributors.forEach { candidates.add(it.toString()) }
        candidates.add(metadata.getMetaAttribute("author"))
        for ((qName, value) in metadata.otherProperties) {
            if (qName.toString().contains("creator", true)) candidates.add(value)
        }
        BookAuthorScan.pickAuthor(candidates, book.name)?.let { return it }
        return BookAuthorScan.fromLines(probeFrontLines(), book.name) ?: ""
    }

    /**
     * 书的前几页拆成行，供作者兜底扫描。
     *
     * 版权页/扉页通常在 spine 第 2~3 项，取 6 项足够；单页文本超 400KB 直接跳过，
     * 避免为了一个作者名去解压几十兆的图册页。
     */
    private fun probeFrontLines(limit: Int = 6): List<String> {
        val eBook = epubBook ?: return emptyList()
        val lines = ArrayList<String>(64)
        for (ref in eBook.spine.spineReferences.take(limit)) {
            val resource = ref.resource ?: continue
            val html = runCatching { String(resource.data, mCharset) }.getOrNull() ?: continue
            lines.addAll(BookAuthorScan.linesFromHtml(html, maxLines = 40))
            if (lines.size >= 80) break
        }
        return lines
    }

    private fun getChapterList(): ArrayList<BookChapter> {
        val chapterList = ArrayList<BookChapter>()
        epubBook?.let { eBook ->
            val refs = eBook.tableOfContents.tocReferences
            if (refs == null || refs.isEmpty()) {
                AppLog.putDebug("Epub: NCX file parse error, check the file: ${book.bookUrl}")
                val spineReferences = eBook.spine.spineReferences
                var i = 0
                val size = spineReferences.size
                while (i < size) {
                    val resource = spineReferences[i].resource
                    var title = resource.title
                    if (TextUtils.isEmpty(title)) {
                        try {
                            val doc =
                                Jsoup.parse(String(resource.data, mCharset))
                            val elements = doc.getElementsByTag("title")
                            if (elements.isNotEmpty()) {
                                title = elements[0].text()
                            }
                        } catch (e: IOException) {
                            e.printStackTrace()
                        }
                    }
                    val chapter = BookChapter()
                    chapter.index = i
                    chapter.bookUrl = book.bookUrl
                    chapter.url = resource.href
                    if (i == 0 && title.isEmpty()) {
                        chapter.title = "封面"
                    } else {
                        chapter.title = title
                    }
                    chapterList.lastOrNull()?.putVariable("nextUrl", chapter.url)
                    chapterList.add(chapter)
                    i++
                }
            } else {
                parseFirstPage(chapterList, refs)
                parseMenu(chapterList, refs, 0)
                for (i in chapterList.indices) {
                    chapterList[i].index = i
                }
            }
        }
        getWordCount(chapterList, book)
        return chapterList
    }

    /*获取书籍起始页内容。部分书籍第一章之前存在封面，引言，扉页等内容*/
    /*tile获取不同书籍风格杂乱，格式化处理待优化*/
    private var durIndex = 0
    private fun parseFirstPage(
        chapterList: ArrayList<BookChapter>,
        refs: List<TOCReference>?
    ) {
        val contents = epubBook?.contents
        if (epubBook == null || contents == null || refs == null) return
        val firstRef = refs.firstOrNull { it.resource != null } ?: return
        var i = 0
        durIndex = 0
        while (i < contents.size) {
            val content = contents[i]
            if (!content.mediaType.toString().contains("htm")) {
                i++
                continue
            }
            /**
             * 检索到第一章href停止
             * completeHref可能有fragment(#id) 必须去除
             * fix https://github.com/gedoor/legado/issues/1932
             */
            if (firstRef.completeHref.substringBeforeLast("#") == content.href) break
            val chapter = BookChapter()
            var title = content.title
            if (TextUtils.isEmpty(title)) {
                val elements = Jsoup.parse(
                    String(epubBook!!.resources.getByHref(content.href).data, mCharset)
                ).getElementsByTag("title")
                title =
                    if (elements.isNotEmpty() && elements[0].text().isNotBlank())
                        elements[0].text()
                    else
                        "--卷首--"
            }
            chapter.bookUrl = book.bookUrl
            chapter.title = title
            chapter.url = content.href
            chapter.startFragmentId =
                if (content.href.substringAfter("#") == content.href) null
                else content.href.substringAfter("#")

            chapterList.lastOrNull()?.endFragmentId = chapter.startFragmentId
            chapterList.lastOrNull()?.putVariable("nextUrl", chapter.url)
            chapterList.add(chapter)
            durIndex++
            i++
        }
    }

    /**
     * 目录树 → 扁平章节列表（P3-0c 起保留层级）。
     *
     * EPUB 的 nav/ncx 是一棵树（卷 → 章 → 节），而 [BookChapter] 的模型是**一条扁平列表**
     * （正文要顺序翻页，不能真的嵌套）。所以层级只能作为**附加信息**带下来：
     * 用 `variable["tocLevel"]` 存深度，目录 UI 靠它缩进。
     *
     * 🔴 为什么不给 `BookChapter` 加一个 `level` 列：那需要 Room 迁移 + 老库升级路径，
     * 而 `variable` 是现成的 String→JSON 容器（`nextUrl` 已经存在里面），
     * 加一个键零成本、老数据缺这个键就是 0 级，天然向后兼容。
     *
     * 深度为 0 的章节**不写**这个键：绝大多数书只有一层目录，不该为它们多存一份 JSON。
     */
    private fun parseMenu(
        chapterList: ArrayList<BookChapter>,
        refs: List<TOCReference>?,
        level: Int
    ) {
        refs?.forEach { ref ->
            if (ref.resource != null) {
                val chapter = BookChapter()
                chapter.bookUrl = book.bookUrl
                chapter.title = ref.title
                chapter.url = ref.completeHref
                chapter.startFragmentId = ref.fragmentId
                if (level > 0) chapter.putVariable(BookChapter.TOC_LEVEL_KEY, level.toString())
                chapterList.lastOrNull()?.endFragmentId = chapter.startFragmentId
                chapterList.lastOrNull()?.putVariable("nextUrl", chapter.url)
                chapterList.add(chapter)
                durIndex++
            }
            if (ref.children != null && ref.children.isNotEmpty()) {
                chapterList.lastOrNull()?.isVolume = true
                parseMenu(chapterList, ref.children, level + 1)
            }
        }
    }


    protected fun finalize() {
        fileDescriptor?.close()
    }

    private fun getWordCount(list: ArrayList<BookChapter>, book: Book) {
        if (!AppConfig.tocCountWords) {
            return
        }
        val chapterList = appDb.bookChapterDao.getChapterList(book.bookUrl)
        if (chapterList.isNotEmpty()) {
            val map = chapterList.associateBy({ it.getFileName() }, { it.wordCount })
            for (bookChapter in list) {
                val wordCount = map[bookChapter.getFileName()]
                if (wordCount != null) {
                    bookChapter.wordCount = wordCount
                }
            }
        }
    }

}
