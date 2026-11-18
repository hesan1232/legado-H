package io.legado.app.ui.book.read.page.provider

import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.text.style.RelativeSizeSpan
import android.text.style.ReplacementSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.text.style.URLSpan
import io.legado.app.BuildConfig
import io.legado.app.constant.AppLog
import io.legado.app.constant.AppPattern
import io.legado.app.constant.PageAnim
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.help.book.BookContent
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.FqProbe
import io.legado.app.help.book.StructuredContentLoader
import io.legado.app.help.book.getBookSource
import io.legado.app.help.book.isEpub
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LayoutMode
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.model.ImageProvider
import io.legado.app.model.ReadBook
import io.legado.app.model.localBook.EpubFontStore
import io.legado.app.model.localBook.epubcss.EpubBox
import io.legado.app.model.localBook.epubcss.EpubBoxFrame
import io.legado.app.model.localBook.epubcss.EpubDuokanCompat
import io.legado.app.model.localBook.epubcss.EpubFloat
import io.legado.app.model.localBook.epubcss.EpubFloatFrame
import io.legado.app.model.localBook.epubcss.EpubFloatSide
import io.legado.app.model.localBook.epubcss.EpubFirstLineStyle
import io.legado.app.model.localBook.epubcss.EpubGallery
import io.legado.app.model.localBook.epubcss.EpubImageKind
import io.legado.app.model.localBook.epubcss.EpubChapterBackground
import io.legado.app.model.localBook.epubcss.EpubPageBackground
import io.legado.app.model.localBook.epubcss.EpubParaAlign
import io.legado.app.model.localBook.epubcss.EpubParaType
import io.legado.app.model.localBook.epubcss.EpubParagraph
import io.legado.app.model.localBook.epubcss.EpubRun
import io.legado.app.model.localBook.epubcss.EpubTextShadow
import io.legado.app.model.localBook.epubcss.EpubTableCell
import io.legado.app.model.localBook.epubcss.StructuredChapter
import io.legado.app.ui.book.read.page.entities.TextChapter
import io.legado.app.ui.book.read.page.entities.GalleryPage
import io.legado.app.ui.book.read.page.entities.TextLine
import io.legado.app.ui.book.read.page.entities.TextPage
import io.legado.app.ui.book.read.page.entities.column.ImageColumn
import io.legado.app.ui.book.read.page.entities.column.MediaColumn
import io.legado.app.ui.book.read.page.entities.column.RunStyle
import io.legado.app.ui.book.read.page.entities.column.TextColumn
import io.legado.app.utils.dpToPx
import io.legado.app.utils.fastSum
import io.legado.app.utils.getTextWidthsCompat
import io.legado.app.utils.splitNotBlank
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.LinkedList
import kotlin.math.roundToInt
import android.util.Size
import androidx.core.text.HtmlCompat
import io.legado.app.constant.AppPattern.noWordCountRegex
import io.legado.app.data.appDb
import io.legado.app.ui.book.read.page.entities.TextLine.Companion.atLeastApi28
import io.legado.app.ui.book.read.page.entities.column.TextHtmlColumn
import io.legado.app.ui.book.read.page.provider.ChapterProvider.reviewStr
import io.legado.app.ui.book.read.page.provider.ChapterProvider.srcReplaceStr
import io.legado.app.ui.book.read.page.provider.ChapterProvider.srcReplaceChar
import io.legado.app.ui.book.read.page.provider.ChapterProvider.srcReplacementChar
import io.legado.app.utils.StringUtils
import androidx.core.text.parseAsHtml
import androidx.core.util.component1
import androidx.core.util.component2
import io.legado.app.help.TextViewTagHandler
import io.legado.app.help.TextViewTagHandler.Companion.HR_PLACE_CHAR
import io.legado.app.help.TextViewTagHandler.Companion.HR_PLACE_STR
import io.legado.app.model.analyzeRule.AnalyzeUrl.Companion.paramPattern
import io.legado.app.ui.book.read.page.entities.column.BaseColumn
import io.legado.app.ui.book.read.page.entities.column.TextBaseColumn
import io.legado.app.ui.book.read.page.provider.ChapterProvider.reviewChar
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonObject

class TextChapterLayout(
    scope: CoroutineScope,
    private val textChapter: TextChapter,
    private val textPages: ArrayList<TextPage>,
    private val book: Book,
    private val bookContent: BookContent,
) {

    @Volatile
    private var listener: LayoutProgressListener? = textChapter

    /* 🔴 P4-44：几何量一律**取用时读**，不再在构造时快照。
     *
     * 快照的代价真机可见（《道诡异仙》制作说明页）：`TextChapterLayout` 在
     * 「视图还是小尺寸」的那一刻被创建（窗口从分屏/浮窗还原、折叠屏展开、
     * 沉浸模式切换、刘海填充开关改 `vwRoot` padding……），整章就按那个小高度
     * 分页 —— 页脚写着 `2/10`，而屏幕上只排到三分之一，卡片被拦腰截断，
     * 剩下的段落在**这一页之外**，看起来就是「下面不显示」。
     *
     * 尺寸变化本身会触发 `notifyViewSizeChange` → `UP_CONFIG` → `ReadBook`
     * 重载本章（旧 job 被取消），所以「中途读到新值」的窗口只存在于被取消的
     * 那次排版里，不会产出前后不一致的正式分页。
     * `doublePage`/字体度量等**非尺寸**量仍保持快照语义：同一章内不该前后变化。 */
    private val paddingLeft: Int get() = ChapterProvider.paddingLeft
    private val paddingRight: Int get() = ChapterProvider.paddingRight
    private val paddingTop: Int get() = ChapterProvider.paddingTop
    private val paddingBottom: Int get() = ChapterProvider.paddingBottom

    private val titlePaint = ChapterProvider.titlePaint
    private val titlePaintTextHeight = ChapterProvider.titlePaintTextHeight
    private val titlePaintFontMetrics = ChapterProvider.titlePaintFontMetrics

    private val contentPaint = ChapterProvider.contentPaint
    private val reviewCharWidth by lazy { contentPaint.measureText(srcReplaceStr) * 1.5556f }
    private val contentPaintTextHeight = ChapterProvider.contentPaintTextHeight
    private val contentPaintFontMetrics = ChapterProvider.contentPaintFontMetrics

    private val titleTopSpacing = ChapterProvider.titleTopSpacing
    private val titleBottomSpacing = ChapterProvider.titleBottomSpacing
    private val lineSpacingExtra = ChapterProvider.lineSpacingExtra
    private val paragraphSpacing = ChapterProvider.paragraphSpacing

    /** 见 [paddingLeft] 的注释（P4-44：尺寸量取用时读，不快照） */
    private val visibleHeight: Int get() = ChapterProvider.visibleHeight
    private val visibleWidth: Int get() = ChapterProvider.visibleWidth

    private val viewWidth: Int get() = ChapterProvider.viewWidth
    private val doublePage = ChapterProvider.doublePage
    private val indentCharWidth = ChapterProvider.indentCharWidth
    private val stringBuilder = StringBuilder()

    private val paragraphIndent = ReadBookConfig.paragraphIndent
    /** P2-6 三态：本实例创建时取一次，同一章内不会因用户中途改设置而前后不一致 */
    private val epubLayoutSource = ReadBookConfig.epubLayoutSource
    private val titleMode = ReadBookConfig.titleMode
    private val layoutMode = ReadBookConfig.layoutMode
    private val isMiddleTitle = ReadBookConfig.isMiddleTitle
    private val textFullJustify = ReadBookConfig.textFullJustify
    private val adaptSpecialStyle = AppConfig.adaptSpecialStyle
    private val pageAnim = book.getPageAnim()
    /** 滚动模式（D-06b 图集退化、滚动下的手势归属都用它） */
    private val isScrollMode = pageAnim == PageAnim.scrollPageAnim

    private var pendingTextPage = TextPage()

    /**
     * 当前生效的页面底色（P4-30b）。
     *
     * 结构化排版按**段落下标**推进它（[setTypeStructured]），每建一张新页就落到
     * `TextPage.chapterBackground` 上 —— 这样「一页用哪个底色」在排版期就定死了，
     * 绘制期不需要再猜段号（图片段不产生文本行，段号会比下标小，猜必错）。
     */
    private var layoutBackground: EpubPageBackground? = null

    private val bookChapter inline get() = textChapter.chapter
    private val displayTitle inline get() = textChapter.title
    private val chaptersSize inline get() = textChapter.chaptersSize

    private var durY = 0f
    private var absStartX = paddingLeft
    private var floatArray = FloatArray(128)

    private var isCompleted = false
    private val job: Coroutine<*>

    var exception: Throwable? = null

    var channel = Channel<TextPage>(Channel.UNLIMITED)


    init {
        job = Coroutine.async(
            scope,
            start = CoroutineStart.LAZY,
            executeContext = IO
        ) {
            launch {
                val bookSource = book.getBookSource() ?: return@launch
                BookHelp.saveImages(bookSource, book, bookChapter, bookContent.toString())
            }
            getTextChapter(book, bookChapter, displayTitle, bookContent)
        }.onError {
            exception = it
            onException(it)
        }.onCancel {
            channel.cancel()
        }.onFinally {
            isCompleted = true
        }
        job.start()
    }

    fun cancel() {
        job.cancel()
        listener = null
    }

    private fun onPageCompleted() {
        val textPage = pendingTextPage
        textPage.index = textPages.size
        textPage.chapterIndex = bookChapter.index
        textPage.chapterSize = chaptersSize
        textPage.title = displayTitle
        textPage.doublePage = doublePage
        textPage.paddingTop = paddingTop
        textPage.isCompleted = true
        textPage.textChapter = textChapter
        textPage.upLinesPosition()
        textPage.upRenderHeight()
        textPages.add(textPage)
        channel.trySend(textPage)
        try {
            listener?.onLayoutPageCompleted(textPages.lastIndex, textPage)
        } catch (e: Exception) {
            e.printStackTrace()
            AppLog.put("调用布局进度监听回调出错\n${e.localizedMessage}", e)
        }
    }

    private fun onCompleted() {
        channel.close()
        try {
            listener?.onLayoutCompleted()
        } catch (e: Exception) {
            e.printStackTrace()
            AppLog.put("调用布局进度监听回调出错\n${e.localizedMessage}", e)
        } finally {
            listener = null
        }
    }

    private fun onException(e: Throwable) {
        channel.close(e)
        if (e is CancellationException) {
            listener = null
            return
        }
        try {
            listener?.onLayoutException(e)
        } catch (e: Exception) {
            e.printStackTrace()
            AppLog.put("调用布局进度监听回调出错\n${e.localizedMessage}", e)
        } finally {
            listener = null
        }
    }

    /**
     * 取本章的结构化段落（P2-3 读侧）。
     *
     * 三道门都过了才返回非空，任一不过就返回 null 走压平路径：
     * 1. 上层已注入（[BookContent.structured]，留给预热场景）；
     * 2. 灰度开关 `ReadBookConfig.useStructuredEpub` 打开；
     * 3. 当前是精排模式 + **有结构化数据源**（EPUB 的 zip，或书源采到的 `.rh`）。
     *
     * 🔴 本方法会**阻塞 IO**（读缓存文件，未命中时还要解压 zip / 读 `.rh` 算一遍），
     * 只能从排版协程调用 —— [getTextChapter] 运行在 `executeContext = IO` 里。
     */
    private fun resolveStructuredParagraphs(
        content: BookContent,
        displayTitle: String
    ): StructuredChapter? {
        /* P4-2：这里**不再**删重复标题。删还是留由 [getTextChapter] 按
         * 「书里有没有自己的标题」决定 —— 保留原文才能用作者写的标题样式。 */
        content.structured?.let { return it }
        if (!ReadBookConfig.useStructuredEpub) return null
        if (layoutMode != LayoutMode.PRECISE) return null
        /* P3-0b：门禁从「必须是 EPUB」放宽成「有结构化数据源」。
         * 书源靠 `.rh` 旁路，没有就老实走压平 —— [StructuredContentLoader] 内部
         * 还会再判一次，这里提前短路只是省一次调用。 */
        if (!book.isEpub && !BookHelp.hasRawContent(book, bookChapter)) return null
        val paragraphs = StructuredContentLoader.load(
            book = book,
            chapter = bookChapter,
            baseTextSizePx = contentPaint.textSize,
            baseTextColor = ReadBookConfig.textColor,
            /* 阅读器缩进以全角空格个数表达（`　　` ⇒ 2em）。传给 builder 是为了
             * `SETTINGS` 态能覆盖书籍的 `text-indent` —— 三态的「跟设置」必须真的
             * 用用户设的缩进，而不是「作者没写才用」。 */
            defaultIndentEm = paragraphIndent.length.toFloat(),
            defaultAlign = if (textFullJustify) EpubParaAlign.JUSTIFY else EpubParaAlign.START,
            layoutSource = epubLayoutSource
        ) ?: return null
        return paragraphs
    }

    /**
     * P4-47：压平路径的「纯插图章」判据（封面 / 扉页 / 单图插页）。
     *
     * 压平后的 `contents` 是**保留 `<img>` 的 HTML 片段**（[HtmlFormatter.formatKeepImg]），
     * 所以「有没有字」要先去标签再看可见字符，不能直接判空串。
     *
     * 两条**同时**成立才算：
     * - 去掉标签后没有任何字母/数字（中文算字母）；
     * - 全章至少有一张 `<img>`。
     *
     * 第二条是刻意的：没有图又没字时保持老行为（插标题），否则封面解析失败的书
     * 会得到一整页纯空白 —— 那比多两个字更难理解「这里本来有什么」。
     */
    private fun isImageOnlyChapter(contents: List<String>): Boolean {
        if (contents.isEmpty()) return false
        var hasImage = false
        for (raw in contents) {
            if (raw.contains("<img", ignoreCase = true)) hasImage = true
            val text = raw.replace(htmlTagRegex, "")
            if (text.any { it.isLetterOrDigit() }) return false
        }
        return hasImage
    }

    /**
     * 书本正文自带标题吗？（P4-2 标题归属判据，P4-7 放宽）
     *
     * 三个判据，任一成立就算「书的标题作数」，阅读器不再插自己的标题：
     * 1. 第一个非图段是 `h1`..`h6` —— 这就是作者写的章节标题，直接听书的；
     * 2. 第一个非图段是普通块，但文本与章节名一致（[isSameTitle]，含后缀匹配）；
     * 3. 全章只有图片、没有任何文字 —— 封面页/纯插图页，插一行「Cover」只会破坏版面；
     * 4. 第一个非图段虽是普通块，但**长得就是个标题**（居中 + 字号不小于正文 + 短句）
     *    —— 凡人修仙传卷首就是 `div.vol-title{text-align:center;font-size:1.4em}`，
     *    这类 div 在 CSS 里承担 h1 的角色，`type == HEADING` 那条认不出来。
     *
     * 🔴 第 1 条是 P4-7 新加的，也是真机上「所有章节都插了章节名」的直接原因：
     * 多看制书的目录名几乎都带序号前缀（「第二章 番外：赵霜点」），而书内 `<h2>` 只写
     * 「番外：赵霜点」。旧判据把它当「名字不同」⇒ 插一份阅读器标题 ⇒ 章首标题出现两遍。
     * 只要第一段本身是标题元素，作者意图就没有歧义，不必再比名字。
     *
     * 注意这里**不删任何东西** —— 调用方拿到 true 时保留书里的标题、跳过阅读器标题；
     * 拿到 false 时仍走老的 `dropDuplicatedTitle`。
     */
    private fun structuredOwnsTitle(
        paragraphs: List<EpubParagraph>,
        displayTitle: String
    ): Boolean {
        // 纯插图章（封面 / 扉页）：没有正文可认领标题，**也不要插一行字进去**
        if (paragraphs.all { it.text.isBlank() }) return true
        /* P4-47：**首段就是整页图**时同样不插标题。
         *
         * 上一行只挡「全章一个字都没有」，可真实封面页常在图下面挂一行字
         * （《关注电报小说频道》这类推广链接、《XX 制作》署名），于是 `all{blank}`
         * 判 false，标题被插进图片上方 —— 真机《凡人修仙传》开卷第一页就是
         * 「封面」两个大字 + 一张封面图。
         *
         * 判据用 `imageKind.needsOwnPage`（FULLSCREEN/SINGLE/GALLERY_CELL）：
         * 那正是「这一页被这张图占掉」的语义，作者已经在 CSS 里声明了版面意图。
         * 普通插图（卷首页 `div.vol-div > img`）不算 —— 那种页面上下还有卷名文字。 */
        val firstPara = paragraphs.firstOrNull()
        if (firstPara?.type == EpubParaType.IMAGE &&
            firstPara.imageKind.needsOwnPage &&
            !firstPara.imageSrc.isNullOrBlank()
        ) {
            return true
        }
        val first = paragraphs.firstOrNull {
            it.type != EpubParaType.IMAGE && it.type != EpubParaType.HR
        } ?: return false
        if (first.type == EpubParaType.HEADING) return true
        if (first.type != EpubParaType.BODY) return false
        if (looksLikeTitle(first)) return true
        return isSameTitle(first.text, displayTitle)
    }

    /**
     * 「长得就是个标题」的首段（P4-10）。
     *
     * 制书工具产出的 EPUB 里，卷名/部名经常写在 `div` 而不是 `h1`..`h6` 上 ——
     * 凡人修仙传 `Section0002.xhtml` 就是
     * `<div class="vol-title">作品相关</div>`（`text-align:center; font-size:1.4em`），
     * 而这一章的目录名是 ncx 父节点的「第一卷 七玄门风云」。
     * 只看 `type == HEADING` 会判成「书里没有标题」⇒ 阅读器在图片之前插一行
     * 「第一卷 七玄门风云」—— 多看不插，因为书的版面本身已经是完整的卷首页。
     *
     * 判据三条**同时**成立（刻意收紧：只有第一章雇下的那一版 Mr 喊得住）：
     * - 居中（`center` 之外还有一种常见写法是 margin auto，但居中足够覆盖九成）；
     * - 字号不小于正文（标题 ≥ 1em）；
     * - 短句且不是以句号结尾（引文、题记通常很长或以标点收尾）。
     */
    private fun looksLikeTitle(para: EpubParagraph): Boolean {
        if (para.align != EpubParaAlign.CENTER) return false
        if (para.sizeScale < 1f) return false
        val text = para.text.trim()
        if (text.isEmpty() || text.length > 30) return false
        return text.last() !in "。，、；：？！.”\"」』"
    }

    /**
     * 去掉正文开头与章节标题重复的那一段。
     *
     * 🔴 为什么必须有：`Book.getDelTag(Book.hTag)` 的默认值是 false（`delTag` 初始 0），
     * 所以 EPUB 正文里的 `<h1>` **不会**被 `getBody` 删掉。压平路径靠
     * `ContentProcessor.getContent` 的 removeSameTitle 正则把它裁掉；结构化路径
     * 不经过 ContentProcessor —— 不在这里补一刀，真机上会看到标题画两遍
     * （一次是 `displayTitle`，一次是正文里的 h1 段）。
     *
     * 判据刻意收紧：只认「完全相同」或「差异部分全是标点/空白」。
     * 宁可偶尔留一个重复标题，也不能把正常的正文首段吃掉 ——
     * 「第一章」与正文首段「第一章的少年」只是前缀相同，不能算重复。
     */
    private fun dropDuplicatedTitle(
        paragraphs: List<EpubParagraph>,
        displayTitle: String
    ): List<EpubParagraph> = dropDuplicatedTitleWithIndex(paragraphs, displayTitle).first

    /**
     * [dropDuplicatedTitle] 的带下标版本（P4-30）。
     *
     * @return `first` = 删后的段落；`second` = 被删段落的下标（-1 = 没删）。
     *   需要这个下标来平移 [StructuredChapter.backgrounds] 的区间起点 ——
     *   删一段之后，后面所有区间的起始段号都要前移一位。
     */
    private fun dropDuplicatedTitleWithIndex(
        paragraphs: List<EpubParagraph>,
        displayTitle: String
    ): Pair<List<EpubParagraph>, Int> {
        if (paragraphs.isEmpty()) return paragraphs to -1
        val index = paragraphs.indexOfFirst {
            it.type != EpubParaType.IMAGE && it.type != EpubParaType.HR
        }
        if (index < 0) return paragraphs to -1
        val first = paragraphs[index]
        if (first.type != EpubParaType.HEADING && first.type != EpubParaType.BODY) {
            return paragraphs to -1
        }
        if (!isSameTitle(first.text, displayTitle)) return paragraphs to -1
        return ArrayList(paragraphs).apply { removeAt(index) } to index
    }

    /** 去空白后比较，并允许其一是一方的「前缀 + 纯标点后缀」 */
    private fun isSameTitle(first: String, title: String): Boolean {
        val f = first.filterNot { it.isWhitespace() }
        val t = title.filterNot { it.isWhitespace() }
        if (f.isEmpty() || t.isEmpty()) return false
        if (f == t) return true
        if (f.startsWith(t)) {
            val rest = f.substring(t.length)
            if (rest.all { !it.isLetterOrDigit() }) return true
        }
        if (t.startsWith(f) && f.length >= 2) {
            val rest = t.substring(f.length)
            if (rest.all { !it.isLetterOrDigit() }) return true
        }
        /* P4-7：**后缀**匹配 —— 目录名带章节序号/卷名前缀，书内标题只写后半截。
         *
         * 这是多看制书的标准写法，也是最容易漏的一种：
         * - 目录「第二章 番外：赵霜点」 vs 书里 `<h2 class="neirong">番外：赵霜点</h2>`
         * - 目录「第一部 小丑」       vs 书里 `<h1 class="volume-title">小丑</h1>`
         * 旧判据只认「相同 / 一方以另一方开头」，这两种都判 false ⇒ 阅读器标题照插一份，
         * 真机上就是「章首多了一行章节名，下面正文里还有一行书的标题」。
         *
         * 门槛 `f.length >= 4`：太短的后缀容易偶然命中（「上」「一」这类单字卷名），
         * 宁可漏判去插标题，也不能把正文首段吃掉。 */
        if (f.length >= 4 && t.endsWith(f)) return true
        return false
    }

    /**
     * 获取拆分完的章节数据
     */
    private suspend fun getTextChapter(
        book: Book,
        bookChapter: BookChapter,
        displayTitle: String,
        bookContent: BookContent,
    ) {
        val contents = bookContent.textList
        val structuredParagraphs = resolveStructuredParagraphs(bookContent, displayTitle)
        /* P4-7c：页面背景是**章节级**产物，直接取即可（不再挂在段落上）。
         * 它不受 `dropDuplicatedTitle` 影响 —— 那一步只删段落，碰不到章节元信息。 */
        textChapter.pageBackground = structuredParagraphs?.pageBackground
        val imageStyle = book.getImageStyle()
        val isSingleImageStyle = imageStyle.equals(Book.imgStyleSingle, true)
        LineBreakProbe.reset()

        /* 🔴 标题归属（P4-2）：书本正文自带与章节名一致的一级标题时，
         * **用书里的那个**，不再画阅读器标题。
         *
         * 之前是反的：`dropDuplicatedTitle` 删掉书里的 h1、保留阅读器画的纯文本标题。
         * 对网络小说（正文没有标题）没问题，对 EPUB 是错的 —— 书里的标题带着作者的
         * 字号、居中、字重、行距，换成阅读器的标题等于把排版还原成 txt。
         *
         * 判据仍然是 [isSameTitle]（完全相同，或差异只有标点/空白）：
         * 只有能确定「这两个是同一个标题」时才反转，否则保持老行为（删书里的留阅读器的），
         * 免得出现「第一章」+「第一章 xxx」两条标题。
         */
        val bookOwnsTitle = structuredParagraphs != null &&
            layoutMode == LayoutMode.PRECISE &&
            structuredOwnsTitle(structuredParagraphs, displayTitle)
        val effectiveParagraphs = when {
            structuredParagraphs == null -> null
            bookOwnsTitle -> structuredParagraphs
            /* 🔴 删标题只能删段落，**不能把章节级页面背景一起丢了** ——
             * 背景来自 `<body>`，与标题无关。 */
            else -> {
                val (dropped, removedAt) =
                    dropDuplicatedTitleWithIndex(structuredParagraphs, displayTitle)
                StructuredChapter(
                    dropped,
                    structuredParagraphs.pageBackground,
                    /* P4-30：删掉一段 ⇒ 它**之后**的区间起点前移一位。
                     * 恰好落在被删位置上的区间（该文件只有这一段）不前移：
                     * 那个位置现在站的是原来的下一段。 */
                    if (removedAt < 0) {
                        structuredParagraphs.backgrounds
                    } else {
                        structuredParagraphs.backgrounds.map { seg ->
                            if (seg.startParagraph > removedAt) {
                                seg.copy(startParagraph = seg.startParagraph - 1)
                            } else {
                                seg
                            }
                        }
                    }
                )
            }
        }
        /* P4-30：一章多文件时每个文件各自的背景（《诡秘之主》「制作说明」章的
         * `introduction.xhtml` 土黄底就靠这个，否则被前一文件的 `.box-bg` 白底盖掉）。
         *
         * 🔴 必须取 `effectiveParagraphs` 而不是 `structuredParagraphs` ——
         * 上面的 `when` 可能已经删掉一个重复标题段，区间起点全都被平移过；
         * 拿原始列表会让每个区间都错开一位。
         */
        textChapter.chapterBackgrounds = effectiveParagraphs?.backgrounds.orEmpty()

        /* P4-2：`!bookOwnsTitle` —— 书里自带标题时不再画阅读器标题。
         * 卷标题（`isVolume`）与空章节（`contents.isEmpty()`）书里没有正文，
         * `structuredOwnsTitle` 必然返回 false，所以这两个分支不受影响。
         *
         * 🔴 P4-47：压平路径也要认「纯插图章」。
         *
         * 结构化路径有 [structuredOwnsTitle] 第 3 条兜着（全章无文字 ⇒ 不插标题），
         * 但压平路径没有对应判据 —— 封面页于是变成「一个大字『封面』+ 下面一张图」
         * （真机《凡人修仙传》开卷第一页就是这两个字）。封面/扉页的版面本来就只有一张图，
         * 阅读器往里插一行章节名是纯噪音。
         *
         * 判据保持窄：**去掉标签后一个字都没有、且确实带图**。有文字就不动
         * （卷首页 `div.vol-title` 那种要保留）；没图也不动（否则会得到一张纯空白页，
         * 比多两个字更糟）。 */
        val flatImageOnly = effectiveParagraphs == null && isImageOnlyChapter(contents)
        if ((titleMode != 2 || bookChapter.isVolume || contents.isEmpty()) &&
            !bookOwnsTitle && !flatImageOnly
        ) {
            var firstLine = true
            //标题非隐藏
            displayTitle.splitNotBlank("\n").forEach { text ->
                val srcList = LinkedList<String>()
                val clickList = LinkedList<String?>()
                val titleImg = if (firstLine) {
                    firstLine = false
                    bookChapter.imgUrl
                } else {
                    null
                }
                val imgText = if (titleImg.isNullOrEmpty()) {
                    null
                } else {
                    val urlMatcher = paramPattern.matcher(titleImg)
                    var click: String? = null
                    var style: String? = null
                    var imgSize = ImageProvider.getImageSize(book, titleImg, ReadBook.bookSource)
                    if (urlMatcher.find()) {
                        var width: String? = null
                        val urlOptionStr = titleImg.substring(urlMatcher.end())
                        GSON.fromJsonObject<Map<String, String>>(urlOptionStr).getOrNull()
                            ?.let { map ->
                                map.forEach { (key, value) ->
                                    when (key) {
                                        "style" -> style = value
                                        "width" -> width = value
                                        "click" -> click = value
                                    }
                                }
                            }
                        width?.let {
                            if (width.endsWith("%")) {
                                width.dropLast(1).toIntOrNull()?.let { percentage ->
                                    val imgWidth = visibleWidth * percentage / 100
                                    val (sizeHeight, sizeWidth) = imgSize
                                    imgSize = Size(imgWidth, sizeHeight * imgWidth / sizeWidth)
                                }
                            } else {
                                width.toIntOrNull()?.let { width ->
                                    val (sizeHeight, sizeWidth) = imgSize
                                    imgSize = Size(width, sizeHeight * width / sizeWidth)
                                }
                            }
                        }
                    }
                    if (style == null) {
                        style = if (imgSize.width < 80 && imgSize.height < 80) {
                            "text"
                        } else {
                            imageStyle
                        }
                    }
                    when (style) {
                        "text" -> {
                            srcList.add(titleImg)
                            clickList.add(click)
                            srcReplaceChar
                        }
                        "TEXT" -> {
                            srcList.add(titleImg)
                            clickList.add(click)
                            reviewChar
                        }
                        else -> {
                            setTypeImage(
                                book,
                                titleImg,
                                contentPaintTextHeight,
                                style,
                                imgSize,
                                click
                            )
                            null
                        }
                    }
                }
                setTypeText(
                    book,
                    if (imgText != null) text + imgText else text,
                    titlePaint,
                    titlePaintTextHeight,
                    titlePaintFontMetrics,
                    imageStyle,
                    srcList = srcList,
                    clickList = clickList,
                    isTitle = true,
                    emptyContent = contents.isEmpty(),
                    isVolumeTitle = bookChapter.isVolume
                )
                /* 🔴 P4-22：`last()` 换 `lastOrNull()`。
                 * `displayTitle.splitNotBlank("\n")` 在标题**全空**时返回空表，
                 * forEach 一轮都不跑 ⇒ 到这里 `pendingTextPage.lines` 还是空的，
                 * `last()` 直接抛 `java.util.NoSuchElementException`，
                 * 整章排版 job 一起挂掉（真机表现为「翻到这一章白屏 + toast」）。 */
                pendingTextPage.lines.lastOrNull()?.isParagraphEnd = true
                stringBuilder.append("\n")
            }
            durY += titleBottomSpacing

            // 如果是单图模式且当前页有内容，强制分页
            if (isSingleImageStyle && pendingTextPage.lines.isNotEmpty() && contents.isNotEmpty()) {
                prepareNextPageIfNeed()
            }
        }

        val isTextImageStyle = imageStyle.equals(Book.imgStyleText, true)

        val sb = StringBuffer()
        var isSetTypedImage = false
        var wordCount = 0
        /* ---------------- P2-4 结构化 / 压平 二选一 ----------------
         * 条件三项缺一不可：
         *  1. 有结构化数据（[resolveStructuredParagraphs] 已经过开关与降级判断）；
         *  2. 灰度开关打开（`ReadBookConfig.useStructuredEpub`，默认关）；
         *  3. 精排模式 —— 结构化只负责「段落样式」，断行靠 preciseSpecs，
         *     另外两态（ZH/STATIC）本就是 A/B 对照用的旧引擎，不该被结构化污染。
         */
        if (effectiveParagraphs != null && layoutMode == LayoutMode.PRECISE) {
            /* P4-22：结构化排版**单章兜底**。
             *
             * 之前这里没有任何捕获：结构化路径里任何一处抛异常（真机出现过
             * `java.util.NoSuchElementException`，翻到《诡秘之主》版权页必现）
             * 都会把整章的排版 job 打挂 —— `ReadBook` 那边只弹一个 toast，
             * 页面上什么都没排出来，等于这一章读不了。
             *
             * 现在：异常记完整栈（`AppLog.put` 带 throwable，设置里的「日志」能看全），
             * 并**保留已经排出来的行**（半页可读远好过整章白屏）。
             * 注意 `CancellationException` 必须原样抛 —— 它表示用户在翻页时取消了
             * 这次排版，不是错误。 */
            wordCount = try {
                setTypeStructured(book, effectiveParagraphs, imageStyle)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLog.put("结构化排版失败：${bookChapter.title}", e)
                pendingTextPage.lines.size
            }
            /* 排查探针（P4-37）：结构化这一章走到这里，说明选的是精排。
             * 「数据有没有 click」看 [io.legado.app.help.book.StructuredContentLoader]，
             * 「click 有没有装到图上」看 [addCharToLine]。 */
            FqProbe.log("精排路径 ${bookChapter.title} 段=${effectiveParagraphs.paragraphs.size}")
        } else {
            FqProbe.log("压平路径 ${bookChapter.title}")
        // ↓ 以下为压平路径，逐行保持原样（刻意不重排缩进，减少 diff 噪音）
        contents.forEach { content ->
            currentCoroutineContext().ensureActive()
            if (adaptSpecialStyle) {
                val text = content.trim()
                if (text == "[newpage]") {
                    prepareNextPageIfNeed()
                    return@forEach
                } else if (text.startsWith("<usehtml>")) {
                    val endInt = text.lastIndexOf("<")
                    if (endInt > 9) {
                        setTypeHtml(imageStyle, book, text.substring(9, endInt))
                        return@forEach
                    }
                }
            }
            var text = content.replace(srcReplaceChar, srcReplacementChar)
            if (isTextImageStyle) {
                //图片样式为文字嵌入类型
                val srcList = LinkedList<String>()
                sb.setLength(0)
                val matcher = AppPattern.imgPattern.matcher(text)
                while (matcher.find()) {
                    matcher.group(1)?.let { src ->
                        srcList.add(src)
                        matcher.appendReplacement(sb, srcReplaceStr)
                    }
                }
                matcher.appendTail(sb)
                text = sb.toString()
                wordCount += text.replace(noWordCountRegex,"").length
                setTypeText(
                    book,
                    text,
                    contentPaint,
                    contentPaintTextHeight,
                    contentPaintFontMetrics,
                    imageStyle,
                    srcList = srcList,
                    clickList = null
                )
            } else {
                if (isSingleImageStyle && isSetTypedImage) {
                    isSetTypedImage = false
                    prepareNextPageIfNeed()
                }
                var start = 0
                val srcList = LinkedList<String>()
                val clickList = LinkedList<String?>()
                sb.setLength(0)
                var isFirstLine = true
                if (content.contains("<img")) {
                    val matcher = AppPattern.imgPattern.matcher(text)
                    while (matcher.find()) {
                        currentCoroutineContext().ensureActive()
                        val imgSrc = matcher.group(1)!!
                        var style: String? = null
                        var click: String? = null
                        var imgSize = ImageProvider.getImageSize(book, imgSrc, ReadBook.bookSource)
                        val urlMatcher = paramPattern.matcher(imgSrc)
                        if (urlMatcher.find()) {
                            var width: String? = null
                            val urlOptionStr = imgSrc.substring(urlMatcher.end())
                            GSON.fromJsonObject<Map<String, String>>(urlOptionStr).getOrNull()?.let { map ->
                                map.forEach { (key, value) ->
                                    when (key) {
                                        "style" -> style = value
                                        "width" -> width = value
                                        "click" -> click = value
                                    }
                                }
                            }
                            width?.let {
                                if (width.endsWith("%")) {
                                    width.dropLast(1).toIntOrNull()?.let { percentage ->
                                        val imgWidth = visibleWidth * percentage / 100
                                        val (sizeHeight, sizeWidth) = imgSize
                                        imgSize = Size(imgWidth, sizeHeight * imgWidth / sizeWidth)
                                    }
                                } else {
                                    width.toIntOrNull()?.let { width ->
                                        val (sizeHeight, sizeWidth) = imgSize
                                        imgSize = Size(width, sizeHeight * width / sizeWidth)
                                    }
                                }
                            }
                        }
                        if (style == null) {
                            style = if (imgSize.width < 80 && imgSize.height < 80) {
                                "text"
                            } else {
                                imageStyle
                            }
                        }
                        if (start < matcher.start()) {
                            sb.append(text.subSequence(start, matcher.start()))
                        }
                        when (style) {
                            "TEXT" -> {
                                sb.append(reviewChar)
                                srcList.add(imgSrc)
                                clickList.add(click)
                            }
                            "text" -> {
                                sb.append(srcReplaceChar)
                                srcList.add(imgSrc)
                                clickList.add(click)
                            }
                            else -> {
                                val textBefore = sb.toString()
                                if (textBefore.isNotBlank()) {
                                    wordCount += textBefore.replace(noWordCountRegex, "").length
                                    setTypeText(
                                        book,
                                        sb.toString(),
                                        contentPaint,
                                        contentPaintTextHeight,
                                        contentPaintFontMetrics,
                                        "TEXT",
                                        isFirstLine = isFirstLine,
                                        srcList = srcList,
                                        clickList = clickList
                                    )
                                    sb.setLength(0)
                                    isFirstLine = false
                                }
                                setTypeImage(
                                    book,
                                    imgSrc,
                                    contentPaintTextHeight,
                                    style,
                                    imgSize,
                                    click
                                )
                                isSetTypedImage = true
                            }
                        }
                        start = matcher.end()
                    }
                }
                if (start < content.length) {
                    if (isSingleImageStyle && isSetTypedImage) {
                        isSetTypedImage = false
                        prepareNextPageIfNeed()
                    }
                    val textAfter = content.subSequence(start, content.length)
                    sb.append(textAfter)
                }
                text = sb.toString()
                if (text.isNotBlank()) {
                    wordCount += text.replace(noWordCountRegex,"").length
                    setTypeText(
                        book,
                        text,
                        contentPaint,
                        contentPaintTextHeight,
                        contentPaintFontMetrics,
                        "TEXT",
                        isFirstLine = isFirstLine,
                        srcList = srcList,
                        clickList = clickList
                    )
                }
            }
            /* 🔴 P4-22：同一类崩溃的第二个入口。
             * `contents` 里的空段 / 纯空白段（`<hr>`、`<div>&#160;</div>` 在
             * `ContentProcessor` 里都会留下一条空串）不会产生任何行；
             * 若是本章**第一个**内容块就是这种，`lines` 仍为空 ⇒ `last()` 抛
             * `NoSuchElementException`。上一句的 `isBlank()` 已经跳过排版，
             * 这里也必须跳过「标记段末」。 */
            pendingTextPage.lines.lastOrNull()?.isParagraphEnd = true
            stringBuilder.append("\n")
        }
        } // end else：压平路径
        val chapterWordCount = StringUtils.wordCountFormat(wordCount.toString())
        bookChapter.wordCount = chapterWordCount
        appDb.bookChapterDao.upWordCount(bookChapter.bookUrl, bookChapter.url, chapterWordCount)
        val textPage = pendingTextPage
        val endPadding = 20.dpToPx()
        val durYPadding = durY + endPadding
        if (textPage.height < durYPadding) {
            textPage.height = durYPadding
        } else {
            textPage.height += endPadding
        }
        textPage.text = stringBuilder.toString()
        currentCoroutineContext().ensureActive()
        /* P4-43：**release 也生效**的成品对账（`checkChapterConservation` 被
         * `BuildConfig.DEBUG` 短路，正式包一个字节都不打）。
         *
         * 用来分辨「这一章被切成几页」—— 用户报「制作说明下面少一部分」时，
         * `页=1` 说明内容都排在这一页里，缺的就是绘制/裁剪；`页=2` 则可能是
         * 他只看了第一页（或者第二页被翻页手势跳过）。 */
        FqProbe.log(
            "排版对账 页=${textPages.size + 1} 字=$wordCount" +
                " 可用高=$visibleHeight 版心宽=$visibleWidth" +
                " 末页高=${pendingTextPage.height.toInt()}" +
                " 优化渲染=${AppConfig.optimizeRender}"
        )
        checkChapterConservation(textPages + pendingTextPage)
        LineBreakProbe.report(layoutMode.value)
        onPageCompleted()
        onCompleted()
    }

    /**
     * 排版图片
     */
    private suspend fun setTypeImage(
        book: Book,
        src: String,
        textHeight: Float,
        imageStyle: String?,
        size: Size,
        click: String?
    ) {
        if (size.width > 0 && size.height > 0) {
            prepareNextPageIfNeed(durY)
            var height = size.height
            var width = size.width
            when (imageStyle?.uppercase()) {
                Book.imgStyleFull -> {
                    width = visibleWidth
                    height = size.height * visibleWidth / size.width
                    if (pageAnim != PageAnim.scrollPageAnim && height > visibleHeight - durY) {
                        if (height > visibleHeight) {
                            width = width * visibleHeight / height
                            height = visibleHeight
                        }
                        prepareNextPageIfNeed(durY + height)
                    }
                }

                Book.imgStyleSingle -> {
                    width = visibleWidth
                    height = size.height * visibleWidth / size.width
                    if (height > visibleHeight) {
                        width = width * visibleHeight / height
                        height = visibleHeight
                    }
                    if (durY > 0f) {
                        prepareNextPageIfNeed()
                    }

                    // 图片竖直方向居中：调整 Y 坐标
                    if (height < visibleHeight) {
                        val adjustHeight = (visibleHeight - height) / 2f
                        durY = adjustHeight // 将 Y 坐标设置为居中位置
                    }
                }

                else -> {
                    if (size.width > visibleWidth) {
                        height = size.height * visibleWidth / size.width
                        width = visibleWidth
                    }
                    if (height > visibleHeight) {
                        width = width * visibleHeight / height
                        height = visibleHeight
                    }
                    prepareNextPageIfNeed(durY + height)
                }
            }
            val textLine = TextLine(isImage = true)
            textLine.text = " "
            textLine.lineTop = durY + paddingTop
            durY += height
            textLine.lineBottom = durY + paddingTop
            val (start, end) = if (visibleWidth > width) {
                when (imageStyle?.uppercase()) {
                    "RIGHT" -> Pair(visibleWidth - width, visibleWidth)
                    "LEFT" -> Pair(0f, width)
                    else -> {
                        val adjustWidth = (visibleWidth - width) / 2f
                        Pair(adjustWidth, adjustWidth + width)
                    }
                }
            } else {
                Pair(0f, width)
            }
            textLine.addColumn(
                ImageColumn(start = absStartX + start.toFloat(), end = absStartX + end.toFloat(), src = src, click = click)
            )
            calcTextLinePosition(textPages, textLine, stringBuilder.length)
            stringBuilder.append(" ") // 确保翻页时索引计算正确
            pendingTextPage.addLine(textLine)
        }
        durY += textHeight * paragraphSpacing / 10f
    }

    /**
     * 排版html样式
     */
    private suspend fun setTypeHtml(
        imageStyle: String?,
        book: Book,
        htmlContent: String,
    ) {
        val textViewTagHandler = TextViewTagHandler()
        val spanned = htmlContent.parseAsHtml(HtmlCompat.FROM_HTML_MODE_COMPACT, tagHandler = textViewTagHandler)
        val width = visibleWidth
        val textPaint = contentPaint
        val textColor = ReadBookConfig.textColor
        if (textPaint.color != textColor) {
            textPaint.color = textColor
        }
        val staticLayout = if (atLeastApi28) {
            StaticLayout.Builder.obtain(spanned, 0, spanned.length, textPaint, width)
                .setIncludePad(true)
                .setUseLineSpacingFromFallbacks(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            StaticLayout(
                spanned,
                textPaint,
                width,
                Layout.Alignment.ALIGN_NORMAL,
                1f,
                0f,
                true
            )
        }
        val tempPaint = TextPaint(textPaint)
        for (lineIndex in 0 until staticLayout.lineCount) {
            val lineStart = staticLayout.getLineStart(lineIndex)
            val lineEnd = staticLayout.getLineEnd(lineIndex)
            if (lineStart == lineEnd) { //这一行没有内容，跳过
                continue
            }
            val textLine = TextLine(isHtml = true)
            val lineText = StringBuilder()
            val lineLeft = staticLayout.getLineLeft(lineIndex)
            textLine.startX = absStartX + lineLeft //x坐标
            val mLineTop = staticLayout.getLineTop(lineIndex).toFloat()
            val mLineBottom = staticLayout.getLineBottom(lineIndex).toFloat()
            val lineHeight = mLineBottom - mLineTop
            prepareNextPageIfNeed(durY + lineHeight)
            textLine.upTopBottom(durY, lineHeight, textPaint.fontMetrics) //y坐标

            val columns = mutableListOf<BaseColumn>()
            var charIndex = lineStart
            /* P4-13：整行先探一次「有没有加粗/斜体/下划线」。
             * 绝大多数正文行一个都没有 ⇒ 下面逐字的判定全部短路，热路径零成本；
             * 只有真带样式的行才付出 `getSpans` 的代价。 */
            val lineHasStyleSpan =
                spanned.getSpans(lineStart, lineEnd, StyleSpan::class.java).isNotEmpty() ||
                    spanned.getSpans(lineStart, lineEnd, UnderlineSpan::class.java).isNotEmpty()
            while (charIndex < lineEnd) {
                val char = spanned[charIndex].toString()
                lineText.append(char)
                if (char == "\n") {
                    textLine.isParagraphEnd = true
                    durY += lineHeight * paragraphSpacing / 10f //段距
                    charIndex++
                    continue
                }
                val charX = staticLayout.getPrimaryHorizontal(charIndex)
                val textSize = extractTextSize(spanned, charIndex, textPaint.textSize)
                val textColor = extractTextColor(spanned, charIndex)
                val linkUrl = extractLinkUrl(spanned, charIndex)
                val styleBits = if (lineHasStyleSpan) extractHtmlStyleBits(spanned, charIndex) else 0
                val charRight = if (charIndex + 1 < lineEnd) {
                    staticLayout.getPrimaryHorizontal(charIndex + 1)
                } else {
                    tempPaint.textSize = textSize
                    val charWidth = tempPaint.measureText(char)
                    charX + charWidth
                }
                var needAddText = true
                spanned.getSpans(charIndex, charIndex + 1, ImageSpan::class.java).firstOrNull()?.let { span -> //处理图片
                    val source = span.source ?: return@let
                    val urlMatcher = paramPattern.matcher(source)
                    if (urlMatcher.find()) {
                        val urlOptionStr = source.substring(urlMatcher.end())
                        val urlOption = GSON.fromJsonObject<Map<String, String>>(urlOptionStr).getOrNull() ?: return@let
                        var iStyle = urlOption["style"]
                        val width = urlOption["width"]
                        val click = urlOption["click"]
                        var imgSize = ImageProvider.getImageSize(book, source, ReadBook.bookSource)
                        width?.let {
                            if (width.endsWith("%")) {
                                width.dropLast(1).toIntOrNull()?.let { percentage ->
                                    val imgWidth = visibleWidth * percentage / 100
                                    val (sizeHeight, sizeWidth) = imgSize
                                    imgSize = Size(imgWidth, sizeHeight * imgWidth / sizeWidth)
                                }
                            } else {
                                width.toIntOrNull()?.let { width ->
                                    val (sizeHeight, sizeWidth) = imgSize
                                    imgSize = Size(width, sizeHeight * width / sizeWidth)
                                }
                            }
                        }
                        if (iStyle == null) {
                            iStyle = if (imgSize.width < 80 && imgSize.height < 80) {
                                "text"
                            } else {
                                imageStyle
                            }
                        }
                        when (iStyle?.uppercase()) {
                            "TEXT" -> {
                                ImageProvider.cacheImage(book, source, ReadBook.bookSource)
                                columns.add(
                                    ImageColumn(
                                        start = absStartX + charX,
                                        end = absStartX + charRight,
                                        src = source,
                                        click = click
                                    )
                                )
                            }
                            else -> {
                                setTypeImage(
                                    book,
                                    source,
                                    contentPaintTextHeight,
                                    iStyle,
                                    imgSize,
                                    click
                                )
                            }
                        }
                    } else {
                        val imgSize = ImageProvider.getImageSize(book, source, ReadBook.bookSource)
                        setTypeImage(
                            book,
                            source,
                            contentPaintTextHeight,
                            imageStyle,
                            imgSize,
                            null
                        )
                    }
                    needAddText = false
                }
                spanned.getSpans(charIndex, charIndex + 1, ReplacementSpan::class.java).firstOrNull()?.let { _ -> //自定义标签
                    if (char == HR_PLACE_CHAR) {
                        columns.add(
                            TextHtmlColumn(
                                absStartX.toFloat(),
                                (absStartX + width - paddingRight).toFloat(),
                                HR_PLACE_STR,
                                textSize,
                                textColor,
                                linkUrl
                            )
                        )
                        needAddText = false
                    }
                }
                if (needAddText) {
                    columns.add(
                        TextHtmlColumn(
                            absStartX + charX,
                            absStartX + charRight,
                            char,
                            textSize,
                            textColor,
                            linkUrl,
                            bold = (styleBits and HTML_STYLE_BOLD) != 0,
                            italic = (styleBits and HTML_STYLE_ITALIC) != 0,
                            underline = (styleBits and HTML_STYLE_UNDERLINE) != 0
                        )
                    )
                }
                charIndex++
                if (charIndex == lineEnd && lineIndex == staticLayout.lineCount - 1) {
                    textLine.isParagraphEnd = true
                    durY += lineHeight * paragraphSpacing / 10f //段距
                }
            }
            textLine.text = lineText.toString()
            if (textFullJustify && !textLine.isParagraphEnd) {
                justifyHtmlLine(columns, textLine, visibleWidth)
            } else {
                textLine.addColumns(columns)
            }
            calcTextLinePosition(textPages, textLine, stringBuilder.length)
            stringBuilder.append(lineText)
            val textPage = pendingTextPage
            textPage.addLine(textLine)
            durY += lineHeight * lineSpacingExtra //行距
            if (textPage.height < durY) {
                textPage.height = durY
            }
        }
    }

    /**
     * 对HTML行进行两端对齐
     */
    private fun justifyHtmlLine(
        columns: MutableList<BaseColumn>,
        textLine: TextLine,
        lineWidth: Int
    ) {
        if (columns.isEmpty()) return
        // 计算当前行的总宽度
        val firstCol = columns.first()
        val lastCol = columns.last()
        val currentWidth = lastCol.end - firstCol.start
        // 计算剩余空间
        val residualWidth = lineWidth - currentWidth

        if (residualWidth <= 0) {
            textLine.addColumns(columns)
            return
        }

        // 统计空格数量
        val spaceCount = columns.count {
            (it as? TextBaseColumn)?.charData == " "
        }

        if (spaceCount > 1) {
            // 多个空格：调整空格间距
            val spaceIncrement = residualWidth / spaceCount
            textLine.wordSpacing = spaceIncrement

            // 重新计算字符位置
            var currentX = firstCol.start
            for (i in columns.indices) {
                val col = columns[i]
                val width = col.end - col.start

                if ((col as? TextBaseColumn)?.charData == " " && i != columns.lastIndex) {
                    // 空格，增加额外的间距
                    col.start = currentX
                    col.end = currentX + width + spaceIncrement
                    currentX = col.end
                } else {
                    // 非空格或最后一个字符
                    col.start = currentX
                    col.end = currentX + width
                    currentX = col.end
                }

                textLine.addColumn(col)
            }
        } else {
            // 没有或只有一个空格：调整字符间距
            val gapCount = columns.lastIndex
            if (gapCount > 0) {
                val charIncrement = residualWidth / gapCount
                var currentX = firstCol.start
                for (i in columns.indices) {
                    val col = columns[i]
                    val width = col.end - col.start

                    if (i != columns.lastIndex) {
                        // 非最后一个字符，增加额外的间距
                        col.start = currentX
                        col.end = currentX + width + charIncrement
                        currentX = col.end
                    } else {
                        // 最后一个字符，不增加额外间距
                        col.start = currentX
                        col.end = currentX + width
                    }

                    textLine.addColumn(col)
                }
            } else {
                // 只有一个字符，不需要调整
                textLine.addColumns(columns)
            }
        }
    }

    private fun extractTextSize(spanned: Spanned, index: Int, defaultSize: Float): Float {
        val relativeSpans = spanned.getSpans(index, index + 1, RelativeSizeSpan::class.java)
        // 如果有 RelativeSizeSpan，基于基准大小计算
        relativeSpans.firstOrNull()?.let { span ->
            return defaultSize * span.sizeChange
        }
//        val sizeSpans = spanned.getSpans(index, index + 1, AbsoluteSizeSpan::class.java)
//        sizeSpans.firstOrNull()?.let { span ->
//            return span.size.toFloat()
//        }
        return defaultSize
    }

    private fun extractTextColor(spanned: Spanned, index: Int): Int? {
        val foregroundSpans = spanned.getSpans(index, index + 1, ForegroundColorSpan::class.java)
        return foregroundSpans.firstOrNull()?.foregroundColor
    }

    private fun extractLinkUrl(spanned: Spanned, index: Int): String? {
        // 检查URLSpan（超链接）
        val urlSpans = spanned.getSpans(index, index + 1, URLSpan::class.java)
        urlSpans.firstOrNull()?.let { span ->
            return span.url
        }
        return null
    }

    /* ---------------- `<usehtml>` 的粗体/斜体/下划线（P4-13） ----------------
     *
     * androidx 的 `HtmlCompat` 把 `<b>/<strong>` 映射成 `StyleSpan(Typeface.BOLD)`、
     * `<i>/<em>` → `StyleSpan(ITALIC)`、`<u>` → `UnderlineSpan`。
     * 这三种 span 原先一条都没被读，书源按老版本兼容写法输出 `<b>` 时读者看不到任何差别。
     *
     * 返回值是位掩码而不是三个 Boolean：逐字判定要调三次 `getSpans`，
     * 合成一次调用 + 一次返回能少两次数组分配（这段代码在每章每字的循环里）。
     */
    private fun extractHtmlStyleBits(spanned: Spanned, index: Int): Int {
        var bits = 0
        for (span in spanned.getSpans(index, index + 1, StyleSpan::class.java)) {
            when (span.style) {
                Typeface.BOLD, Typeface.BOLD_ITALIC -> bits = bits or HTML_STYLE_BOLD
                Typeface.ITALIC -> bits = bits or HTML_STYLE_ITALIC
            }
        }
        if (spanned.getSpans(index, index + 1, UnderlineSpan::class.java).isNotEmpty()) {
            bits = bits or HTML_STYLE_UNDERLINE
        }
        return bits
    }

    private companion object {
        const val HTML_STYLE_BOLD = 1
        const val HTML_STYLE_ITALIC = 2
        const val HTML_STYLE_UNDERLINE = 4

        /** P4-47：去标签用（压平正文里 HTML 标签全在，判「有没有字」必须先剥掉）。 */
        val htmlTagRegex = Regex("<[^>]*>")
    }


    /**
     * 一行的排版输入（A5）—— 三种引擎（精排 / ZhLayout / StaticLayout）的产物统一成这个形状，
     * 后面的装配循环（列坐标、对齐、段距、进度记账）三态共用一份代码。
     *
     * 为什么不再让调用方拿 `Layout.getLineStart/End` 再切一遍簇：
     * 字符偏移 ↔ 簇下标来回换算是 §8.1.1 那类 bug 的温床；精排直接产出"簇区间 + 压缩量"，
     * 这里只把 `text.substring` 留给需要字符偏移的地方（`textLine.text` / `chapterPosition`）。
     */
    private class LineSpec(
        val text: String,
        val words: List<String>,
        val widths: List<Float>,
        /** 每簇压缩量（下标与 [words] 对齐）；null = 该行零压缩 */
        val compress: FloatArray?,
    )

    /** 悬挂余量上限：双页模式直接禁用（A6/P1-5，避免标点画进另一栏） */
    private val hangLimitEm = if (doublePage) 0f else LineCompressor.HANG_EM

    /**
     * @param lineWidth 本段可用的行宽。**默认是版心宽度**，只有带盒子的段落
     *   （P4-2：`padding` / `margin` / `border` 两侧）才传更小的值。
     *   它是「断行」与「摆放」共用的唯一宽度口径 —— 传了窄宽度却按版心摆放，
     *   文字会从盒子里溢出去。
     */
    private suspend fun buildLineSpecs(
        text: String,
        textPaint: TextPaint,
        widthsArray: FloatArray,
        isFirstLine: Boolean,
        indentChars: Int,
        lineWidth: Float = visibleWidth.toFloat(),
        /** P4-3：逐行可用宽度（绕排）。null = 每行都用 [lineWidth] */
        widthAt: ((lineIndex: Int) -> Float)? = null,
    ): List<LineSpec> {
        /* 🔴 绕排只走精排：另外两态（ZH/STATIC）的宽度是构造期定死的常量，
         * 没有逐行入口。硬要支持就得改它们的 `Layout` 子类 —— 那是给 A/B 对比
         * 留的降级路径，不值得为绕排扩容。有绕排时直接走精排（观感更接近多看）。 */
        if (widthAt != null) {
            return preciseSpecs(text, textPaint, widthsArray, lineWidth, widthAt)
        }
        return when (layoutMode) {
            LayoutMode.PRECISE -> preciseSpecs(text, textPaint, widthsArray, lineWidth)

            /* 旧中文断行（上游默认路径的"中文模式"）：保留下来做 A/B 对比与降级 */
            LayoutMode.ZH -> {
                val (words, widths) = measureTextSplit(text, widthsArray, paint = textPaint)
                val indentSize = if (isFirstLine) indentChars else 0
                val zh = ZhLayout(
                    text, textPaint, lineWidth.toInt(), words, widths, indentSize, hangLimitEm
                )
                /* A3 探针：DEBUG 下用同一份度量跑一遍新断行器，逐行比字符偏移（章节末汇总一条） */
                LineBreakProbe.compare(zh, words, widths, textPaint, text)
                (0 until zh.lineCount).map { i ->
                    val start = zh.getLineStart(i)
                    val lineText = text.substring(start, zh.getLineEnd(i))
                    val (w, wd) = measureTextSplit(lineText, widthsArray, start, textPaint)
                    LineSpec(lineText, w, wd, zh.getLineCompress(i)?.takeIf { it.size == w.size })
                }
            }

            LayoutMode.STATIC -> {
                val layout = StaticLayout(
                    text, textPaint, lineWidth.toInt(), Layout.Alignment.ALIGN_NORMAL, 0f, 0f, true
                )
                (0 until layout.lineCount).map { i ->
                    val start = layout.getLineStart(i)
                    val lineText = text.substring(start, layout.getLineEnd(i))
                    val (w, wd) = measureTextSplit(lineText, widthsArray, start, textPaint)
                    LineSpec(lineText, w, wd, null)
                }
            }
        }
    }

    /**
     * 精排断行（A5 接线）：[LineBreaker] 直接产出 [LineBox]，压缩量与簇区间在构造时已绑定。
     *
     * 🔴 G-4 取消点：`tick` 每 256 簇检查一次协程状态 —— 单段两千字的大段落要几十毫秒，
     * 期间用户退出阅读/换章必须能立刻中断，否则排版协程会在 IO 线程上白跑完。
     */
    private suspend fun preciseSpecs(
        text: String,
        textPaint: TextPaint,
        widthsArray: FloatArray,
        maxWidth: Float = visibleWidth.toFloat(),
        /** P4-3：逐行可用宽度（绕排）。null = 每行都是 [maxWidth] */
        widthAt: ((lineIndex: Int) -> Float)? = null,
    ): List<LineSpec> {
        val (words, widths) = measureTextSplit(text, widthsArray, paint = textPaint)
        if (words.isEmpty()) return listOf(LineSpec(text, words, widths, null))
        val metrics = PaintLineMetrics(textPaint, words, widths)
        val context = currentCoroutineContext()
        val boxes = LineBreaker(
            metrics = metrics,
            maxWidth = maxWidth,
            widthAt = widthAt,
            tick = { if (!context.isActive) throw CancellationException("排版已取消") },
            foldAlways = true,
            hangLimitEm = hangLimitEm,
            /* A4 预收紧（设置项，默认关）。开了会改变断行决策 ⇒ 页码分布变化，
             * 所以只在用户显式打开时生效，且 `MoreConfigDialog` 里挂的是「整章重排」。 */
            preShrink = ReadBookConfig.preShrink,
        ).breakAll()
        if (BuildConfig.DEBUG) {
            /* 逐行宽度时不变式检查没有单一 maxWidth 口径，跳过（只在 DEBUG 探针里少一条日志） */
            if (widthAt == null) {
                val errs = LineBoxInvariants.check(boxes, 0, words.size, maxWidth, metrics)
                if (errs.isNotEmpty()) {
                    AppLog.putDebug("A5 断行不变式 ${errs.size} 处 | 首例: ${errs.first()}")
                }
            }
            /* 心跳 + 行首禁则统计：这两项是精排的"是否在跑 / 是否达标"唯一可观测口 */
            LineBreakProbe.beatCompress(boxes)
        }
        return boxes.map { box ->
            LineSpec(
                text = text.substring(box.charStart, box.charEnd),
                words = words.subList(box.clusterStart, box.clusterEnd),
                widths = widths.subList(box.clusterStart, box.clusterEnd),
                compress = box.compress,
            )
        }
    }

    /**
     * 段落内逐行可用宽度与起点（P4-3）。
     *
     * 绕排区是**矩形**：前 N 行宽度恒定（版心 − 障碍宽）、起点恒定（左浮动 = 障碍宽）。
     * 所以不需要通用的「障碍物轮廓求交」—— 那是浏览器排版引擎的活，
     * EPUB 里的图文混排 99% 是「一张矩形图 + 几行文字」，矩形模型足够。
     */
    private class ParagraphFlow(
        private val baseWidth: Float,
        private val frames: List<EpubFloatFrame>
    ) {
        /** 本行起点相对段落左边界的偏移（左浮动才右移） */
        fun insetAt(line: Int): Float {
            var inset = 0f
            frames.forEach { frame ->
                if (frame.side.isLeft && line < frame.rows) inset = maxOf(inset, frame.width)
            }
            return inset
        }

        /** 本行可用宽度 */
        fun widthAt(line: Int): Float {
            if (frames.isEmpty()) return baseWidth
            var used = 0f
            frames.forEach { frame -> if (line < frame.rows) used += frame.width }
            /* 下限 30%：作者写 `width:90%` 又把障碍放大时，行宽不能被算成负数
             * （负宽度会让断行器每簇独占一行，一章变几十页）。 */
            return (baseWidth - used).coerceAtLeast(baseWidth * 0.3f)
        }
    }

    /**
     * 绕排障碍 → 几何（P4-3）。
     *
     * 三件事必须在这里定死，下游（断行、摆放、绘制）拿到的必须是同一份数字：
     * 1. **宽度**：作者写了 px/百分比就听作者的；没写才量图（量图要 IO，只能在这里做）。
     * 2. **高度**：同理；首字下沉的高度 = 行数 × 行高。
     * 3. **行数** `rows`：`ceil(高度 / 行高)`，上限 8 行（防作者写 `height:100%` 把整页占满）。
     *
     * 同侧只取第一个障碍：CSS 里同侧多个 float 会依次横排，但正文只可能绕最外那个，
     * 多放几个只会让行宽被重复扣减。
     */
    private suspend fun resolveFloatFrames(
        book: Book,
        floats: List<EpubFloat>,
        lineWidth: Float,
        lineHeight: Float,
        textPaint: TextPaint,
    ): List<EpubFloatFrame> {
        if (floats.isEmpty() || lineHeight <= 0f) return emptyList()
        val result = ArrayList<EpubFloatFrame>(2)
        var leftUsed = 0f
        var rightUsed = 0f
        floats.forEach { float ->
            val side = float.side
            if (side == EpubFloatSide.None) return@forEach
            if (side.isLeft && leftUsed > 0f) return@forEach
            if (side.isRight && rightUsed > 0f) return@forEach

            var width = float.widthPx
            var height = float.heightPx
            var letterSize = 0f
            /* 🔴 百分比宽度必须**先**定下来，再交给量图步骤去算高度。
             * 顺序反了会算出一对不匹配的宽高：作者写 `width:45%` 时，
             * 量图先用「55% 上限」得到临时宽度、据此比例算出高度，随后宽度被
             * 百分比覆盖，高度却留着按旧宽度算的值 —— 图片被压扁成横条。 */
            if (float.widthPercent > 0f) width = lineWidth * float.widthPercent

            if (float.isLetter) {
                /* 首字下沉：字号要么作者给了（`font-size:3em`），要么由行数反推
                 * （`duokan-two-line-caps`）。两者都没有时按 3 行。 */
                val rowsWanted = float.letterRows.coerceIn(0, 6)
                val byRows = if (rowsWanted > 0) rowsWanted * lineHeight * LETTER_FILL else 0f
                letterSize = when {
                    float.letterSizePx > 0f -> float.letterSizePx
                    byRows > 0f -> byRows
                    else -> 3f * lineHeight * LETTER_FILL
                }
                /* 量字宽要用**和绘制时同一个字号**，否则「框比字宽」或「字溢框」
                 * 都会让右侧文字贴着字体重叠。 */
                val paint = TextPaint(textPaint).also { it.textSize = letterSize }
                val measured = paint.measureText(float.letter)
                if (width <= 0f) width = measured * LETTER_WIDTH_FILL
                if (height <= 0f) {
                    val rows = if (rowsWanted > 0) rowsWanted
                    else kotlin.math.ceil(letterSize / lineHeight).toInt().coerceIn(1, 6)
                    height = rows * lineHeight
                }
            } else {
                val src = float.imageSrc
                if (!src.isNullOrEmpty()) {
                    /* 🔴 量尺寸**不能只在「宽或高缺一个」时做**。
                     *
                     * `ImageProvider.getImageSize` 内部第一步是 `cacheImage` —— EPUB 解压 /
                     * 网络下载落盘全在那里。作者同时写了 `width` + `height` 时若跳过这一步，
                     * 绘制期 `ImageProvider.getImage` 会因为缓存文件还不存在**直接返回错误占位图**
                     * （它不 put 进 LRU，所以不是永久错图，但每次都是裂图）。
                     * 正文插图的尺寸计算天然会走到这里，绕排图必须自己也走一遍。 */
                    val size = runCatching {
                        ImageProvider.getImageSize(book, src, ReadBook.bookSource)
                    }.getOrNull()
                    if (size != null && size.width > 4 && size.height > 4) {
                        val nw = size.width.toFloat()
                        val nh = size.height.toFloat()
                        if (width <= 0f) width = minOf(nw, lineWidth * 0.55f)
                        if (height <= 0f) height = nh * (width / nw)
                    }
                }
            }
            if (width <= 0f || height <= 0f) return@forEach

            width = width.coerceAtMost(lineWidth * 0.85f)
            val rows = kotlin.math.ceil(height / lineHeight).toInt().coerceIn(1, 8)
            /* 高度按整行对齐：障碍底部必须落在行边界上，否则下一行会「半行绕排」。 */
            val alignedHeight = rows * lineHeight
            val left = if (side.isLeft) leftUsed else (lineWidth - width).coerceAtLeast(0f)
            if (side.isLeft) leftUsed += width else rightUsed += width

            result += EpubFloatFrame(
                float = if (float.isLetter) float.copy(letterSizePx = letterSize) else float,
                side = side,
                left = left,
                width = width,
                height = alignedHeight,
                rows = rows,
                letterSizePx = letterSize
            )
        }
        return result
    }

    /**
     * 排版文字
     */
    @Suppress("DEPRECATION")
    private suspend fun setTypeText(
        book: Book,
        text: String,
        textPaint: TextPaint,
        textHeight: Float,
        fontMetrics: Paint.FontMetrics,
        imageStyle: String?,
        isTitle: Boolean = false,
        isFirstLine: Boolean = true,
        emptyContent: Boolean = false,
        isVolumeTitle: Boolean = false,
        srcList: LinkedList<String>? = null,
        clickList: LinkedList<String?>?,
        /**
         * 整段强制对齐（P2-4 结构化段落的 `text-align`）。
         *
         * 与 `isTitle` 的居中**不共用**：标题居中只作用于「单行/最后一行」，
         * 多行标题的中间行仍走两端对齐；结构化段落要求每一行都按同一规则摆，
         * 且不拉伸（拉伸会把居中的说明文字又撑成满行）。
         */
        alignMode: EpubParaAlign? = null,
        /**
         * 段后距是否按全局 `paragraphSpacing` 追加。
         * 结构化路径传 false —— 段距改由 [EpubParagraph.spaceAfterEm] 逐段给，
         * 否则会「书籍段距 + 阅读器段距」叠加，多看书会散架。
         */
        applyParagraphSpacing: Boolean = true,
        /**
         * 首行缩进占几个全角字符。
         *
         * 🔴 必须等于调用方**拼进 `text` 的缩进字符数**（[withIndent]）。
         * 默认值取全局 `paragraphIndent.length`，结构化路径必须显式传 ——
         * 书籍 CSS 可能是 `text-indent:1em`，与阅读器的 2 字符缩进不同；
         * 不传会让 `addCharsToLineFirst` 把正文首字当缩进吃掉（真丢字）。
         */
        indentChars: Int = paragraphIndent.length,
        /**
         * 段落盒子（P4-2）。非 null 时：
         * 1. 行宽扣掉 `margin + padding + border` 的两侧，断行与两端对齐都用窄宽度；
         * 2. 文字起点右移 `margin.left + border + padding.left`；
         * 3. 每行挂 [EpubBoxFrame]，绘制层负责画背景/边框。
         *
         * 只有结构化路径会传 —— 压平路径没有 DOM，也就没有盒子。
         */
        box: EpubBox? = null,
        /**
         * 盒子的上边框/上圆角是否画在本段（P4-7）。
         *
         * 段落自己的盒子恒为 true（本段就是盒子的全部）；
         * 容器盒子只有**它覆盖的第一段**为 true —— 否则容器里每段都画一条上边框。
         */
        boxFirstLine: Boolean = true,
        /** 盒子的下边框/下圆角是否画在本段（容器盒子只有末段为 true） */
        boxLastLine: Boolean = true,
        /**
         * 本段的内嵌字体文件路径（P4-7b）。null = 系统字体。
         *
         * 只影响**绘制**，不参与断行：断行用 `textPaint` 的度量，而字体文件在排版时
         * 还没加载（要在绘制线程上 `createFromFile`）。理论上换字体后每行能装的字数会变，
         * 但多看制书用内嵌字体的都是标题/题记这类短句，不会因度量差异而溢出。
         */
        fontPath: String? = null,
        /**
         * 段级字号缩放（P4-26b）。结构化路径传 `para.sizeScale`（CSS `font-size:70%`
         * 等折算成相对正文字号的倍数）。断行用 `textPaint`（已按缩放拷贝过 textSize）
         * 量宽，但绘制层的列是共享 `contentPaint` 画的 —— 不把这个值挂到行上，
         * 绘制就是「列坐标按缩放排、字形按原字号画」，整段叠字。
         */
        textScale: Float = 1f,
        /**
         * 绕排障碍（P4-3）：图片绕排 / 首字下沉。
         *
         * 非空时**前 N 行**的可用宽度要扣掉障碍宽度、起点右移（左浮动），
         * 第 N+1 行恢复满宽。N 由障碍高度 ÷ 行高算出。
         *
         * 🔴 与 [box] 的区别：box 是「整段一个宽度（常量）」，floats 是「逐行变宽度」。
         * 两者同时存在时先按 box 扣 inset，再在剩余宽度上算绕排。
         */
        floats: List<EpubFloat> = emptyList(),
        /**
         * 书籍 CSS 的行距（em，相对本段字号）（P4-8）。
         *
         * > 0 时每行的行进距 = `bookLineHeight * paint.textSize`（即书籍声明的
         * 行盒高度），替换阅读器的 `textHeight * lineSpacingExtra` ——
         * 多看系制书几乎都在样式表里写行距，不消费它就是「制作说明行行叠字」。
         * 字形在行盒内垂直居中（浏览器行为），行盒不小于字形高度。
         */
        bookLineHeight: Float = 0f,
        /**
         * 盒子背景在本段首行向上 / 末行向下延伸的高度 px（P4-8）。
         *
         * 段距（spaceBefore/After）产生行与行之间的空隙，容器盒子的背景与左右
         * 边框必须画进空隙，拼出来才是连续面板（序列途径页的白条就是缺它）。
         */
        boxExtendTopPx: Float = 0f,
        boxExtendBottomPx: Float = 0f,
        /**
         * P4-9：段落**自身**盒子的水平内边距（容器盒子接管绘制之后再叠加）。
         *
         * 容器盒子优先画（[box] 传的是容器），但文字原本还要再让出自己那点 padding ——
         * 诡秘之主制作说明页 `div.box`（卡片）里的 `p.box-note{padding:1.5px 10px}`
         * 就是如此：只有卡片内缩，注释文字会贴上卡片边框。
         */
        /**
         * P4-10：作者写给这个盒子的**内容宽度**（px；0 = 未指定，撑满可用宽度）。
         *
         * 诡秘之主卷首 `h1.volume-title{width:35px}`，配上 padding/边框正好一个字宽，
         * 「小丑」于是一个字一行竖着排 —— 不消费它，两字满满当当横排铺满版心，
         * 多看那条带边框的窄竖标题完全不见。
         */
        boxWidthPx: Float = 0f,
        /** P4-10：同上，百分比形式（0..1）；排版层才有版心宽度，换算只能在这里做 */
        boxWidthPercent: Float = 0f,
        extraInsetLeftPx: Float = 0f,
        extraInsetRightPx: Float = 0f,
        /**
         * P4-12（#51）：本段的行内样式区间。
         *
         * 偏移相对**段落正文**（`EpubParagraph.runs` 的口径），而本函数的 `text` 是
         * `缩进 + 正文` ⇒ 内部一律加 [indentChars] 再比。这里做两件事：
         * 1. **字宽按 `sizeScale` 缩放**（在断行**之前**）—— 不缩就是「按原宽占位、
         *    按放大后的尺寸绘制」，相邻两字直接叠在一起；
         * 2. 每行装配完之后把样式挂到列上（加粗/斜体/颜色/下划线/链接），
         *    绘制层逐列换 paint，见 `TextColumn.drawStyled`。
         */
        runs: List<EpubRun> = emptyList(),
        /**
         * P4-14：本段作者写的额外 `letter-spacing`（px）。**0 = 没写**。
         *
         * 阅读器的全局字间距已经挂在 `textPaint` 上（走 Android 原生 `letterSpacing`），
         * 这一份是**叠加**在其上的书籍意图。
         *
         * 🔴 实现方式与全局那份不同：原生 letterSpacing 作用于 `drawText` 内部的
         * 字形推进，而我们这里**一个列一次 drawText**（CJK 逐字），所以只需要把
         * 间距折进每个字符的 advance —— 折完之后断行、对齐、列坐标
         * 全都跟着走，测量与绘制天然一致。
         *
         * 已知取舍：拉丁词是整词一个列，折进的是整个词的宽度，
         * 词**内部**不会散开（间距表现为词尾多一点留白）。作者同时给
         * 中文正文写 letter-spacing 的情况才是常态，那条路径完全正确。
         */
        letterSpacingPx: Float = 0f,
        /**
         * P4-16：本段作者写的 `word-spacing`（px）。**0 = 没写**。
         *
         * 与 [letterSpacingPx] 只差作用对象：它只加在**空格字符**（U+0020）上。
         * 中文正文没有空格 ⇒ 对中文几乎无效，它是西文书 / 制书模板拉宽排版才用的。
         *
         * 🔴 折进 `widthsArray` 时**只认 ' '**：Android 的 `Paint.wordSpacing` 就是按
         * 空格字形加宽的，多折一个全角空格（U+3000）或不断行空格（U+00A0）会让
         * 「断行按宽算、绘制按原宽画」，整行右边缘一路偏出去。
         *
         * 🔴 首行缩进那几个空格**不算**：它们是占位不是词间隔（同 [letterSpacingPx]）。
         */
        wordSpacingPx: Float = 0f,
        /**
         * P4-14：整段文字阴影。null = 没有。
         *
         * 挂在行上而不是列上：`TextColumn.draw` 的默认分支用全局共享 paint，
         * 同一份阴影该由「行」统一提供，列只问「这一行有没有」。
         */
        textShadow: EpubTextShadow? = null,
        /**
         * P4-14：`::first-line` 的首行样式。null = 没写。
         *
         * 🔴 带 `font-size` 时这一行的**宽度**变了，而断行之前没人知道首行有几个字 ——
         * 所以走两趟：先按基准字号断一次拿到首行长度，把那一段的字宽按
         * `sizeScale` 折了再断一次。代价是这一段多一次断行，而一本书里通常只有
         * 每章第一段会命中 `::first-line`，可以忽略。
         */
        firstLineStyle: EpubFirstLineStyle? = null,
        /**
         * P4-12（D-10）：本段已经预支的段前距（px）。
         *
         * 只有「块原子性」要用：判断「整段能不能塞进本页剩余空间」时，剩余空间不能把
         * 已经预支的段前距算成本段占用的高度；换页之后也要把它补回来
         * （`prepareNextPageIfNeed` 会把 `durY` 归零）。
         */
        spaceBeforePx: Float = 0f,
        /**
         * P4-12：`page-break-inside: avoid` —— 作者的显式「这段别切开」要求。
         *
         * 与 [box] 那个「有边框就猜它是卡片」的启发式分开：有的书没有边框但明确写了
         * avoid（题记、版权块），有的书有边框却允许切开（长表格）。
         */
        keepTogether: Boolean = false,
        /**
         * P4-21：书里为这一段显式声明的文字色（ARGB）。null = 没写，跟随阅读主题。
         *
         * 只存**白天原色**，夜间反色在绘制层做（[io.legado.app.ui.book.read.page.provider.EpubNightTint]）——
         * 夜间开关是运行时状态，写进排版结果就得整章重排。
         */
        bookColor: Int? = null,
    ) {
        /* 盒子几何：左侧内缩 = margin + 边框 + padding，右侧同理。
         * 与 [EpubBox.hasGeometry] 同一个口径，垂直方向不在这里处理（已折进段距）。
         *
         * P4-10：盒子可能**写死了宽度**（`width:35px` / `width:60%`）。
         * CSS 默认 content-box：`width` 是内容宽，边框与 padding 加在它外面。
         * 盒子于是在「版心扣掉 margin」这块地方按 `align` 定位
         * （居中/靠右来自 `margin:auto` 的书写习惯，这里用 `text-align` 近似），
         * 剩下的空白不画任何东西 —— 这才是浏览器渲染 `width` 的样子。 */
        val marginLeftPx = box?.margin?.leftPx ?: 0f
        val marginRightPx = box?.margin?.rightPx ?: 0f
        val borderLeftPx = box?.border?.leftWidthPx ?: 0f
        val borderRightPx = box?.border?.rightWidthPx ?: 0f
        val padLeftPx = box?.padding?.leftPx ?: 0f
        val padRightPx = box?.padding?.rightPx ?: 0f
        val availOuter = visibleWidth - marginLeftPx - marginRightPx
        /* 🔴 `extraInset*` **不进** `innerInset`。
         * 它是「容器盒子接管绘制之后，段落自己那点 padding 仍要吃掉行宽」的量：
         * 属于盒子**内部**，不撑大盒子。此前把它并进 `innerInset`，又在下面
         * `lineWidth` 里减了一次 ⇒ 有 `div.box > p.box-note{padding:0 10px}` 这种结构的书
         * （《诡秘之主》制作说明页三段都中）行宽被扣了两遍 20px。 */
        val innerInset = borderLeftPx + borderRightPx + padLeftPx + padRightPx
        val wantedContent = when {
            boxWidthPercent > 0f -> (availOuter - innerInset) * boxWidthPercent.coerceIn(0.05f, 1f)
            boxWidthPx > 0f -> boxWidthPx
            else -> 0f
        }
        val contentWidth = if (wantedContent > 0f) {
            wantedContent.coerceAtMost(availOuter - innerInset)
        } else {
            availOuter - innerInset
        }.coerceAtLeast(0f)
        /* 盒子在自己那块可用区间里的水平偏移量。
         * 🔴 `align` 之外的 blank/START 都靠左：CSS 里「居中」几乎都伴随
         * `margin:auto`，而 `left/right:auto` 的默认就是靠左。 */
        val slack = (availOuter - innerInset - contentWidth).coerceAtLeast(0f)
        val boxOffset = when (alignMode) {
            EpubParaAlign.CENTER -> slack / 2f
            EpubParaAlign.END -> slack
            else -> 0f
        }
        val boxLeft = absStartX + marginLeftPx + boxOffset
        val boxRight = boxLeft + borderLeftPx + padLeftPx + contentWidth + padRightPx + borderRightPx
        val contentStartX = (boxLeft + borderLeftPx + padLeftPx + extraInsetLeftPx).roundToInt()
        /* 断行宽度只到内容宽为止。
         *
         * 🔴 下限**只能给到「一个字的一小半」**，绝不能给「两个字」。
         * 这里原先写着 `coerceAtLeast(textPaint.textSize * 2f)`，后果真机可见：
         * 《诡秘之主》卷首 `h1.volume-title{width:35px}` 的字号是 40px+，
         * 35px 被抬到 80px（两个字宽）⇒「小丑」「序列途径」两个/四个字**横排挤在
         * 一条窄边框里溢出**，而多看是一个字一行竖着排。
         *
         * 窄盒是作者的显式版式意图（竖排书名、题签），行宽就该跟着盒子走；
         * `LineBreaker` 每行至少收 1 个字，不会因为行宽 < 字宽而死循环，
         * 溢出 1~2px 远比「竖排变横排」好。
         * 留 `0.6 字宽` 只是为了不让行宽变成 0 或负数（那会让断行器的
         * 「这一行能放什么」判据退化）。 */
        val lineWidth = (contentWidth - extraInsetLeftPx - extraInsetRightPx)
            .coerceAtLeast(textPaint.textSize * 0.6f)

        /* P4-3：绕排几何。行高口径必须与下方 `durY += lineBox`
         * 完全一致，否则「障碍占 2 行」会算成 3 行或 1 行，文字要么压图要么留空。 */
        /* P4-8：行盒高度。书籍声明了 line-height 就用书的（换算成 px），
         * 且不小于字形高度（防止 `line-height:1.2em` 之类把行压叠）；
         * 没声明回退阅读器行距。 */
        val lineBox = if (bookLineHeight > 0.01f) {
            (bookLineHeight * textPaint.textSize).coerceAtLeast(textHeight)
        } else {
            textHeight * lineSpacingExtra
        }
        val floatFrames = resolveFloatFrames(book, floats, lineWidth, lineBox, textPaint)
        val flow = ParagraphFlow(lineWidth, floatFrames)

        val widthsArray = allocateFloatArray(text.length)
        textPaint.getTextWidthsCompat(text, widthsArray, reviewCharWidth)
        /* P4-12：行内字号缩放折进字宽。必须在断行之前 —— 断行、两端对齐、压缩
         * 全都读这份 widths，晚一步就是「按原宽断行、按缩放绘制」。 */
        if (runs.isNotEmpty()) applyRunWidthScale(widthsArray, runs, indentChars, text.length)
        /* P4-14：逐段字间距。同样必须在断行之前，理由同上。
         *
         * 缩进字符（书籍 `text-indent` 拼进开头的那几个空格）**不加间距** ——
         * 它们是占位不是字形，加宽会让首行起点比预期更靠右，看起来像「多缩进了一点」。 */
        ParagraphSpacing.applyLetterSpacing(text, widthsArray, indentChars, letterSpacingPx)
        /* P4-16：逐段词间距。只加在空格上（见 [ParagraphSpacing] 与 [wordSpacingPx]）。 */
        ParagraphSpacing.applyWordSpacing(text, widthsArray, indentChars, wordSpacingPx)
        /* A4：中西文间距并进字符 advance（只作用于精排；旧两态保持上游宽度，便于逐像素对比） */
        if (layoutMode == LayoutMode.PRECISE) {
            CjkSpacing.apply(text, widthsArray, textPaint.textSize)
        }
        var specs = buildLineSpecs(
            text, textPaint, widthsArray, isFirstLine, indentChars, lineWidth,
            widthAt = if (floatFrames.isEmpty()) null else flow::widthAt
        )
        /* P4-14：首行字号变了 ⇒ 先量一次拿到首行有几个字，改宽了再断一次。
         * 只迭代一趟：第二趟算出来的首行可能比第一趟少几个字，但差别落在行尾，
         * 继续迭代的收益远小于再断一遍的成本。
         *
         * 🔴 P4-16 复核修的一点：**单行段也必须重断**。原来判据里有 `specs.size > 1`，
         * 单行段（`specs.size == 1`）直接跳过 ⇒ 首行样式按放大后的字号**画**，
         * 列坐标却还是基准字号算出来的 ⇒ 整行右溢出。而 `::first-line` 覆盖的正是
         * 「整个第一行」，单行段里它就是整段 —— 缩放后可能变成两行，这才是对的。
         * 所以 `n` 在单行时取整段长度，而不是「第一行的字数」。 */
        val firstLine = firstLineStyle
        if (firstLine != null && isFirstLine &&
            kotlin.math.abs(firstLine.sizeScale - 1f) > 0.001f
        ) {
            val n = if (specs.size > 1) specs.first().text.length else text.length
            if (n > 0 && n <= text.length) {
                for (i in 0 until n) {
                    widthsArray[i] = (
                        widthsArray[i] * firstLine.sizeScale + firstLine.letterSpacingPx
                        ).coerceAtLeast(0f)
                }
                specs = buildLineSpecs(
                    text, textPaint, widthsArray, isFirstLine, indentChars, lineWidth,
                    widthAt = if (floatFrames.isEmpty()) null else flow::widthAt
                )
            }
        }
        if (BuildConfig.DEBUG) {
            LineBreakProbe.beatSpecs(
                specs.size,
                specs.count { PunctSets.isPost(it.words.firstOrNull() ?: "") }
            )
        }
        val lineCount = specs.size
        /* P4-12（D-10 块原子性）：**带边框/底色的卡片不许被页边界切开**。
         *
         * 判据不是「这段有没有盒子」，而是三条同时成立：
         * 1. 盒子上真的看得见东西（`isVisible`：底色/背景图/任意一条边框）；
         * 2. 本段**整段**在空白页上放得下（`total <= 0.95 页`）—— 放不下的长段落
         *    必须允许切分，否则一页放不下就会无限换页（死循环）；
         * 3. 本页已经排了别的内容（空页上「放不下」是伪命题，直接排就是了）。
         *
         * 满足就整段挪到下一页。做成「先量整段再决定」而不是「逐行看看还剩多少」，
         * 是因为逐行判断要等到切开的**那一刻**才发现 —— 那时前半段已经进了当前页，
         * 想撤回就得把行从 `textPage` 里摘掉，`chapterPosition` 也已累计，风险远大于收益。
         */
        if ((box != null && box.isVisible || keepTogether) &&
            lineCount > 1 && pendingTextPage.lines.isNotEmpty()
        ) {
            /* P4-14：行内有放大字号时段落实际更高，按基准估会低估。
             *
             * 🔴 P4-45：**必须用 `maxOfOrNull`**。`runs` 在绝大多数段落里是空的
             * （只有书里写了 `color`/`font-size`/`<b>` 之类的行内声明才有 run），
             * 而 `maxOf` 对空集合**直接抛 NoSuchElementException** ——
             * 这一段整个被下面的逐段兜底吞掉：真机表现是《道诡异仙》制作说明页
             * 卡片一路画到「参考：…」就没有了，既没有下边框也没有后面的
             * 「版权声明 / 注」，一页排完后面一大片空白。
             *
             * 触发条件是三条同时成立（所以平时看不出来）：盒子可见 + 本段不止一行
             * + 本页已经排了别的内容。短版权页/制作说明正好三条全中：
             * 小字号段落两行以上、容器卡片有底色、页上已经排了标题和前几行。
             * P4-26b 当年加的逐段 try/catch 只是把这个异常**藏起来**了 ——
             * 藏起来的表现就是「少一段，而且不报错」。 */
            val paraScale = (runs.maxOfOrNull { it.sizeScale } ?: 1f).coerceAtLeast(1f)
            val total = lineCount * lineBox * paraScale
            val remaining = visibleHeight - (durY - spaceBeforePx)
            if (total > remaining && total <= visibleHeight * 0.95f) {
                prepareNextPageIfNeed()
                /* 换页后把段前距补回来：`prepareNextPageIfNeed` 已把 `durY` 归零，
                 * 不补的话「跨页的卡片」会比同页的卡片顶得更高一截。 */
                durY = spaceBeforePx
            }
        }
        durY = when {
            //标题y轴居中
            emptyContent && textPages.isEmpty() -> {
                val textPage = pendingTextPage
                if (textPage.lineSize == 0) {
                    val ty = (visibleHeight - lineCount * textHeight) / 2
                    if (ty > titleTopSpacing) ty else titleTopSpacing.toFloat()
                } else {
                    var textLayoutHeight = lineCount * textHeight
                    val fistLine = textPage.getLine(0)
                    if (fistLine.lineTop < textLayoutHeight + titleTopSpacing) {
                        textLayoutHeight = fistLine.lineTop - titleTopSpacing
                    }
                    textPage.lines.forEach {
                        it.lineTop -= textLayoutHeight
                        it.lineBase -= textLayoutHeight
                        it.lineBottom -= textLayoutHeight
                    }
                    durY - textLayoutHeight
                }
            }

            isTitle && textPages.isEmpty() && pendingTextPage.lines.isEmpty() -> {
                when (imageStyle?.uppercase()) {
                    Book.imgStyleSingle -> {
                        val ty = (visibleHeight - lineCount * textHeight) / 2
                        if (ty > titleTopSpacing) ty else titleTopSpacing.toFloat()
                    }

                    else -> durY + titleTopSpacing
                }
            }

            else -> durY
        }
        /* P4-12：本段已排版到的字符位置（**含缩进**的坐标，与 `text` 同口径）。
         * runs 的偏移是「段落正文」坐标，比对时统一减掉 `indentChars`。 */
        var paraCharOffset = 0
        specs.forEachIndexed { lineIndex, spec ->
            val textLine = TextLine(isTitle = isTitle)
            if (fontPath != null) textLine.fontPath = fontPath
            /* P4-26b：段级字号缩放。快绘制与逐列绘制都按它缩放 paint 的 textSize。 */
            textLine.lineTextScale = textScale
            /* P4-21：书里写的段落文字色。绘制层据此上屏（夜间自动反色）——
             * 此前 `EpubParagraph.color` 解析、落盘都有，就是没人读到绘制层，
             * 于是「制作说明」的浅绿/浅紫字一直显示成主题色。 */
            textLine.bookColor = bookColor ?: 0
            prepareNextPageIfNeed(durY + lineBox)
            val lineText = spec.text
            val words = spec.words
            val widths = spec.widths
            val desiredWidth = widths.fastSum()
            /* P4-3：本行真正能用的宽度与起点。
             * 绕排区内的行变窄且（左浮动时）起点右移；区外的行恢复满宽。 */
            val lineInset = if (floatFrames.isEmpty()) 0f else flow.insetAt(lineIndex)
            val lineAvail = if (floatFrames.isEmpty()) lineWidth else flow.widthAt(lineIndex)
            /* 该行的标点压缩量（按簇对齐到 words），绘制必须减掉，
               否则"断行以为压了、绘制照全宽画"（上游只能整行均缩）。
               簇数在 [LineSpec] 构造时已校验，这里直接用。 */
            val lineCompress = spec.compress
            textLine.text = lineText
            textLine.textShadow = textShadow
            /* P4-16：书籍 CSS 的字距/词距。排版已经把它们折进字宽，绘制必须让 paint
             * 也知道 —— 挂在行上（每行都要），不能只挂首行。 */
            textLine.cssLetterSpacingPx = letterSpacingPx
            textLine.cssWordSpacingPx = wordSpacingPx
            /* P4-2：盒子帧。首行/末行标记决定这一行画不画上下边框与上下圆角。
             * P4-8：首行/末行携带段距延伸量，容器盒子的背景与左右边框
             * 要连续地画过段与段之间的空隙。 */
            if (box != null) {
                textLine.boxFrame = EpubBoxFrame(
                    box = box,
                    left = boxLeft,
                    right = boxRight,
                    firstLine = boxFirstLine && lineIndex == 0,
                    lastLine = boxLastLine && lineIndex == specs.lastIndex,
                    extendTop = if (lineIndex == 0) boxExtendTopPx else 0f,
                    extendBottom = if (lineIndex == specs.lastIndex) boxExtendBottomPx else 0f
                )
            }
            /* P4-3：绕排障碍只在**首行**挂 —— 图形/大字跨 N 行，但绘制对象只有一套，
             * 挂在首行既省内存（每行一个列表会让翻页时的绘制遍历多走 N 次空判断），
             * 也避免同一张图被画 N 遍。 */
            if (lineIndex == 0 && floatFrames.isNotEmpty()) {
                textLine.floatFrames = floatFrames
                textLine.floatContentStartX = contentStartX
            }
            val manualStartX = when (alignMode) {
                EpubParaAlign.CENTER -> (lineAvail - desiredWidth) / 2
                EpubParaAlign.END -> lineAvail - desiredWidth
                else -> null
            }
            if (manualStartX != null) {
                /* 整段对齐：每一行都按自身宽度摆放，**不做两端对齐** ——
                 * 拉伸会把居中的说明文字又撑成满行，看起来和普通正文没区别。
                 * `coerceAtLeast(0f)` 防超长行（一行装不下 desiredWidth）被推成负坐标。 */
                addCharsToLineNatural(
                    book, contentStartX, textLine, words, textPaint,
                    (manualStartX + lineInset).coerceAtLeast(0f), false, lineCompress, widths,
                    srcList, clickList, indentChars, lineAvail, lineInset
                )
            } else when (lineIndex) {
                0 if specs.size > 1 && !isTitle && isFirstLine -> {
                    //多行的第一行 非标题
                    addCharsToLineFirst(
                        book, contentStartX, textLine, words, textPaint,
                        desiredWidth, lineCompress, widths, srcList, clickList, indentChars,
                        lineAvail, lineInset
                    )
                }
                specs.size - 1 -> {
                    //最后一行、单行
                    //标题x轴居中
                    val startX = if (
                        isTitle &&
                        (isMiddleTitle || emptyContent || isVolumeTitle
                                || imageStyle?.uppercase() == Book.imgStyleSingle)
                    ) {
                        (lineAvail - desiredWidth) / 2
                    } else {
                        0f
                    }
                    addCharsToLineNatural(
                        book, contentStartX, textLine, words, textPaint,
                        startX + lineInset, !isTitle && lineIndex == 0, lineCompress, widths,
                        srcList, clickList, indentChars, lineAvail, lineInset
                    )
                }
                else -> {
                    if (
                        isTitle &&
                        (isMiddleTitle || emptyContent || isVolumeTitle
                                || imageStyle?.uppercase() == Book.imgStyleSingle)
                    ) {
                        //标题居中
                        val startX = (lineAvail - desiredWidth) / 2
                        addCharsToLineNatural(
                            book, contentStartX, textLine, words, textPaint,
                            startX + lineInset, false, lineCompress, widths, srcList, clickList,
                            indentChars, lineAvail, lineInset
                        )
                    } else {
                        //中间行
                        addCharsToLineMiddle(
                            book, contentStartX, textLine, words, textPaint,
                            desiredWidth, lineInset, lineCompress, widths, srcList, clickList,
                            lineAvail
                        )
                    }
                }
            }
            if (doublePage) {
                textLine.isLeftLine = absStartX < viewWidth / 2
            }
            /* P4-12：把行内样式挂到列上。放在装配**之后**（列已经对齐、压缩、缩进都定了），
             * 只写样式不改几何 —— 列坐标是断行/对齐算出来的真值，绘制层不许碰。 */
            /* P4-14：行内字号缩放必须吃进行高与基线。drawStyled 按 `textSize * sizeScale`
             * 画，若行高（`durY += lineBox`）与基线（`lineBase = lineBottom - 基准descent`）
             * 仍按基准字号算，放大字的字头会顶进上一行 —— 龙族/诡秘的「制作说明」页整页
             * 叠字、画廊「滑动切换，点击放大」字符互叠，全是这一个根因。
             * 浏览器 line-box 语义：行高取**行内最大字号**。 */
            var rowScale = 1f
            /* P4-14：首行样式只作用于本段第一行（`lineIndex == 0`），且排在 [runs]
             * **之前**落笔 —— 行内 `<span>` 是作者更具体的声明，优先级高于
             * `::first-line`（CSS 层叠里也是如此）。 */
            if (lineIndex == 0 && firstLineStyle != null) {
                rowScale = maxOf(rowScale, firstLineStyle.sizeScale)
                applyFirstLineStyle(textLine, firstLineStyle)
            }
            if (runs.isNotEmpty()) {
                rowScale = maxOf(
                    rowScale,
                    applyRunStyle(textLine, runs, paraCharOffset, indentChars)
                )
                paraCharOffset += lineText.length
            }
            calcTextLinePosition(textPages, textLine, stringBuilder.length)
            stringBuilder.append(lineText)
            val rowTextHeight = textHeight * rowScale
            val rowBox = lineBox * rowScale
            textLine.upTopBottom(
                durY + (rowBox - rowTextHeight) / 2f, rowTextHeight,
                scaledMetrics(fontMetrics, rowScale)
            )
            val textPage = pendingTextPage
            textPage.addLine(textLine)
            durY += rowBox
            if (textPage.height < durY) {
                textPage.height = durY
            }
        }
        if (applyParagraphSpacing) {
            durY += textHeight * paragraphSpacing / 10f
        }
    }

    /**
     * 结构化章节排版（P2-4）。
     *
     * 与压平路径（`contents.forEach`）的分工：
     * - 段落边界来自 EPUB 的块级结构，不再是「`\n` 切分」；
     * - 缩进/对齐/段距/字号逐段来自书籍 CSS，不再是全局 `paragraphIndent`；
     * - **断行仍然走 [preciseSpecs]**（A3-A6 一行没变），所以禁则/压缩/中西间距
     *   在结构化下同样生效 —— 这是「只借 L2/L3」路线的前提。
     *
     * @return 章节字数（与压平路径同一算法，读者看到的字数不能因为换了路径而变）
     */
    /**
     * 背景图预取（P4-2）。
     *
     * 绘制层的 `ImageProvider.getImage` 是**同步且只读**的：它只查本地缓存文件，
     * 没有就返回内置的错误占位图。正文插图之所以能用，是因为排版时为了算尺寸
     * 调过 `getImageSize`（内部 `cacheImage` 会真的去下载/解 zip）。
     * 背景图不参与任何尺寸计算，不预热就永远是占位图 —— 而且错误图会被写进
     * LRU 缓存，后续绘制一直命中错误图，看起来像「设置没生效」。
     *
     * 上限 8 张：一页最多也放不下更多底图，多出来的放弃预热（绘制时再补）。
     * 任何异常都咽掉：拿不到背景图只影响观感，不能拖垮整章排版。
     */
    private suspend fun warmBackgroundImages(
        book: Book,
        chapter: StructuredChapter
    ) {
        val paragraphs = chapter.paragraphs
        val hrefs = sequence {
            /* P4-7c：页面背景优先（它铺满整页，拿不到占位图最显眼）。
             * 从**章节**上取而不是从段落上取 —— 空章（整页一张底图）没有段落可扫，
             * 不预热就永远画成占位图。 */
            chapter.pageBackground
                ?.background?.imageHref
                ?.takeIf { it.isNotBlank() }
                ?.let { yield(it) }
            /* P4-30：分区间的背景图也要预热 —— 翻到第二个文件那几页时
             * 才去解压底图，用户就会先看到一页占位图。 */
            yieldAll(
                chapter.backgrounds.asSequence()
                    .mapNotNull { it.background.background.imageHref?.takeIf { h -> h.isNotBlank() } }
            )
            yieldAll(
                paragraphs.asSequence()
                    .mapNotNull { it.box?.background?.imageHref?.takeIf { h -> h.isNotBlank() } }
            )
        }.distinct().take(8).toList()
        for (href in hrefs) {
            runCatching { ImageProvider.getImageSize(book, href, ReadBook.bookSource) }
        }
    }

    /**
     * 百分比 margin/padding 按当前版心宽折算（P4-20）。
     *
     * ## 为什么必须在排版层做
     *
     * CSS 的百分比 `margin`/`padding` 相对**包含块宽度**，而版心宽要到打开阅读界面
     * 才知道，并且会随字号、页边距、横竖屏一直变 —— 解析期的结果不能直接写进缓存。
     * 所以解析层只存比例，这里每次排版按 `visibleWidth` 现算。
     *
     * ## 为什么集中成一个入口
     *
     * 下游有六处直接读 `box.margin.leftPx`（行宽收窄、盒子左右边、段距、叠缝……）。
     * 在这里把比例**折进 `margin`/`padding` 的 px 字段**，六处一行都不用改，
     * 也不会出现「有的地方按百分比、有的地方按 0」的半吊子状态。
     *
     * ## 垂直方向为什么单独补段距
     *
     * 段距（`spaceBeforeEm`/`spaceAfterEm`）是解析期按 px margin 算好并落盘的，
     * 里面不含百分比部分；而 [EpubBox.resolvedFor] 只改盒子的 margin 字段，
     * 不会回头改段距。所以这里补一条 `比例 × 版心宽 / 行高`，
     * 且**不套 `maxSpaceEm` 上限** —— 上限是给「书里写了 3em 段距」防呆的，
     * 而 `.book-title{margin:125% auto 0}` 那种「把标题推到版面下半页」是作者的
     * 显式版式意图，压到 3em 就等于没做。
     */
    private fun resolvePercentBox(para: EpubParagraph): EpubParagraph {
        val box = para.box
        val container = para.containerBox
        val boxHasRatio = box != null &&
            (!box.marginRatio.isZero || !box.paddingRatio.isZero)
        val containerHasRatio = container != null &&
            (!container.marginRatio.isZero || !container.paddingRatio.isZero)
        if (!boxHasRatio && !containerHasRatio) return para
        val width = visibleWidth.toFloat()
        val lineHeight = contentPaintTextHeight
        fun em(px: Float) = if (lineHeight > 0f) px / lineHeight else 0f
        var before = para.spaceBeforeEm
        var after = para.spaceAfterEm
        /* 用户在版式设置里选了「完全跟随设置」时，书籍的段距一律不看 ——
         * 百分比 margin 的**垂直**部分属于段距，跟着同一个开关走。
         * 水平缩进不归这个开关管：它决定盒子画在哪，盒子本身仍要照书显示。 */
        val useVertical = epubLayoutSource.useBookSpacing
        if (useVertical && box != null) {
            before += em((box.marginRatio.top + box.paddingRatio.top) * width)
            after += em((box.marginRatio.bottom + box.paddingRatio.bottom) * width)
        }
        /* 容器盒的垂直留白在 builder 里被补到「首段前 / 末段后」（见
         * `EpubParagraphBuilder.applyContainerBox` 规则 3），这里跟着同一个口径。 */
        if (useVertical && container != null) {
            if (para.containerFirst) {
                before += em((container.marginRatio.top + container.paddingRatio.top) * width)
            }
            if (para.containerLast) {
                after += em((container.marginRatio.bottom + container.paddingRatio.bottom) * width)
            }
        }
        return para.copy(
            spaceBeforeEm = before,
            spaceAfterEm = after,
            box = box?.resolvedFor(width),
            containerBox = container?.resolvedFor(width)
        )
    }

    private suspend fun setTypeStructured(
        book: Book,
        chapter: StructuredChapter,
        imageStyle: String?,
    ): Int {
        warmBackgroundImages(book, chapter)
        val paragraphs = chapter.paragraphs
        /* P4-30b：一章跨多个 xhtml 时每个文件各自的页面底色，按**段落下标**推进。
         * 下标是解析期就定好的（`EpubChapterBackground.startParagraph`），
         * 与「产生了文本行的段落序号」无关 —— 后者会被图片段拉偏（见 [TextPage.chapterBackground]）。 */
        val backgrounds = chapter.backgrounds
        layoutBackground = EpubChapterBackground.at(backgrounds, 0)
        /* 首段之前的页（阅读器标题页 / 空页）用第一个区间的底色：
         * 否则标题会孤零零压在白底上，正文一翻才变土黄。 */
        if (backgrounds.isNotEmpty()) pendingTextPage.chapterBackground = layoutBackground
        var wordCount = 0
        /* D-05：跨页图的右半由左半一起画掉，轮到它自己时直接跳过（不产生任何行）。 */
        var skipSpreadRight = false
        /* P4-26b：逐段兜底的熔断计数（每章重置）。 */
        var paragraphFailures = 0
        paragraphs.forEachIndexed { index, rawPara ->
            currentCoroutineContext().ensureActive()
            /* P4-30b：先把底色推进到「本段所属的文件」。
             *
             * 必须在任何分行/建页之前做 —— 区间切换时解析期已经给这一段打了
             * `page-break-before`，新页正是在下面 `setTypeText` 里创建的，
             * 晚一步推进，新页就会盖上上一页的底色（真机症状：简介页两页，
             * 第二页底色对、第一页还是上一页的白）。
             *
             * `lines.isEmpty()` 那笔：上一段恰好排满页时，新页在**上一段末尾**
             * 就已经建好了（那时底色还是旧的），这里补盖一次。 */
            layoutBackground = EpubChapterBackground.at(backgrounds, index)
            if (pendingTextPage.lines.isEmpty()) {
                pendingTextPage.chapterBackground = layoutBackground
            }
            /* P4-20：百分比 margin/padding 在这一行统一折成像素。下面的所有分支
             * （图片/图集/H-R/文本）拿到的 `para` 都已经没有比例字段，
             * 六处 `box.margin.leftPx` 之类的消费点一个都不用改。 */
            val para = resolvePercentBox(rawPara)
            /* P4-26b：**逐段兜底**而不是整章兜底（#53 的升级）。
             *
             * 真机现象：《诡秘之主》制作说明页只显示「制作说明」标题 + 边框卡片，
             * 后面正文/分隔线全没了，下一章（introduction）也不显示 —— 整章兜底下
             * 「异常之前的行保留」，但异常发生在第 2 段 ⇒ 整章等于只剩标题，
             * 且**后续章节不受影响**这件事其实用户看不到（他以为被截断了）。
             *
             * 一段排版失败不该吞掉后面所有段：单段 try/catch，记**段级上下文**
             * （下标/类型/className/文本头）进 AppLog，失败段落跳过、后续继续。
             * 连续失败 5 次说明排版状态可能已经坏了（pendingTextPage/stringBuilder），
             * 这时才升级成整章中断（rethrow 给外层兜底）。
             *
             * 🔴 跳过的段落必须维持守恒：文本段补 `\n`（与正常路径一致）、HR 段补
             * 占位符 —— 不补的话后面所有行的 `chapterPosition` 集体前移，
             * 进度条、选中、朗读都会错位。 */
            try {
                when (para.type) {
                EpubParaType.IMAGE -> {
                    if (skipSpreadRight) {
                        skipSpreadRight = false
                    } else {
                        // 图片段不产生文本行，也不吃 `\n`（守恒判据的 +1 只属于文本段）
                        val src = para.imageSrc
                        if (!src.isNullOrEmpty()) {
                            /* D-05：双页模式下，`spread-left` + `spread-right` 合成一幅跨页图。
                             * 单页模式不做（两半各自独占一页才是多看单页的观感）。 */
                            val right = spreadRightOf(paragraphs, index, para)
                            /* 🔴 P4-16 复核：拼合**失败必须回退**。原来只看 `right != null`
                             * 就把 `skipSpreadRight` 置位，而 `setTypeStructuredSpread`
                             * 内部有一串提前 return（图缺失 / 尺寸为 0 / 算不出缩放）；
                             * 一旦走到，左半没画、右半又被跳过 ⇒ **整张跨页图消失**。
                             * 改成「画成了才算拼合成功」，否则按普通图片段画左半，
                             * 右半照常走它自己的一次迭代（不再 skip）。 */
                            if (right != null && setTypeStructuredSpread(book, src, right)) {
                                skipSpreadRight = true
                            } else {
                                setTypeStructuredImage(
                                    book = book,
                                    para = para,
                                    src = src,
                                    imageStyle = imageStyle,
                                    hasMore = index < paragraphs.lastIndex
                                )
                            }
                        }
                    }
                }

                /* P4-11：图集 = 独占一页 + 页内横向翻帧（多看语义）。
                 * 不吃 `\n`：它不是文本段，和其它图片一样只占一个字符位。 */
                EpubParaType.GALLERY -> {
                    val gallery = para.gallery
                    if (gallery != null && !gallery.isEmpty) {
                        setTypeGallery(
                            book = book,
                            gallery = gallery,
                            hasMore = index < paragraphs.lastIndex,
                            /* P4-33：容器 `margin-top`（`.gallery-pic{margin:8em 0 .5em}`）。
                             * 图集整块收成一段，容器不产段 ⇒ 这段边距本来无处安放，
                             * 图贴死在页眉下（未做项 #4）。 */
                            spaceBeforeEm = para.spaceBeforeEm
                        )
                    }
                }

                /* P4-11：音视频块。 */
                EpubParaType.MEDIA -> {
                    if (para.media != null) {
                        setTypeMediaBlock(book, para)
                    }
                }

                EpubParaType.HR -> {
                    /* 分隔线：压平路径把它变成 `HR_PLACE_CHAR` 一个字符 + 一条
                     * `TextHtmlColumn(HR_PLACE_STR)` 画 3px 横线。结构化路径没有那个字符
                     * （`<hr>` 在压平里是块级 ⇒ 只剩 `\n`），所以在这里**自己造一行**：
                     * 一个横跨版心的 Html 列，行文本仍记一个占位字符 —— 页码/进度按行文本
                     * 偏移计算，行里一个字符都没有会让 `chapterPosition` 少算一位。 */
                    setTypeStructuredRule(para)
                    stringBuilder.append(HR_PLACE_CHAR)
                    pendingTextPage.lines.lastOrNull()?.isParagraphEnd = true
                }

                else -> {
                    /* P4-52：空盒子段 —— `<p class="fg"></p>` 这种「只有边框、没有字」
                     * 的分隔线。它不占字符，所以**不 append `\n`**（解析层也没给它
                     * 记字符，守恒口径一致：进度/选中偏移不变）。 */
                    if (para.text.isEmpty() && para.box?.isVisible == true) {
                        setTypeStructuredEmptyBox(para)
                        pendingTextPage.lines.lastOrNull()?.isParagraphEnd = true
                    } else {
                    /* `fullText` 而不是 `text`：首字下沉的字符被摘到 floats 里，
                     * 用 text 会让本书字数统计少一个字/段（P4-3）。 */
                    wordCount += para.fullText.replace(noWordCountRegex, "").length
                    /* P4-10：表格行走列模型，普通段走常规结构化排版。 */
                    if (para.isTableRow) {
                        setTypeStructuredTableRow(book, para)
                    } else {
                        setTypeStyledText(book, para, imageStyle)
                    }
                    pendingTextPage.lines.lastOrNull()?.isParagraphEnd = true
                    stringBuilder.append("\n")
                    }
                }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val context = "结构化段落排版失败(#$index type=${para.type}" +
                    " class=${para.className} src=${para.imageSrc}" +
                    " text=${para.text.take(24)})"
                paragraphFailures++
                if (paragraphFailures >= 5) {
                    AppLog.put("$context —— 连续失败 $paragraphFailures 次，疑似排版状态已坏，整章中断", e)
                    throw e
                }
                AppLog.put("$context，跳过该段继续", e)
                /* P4-45：失败段必须能在**日志包**里看见。
                 * 此前只进 `AppLog`（`logs.zip` 里的 appLog-*.txt 是异步刷盘的，
                 * 崩溃/杀进程时常常缺最后几条），而 `FqProbe` 走 logcat 立刻可见。
                 * 「少一段、不报错、卡片开口」这种症状没有这一行根本定不了位。 */
                FqProbe.log("$context 跳过 异常=${e::class.java.simpleName}: ${e.message}")
                /* 守恒补位：文本段补 `\n`、HR 段补占位符（与正常路径逐字一致）；
                 * 图片/图集/音视频本来就不进 stringBuilder，不用补。 */
                when (para.type) {
                    EpubParaType.HR -> stringBuilder.append(HR_PLACE_CHAR)
                    EpubParaType.BODY, EpubParaType.HEADING -> stringBuilder.append("\n")
                    else -> Unit
                }
            }
        }
        /* P4-43 取证：把「结构化页显示不全」的三种可能一次分离。
         *
         * 用户报《道诡异仙》制作说明页「下面少一部分」，而同一页的解析结果
         * （8 段全在容器盒内、圆角/边框/内边距都对）在单测里是全绿的 ——
         * 说明要么段落被排版层跳过、要么这章本来就被切成了两页、要么容器盒没闭合。
         *
         * - `段/失败`：解析给了几段、排版跳过几段（失败段另有段级 AppLog）；
         * - `页`：这章切成几页。**是 1 页还少内容 = 绘制/裁剪问题**；
         *   大于 1 页就有可能是「只看了第一页」；
         * - `容器段/首/末`：认领容器盒的段数，以及其中带「首段」「末段」标记的数量。
         *   首>0 而末=0 就是卡片只开头不封口（P4-43 改的正是这条）。
         *
         * 每章一条，不会刷屏。 */
        /* P4-45：章尾收口 —— 容器卡片「末段」缺失时的最后一道保险。
         *
         * 解析层已经把 `containerLast` 打在区间末段上，但只要那一段因为**任何**原因
         * 没进入这一页（排版异常被逐段兜底吞掉、图片段提前 return、状态异常……），
         * 这一组盒子就没人画下边框和下圆角：真机表现是卡片一路画到最后一个可见行、
         * 底边是一条直角硬线，下面什么都没有。
         *
         * 章尾不存在「下一页接着画」，所以此刻仍未闭合的盒子一定要在这里收口 ——
         * 补一条 `lastLine` 只是让最后一行多画一条下边框，比「卡片开口」安全得多。
         *
         * 🔴 P4-46 两处收紧：
         * 1. 从**最后一页往回**找（不是只看 `pendingTextPage`）。章尾可能多出一个
         *    空页（`page-break-after` / 图片段收尾），那时 `pendingTextPage` 里一行盒子
         *    都没有，这道保险等于没装；
         * 2. 连同 `extendBottom` 一起补。只补 `lastLine` 只能让下边框/下圆角出现，
         *    容器 `padding-bottom` 那截留白仍然是空的 —— 真机上就是「边线有了，
         *    但卡片比该有的矮一截」。延伸量取盒自己的 `padding/margin` 底边之和，
         *    与 builder 折进末段 `spaceAfterEm` 的口径同源（那里也是这两项相加）。
         *
         * 🔴 P4-47：从「章尾那一个盒子」推广成**整章每一个盒子**。
         *
         * 真机第四次反馈仍然是「卡片最后一个字下面直角硬切」，而上一版三条路径
         * （断行下标 / 端点补标 / 章尾收口）**按理都该生效**——说明它们共同的假设
         * 「能算出哪一行是盒子最后一行」本身不可靠。现在改成完全不猜：
         * 对每一页取「盒子在本页出现的最后一行」，再看**下一页有没有同一个盒子**
         * （对象身份比较，见 [BoxGroup.closingRows]）；下一页没有 ⇒ 它就该在这里闭口。
         *
         * 这一条覆盖的不只是章尾：卡片结束在页面中间（后面接普通正文）也成立 ——
         * 那正是「章尾收口」永远够不到的情况。 */
        val allPages = ArrayList<TextPage>(textPages.size + 1).apply {
            addAll(textPages)
            add(pendingTextPage)
        }
        /* P4-51：章级账本，把「盒子实例在整章的第一行/最后一行」一次性钉死。
         * 取代此前的「按页 + 看下一页」收口 —— 那条判据依赖页序与连续段，
         * 真机上仍有漏网（《道诡异仙》制作说明页连着五轮「底部直角硬切」）。 */
        finalizeBoxEdges(allPages)
        FqProbe.log(
            "结构化对账 段=${paragraphs.size} 失败=$paragraphFailures" +
                " 页=${textPages.size + 1} 字=$wordCount" +
                " 容器段=${paragraphs.count { it.containerBox != null }}" +
                " 首=${paragraphs.count { it.containerFirst }}" +
                " 末=${paragraphs.count { it.containerLast }}" +
                " 可用高=$visibleHeight 版心宽=$visibleWidth" +
                /* P4-44：排版用的「渲染视图高」必须等于屏幕高。若这里明显小于
                 * 屏幕（例如只有 1/3），就是排版尺寸没跟上视图尺寸 ——
                 * 真机表现正是「一页排到屏幕小半截、下面空一大片」。 */
                " 视图高=${ChapterProvider.viewHeight + ChapterProvider.contentTopInset +
                    ChapterProvider.contentBottomInset}" +
                " 视图宽=${ChapterProvider.viewWidth}" +
                " 顶让=${ChapterProvider.contentTopInset}/${ChapterProvider.contentBottomInset}" +
                " 边距=$paddingTop/$paddingBottom" +
                " 优化渲染=${AppConfig.optimizeRender}" +
                " 刘海=${ChapterProvider.contentLeftInset}/${ChapterProvider.contentRightInset}"
        )
        /* P4-44 取证：小章节（制作说明/版权页这种）逐页 dump 行数与占用高度。
         * 判读：某页 `行` 很少而 `高` 远小于可用高 ⇒ 这一页被提前截断
         * （下一页还有内容）；行数正常但真机只显示一半 ⇒ 绘制/裁剪问题。 */
        if (textPages.size <= 3) {
            (textPages + pendingTextPage).forEachIndexed { i, p ->
                FqProbe.log(
                    "页${i + 1}/${textPages.size + 1} 行=${p.lineSize} 高=${p.height.toInt()}" +
                        " 首=${p.lines.firstOrNull()?.text?.take(10)}" +
                        " 末=${p.lines.lastOrNull()?.text?.take(10)}"
                )
            }
        }
        return wordCount
    }

    /**
     * 结构化图片块（P2-7 多看语义 + P2-8 图片样式）。
     *
     * 与压平路径的 `setTypeImage` **刻意分成两个函数**：那个函数的三种分支
     * （`FULL`/`SINGLE`/默认）已被真机反复校准，加参数进去会同时改动老路径的手感；
     * 这里重写一份、只服务结构化，老路径一个字节都不动。
     *
     * ## 尺寸决策顺序（先具体、后笼统）
     *
     * 1. **出血**（`duokan-bleed`）→ 宽度 = 版心 + 被出血那几侧的页边距，画到屏幕物理边缘；
     * 2. **独占页语义**（`image-single` / `gallery-cell` / `page-fullscreen`）或阅读器设成「单图」→ 宽度 = 版心；
     * 3. **作者宽度百分比**（`img{width:60%}`）→ 按版心折算；
     * 4. 其余 → 自然尺寸，**只缩不放**（放大等于用算法糊图，多看也不放大）。
     *
     * ## 高度与垂直位置
     *
     * - 超过可用高度就等比缩；
     * - 单图/图集单元竖直居中（多看系都这样，图在页中间才像"插图页"）；
     * - 出血图顶到屏幕（`EDGE_TOP` 时 lineTop 直接置 0，绕过 `paddingTop`）。
     *
     * @param hasMore 后面还有没有内容 —— 独占页的图**之后**要换页，但章末最后一张图
     *   不能换页（否则会多出一张空白页，翻页时看得见）。
     */
    private suspend fun setTypeStructuredImage(
        book: Book,
        para: EpubParagraph,
        src: String,
        imageStyle: String?,
        hasMore: Boolean
    ) {
        val size = ImageProvider.getImageSize(book, src, ReadBook.bookSource)
        if (size.width <= 0 || size.height <= 0) return
        /* 1×1 之类的透明占位图（多看模板用来撑间距）直接跳过：
         * 画出来是一条 1px 的线，只会把正文顶开一点，不如不画。 */
        if (size.width <= 4 && size.height <= 4) return

        val kind = para.imageKind
        val bleed = para.bleedEdges
        /* 图标级小图（宽高都 < 80px，与压平路径判据一致）：书里把它们当**行内**图用
         * （表情、装饰符、脚注小喇叭）。P4-5 起真正夹在文字中间的那些已经走行内图通路
         * （`EpubParagraph.imageSrcs` → 占位符 → `ImageColumn`），**到不了这个分支**。
         * 还留在这里的是「独占一段的小图」（`<p><img></p>` 这类没有相邻文字的写法）：
         * 按自然尺寸单独占一行 —— 至少不丢图，但**不加段距**，
         * 否则一段里三个图标会拉开一整屏。 */
        val isIcon = size.width in 1 until 80 && size.height in 1 until 80
        /* 🔴 书籍语义优先，阅读器设置只兜底。
         *
         * 以前这里 `imageStyle == 单图` 是无条件参与的，后果很具体：
         * 用户在阅读界面把「图片样式」设成**单图**之后，书里**每一张**插图（包括正文
         * 段落间的小插图）都被判成独占页 ⇒ 图前换页、图后换页，正文被切成两半，
         * 表现为「图片直接导致章节内容重开一页」。
         *
         * 判据：书自己声明了语义（`duokan-image-single` / `-gallery-cell` /
         * `-page-fullscreen` / `duokan-bleed`）就听书的；只有 `PLAIN`（书没声明）时
         * 才让阅读器的「单图/全宽」生效 —— 那时用户设置是唯一的意图来源。 */
        val kindOwnsLayout = kind != EpubImageKind.PLAIN
        val singleStyle = !kindOwnsLayout && imageStyle.equals(Book.imgStyleSingle, true)
        val fullStyle = !kindOwnsLayout && imageStyle.equals(Book.imgStyleFull, true)
        /* 🔴 `duokan-bleed` **不在** `ownPage` 里（P4-7 修正）。
         *
         * 出血只说明「这张图要越过页边距画到屏幕边缘」，与「占掉整页」是两件事。
         * 之前把 `bleed != 0` 并进独占页，后果正是真机上看到的：多看制书几乎每章开头
         * 都有一条 `div.logo{duokan-bleed:lefttopright}` 的小装饰条，排完图就强制换页，
         * 于是「图下面直接分页，可图本身才占屏幕五分之一」。
         *
         * 出血图之后**不换页**：正文紧跟着排。真正占满整页的出血图（卷首大图）
         * 高度等于可用高度，`durY` 自然落到页底，下一段自己会换页 —— 不需要额外规则。
         *
         * 但**上出血**是例外：它的 y 被钉在屏幕顶端（`lineTop = -contentTopInset`），
         * 若当前页已经有正文就会直接盖上去 ⇒ 必须从新页开始（见 `startsNewPage`）。 */
        val ownPage = kind.needsOwnPage || singleStyle

        val bleedLeft = (bleed and EpubDuokanCompat.EDGE_LEFT) != 0
        val bleedRight = (bleed and EpubDuokanCompat.EDGE_RIGHT) != 0
        val bleedTop = (bleed and EpubDuokanCompat.EDGE_TOP) != 0
        val bleedBottom = (bleed and EpubDuokanCompat.EDGE_BOTTOM) != 0

        // 🔴 `visibleWidth`/`visibleHeight` 是 Int：混着 Float 算会把 when 推成
        // `Number & Comparable<*>`，报一堆看不懂的「candidates not applicable」
        val contentWidth = visibleWidth.toFloat()
        val contentHeight = visibleHeight.toFloat()
        val naturalW = size.width.toFloat()
        val naturalH = size.height.toFloat()
        // 🔴 页边距是 Int（px），这里全程按 Float 算：`if (…) paddingLeft else 0f` 会因
        // Int/Float 混用推成 `Comparable<*> & Number` 而编译失败
        val bleedExtraWidth =
            (if (bleedLeft) paddingLeft.toFloat() else 0f) +
                (if (bleedRight) paddingRight.toFloat() else 0f)
        var width = when {
            bleed != 0 -> contentWidth + bleedExtraWidth
            kind.needsOwnPage || fullStyle -> contentWidth
            para.widthPercent > 0f -> contentWidth * para.widthPercent / 100f
            /* P4-26b：HTML 属性写死的 px 展示宽（`<img width="120">`）。EPUB 的 CSS px
             * 是设备无关像素，按 dp 折成物理 px 才与多看观感一致（120px ≈ 1/3 屏宽），
             * 再夹到版心内防溢出。优先级压在百分比之下：百分比是更明确的声明。 */
            para.attrWidthPx > 0f -> (para.attrWidthPx.dpToPx()).coerceAtMost(contentWidth)
            else -> minOf(naturalW, contentWidth)
        }
        if (width <= 0f) return
        var height = naturalH * width / naturalW
        /* 高度上限：出血顶到底时可用高度也变大（页眉页脚/状态栏/导航栏也被图盖住）。
         * P4-4 起渲染视图铺满整页，所以可用高度要把上下被页眉页脚盖住的那两段加回来。 */
        val topBleedExtra = if (bleedTop || kind == EpubImageKind.FULLSCREEN) {
            paddingTop.toFloat() + ChapterProvider.contentTopInset.toFloat()
        } else {
            0f
        }
        /* P4-14：全屏图（`duokan-page-fullscreen` / SVG 封面）与**下出血同权**。
         *
         * 它的 `bleed` 往往是 0（SVG 写法里没有 `duokan-bleed` 这个属性），但语义是
         * 「铺到屏幕物理边缘」。只按 `bleedBottom` 给额外高度的话，`maxHeight` 就停在
         * 版心下沿 ⇒ 图顶到了状态栏上沿、却在下边留下 `paddingBottom + 导航栏 inset`
         * 那么一条 —— 那条带子透出来的正是 `PageView.vwRoot` 上用户自己设的阅读背景色
         * （真机 #7：图片已经全屏了，底部还有一块背景色压着）。 */
        val bottomBleedExtra = if (bleedBottom || kind == EpubImageKind.FULLSCREEN) {
            paddingBottom.toFloat() + ChapterProvider.contentBottomInset.toFloat()
        } else {
            0f
        }
        val maxHeight = contentHeight + topBleedExtra + bottomBleedExtra
        if (height > maxHeight) {
            width *= maxHeight / height
            height = maxHeight
        }
        /* P4-8/P4-22：全屏图（`duokan-page-fullscreen` / SVG 封面）铺满整页。
         *
         * 🔴 基准必须是**物理屏幕**，不是版心。
         * 旧写法用 `contentWidth`（版心宽，已扣掉左右页边距）算缩放，
         * 而高度侧用的是含页眉页脚补偿的 `maxHeight`。两者口径不一致的后果真机可见：
         * 《诡秘之主》的 SVG 封面（1000×1333）在 9:19.5 的屏上，宽度只铺到版心
         * 那 78%，上下各留一条黑边 —— 看上去就是「封面还是没全屏」。
         *
         * P4-27：**语义从 cover 改回 meet（不裁剪）**。用户明确要求「封面完整显示、
         * 不裁剪，宽度优先或高度优先都行」；这也是书里自己写的
         * `preserveAspectRatio="xMidYMid meet"` —— cover 会把封面左右的金框裁掉。
         * 于是两个方向各算一个比例取**小**者：整张图一定落在屏幕内，
         * 比例差出来的部分用背景色在上下/左右留白（居中，见下方 lineTop / start）。
         */
        if (kind == EpubImageKind.FULLSCREEN) {
            val screenW = contentWidth + paddingLeft.toFloat() + paddingRight.toFloat()
            val screenH = maxHeight
            val fitScale = if (screenW > 0f && screenH > 0f && naturalW > 0f && naturalH > 0f) {
                minOf(screenW / naturalW, screenH / naturalH)
            } else {
                1f
            }
            width = naturalW * fitScale
            height = naturalH * fitScale
        }

        // ---- 分页 ----
        /* `startsNewPage`：必须从页顶开始的三种图 —— 独占页语义、阅读器「单图」、
         * 以及**上出血**（y 被钉在屏幕顶端，页里已有内容就会盖上去）。 */
        val startsNewPage = ownPage || bleedTop
        if (startsNewPage && pendingTextPage.lines.isNotEmpty()) {
            prepareNextPageIfNeed()
        } else if (!startsNewPage && durY + height > contentHeight) {
            prepareNextPageIfNeed(durY + height)
        }
        if (!isIcon && para.spaceBeforeEm > 0f) {
            durY += contentPaintTextHeight * para.spaceBeforeEm
        }
        /* 竖直居中（仅当本页还空着，否则会盖住上面的正文）。
         * P4-7：全屏页（`duokan-page-fullscreen` / SVG 封面）也居中 ——
         * 封面图的比例几乎不可能正好等于屏幕比例，不居中就会贴顶、下方一条大空白。 */
        if ((kind == EpubImageKind.SINGLE || kind == EpubImageKind.GALLERY_CELL ||
                kind == EpubImageKind.FULLSCREEN || singleStyle) &&
            pendingTextPage.lines.isEmpty() && height < contentHeight
        ) {
            durY = (contentHeight - height) / 2f
        }

        // `absStartX`/`paddingTop` 都是 Int（px），这里先转 Float 再参与几何计算
        val absStartXf = absStartX.toFloat()
        val paddingTopF = paddingTop.toFloat()
        /* 🔴 P4-4：上出血要画进「状态栏 + 页眉」那一带。
         *
         * 内容视图的 `y = 0` 是页眉下边缘，`y = -contentTopInset` 才是屏幕顶端 ——
         * 所以「顶到屏幕」在本坐标系里就是负值。改造前这里写 0f，等于顶到页眉下方，
         * 状态栏那一条永远是背景色（用户看到的「空白」）。
         * 左右同理：`slotLeft` 的下限是 0（内容视图左边缘 = 屏幕左边缘）。 */
        val lineTop = if (bleedTop) {
            /* P4-8：上出血顶到屏幕物理顶端（含状态栏）。 */
            -ChapterProvider.contentTopInset.toFloat()
        } else if (kind == EpubImageKind.FULLSCREEN) {
            /* P4-27：全屏图现在是 meet（不裁剪）⇒ 高度可能小于屏幕，要**竖直居中**，
             * 否则封面贴着状态栏、下面空一大块。基准同样是屏幕盒：
             * 屏幕顶端是 `-contentTopInset`，可用高度是 `maxHeight`。 */
            -ChapterProvider.contentTopInset.toFloat() +
                    ((maxHeight - height) / 2f).coerceAtLeast(0f)
        } else {
            durY + paddingTopF
        }
        val slotLeft = if (bleedLeft) (absStartXf - paddingLeft).coerceAtLeast(0f) else absStartXf
        // 出血时"槽"就是图本身（宽度已含页边距），否则槽是版心
        val slotWidth = if (bleed != 0) width else contentWidth
        val start = when (para.align) {
            EpubParaAlign.START -> slotLeft
            EpubParaAlign.END -> slotLeft + slotWidth - width
            // 图片默认居中：多看系的插图都居中，JUSTIFY 对图片没有意义
            else -> slotLeft + (slotWidth - width) / 2f
        }

        val textLine = TextLine(isImage = true)
        textLine.text = " "
        textLine.lineTop = lineTop
        durY = lineTop - paddingTop + height
        textLine.lineBottom = durY + paddingTop
        /* P4-2：图片容器也可能有底色（`.duokan-image-gallery{background:#f5f5f5}`）——
         * 图集单元和整页底图就靠它。盒子横向按 margin 内缩，
         * **纵向不吃 padding**：图片段的可用高度是排版时按图片尺寸算出来的，
         * 这里再加 padding 会把图挤出页面（要加就得回到上面的尺寸决策里重算，
         * 那是另一片的活）。
         *
         * P4-7c：**优先画容器盒子**。`<div class="duokan-image-gallery-cell">` 自带
         * `border:1px solid`，而 cell 的第一项就是 `<img>` —— builder 把容器盒下放到了
         * 图段与图题段上。以前这里只认 `para.box`（段自己的盒），结果图没框、
         * 下面的图题却画着左右和下边框，视觉上是一个「上面开口的框」套在图题上，
         * 图被甩在框外 —— 这就是「画廊渲染的不对」。
         * 取 `containerBox ?: box`：两者同时存在时容器在外层，画它才连得起来。 */
        val imageBox = para.containerBox ?: para.box
        val imageBoxIsContainer = para.containerBox != null
        imageBox?.let { b ->
            textLine.boxFrame = EpubBoxFrame(
                box = b,
                left = absStartXf + b.margin.leftPx,
                right = absStartXf + visibleWidth.toFloat() - b.margin.rightPx,
                /* 容器盒跨多段时，上边框只画在第一段、下边框只在末段 ——
                 * 图题/图注那几段各自会按自己的 first/last 接着画，合起来才是一个整框。 */
                firstLine = if (imageBoxIsContainer) para.containerFirst else true,
                lastLine = if (imageBoxIsContainer) para.containerLast else true
            )
        }
        val imgClick = para.imageClicks.firstOrNull()?.ifEmpty { null }
        textLine.addColumn(
            /* P4-6：孤立成段的脚注图标（`<p><a href="#fn"><img note.png></a></p>`）也带点击动作。
             * 正常书里脚注都走行内路径（builder 对脚注锚点强制行内），这条是兜底：
             * 万一锚点位置特殊走了独立图片段，点了也不该没反应。 */
            ImageColumn(
                start = start,
                end = start + width,
                src = src,
                click = imgClick
            )
        )
        /* 排查探针（P4-38）：独立图段的命中矩形。
         * 命中测试是 `y ∈ (lineTop, lineBottom) && x ∈ (start, end+20dp)`；
         * 这里把四个边界和图宽一起打出来，宽度为 0 / 行高与图高不符一眼可见。 */
        if (!imgClick.isNullOrBlank()) {
            FqProbe.log(
                "图段 y=[${textLine.lineTop.toInt()},${textLine.lineBottom.toInt()}]" +
                    " x=[${start.toInt()},${(start + width).toInt()}]" +
                    " h=${height.toInt()} click=${imgClick.take(48)}"
            )
        }
        calcTextLinePosition(textPages, textLine, stringBuilder.length)
        stringBuilder.append(" ") // 与压平路径一致：图片在章节文本里占一个位置
        pendingTextPage.addLine(textLine)

        if (!isIcon && para.spaceAfterEm > 0f) {
            durY += contentPaintTextHeight * para.spaceAfterEm
        }
        if (ownPage && hasMore) {
            prepareNextPageIfNeed()
        }
    }

    /**
     * 单个结构化段落 → 断行 + 装配。
     *
     * 段距策略：结构化路径**关掉全局 `paragraphSpacing`**（[setTypeText] 的
     * `applyParagraphSpacing = false`），改由书籍 CSS 的 `spaceBefore/AfterEm` 决定 ——
     * 否则「书籍段距 + 阅读器段距」会叠加，多看模板里 `p{margin-bottom:0.5em}` 的书
     * 会散成一片空白。作者完全没写 margin 时（多数网络小说转 EPUB）两处都是 0，
     * 视觉上比现状更紧，这是刻意的：段距是书的设计，不该由阅读器强加。
     */
    private suspend fun setTypeStyledText(
        book: Book,
        para: EpubParagraph,
        imageStyle: String?,
    ) {
        val scale = para.sizeScale
        /* P4-7b：内嵌字体必须在**排版阶段**就装到 paint 上，不能只在绘制时换。
         * 断行是按 `textPaint` 的字符 advance 算的 —— 用系统字体量宽、用艺术字体画，
         * 标题会溢出或压字。`EpubFontStore.typefaceOf` 带 LRU，同一字体只加载一次。 */
        val typeface = para.fontPath?.let { EpubFontStore.typefaceOf(it) }
        val paint: TextPaint
        val textHeight: Float
        val fontMetrics: Paint.FontMetrics
        if (kotlin.math.abs(scale - 1f) <= 0.01f && typeface == null) {
            paint = contentPaint
            textHeight = contentPaintTextHeight
            fontMetrics = contentPaintFontMetrics
        } else {
            /* 拷贝而非改全局：`contentPaint` 是所有章节共用的同一个对象，
             * 就地改 textSize/typeface 会让后续章节/页眉页脚一起变。 */
            paint = TextPaint(contentPaint)
            if (kotlin.math.abs(scale - 1f) > 0.01f) {
                paint.textSize = contentPaint.textSize * scale
            }
            if (typeface != null) {
                paint.typeface = typeface
            }
            fontMetrics = paint.fontMetrics
            textHeight = fontMetrics.descent - fontMetrics.ascent + fontMetrics.leading
        }
        if (para.spaceBeforeEm > 0f) {
            durY += textHeight * para.spaceBeforeEm
        }
        /* P4-12：`page-break-before: always`（同时补回段前距）。
         * 多看制书的卷首/扉页都这么写 —— 此前这条声明**解析了但没人读**，
         * 于是「卷首大标题直接接在上一章末尾」，一页里凭空冒出一个标题。 */
        if ((para.pageBreak and EpubParagraph.BREAK_BEFORE) != 0 &&
            pendingTextPage.lines.isNotEmpty()
        ) {
            prepareNextPageIfNeed()
            if (para.spaceBeforeEm > 0f) durY += textHeight * para.spaceBeforeEm
        }
        /* P4-3：首字下沉的字符已经不在 `para.text` 里，但它仍占一个字符位置 ——
         * 先把它记进章节字符串，否则本段之后所有行的 `chapterPosition` 会少 1，
         * 表现为进度条与跳转偏移、选中取不到首字。 */
        if (para.leadingLetter.isNotEmpty()) {
            stringBuilder.append(para.leadingLetter)
        }
        /* P4-8：盒子背景延伸量的口径。容器优先（与下方 `box = containerBox ?: box` 一致）。
         * 延伸的是「段距里属于盒子内部的那一半」—— 段距 = 自身 margin + padding
         * （builder 把它们一起折进 spaceBefore/AfterEm），而 CSS 里 margin 在盒子**外面**，
         * 背景不该涂过去；padding 则必须涂（见 EpubParagraphBuilder 段距处的注释）。 */
        val boxForExtend = para.containerBox ?: para.box
        val boxExtendTopPx = boxExtendPx(
            spaceEm = para.spaceBeforeEm,
            textHeight = textHeight,
            marginPx = if (para.containerBox != null) 0f
            else (boxForExtend?.margin?.topPx ?: 0f),
            fontPx = paint.textSize
        )
        val boxExtendBottomPx = boxExtendPx(
            spaceEm = para.spaceAfterEm,
            textHeight = textHeight,
            marginPx = if (para.containerBox != null) 0f
            else (boxForExtend?.margin?.bottomPx ?: 0f),
            fontPx = paint.textSize
        )
        /* P4-46：本段排完时，`pendingTextPage` 上有几行已经存在了。
         * 用来定位「本段的第一行」—— 不靠 `specs` 的下标（见下方补标处）。 */
        val pageBefore = pendingTextPage
        val lineCountBefore = pageBefore.lines.size
        setTypeText(
            book = book,
            text = withIndent(para),
            textPaint = paint,
            textHeight = textHeight,
            fontMetrics = fontMetrics,
            imageStyle = imageStyle,
            isTitle = false,
            isFirstLine = true,
            /* P4-5：行内图。src 顺序与 `text` 里占位符顺序严格一致 ——
             * `addCharToLine` 是「遇到占位符就从队头取一个」，错位会让两张图标互换，
             * 且不会有任何报错。 */
            srcList = if (para.imageSrcs.isEmpty()) null else LinkedList(para.imageSrcs),
            /* P4-6：脚注点击动作，与 `srcList` 等长同序。空串（无动作）在这里归一成 null ——
             * `ImageColumn.click` 的语义是「null = 不可点」，用空串也能工作（下游都判
             * `isNullOrBlank`），但会让「有没有动作」这件事在调试时看不出来。
             *
             * 🔴 长度**按 srcList 重新对齐**：坏缓存/手改过的缓存可能让 `C|` 行比 `I|` 少一项，
             * 直接交给 `addCharToLine` 的队头消费就是「第 2 张图吃到第 1 个脚注」。 */
            clickList = if (para.imageClicks.isEmpty()) {
                null
            } else {
                val n = para.imageSrcs.size
                val aligned = if (para.imageClicks.size == n) {
                    para.imageClicks
                } else {
                    List(n) { para.imageClicks.getOrNull(it).orEmpty() }
                }
                LinkedList(aligned.map { it.ifEmpty { null } })
            },
            // START/JUSTIFY 交给默认装配分支（JUSTIFY 走两端对齐，START 走不拉伸）
            alignMode = para.align,
            /* 段距来源必须与 builder 的 `useBookSpacing` 用同一个判据，否则会双重叠加或双双为 0：
             * - BOOK/MIXED：段距是书的设计 ⇒ 关掉全局 paragraphSpacing；
             * - SETTINGS：段前/段后已被 builder 清零 ⇒ 段距交回全局 `paragraphSpacing`。 */
            applyParagraphSpacing = !epubLayoutSource.useBookSpacing,
            /* 🔴 必须与 [withIndent] 拼进正文的字符数一致：
             * 书籍可能是 `text-indent:1em`，与阅读器的 2 字符缩进不同；
             * 不传会让断行器把正文首字当缩进簇吃掉。 */
            indentChars = indentCharsOf(para),
            // P4-2：盒子（背景/边框/内边距）—— 有值就收缩行宽并在绘制层落笔
            /* P4-7：容器盒子优先。容器（`div.zzsm` 这类）的 padding/border 必须参与
             * 行宽，否则文字会压到容器边框上；容器自己也负责背景与边框的绘制。
             * 段落自身 box 与容器 box 同时存在时取容器 —— 那种嵌套（段落有底色、
             * 容器也有底色）在 EPUB 里极少，且画两层要改绘制层，不值当。 */
            box = para.containerBox ?: para.box,
            /* 上下边框/圆角画在哪一段：容器覆盖的**首段/末段**，不是每段的首末行。
             * 否则 `div.zzsm` 里 8 个段落会长出 8 组上下边框，看起来像表格。 */
            boxFirstLine = para.containerBox == null || para.containerFirst,
            boxLastLine = para.containerBox == null || para.containerLast,
            // P4-7b：内嵌字体（绘制时按同一路径取 Typeface）
            fontPath = para.fontPath,
            // P4-3：绕排障碍（浮动图 / 首字下沉）—— 有值就逐行变宽度
            floats = para.floats,
            // P4-12（#51）：行内样式（加粗/斜体/字号/颜色/下划线/链接）
            runs = para.runs,
            // P4-14：作者在 CSS 里写的逐段 letter-spacing（px，0 = 没写）
            letterSpacingPx = para.letterSpacingPx,
            // P4-16：逐段 word-spacing（px，0 = 没写；只作用于空格）
            wordSpacingPx = para.wordSpacingPx,
            // P4-14：整段 text-shadow
            textShadow = para.textShadow,
            // P4-14：`::first-line` 首行样式
            firstLineStyle = para.firstLineStyle,
            // P4-12（D-10）：块原子性要区分「段前距」与「本段高度」
            spaceBeforePx = if (para.spaceBeforeEm > 0f) textHeight * para.spaceBeforeEm else 0f,
            // P4-12：作者显式声明的 `page-break-inside: avoid`
            keepTogether = (para.pageBreak and EpubParagraph.KEEP_TOGETHER) != 0,
            // P4-21：书籍 CSS 里这一段自己的 `color`（夜间绘制时反色）
            bookColor = para.color,
            // P4-8：书籍行距（em）与盒子背景的段距延伸。
            bookLineHeight = para.lineHeightEm,
            /* 🔴 P4-28：容器盒子覆盖的段落，它的 margin 在容器**里面**
             * （`div.box > p.box-note` 的段距就是容器内的一块空白），背景必须涂过去；
             * 只有「盒子就属于这一段自己」时 margin 才在盒子外面、不该涂。
             * 此前一律扣掉 margin，真机表现是制作说明页「注」与「视频」之间横着
             * 一道白缝 —— 容器被切成两块。 */
            boxExtendTopPx = boxExtendTopPx,
            boxExtendBottomPx = boxExtendBottomPx,
            // P4-9：容器接管绘制后，段落自己的 padding 仍要吃掉行宽
            extraInsetLeftPx = if (para.containerBox != null) {
                para.box?.padding?.leftPx ?: 0f
            } else 0f,
            extraInsetRightPx = if (para.containerBox != null) {
                para.box?.padding?.rightPx ?: 0f
            } else 0f,
            // P4-10：盒子的显式宽度（`width:35px` ⇒ 窄盒 ⇒ 一个字一行）
            boxWidthPx = boxForExtend?.widthPx ?: 0f,
            boxWidthPercent = boxForExtend?.widthPercent ?: 0f,
            // P4-26b：段级字号缩放传导到绘制层（此前只进断行 paint，绘制层
            // 按 1.0 画 0.7 排的列坐标 ⇒ CSS 70% 字号段整段叠字）
            textScale = scale
        )
        /* P4-46：容器盒子的首/末端点，在这里按「本段实际产出的行」再钉一次。 */
        stampContainerEdges(para, boxExtendTopPx, boxExtendBottomPx, pageBefore, lineCountBefore)
        if (para.spaceAfterEm > 0f) {
            durY += textHeight * para.spaceAfterEm
        }
        /* P4-51：容器末段必须**真的让出**底边那截（margin + padding）。
         *
         * 只把背景画过去（`extendBottom`）会让卡片**压住下一段的字**；而如果
         * `spaceAfterEm` 折算出来的高度不够（用户关掉「书籍段落间距」、`maxSpaceEm`
         * 夹持、末段不是 `containerLast`），那截留白干脆不存在 —— 真机上就是
         * 「文字贴着卡片下沿、下面什么也没有」。这里按 CSS 补齐实际占位，
         * 与 [finalizeBoxEdges] 补的绘制延伸配套：一个管「画到哪」，一个管「占多高」。 */
        val container = para.containerBox
        if (container != null && para.containerLast) {
            val need = (container.margin.bottomPx + container.padding.bottomPx)
                .coerceAtLeast(0f)
            val have = if (para.spaceAfterEm > 0f) textHeight * para.spaceAfterEm else 0f
            if (need > have) durY += need - have
        }
        /* P4-12：`page-break-after: always` —— 章节/卷尾「本页到此为止」的声明。 */
        if ((para.pageBreak and EpubParagraph.BREAK_AFTER) != 0 &&
            pendingTextPage.lines.isNotEmpty()
        ) {
            prepareNextPageIfNeed()
        }
    }

    /**
     * P4-46：给容器盒子的**首段/末段**补标「这一行就是盒子的端点」。
     *
     * ## 为什么不能只靠 `lineIndex == specs.lastIndex`
     *
     * 端点标记与延伸量此前只在 [setTypeText] 的建行循环里按**断行下标**挂：
     * `lastLine = boxLastLine && lineIndex == specs.lastIndex`。这个判据成立的前提是
     * 「`specs` 里的每一行都真的产出了一个 `TextLine`」——只要有一行没落地
     * （段尾空白行、块原子性分支提前 return、异常被逐段兜底吞掉……），
     * **最后一个真正落地的那一行就永远拿不到 `lastLine` / `extendBottom`**。
     *
     * 真机表现（《道诡异仙》制作说明页，用户二次反馈「还是少了一点点」）：
     * 文字全都排出来了，卡片却在最后一个字下面 1/3 行高处**直角硬切** ——
     * 既没有下边框、没有下圆角，也没有容器 `padding-bottom:1em` 那截留白。
     * 反面佐证：同一段公式在**首行**上 `extendTop` 是生效的（卡片顶边到标题
     * 正好 1em），说明公式本身没错，错的是「哪一行算最后一行」。
     *
     * ## 判据改成「本段实际产出的行」
     *
     * 调用点在 [setTypeText] 之后、段距累加之前，此刻 `pendingTextPage` 的最后一行
     * 就是本段最后一行（`prepareNextPageIfNeed` 只会在**加行之前**换页，
     * 段落跨页时它同样落在新页的最后）。首行同理，用调用前的行数取下标；
     * 跨页时段首行已经不在当前页，跳过即可（那一页的盒子另有一份分组）。
     *
     * 补标是**幂等**的：标记已经对了就什么都不做，只在「标记丢了」或
     * 「延伸量还是 0 而本段有段后距」时改写，重复调用不会把值越叠越大。
     */
    /**
     * P4-51：章级盒子账本 —— 按「盒子实例在整章的第一行/最后一行」重钉端点标记。
     *
     * ## 为什么取代了原来的「按页收口」
     *
     * 老实现（P4-47）对每一页取「盒子在本页连续出现的最后一行」，再看下一页有没有
     * 同一个盒子。它依赖两个前提：页序可得、页内连续。真机上仍然漏：
     * 《道诡异仙》制作说明页连着五轮都是「文字排完了，卡片在最后一个字下面直角硬切」
     * —— 没有下边框、没有下圆角、也没有容器 `padding:1em` 那截留白；
     * 而同一页的**上边框和上圆角是对的**，说明盒子实例、分组、矩形、绘制都没问题，
     * 只是「哪一行是最后一行」这一件事一直被算错。
     *
     * 这里换掉全部前提：把整章所有行按顺序摊平，同一个盒子实例**第一次**出现的行
     * 就是首行、**最后一次**出现的就是末行。这是可观测事实，不需要任何上游标记
     * （断行下标、`containerLast`、上一轮的 `lastLine`）为真 —— 那些标记错得再多，
     * 也不影响「它在章内最后出现在哪一行」。
     *
     * ## 为什么连延伸量也一起重钉
     *
     * 端点要画下边框与下圆角，**还要有画在那里的背景**。容器 `padding-bottom`
     * 那截留白原本靠解析层折进末段 `spaceAfterEm`（[EpubParagraphBuilder] 规则 3），
     * 再由 [boxExtendPx] 折成 `extendBottom`。这条链任何一环失手（末段不是
     * `containerLast`、用户关掉书籍段落间距、`maxSpaceEm` 夹持），卡片底部就少了
     * 一截，而且**没有下边框** —— 两个症状同时出现，正是真机截图的样子。
     *
     * 所以这里直接用盒子自己的 `padding` 兜底（`maxOf`，不叠加）：
     * 上游给够了就不动，给少了按 CSS 补齐。
     *
     * 🔴 **P4-54：只能用 `padding`，绝不能加 `margin`。**
     * CSS 里 margin 在盒子**外面**，背景与边框都不该涂过去。把 margin 也算进来时，
     * `<p class="fg"></p>`（`margin:1em 0 .5em; border-top:1px`）的上下 1.5em
     * 全被当成「盒子内部」⇒ 一条 1px 的分隔线被画成 **117px 高的空心白框**
     * （真机上就是「多了两个白框」）。[boxExtendPx] 的 `space - margin` 也是同一口径。
     *
     * 🔴 只对**可见盒子**生效：绝大多数段落的 `box` 只有 margin/padding
     * （`isVisible=false`），它们共用「空盒子」实例，掺进账本会把首末算到不相干的行上。
     */
    private fun finalizeBoxEdges(allPages: List<TextPage>) {
        val total = allPages.sumOf { it.lines.size }
        if (total == 0) return
        val keys = ArrayList<Any?>(total)
        allPages.forEach { page ->
            page.lines.forEach { line ->
                keys.add(line.boxFrame?.box?.takeIf { it.isVisible })
            }
        }
        val edges = BoxGroup.chapterEdges(keys)
        var changed = 0
        var cursor = 0
        allPages.forEachIndexed { pageIndex, page ->
            page.lines.forEachIndexed { _, line ->
                val edge = edges[cursor++]
                val frame = line.boxFrame ?: return@forEachIndexed
                val box = frame.box
                if (!box.isVisible) return@forEachIndexed
                val wantTop = if (edge.isFirst) {
                    box.padding.topPx.coerceAtLeast(0f)
                } else 0f
                val wantBottom = if (edge.isLast) {
                    box.padding.bottomPx.coerceAtLeast(0f)
                } else 0f
                val newTop = maxOf(frame.extendTop, wantTop)
                val newBottom = maxOf(frame.extendBottom, wantBottom)
                if (frame.firstLine == edge.isFirst && frame.lastLine == edge.isLast &&
                    newTop == frame.extendTop && newBottom == frame.extendBottom
                ) return@forEachIndexed
                line.boxFrame = frame.copy(
                    firstLine = edge.isFirst,
                    lastLine = edge.isLast,
                    extendTop = newTop,
                    extendBottom = newBottom
                )
                changed++
                if (edge.isFirst || edge.isLast) {
                    FqProbe.log(
                        "盒账本 页=${pageIndex + 1} 行=${line.text.take(10)}" +
                            " 首=${edge.isFirst} 末=${edge.isLast}" +
                            " ext=${newTop.toInt()}/${newBottom.toInt()}" +
                            " 底色=${box.backgroundColor?.let { Integer.toHexString(it) } ?: "null"}"
                    )
                }
            }
        }
        if (changed > 0) {
            FqProbe.log("盒账本 重钉 $changed 行 / 盒子=${keys.filterNotNull().size}")
        }
    }

    private fun stampContainerEdges(
        para: EpubParagraph,
        extendTopPx: Float,
        extendBottomPx: Float,
        pageBefore: TextPage,
        lineCountBefore: Int
    ) {
        if (para.containerBox == null) return
        val page = pendingTextPage
        if (para.containerFirst) {
            val first = when {
                page !== pageBefore -> page.lines.firstOrNull()
                page.lines.size > lineCountBefore -> page.lines[lineCountBefore]
                else -> null
            }
            val frame = first?.boxFrame
            if (first != null && frame != null &&
                (!frame.firstLine || frame.extendTop < extendTopPx)
            ) {
                first.boxFrame = frame.copy(
                    firstLine = true,
                    extendTop = maxOf(frame.extendTop, extendTopPx)
                )
                FqProbe.log(
                    "容器首行补标 行=${first.text.take(10)}" +
                        " 首=${frame.firstLine} ext=${frame.extendTop.toInt()}→" +
                        "${maxOf(frame.extendTop, extendTopPx).toInt()}"
                )
            }
        }
        if (para.containerLast) {
            val last = page.lines.lastOrNull()
            val frame = last?.boxFrame
            if (last != null && frame != null &&
                (!frame.lastLine || frame.extendBottom < extendBottomPx)
            ) {
                last.boxFrame = frame.copy(
                    lastLine = true,
                    extendBottom = maxOf(frame.extendBottom, extendBottomPx)
                )
                FqProbe.log(
                    "容器末行补标 行=${last.text.take(10)}" +
                        " 末=${frame.lastLine} ext=${frame.extendBottom.toInt()}→" +
                        "${maxOf(frame.extendBottom, extendBottomPx).toInt()}"
                )
            }
        }
    }

    /**
     * P4-8：盒子背景要往段距里延伸多少 px。
     *
     * 段距 [spaceEm] 是 `(margin + padding) / 字号`（builder 折的），
     * 延伸量 = 整段距 **减掉 margin 那部分** —— margin 在盒子外面，涂上去
     * 等于把面板撑大一圈（`.intro-box` 的 18px margin 会把卡片顶到紧贴上一块）。
     * 结果下限为 0：`margin` 比段距还大（段距被 `maxSpaceEm` 截断）时宁可不延伸。
     */
    private fun boxExtendPx(
        spaceEm: Float,
        textHeight: Float,
        marginPx: Float,
        fontPx: Float
    ): Float {
        if (spaceEm <= 0f || fontPx <= 0f) return 0f
        val spacePx = textHeight * spaceEm
        return (spacePx - marginPx).coerceIn(0f, spacePx)
    }

    /**
     * 结构化分隔线（`<hr>`，P2-10）。
     *
     * 压平路径的 `<hr>` 会变成一个占位字符 + 一条 `TextHtmlColumn(HR_PLACE_STR)`，
     * [io.legado.app.ui.book.read.page.entities.column.TextHtmlColumn.drawText] 遇见它
     * 就在列区间里画 3px 横线。这里**直接造一行**走同一个绘制分支：
     * 不加图片列、不加新列类型，也不用改绘制层。
     *
     * 🔴 行里保留一个占位字符（[HR_PLACE_CHAR]）：`chapterPosition` / `pagePosition`
     * 是按「行文本在章节里的偏移」累加的，行里一个字符都没有会让后续所有行的位置少 1，
     * 表现是进度条与跳转略微偏移、选中复制取不到这一行。
     */
    /**
     * P4-52：空盒子段（`<p class="fg"></p>`）—— 没有文字，全部内容就是它自己的边框。
     *
     * ## 为什么不复用 [setTypeStructuredRule]
     *
     * `<hr>` 那条路径假设「一行文字高 + 一条横线」：`hr` 的高度本来就是一行，
     * 线画在行里。而空段落的高度在 CSS 里是 **0 + border**（`p.fg` 就是 1px），
     * 上下留白全在 `margin` 里（已折进 `spaceBefore/AfterEm`）。
     * 按一整行排会在线上方白多出 1em，几条线叠起来就明显了。
     *
     * 所以这里把行高设成元素真实高度（border 之和，至少 1px），文字为空、
     * 不加列 —— 绘制时只剩 `drawParagraphBox` 画那一条线。
     */
    private suspend fun setTypeStructuredEmptyBox(para: EpubParagraph) {
        val box = para.box ?: return
        val textHeight = contentPaintTextHeight
        if (para.spaceBeforeEm > 0f) {
            durY += textHeight * para.spaceBeforeEm
        }
        /* 元素高度 = 上下边框。padding 不在这里加：它已经折进 `spaceBefore/AfterEm`
         * （与 [setTypeStyledText] 的段距口径同源），再加一次就是双倍留白。 */
        val own = (box.border.topWidthPx + box.border.bottomWidthPx).coerceAtLeast(1f)
        prepareNextPageIfNeed(durY + own)
        val textLine = TextLine()
        textLine.boxFrame = EpubBoxFrame(
            box = box,
            left = absStartX + box.margin.leftPx,
            right = absStartX + visibleWidth - box.margin.rightPx,
            firstLine = true,
            lastLine = true,
            extendTop = 0f,
            extendBottom = 0f
        )
        calcTextLinePosition(textPages, textLine, stringBuilder.length)
        textLine.upTopBottom(durY, own, contentPaintFontMetrics)
        pendingTextPage.addLine(textLine)
        durY += own
        if (para.spaceAfterEm > 0f) {
            durY += textHeight * para.spaceAfterEm
        }
    }

    private suspend fun setTypeStructuredRule(para: EpubParagraph) {
        val textHeight = contentPaintTextHeight
        if (para.spaceBeforeEm > 0f) {
            durY += textHeight * para.spaceBeforeEm
        }
        val textLine = TextLine()
        prepareNextPageIfNeed(durY + textHeight)
        /* P4-8：HR 也要挂容器盒子帧。制作说明页的 `<hr class="box-line">` 在
         * `div.zzsm` 容器里 —— 不挂帧，这一行既不画容器背景也不延伸，
         * 容器面板在分隔线处断开（真机见「白条中间缺一口」）。 */
        val box = para.containerBox
        val start: Float
        val end: Float
        if (box != null) {
            // P4-10：用**单边**宽：作者只写 `border-left` 时右边不应有 interior offset
            start = absStartX + box.margin.leftPx + box.padding.leftPx + box.border.leftWidthPx
            end = absStartX + visibleWidth -
                (box.margin.rightPx + box.padding.rightPx + box.border.rightWidthPx)
            textLine.boxFrame = EpubBoxFrame(
                box = box,
                left = absStartX + box.margin.leftPx,
                right = absStartX + visibleWidth - box.margin.rightPx,
                firstLine = para.containerFirst,
                lastLine = para.containerLast,
                // P4-28：HR 的段距在容器**内部**，背景要涂满（同正文段，见 setTypeStyledText）
                extendTop = boxExtendPx(
                    para.spaceBeforeEm, textHeight, 0f, contentPaint.textSize
                ),
                extendBottom = boxExtendPx(
                    para.spaceAfterEm, textHeight, 0f, contentPaint.textSize
                )
            )
        } else {
            start = absStartX.toFloat()
            end = start + visibleWidth.toFloat()
        }
        /* P4-28：分隔线自己的样子（`hr.box-line{border-bottom:1px dotted #ff0000}`）
         * 由 `<hr>` **自己的**盒子给出，不是「3px 文字色实线」。
         *
         * 旧实现固定画 `drawRect(start, 0, end, 3f, textPaint)` —— 真机上制作说明页
         * 那条本该是 1px 虚线的分隔线，被画成一根 3px 的近黑实线，
         * 而且颜色跟着正文文字色走（夜间反色后还会变白）。
         *
         * 🔴 P4-29：**四条边都要看，不能只认 `border-top`**。书里两种写法都有：
         * `border-width:1px 0 0 0`（上边）和 `border-width:0 0 1px 0`（下边，
         * 《诡秘之主》`.book-line` 就是它）。只认上边 ⇒ 下边那条线退回
         * 「3px 文字色」，等于没修。 */
        val ruleBox = para.box
        val ruleSide = sequenceOf(
            ruleBox?.border?.top, ruleBox?.border?.bottom,
            ruleBox?.border?.left, ruleBox?.border?.right
        ).filterNotNull().firstOrNull { it.widthPx > 0f }
        val ruleWidth = ruleSide?.widthPx?.takeIf { it > 0f }
            ?: ruleBox?.border?.widthPx?.takeIf { it > 0f }
            ?: 3f
        val ruleColor = ruleSide?.color ?: ruleBox?.border?.color
        textLine.text = HR_PLACE_CHAR
        textLine.addColumn(
            TextHtmlColumn(
                start = start,
                end = end,
                charData = HR_PLACE_STR,
                mTextSize = contentPaint.textSize,
                mTextColor = contentPaint.color,
                linkUrl = null,
                hrWidthPx = ruleWidth,
                hrColor = ruleColor
            )
        )
        calcTextLinePosition(textPages, textLine, stringBuilder.length)
        textLine.upTopBottom(durY, textHeight, contentPaintFontMetrics)
        pendingTextPage.addLine(textLine)
        durY += textHeight * lineSpacingExtra
        if (para.spaceAfterEm > 0f) {
            durY += textHeight * para.spaceAfterEm
        }
    }

    /**
     * 表格行（P4-10）：按**列模型**把一行摊到一条文本行上。
     *
     * 旧实现（P4-7d）把每格文本用全角空格补齐再拼成一段 —— 空格进了正文，
     * 字数统计/搜索/TTS 全部多出不存在的字符；而 CJK 与西文混排时「N 个全角空格」
     * 对不齐，观感就是「表格分条渲染、歪歪扭扭」。
     *
     * 这里直接给每格算一个**绝对 x 起点**：
     * - 列宽由解析层按整表最大值写定（见 `EpubParagraphBuilder.walkTable`）；
     * - 总宽超过可用宽度就整表等比缩小（不会丢列）；
     * - 每格再按自己的 `text-align` 在列内摆：
     *   `td.role{text-align:center}` 的「序列9：」才会真的居中停在自己的列里；
     * - 每格用自己的字号取样 measure（`td.role{font-size:0.9em}` 比第二列小），
     *   列内有换不开的长文本时按列宽溢出（表格单元格不折行，与浏览器 `nowrap` 同口径）。
     *
     * 🔴 文本仍是各格内容的**直接拼接**（不插任何填充字符），`chapterPosition`
     * 的守恒保证与普通段落完全一致 —— 这也是告别 P4-7d 的主要原因。
     */
    private suspend fun setTypeStructuredTableRow(
        book: Book,
        para: EpubParagraph
    ) {
        val cells = para.cells
        if (cells.isEmpty()) return
        val baseHeight = contentPaintTextHeight
        if (para.spaceBeforeEm > 0f) {
            durY += baseHeight * para.spaceBeforeEm
        }
        /* 可用区间：容器盒子（`div.intro-box` 卡片）与其它段同一个口径 ——
         * 否则表格会画到卡片边框外面，看着像「表格不归容器管」。 */
        val box = para.containerBox
        val baseStart = if (box != null) {
            absStartX + box.margin.leftPx + box.padding.leftPx + box.border.leftWidthPx
        } else {
            absStartX.toFloat()
        }
        val availWidth = (if (box != null) {
            absStartX + visibleWidth -
                (box.margin.rightPx + box.padding.rightPx + box.border.rightWidthPx)
        } else {
            absStartX + visibleWidth.toFloat()
        } - baseStart).coerceAtLeast(contentPaint.textSize * 2f)
        val totalWidth = cells.sumOf { (it.widthPx + it.padEndPx).toDouble() }.toFloat()
        val scale = if (totalWidth > availWidth && totalWidth > 0f) {
            availWidth / totalWidth
        } else {
            1f
        }
        /* P4-29：`table{margin:… auto}` 的表按 CSS 是 shrink-to-fit 后**水平居中**。
         * 表格总宽 = 各列宽之和（不含被 `scale` 缩掉的部分），居中量按版心现算。
         * 解析层把「居中」这个意图记在 `para.align` 上（见 `walkTable`）——
         * 解析期没有版心宽，算不出 px。 */
        val rowWidth = totalWidth * scale
        val rowOffset = if (para.align == EpubParaAlign.CENTER) {
            ((availWidth - rowWidth) / 2f).coerceAtLeast(0f)
        } else {
            0f
        }
        val start = baseStart + rowOffset
        /* P4-45：同 [setTypeText] 里那条 `runs.maxOf` —— `maxOf` 对空集合抛异常，
         * 空表行（`cells` 被解析层过滤干净、只剩盒子）会静默丢掉整行。 */
        val rowScale = (cells.maxOfOrNull { it.sizeScale } ?: 1f).coerceIn(0.5f, 4f)
        val textHeight = contentPaintTextHeight * rowScale
        val lineBox = if (para.lineHeightEm > 0.01f) {
            (para.lineHeightEm * contentPaint.textSize * rowScale).coerceAtLeast(textHeight)
        } else {
            textHeight * lineSpacingExtra
        }
        prepareNextPageIfNeed(durY + lineBox)
        val textLine = TextLine()
        textLine.text = para.text
        if (box != null) {
            textLine.boxFrame = EpubBoxFrame(
                box = box,
                left = absStartX + box.margin.leftPx,
                right = absStartX + visibleWidth - box.margin.rightPx,
                firstLine = para.containerFirst,
                lastLine = para.containerLast,
                extendTop = boxExtendPx(
                    para.spaceBeforeEm, baseHeight, box.margin.topPx, contentPaint.textSize
                ),
                extendBottom = boxExtendPx(
                    para.spaceAfterEm, baseHeight, box.margin.bottomPx, contentPaint.textSize
                )
            )
        }
        var cellX = 0f
        for (cell in cells) {
            val cellWidth = cell.widthPx * scale
            if (cell.text.isNotEmpty()) {
                val paint = if (kotlin.math.abs(cell.sizeScale - 1f) > 0.01f) {
                    TextPaint(contentPaint).apply {
                        textSize = contentPaint.textSize * cell.sizeScale
                    }
                } else {
                    contentPaint
                }
                val widthsArray = allocateFloatArray(cell.text.length)
                paint.getTextWidthsCompat(cell.text, widthsArray, reviewCharWidth)
                val widths = widthsArray.take(cell.text.length)
                val words = Array(cell.text.length) { cell.text[it].toString() }.asList()
                val desired = widths.sum()
                /* 格内对齐：`td.role{text-align:center}` 让「序列9：」居中停在本列 */
                val offsetInCell = when (cell.align) {
                    EpubParaAlign.CENTER -> (cellWidth - desired) / 2f
                    EpubParaAlign.END -> cellWidth - desired
                    else -> 0f
                }.coerceAtLeast(0f)
                addCharsToLineNatural(
                    book, start.roundToInt(), textLine, words, paint,
                    cellX + offsetInCell, false, null, widths, null, null, 0, availWidth, 0f
                )
            }
            cellX += cellWidth + cell.padEndPx * scale
        }
        /* P4-12：单元格的行内样式（加粗/颜色/链接）与**格级字号缩放**。
         *
         * `cell.sizeScale` 此前只用来量宽（`paint.textSize * cell.sizeScale`），绘制却用
         * 全局 paint ⇒ 量出来占得宽、画出来是基准字号，字与字之间空出一截。
         * 折进列样式之后，量宽与绘制用的是同一个倍率。 */
        val cellRuns = buildCellRuns(cells)
        if (cellRuns.isNotEmpty()) applyRunStyle(textLine, cellRuns, 0, 0)
        calcTextLinePosition(textPages, textLine, stringBuilder.length)
        stringBuilder.append(para.text)
        textLine.upTopBottom(
            durY + (lineBox - textHeight) / 2f, textHeight,
            scaledMetrics(contentPaintFontMetrics, rowScale)
        )
        val textPage = pendingTextPage
        textPage.addLine(textLine)
        durY += lineBox
        if (textPage.height < durY) {
            textPage.height = durY
        }
        if (para.spaceAfterEm > 0f) {
            durY += baseHeight * para.spaceAfterEm
        }
    }

    /**
     * 图集页（P4-11）：一帧一屏，横向翻帧由触摸层驱动（[GalleryPage]）。
     *
     * ## 版面几何
     *
     * ```
     * ┌──────────────── 本页 ────────────────┐
     * │            （上图：contain 缩放）      │  imageRect
     * │                                        │
     * ├────────────────────────────────────────┤
     * │  图题（居中，正文号）                    │  captionTop
     * │  图注（居中，0.85 号，最多 2 行）        │
     * │              ● ○ ○                     │  dotsCenterY
     * └────────────────────────────────────────┘
     * ```
     *
     * 尺寸全部在**排版期**定好写进 [GalleryPage]：绘制层只按帧号取图，
     * 不再做一次几何计算 —— 一边画一边算，翻页动画期间同一页会算出不同高度，
     * 图跟着上下跳。
     *
     * 🔴 图集**必须**从新页开始、且画完就换页：它是「单页块」。
     * 不换页的后果是正文接着排在圆点下面，而图集占满了整页 ⇒ 那几行字永远看不见
     * （看得见的那点会盖在圆点上）。
     */
    private suspend fun setTypeGallery(
        book: Book,
        gallery: EpubGallery,
        hasMore: Boolean,
        spaceBeforeEm: Float = 0f
    ) {
        /* D-06b：**滚动模式逐帧成页**。
         *
         * 滚动模式下页面是竖着叠的，横向拖动会被当成竖向滚动的一部分（`ReadView`
         * 在这种情况下把图集手势整个让给滚动视图，只留圆点可点）⇒ 页内 Pager 等于没有：
         * 用户只能看到第 1 帧，后面 22 帧必须靠点圆点才翻得过去。
         *
         * 所以退化成一帧一页：每页 [GalleryPage] 只装一帧（`drawDots` 在 `count<=1` 时
         * 自动不画圆点），竖着滑下去就是逐帧浏览，点击仍然进全屏。
         * 观感损失是「一帧一屏、不能横滑」，但比「23 帧只看得到 1 帧」好得多。
         */
        if (isScrollMode && gallery.size > 1) {
            gallery.frames.forEachIndexed { index, frame ->
                setTypeGalleryPage(
                    book = book,
                    gallery = EpubGallery(listOf(frame)),
                    hasMore = hasMore || index < gallery.size - 1,
                    /* P4-33：顶距只给第一帧。滚动模式下每帧都是一页，
                     * 每页都推 8em 等于帧与帧之间凭空多出一大块空白。 */
                    spaceBeforeEm = if (index == 0) spaceBeforeEm else 0f
                )
            }
            return
        }
        setTypeGalleryPage(book, gallery, hasMore, spaceBeforeEm)
    }

    private suspend fun setTypeGalleryPage(
        book: Book,
        gallery: EpubGallery,
        hasMore: Boolean,
        spaceBeforeEm: Float = 0f
    ) {
        if (pendingTextPage.lines.isNotEmpty()) {
            prepareNextPageIfNeed()
        }
        /* 🔴 **必须先把每一帧的图片落到缓存目录**，再让绘制层去取。
         *
         * `ImageProvider.getImage` 只查本地缓存文件，文件不存在时返回错误占位图
         * **并把占位图写进 LRU** —— 之后一直命中它。图集是「翻一帧画一帧」，
         * 排版阶段不预热的话，用户翻到第 2 帧看到的就是一张「加载失败」，
         * 而且不会自愈（除非清缓存）。整页图片段没有这个坑：它的排版路径
         * （`setTypeStructuredImage`）会先 `getImageSize` 顺手把文件解出来。
         *
         * 用 `cacheImage` 而不是 `getImageSize`：只解压字节，不做 Bitmap 解边界，
         * 23 帧加起来也只是一次顺序解压。 */
        gallery.frames.forEach { frame ->
            runCatching { ImageProvider.cacheImage(book, frame.src, ReadBook.bookSource) }
        }
        val base = contentPaintTextHeight
        val pageTop = paddingTop.toFloat()
        val pageBottom = paddingTop + visibleHeight.toFloat()
        /* 图注带：标题 1.15 行 + 图注 2 行 × 0.9，再留 0.35 行呼吸。
         * 取「最多」而不是按当前帧实测：不同帧的图注长短不一，按当前帧算会让
         * 每翻一帧图的大小都变一次（视觉上像在缩放）。 */
        val captionBand = base * (1.15f + 0.9f * 2f + 0.35f)
        val dotsBand = 14.dpToPx().toFloat()
        /* P4-33：图集容器自己的 `margin-top`（`.gallery-pic{margin:8em 0 .5em}`）。
         *
         * 图集整块收成一段、容器不产段，所以这段边距没有段可以承载 —— 以前直接丢弃，
         * 真机上图集成了一进页就贴住页眉（未做项 #4）。这里把它加进「图的上沿」。
         *
         * 🔴 必须有上界：8em 在窄屏上就是版心高度的 1/4，无脑推下去会把图压成一细条
         * （`imageBottom` 原来的 `coerceAtLeast(imageTop + 3 行)` 更糟 —— 那会让图溢出
         * 页面、盖住图注和圆点）。所以先把「图的下沿」定死，再让顶距最多吃掉
         * 「剩余高度 - 3 行」那么多。 */
        val imageBottom = (pageBottom - captionBand - dotsBand)
            .coerceAtLeast(pageTop + base * 3.2f)
        val maxTopShift =
            (imageBottom - pageTop - base * 0.2f - base * 3f).coerceAtLeast(0f)
        val topShift = (spaceBeforeEm * base).coerceIn(0f, maxTopShift)
        val imageTop = pageTop + base * 0.2f + topShift
        val left = absStartX.toFloat()
        val imageRect = android.graphics.RectF(
            left, imageTop, left + visibleWidth.toFloat(), imageBottom
        )
        val textLine = TextLine(isImage = true)
        textLine.text = " "
        textLine.lineTop = 0f
        textLine.lineBottom = pageBottom
        calcTextLinePosition(textPages, textLine, stringBuilder.length)
        val textPage = pendingTextPage
        textPage.gallery = GalleryPage(
            frames = gallery.frames,
            imageRect = imageRect,
            captionTop = imageBottom + base * 0.3f,
            dotsCenterY = pageBottom - dotsBand / 2f
        )
        textPage.addLine(textLine)
        durY = visibleHeight.toFloat()
        if (textPage.height < durY) {
            textPage.height = durY
        }
        /* 与图片段一致：占一个字符位（进度/偏移按行文本累计）。 */
        stringBuilder.append(" ")
        if (hasMore) {
            prepareNextPageIfNeed()
        }
    }

    /**
     * 跨页大图的右半（D-05）。不是「左半 + 紧邻的右半」时返回 null。
     *
     * 三个条件缺一不可：
     * 1. **双页模式** —— 单页模式两半各自独占一页才是多看的样子；
     * 2. 本段是 `spread-left`、下一段是 `spread-right`（顺序反了说明书里就写错了，
     *    硬拼只会拼出左右颠倒的图）；
     * 3. 下一段确实是图片段且拿得到 src。
     */
    private fun spreadRightOf(
        paragraphs: List<EpubParagraph>,
        index: Int,
        left: EpubParagraph
    ): EpubParagraph? {
        if (!doublePage) return null
        if (EpubDuokanCompat.spreadSideOf(left.className) != EpubDuokanCompat.SPREAD_LEFT) {
            return null
        }
        val right = paragraphs.getOrNull(index + 1) ?: return null
        if (right.type != EpubParaType.IMAGE) return null
        if (EpubDuokanCompat.spreadSideOf(right.className) != EpubDuokanCompat.SPREAD_RIGHT) {
            return null
        }
        if (right.imageSrc.isNullOrEmpty()) return null
        return right
    }

    /**
     * 跨页图拼合（D-05）：左右两半并排画在**同一行**里，占满整屏宽度。
     *
     * ## 为什么是「一行两列」而不是合成一张 Bitmap
     *
     * 两半本来就是两张独立的 jpg。合成一张要么每次排版都做一次位图拼接（几 MB 的内存 + 一次
     * 缩放），要么缓存一张派生图（图变了要失效、缓存目录要治理）。而 `ImageColumn` 本来就是
     * 「在 [start, end] 之间画一张图、高度取行高」—— 两个列首尾相接就是完整跨页，
     * 中间那道缝在原书里也是两个文件的分界，拼起来与多看一致。
     *
     * ## 几何
     *
     * 缩放按「**整幅** 宽高比同时塞进整屏」算（`min(屏宽/总宽, 可用高/总高)`），
     * 所以两半的缩放系数相同 —— 各自按自己的列宽算会让左右半边高度不一致，
     * 中间出现台阶。
     */
    private suspend fun setTypeStructuredSpread(
        book: Book,
        leftSrc: String,
        right: EpubParagraph
    ): Boolean {
        val rightSrc = right.imageSrc ?: return false
        val leftSize = ImageProvider.getImageSize(book, leftSrc, ReadBook.bookSource)
        val rightSize = ImageProvider.getImageSize(book, rightSrc, ReadBook.bookSource)
        if (leftSize.width <= 0 || rightSize.width <= 0) return false
        if (leftSize.height <= 0 || rightSize.height <= 0) return false
        val totalW = (leftSize.width + rightSize.width).toFloat()
        val totalH = maxOf(leftSize.height, rightSize.height).toFloat()
        val availW = viewWidth.toFloat()
        val availH = visibleHeight.toFloat()
        val scale = minOf(availW / totalW, availH / totalH)
        if (scale <= 0f) return false
        val w1 = leftSize.width * scale
        val w2 = rightSize.width * scale
        val height = totalH * scale
        val left0 = (availW - (w1 + w2)) / 2f
        val top = paddingTop + (availH - height) / 2f

        /* 整屏页：本页已有内容就先收页；画完再收一次（跨页图后面必须换页，
         * 否则正文会紧贴在整屏图下面，一半在屏幕外）。 */
        closeFullWidthPage()
        val textLine = TextLine(isImage = true)
        textLine.text = " "
        textLine.lineTop = top
        textLine.lineBottom = top + height
        textLine.addColumns(
            listOf(
                ImageColumn(start = left0, end = left0 + w1, src = leftSrc),
                ImageColumn(start = left0 + w1, end = left0 + w1 + w2, src = rightSrc)
            )
        )
        calcTextLinePosition(textPages, textLine, stringBuilder.length)
        val textPage = pendingTextPage
        textPage.addLine(textLine)
        stringBuilder.append(" ")
        durY = availH
        if (textPage.height < durY) {
            textPage.height = durY
        }
        closeFullWidthPage()
        return true
    }

    /**
     * 收掉当前这一页（D-05 跨页图专用）。
     *
     * 与 [prepareNextPageIfNeed] 的差别只有一处：双页模式下**整屏元素**要一次跨过两栏。
     * 原函数看到 `absStartX < viewWidth/2` 会以为「左栏满了、该排右栏了」，
     * 于是整屏图之后还剩半页空白；这里先把左栏标记为整页、把起点推到右栏，
     * 再走原函数，页面才会真正关闭。
     *
     * 空页直接返回：不返回的话，章节开头一张跨页图会先吐出一张空白页。
     */
    private suspend fun closeFullWidthPage() {
        if (pendingTextPage.lines.isEmpty()) return
        if (doublePage) {
            pendingTextPage.leftLineSize = pendingTextPage.lineSize
            absStartX = viewWidth / 2 + paddingLeft
        }
        prepareNextPageIfNeed()
    }

    /**
     * 音视频块（P4-11）：居中一行，画成带圆角的「播放条」，点开播放器。
     *
     * 为什么不做成行内小图标（多看原样）：正文里一个 16px 的三角几乎点不中，
     * 而书里这类音频往往是「本章配乐」，值得占一整行。
     */
    private suspend fun setTypeMediaBlock(book: Book, para: EpubParagraph) {
        val media = para.media ?: return
        /* 同图集：poster 若不预热，`MediaColumn` 画出来是错误占位图（见 [setTypeGallery]）。 */
        media.poster?.let { poster ->
            runCatching { ImageProvider.cacheImage(book, poster, ReadBook.bookSource) }
        }
        val base = contentPaintTextHeight
        if (para.spaceBeforeEm > 0f) {
            durY += base * para.spaceBeforeEm
        }
        val height = (base * 2.4f).coerceAtLeast(46.dpToPx().toFloat())
        prepareNextPageIfNeed(durY + height)
        val inset = contentPaint.textSize * 0.5f
        val left = absStartX.toFloat()
        val textLine = TextLine()
        textLine.text = " "
        textLine.addColumn(
            MediaColumn(
                start = left + inset,
                end = left + visibleWidth.toFloat() - inset,
                media = media
            )
        )
        calcTextLinePosition(textPages, textLine, stringBuilder.length)
        textLine.upTopBottom(durY, height, contentPaintFontMetrics)
        val textPage = pendingTextPage
        textPage.addLine(textLine)
        durY += height
        if (textPage.height < durY) {
            textPage.height = durY
        }
        stringBuilder.append(" ")
        if (para.spaceAfterEm > 0f) {
            durY += base * para.spaceAfterEm
        }
    }

    /**
     * 首行缩进：把全角空格拼进正文（与上游 `paragraphIndent` 同一机制）。
     *
     * 🔴 为什么不改成「给断行器传缩进量」：`addCharsToLineFirst` 的列坐标是按
     * `words` 里的实际字符逐个累加的。缩进若不在 `words` 里，首行所有列都会左移
     * 两个全角宽，而 `chapterPosition` 仍按文本偏移算 —— 两边错位，点选生词、
     * 进度条定位都会偏两个字。宁可让缩进成为「正文的一部分」，也不要两套坐标。
     */
    private fun withIndent(para: EpubParagraph): String {
        val chars = indentCharsOf(para)
        if (chars <= 0) return para.text
        return "　".repeat(chars) + para.text
    }

    /**
     * 段落首行缩进占几个全角字符。
     *
     * 上限 8：书里偶尔写 `text-indent: 10em`（诗歌/题记），照搬会把整行挤没。
     * [withIndent] 与 [setTypeText] 的 `indentChars` **必须都走这个函数**，
     * 任何一处单独取整都会重新引入「缩进吞字」。
     */
    private fun indentCharsOf(para: EpubParagraph): Int =
        para.indentEm.roundToInt().coerceIn(0, 8)

    private fun calcTextLinePosition(
        textPages: ArrayList<TextPage>,
        textLine: TextLine,
        sbLength: Int
    ) {
        val lastLine = pendingTextPage.lines.lastOrNull { it.paragraphNum > 0 }
            ?: textPages.lastOrNull()?.lines?.lastOrNull { it.paragraphNum > 0 }
        val paragraphNum = when {
            lastLine == null -> 1
            lastLine.isParagraphEnd -> lastLine.paragraphNum + 1
            else -> lastLine.paragraphNum
        }
        textLine.paragraphNum = paragraphNum
        textLine.chapterPosition =
            (textPages.lastOrNull()?.lines?.lastOrNull()?.run {
                chapterPosition + charSize + if (isParagraphEnd) 1 else 0
            } ?: 0) + sbLength
        textLine.pagePosition = sbLength
    }

    /**
     * 有缩进,两端对齐
     *
     * @param indentChars 首行缩进占几个全角字符。
     * 🔴 **必须与调用方拼进正文的缩进字符数一致**：本函数按 `words.subList(indentChars, …)`
     * 跳过缩进簇，多算一个就会把正文首字画成缩进空格（吞字）；少算一个则缩进字符
     * 被当正文参与两端对齐（行首多一处拉伸）。
     * 结构化路径的缩进来自书籍 CSS（可能是 1em/3em），不等于全局 `paragraphIndent.length`，
     * 所以这个值不能写死读配置。
     */
    private suspend fun addCharsToLineFirst(
        book: Book,
        absStartX: Int,
        textLine: TextLine,
        words: List<String>,
        textPaint: TextPaint,
        /**自然排版长度**/
        desiredWidth: Float,
        /**该行标点压缩量（行内簇偏移对齐）**/
        compress: FloatArray?,
        textWidths: List<Float>,
        srcList: LinkedList<String>?,
        clickList: LinkedList<String?>?,
        indentChars: Int = paragraphIndent.length,
        /** 本段可用行宽（P4-2 盒子内缩时小于版心），只用于溢出探针 */
        lineWidth: Float = visibleWidth.toFloat(),
        /**
         * 本行起点相对段落左边界的额外偏移（P4-3 左浮动绕排）。
         *
         * 🔴 缩进列也要从这里开始：绕排时首行缩进不能还从 x=0 画，
         * 否则两个全角空格会压在大字/图片底下。
         */
        insetX: Float = 0f,
    ) {
        var x = insetX
        if (!textFullJustify) {
            addCharsToLineNatural(
                book, absStartX, textLine, words, textPaint,
                x, true, compress, textWidths, srcList, clickList, indentChars, lineWidth, insetX
            )
            return
        }
        val bodyIndent = indentChars
        repeat(bodyIndent) {
            val x1 = x + indentCharWidth
            textLine.addColumn(
                TextColumn(
                    charData = ChapterProvider.indentChar,
                    start = absStartX + x,
                    end = absStartX + x1
                )
            )
            x = x1
            textLine.indentWidth = x
        }
        textLine.indentSize = bodyIndent
        if (words.size > bodyIndent) {
            val text1 = words.subList(bodyIndent, words.size)
            val textWidths1 = textWidths.subList(bodyIndent, textWidths.size)
            // 压缩量按"行内簇偏移"存，切掉缩进后下标要一起平移
            val compress1 = compress?.let {
                if (it.size > bodyIndent) it.copyOfRange(bodyIndent, it.size) else null
            }
            addCharsToLineMiddle(
                book, absStartX, textLine, text1, textPaint,
                desiredWidth, x, compress1, textWidths1, srcList, clickList, lineWidth
            )
        } else {
            applyRuns(textLine, compress, 0)
            checkLineWidth(textLine, absStartX, tailInkGap(words, textWidths, compress, textPaint), lineWidth, insetX)
        }
    }

    /**
     * 无缩进,两端对齐
     *
     * A5 改造（参考实现 §4.4）：
     * 1. 余量只分给**可拉伸**的间隙 —— 被折叠压过的间隙跳过（否则"压了又拉开"等于白折）；
     * 2. 单间隙超过 0.5em 就整行改左对齐，不硬凑；
     * 3. 只改列坐标，**不插字符**（P0-4：`chapterPosition`/选择/搜索/TTS 全靠字符偏移不变）。
     */
    private suspend fun addCharsToLineMiddle(
        book: Book,
        absStartX: Int,
        textLine: TextLine,
        words: List<String>,
        textPaint: TextPaint,
        /**自然排版长度**/
        desiredWidth: Float,
        /**起始x坐标**/
        startX: Float,
        /**该行标点压缩量（行内簇偏移对齐）**/
        compress: FloatArray?,
        textWidths: List<Float>,
        srcList: LinkedList<String>?,
        clickList: LinkedList<String?>?,
        /** 本段可用行宽（P4-2 盒子内缩时小于版心）：两端对齐的余量按它算 */
        lineWidth: Float = visibleWidth.toFloat(),
        /** 本行起点额外偏移（P4-3 左浮动），只用于溢出探针 */
        insetX: Float = 0f,
    ) {
        if (!textFullJustify) {
            addCharsToLineNatural(
                book, absStartX, textLine, words, textPaint,
                startX, false, compress, textWidths, srcList,
                clickList, paragraphIndent.length, lineWidth, insetX
            )
            return
        }
        /* 缩进列已经在本行最前面 ⇒ 分段时要跳过它们（它们不参与正文绘制） */
        val colOffset = textLine.columns.size
        val em = textPaint.textSize
        val spaceSize = words.count { it == " " }
        textLine.startX = absStartX + startX
        /* 行宽按**有效宽度**算：自然宽减压缩量，余量（含压缩回补）才是可分配空间 */
        val compressSum = compress?.sum() ?: 0f
        val residualWidth = lineWidth - desiredWidth + compressSum
        if (spaceSize > 1) {
            /* 空格对齐：余量只给空格间隙，且跳过被压缩过的空格 */
            val plan = Justify.plan(
                gapCount = words.lastIndex,
                stretchable = { i -> words[i] == " " && (compress?.getOrNull(i) ?: 0f) <= 0f },
                residual = residualWidth,
                em = em
            )
            val d = if (plan.leftAligned) 0f else plan.extra.firstOrNull { it > 0f } ?: 0f
            textLine.wordSpacing = d
            var x = startX
            for (index in words.indices) {
                val char = words[index]
                val cw = textWidths[index] - (compress?.getOrNull(index) ?: 0f)
                val extra = if (index != words.lastIndex && char == " ") d else 0f
                val x1 = x + cw + extra
                addCharToLine(
                    book, absStartX, textLine, char,
                    x, x1, index + 1 == words.size, srcList,
                    clickList
                )
                x = x1
            }
            /* 词间距由 paint 统一施加，无法与"某个被折叠的空格"共存 ⇒ 有压缩就退回逐列绘制 */
            if (compress != null) textLine.fastDrawSafe = false
        } else {
            val plan = Justify.plan(
                gapCount = words.lastIndex,
                stretchable = { i -> (compress?.getOrNull(i) ?: 0f) <= 0f },
                residual = residualWidth,
                em = em
            )
            val d = if (plan.leftAligned) 0f else plan.extra.firstOrNull { it > 0f } ?: 0f
            textLine.extraLetterSpacingOffsetX = -d / 2
            textLine.extraLetterSpacing = d / em
            var x = startX
            for (index in words.indices) {
                val char = words[index]
                val cw = textWidths[index] - (compress?.getOrNull(index) ?: 0f)
                val extra = if (index != words.lastIndex) plan.extra[index] else 0f
                val x1 = x + cw + extra
                addCharToLine(
                    book, absStartX, textLine, char,
                    x, x1, index + 1 == words.size, srcList,
                    clickList
                )
                x = x1
            }
        }
        applyRuns(textLine, compress, colOffset)
        checkLineWidth(textLine, absStartX, tailInkGap(words, textWidths, compress, textPaint), lineWidth, insetX)
    }

    /**
     * 自然排列
     *
     * @param indentChars 首行缩进占几个全角字符（与 [addCharsToLineFirst] 同一个值）。
     * 这里只用来记录 `indentWidth`（下划线与选中背景的起点），但同样不能写死读配置，
     * 否则书籍 1em 缩进的段落会把 `indentWidth` 记到第二个字之后。
     */
    private suspend fun addCharsToLineNatural(
        book: Book,
        absStartX: Int,
        textLine: TextLine,
        words: List<String>,
        textPaint: TextPaint,
        startX: Float,
        hasIndent: Boolean,
        /**该行标点压缩量（行内簇偏移对齐）**/
        compress: FloatArray?,
        textWidths: List<Float>,
        srcList: LinkedList<String>?,
        clickList: LinkedList<String?>?,
        indentChars: Int = paragraphIndent.length,
        /** 本段可用行宽（P4-2 盒子内缩时小于版心），只用于溢出探针 */
        lineWidth: Float = visibleWidth.toFloat(),
        /** 本行起点额外偏移（P4-3 左浮动），只用于溢出探针 */
        insetX: Float = 0f,
    ) {
        val indentLength = indentChars
        var x = startX
        textLine.startX = absStartX + startX
        val colOffset = textLine.columns.size
        for (index in words.indices) {
            val char = words[index]
            val cw = textWidths[index] - (compress?.getOrNull(index) ?: 0f)
            val x1 = x + cw
            addCharToLine(book, absStartX, textLine, char, x, x1, index + 1 == words.size, srcList, clickList)
            x = x1
            if (hasIndent && index == indentLength - 1) {
                textLine.indentWidth = x
            }
        }
        applyRuns(textLine, compress, colOffset)
        checkLineWidth(textLine, absStartX, tailInkGap(words, textWidths, compress, textPaint), lineWidth, insetX)
    }

    /**
     * 末簇「墨迹右缘 → 列右缘」的空白（px）。
     *
     * `checkLineWidth` 需要它把"声明宽度超了"换算成"墨迹真的越界了吗"。
     * 传入的 advance 用**压缩后**的（列宽），因为绘制列右缘就是压缩后的位置 ——
     * 用原始 advance 会把行尾收进的那部分重复扣掉，反而低估墨迹位置。
     */
    private fun tailInkGap(
        words: List<String>,
        textWidths: List<Float>,
        compress: FloatArray?,
        paint: TextPaint,
    ): Float {
        val last = words.lastIndex
        if (last < 0) return 0f
        val adv = textWidths[last] - (compress?.getOrNull(last) ?: 0f)
        return (adv - PunctMetrics.inkRight(paint, words[last])).coerceAtLeast(0f)
    }

    /**
     * 快绘制分段（A5）—— 把"整行等距"拆成"若干段各自等距"。
     *
     * 分段条件只有一个：**行中某簇被压缩过**（`compress[i] > 0`，即相邻标点折叠）。
     * 折叠改变了该簇的 advance，它后面的间隙就成了另一套间距，`drawText` 的单一
     * letterSpacing 表达不了。行尾收进（只压最后一簇）不产生分段 —— 它不改任何间隙，
     * 只把行末的声明宽度收到版心，整行仍然等距（A2 保住快路径的判据在这里继续成立）。
     *
     * `colOffset` = 正文首列在本行 `columns` 里的下标（首行前面有缩进列）。
     */
    private fun applyRuns(textLine: TextLine, compress: FloatArray?, colOffset: Int) {
        if (compress == null || compress.size < 2) return
        var boundaries: MutableList<Int>? = null
        for (i in 0 until compress.size - 1) {
            if (compress[i] <= 0f) continue
            if (boundaries == null) {
                boundaries = ArrayList(4)
                boundaries.add(0)
            }
            boundaries.add(colOffset + i + 1)
        }
        val list = boundaries ?: return
        if (colOffset > 0) list.add(1, colOffset)
        textLine.runStarts = list.toIntArray()
    }

    /**
     * 行宽 tripwire（A5）—— 取代上游 `exceed()` 的**职责②（标记异常）**。
     *
     * `exceed()` 原本干两件事：① 整行均缩救溢出；② 置 `exceed=true` 让该行退出快绘制。
     * A5 之后 ① 由断行期压缩接管（压缩量按簇吸收，墨迹贴齐版心），② 改成按段绘制后不需要了。
     * 但"溢出"这件事仍然必须能看见：真溢出 = 压缩三档没吸收掉（标点串太长 / 单簇超宽），
     * 那是**算法问题**，不是绘制问题 —— 所以留在装配期报一条 DEBUG，而不是悄悄均缩。
     *
     * 🔴 判据是**墨迹**不是声明宽度：行尾硬塞禁首标点（CPS）时声明宽度必然超版心，
     * 而 `，` `？` 的墨迹只占列左半边，视觉上根本没出界。按声明宽度判会每章稳定误报
     * （真机首轮：`，` 溢出 22px，墨迹实际越界 2px < visibleRect 的 10px 裁剪余量）。
     * 参数 `tailInkGap` 由 [tailInkGap] 算：末簇列宽减去墨迹右界。
     */
    private fun checkLineWidth(
        textLine: TextLine,
        absStartX: Int,
        tailGap: Float,
        lineWidth: Float = visibleWidth.toFloat(),
        /** 本行起点额外偏移（P4-3 绕排），右边界要跟着右移 */
        insetX: Float = 0f,
    ) {
        if (!BuildConfig.DEBUG) return
        val endX = textLine.lineEnd
        val limit = absStartX + insetX + lineWidth
        if (endX <= limit + 0.5f) return
        /* 声明宽度超了 ⇒ 再看墨迹：墨迹右缘 = 列右缘 − 末簇右侧空白 */
        val inkEnd = endX - tailGap
        if (inkEnd > limit + 0.5f) {
            LineBreakProbe.overflow(textLine.text, inkEnd - limit)
        }
    }

    /**
     * 行内字号缩放折进字宽（P4-12）。**必须在断行之前调用**。
     *
     * 偏移口径：`runs` 相对段落正文，`widthsArray` 相对 `缩进 + 正文`，所以要加 [indent]。
     * 只用乘不用重测：`getTextWidthsCompat` 是逐簇量出来的，缩放是线性的
     * （字体的字形 advance 与字号成正比，`text-size-adjust` 之外没有例外），
     * 重测一遍要遍历所有簇的 paint 调用，收益为零。
     */
    private fun applyRunWidthScale(
        widthsArray: FloatArray,
        runs: List<EpubRun>,
        indent: Int,
        textLength: Int
    ) {
        for (run in runs) {
            val scale = run.sizeScale
            if (scale <= 0f || kotlin.math.abs(scale - 1f) <= 0.001f) continue
            val from = (run.start + indent).coerceIn(0, textLength)
            val to = (run.end + indent).coerceIn(from, textLength)
            for (i in from until to) widthsArray[i] *= scale
        }
    }

    /**
     * 把行内样式挂到本行的列上（P4-12）。
     *
     * @param lineStart 本行首字在**段落正文**里的偏移（已扣掉缩进）
     * @param indent 缩进字符数 —— 列偏移是「缩进 + 正文」，比对前要减掉
     *
     * ## 为什么按列走而不是按 run 走
     *
     * 一个 run 可以跨行：本行只知道「我这一段字符落在哪个范围」，把范围换算成列才是
     * 这一行关心的事。按 run 走还得处理「run 起点在本行之前」「run 终点在本行之后」，
     * 而按列走只要问一句「这个字符位置有没有样式」。
     *
     * 🔴 缩进列（`indentChar`）也要走一遍：它们的位置落在正文偏移的**负数区**
     * （`pos - indent < 0`），自然取不到样式 —— 不能因为「缩进不该加粗」就跳过循环，
     * 否则后面所有列的偏移都少算两位。
     */
    private fun applyRunStyle(
        textLine: TextLine,
        runs: List<EpubRun>,
        lineStart: Int,
        indent: Int
    ): Float {
        var pos = lineStart
        var styled = false
        var maxScale = 1f
        for (column in textLine.columns) {
            val length = (column as? TextBaseColumn)?.charData?.length ?: 1
            if (column is TextColumn) {
                val style = styleAt(runs, pos - indent)
                if (style != null) {
                    column.runStyle = style
                    /* 纯链接（`<a href="#fn1">`）不算「有样式」：它画法与正文一致，
                     * 只是可点 —— 为它让整行退出快绘制是纯亏。 */
                    if (style.needsOwnPaint) styled = true
                    if (style.sizeScale > maxScale) maxScale = style.sizeScale
                }
            }
            pos += length
        }
        if (styled) textLine.hasRunStyle = true
        return maxScale
    }

    /**
     * P4-14：`::first-line` 落到第一行的每个文字列上。
     *
     * 与 [applyRunStyle] 的差别：这里**无法知道**行内有没有更具体的 span，
     * 所以先铺首行样式，再让 `applyRunStyle` 用行内 `<span>` 覆盖它 —— 后者代表
     * 作者更具体的声明（CSS 层叠里 `span` 赢 `::first-line`）。
     *
     * 🔴 一样必须抠 [RunStyle.needsOwnPaint]：只有加粗/斜体/下划线/颜色/字号变化
     * 才让整行退出快绘制，纯链接不影响。
     */
    private fun applyFirstLineStyle(textLine: TextLine, firstLine: EpubFirstLineStyle) {
        val style = RunStyle(
            bold = firstLine.bold,
            italic = firstLine.italic,
            sizeScale = firstLine.sizeScale,
            color = firstLine.color,
            underline = firstLine.underline,
            script = EpubRun.SCRIPT_NONE
        )
        for (column in textLine.columns) {
            if (column is TextColumn && column.runStyle == null) {
                column.runStyle = style
            }
        }
        if (style.needsOwnPaint) textLine.hasRunStyle = true
    }

    /** 字号缩放线性作用于 font metrics（同一字体的 ascent/descent 与 textSize 成正比） */
    private fun scaledMetrics(m: Paint.FontMetrics, scale: Float): Paint.FontMetrics =
        if (scale == 1f) m else Paint.FontMetrics().apply {
            top = m.top * scale
            ascent = m.ascent * scale
            descent = m.descent * scale
            bottom = m.bottom * scale
            leading = m.leading * scale
        }

    /** 段落偏移 → 列样式（runs 有序，命中率最高的就是当前段，线性扫足够） */
    private fun styleAt(runs: List<EpubRun>, position: Int): RunStyle? {
        if (position < 0) return null
        for (run in runs) {
            if (position < run.start) return null
            if (position < run.end) return RunStyle.of(run)
        }
        return null
    }

    /**
     * 表格行的「整行列样式表」（P4-12）。
     *
     * 单元格的 runs 偏移相对**本格**文本，而列是整行连续的 ⇒ 先按格起始位置平移，
     * 再把**格级字号**合进每一段：格级 `sizeScale` 是「这一列的字比正文小一号」
     * （`td.role{font-size:0.85em}` 用得很广），run 自己的 `font-size` 是格内的再缩放，
     * 两者相乘才是最终倍率。格内没有 run 覆盖的字符也要吃到格级倍率，所以空缺处补一段
     * 只带 `sizeScale` 的 run。
     */
    private fun buildCellRuns(cells: List<EpubTableCell>): List<EpubRun> {
        val out = ArrayList<EpubRun>()
        var offset = 0
        for (cell in cells) {
            val length = cell.length
            if (length > 0) {
                val base = cell.sizeScale
                val hasBaseScale = kotlin.math.abs(base - 1f) > 0.01f
                if (cell.runs.isEmpty()) {
                    if (hasBaseScale) out += EpubRun(offset, offset + length, sizeScale = base)
                } else {
                    var cursor = 0
                    for (run in cell.runs) {
                        val from = run.start.coerceIn(0, length)
                        if (from > cursor && hasBaseScale) {
                            out += EpubRun(offset + cursor, offset + from, sizeScale = base)
                        }
                        val mergedScale = if (kotlin.math.abs(run.sizeScale - 1f) <= 0.01f) {
                            base
                        } else {
                            run.sizeScale * base
                        }
                        out += run.copy(
                            start = offset + from,
                            end = offset + run.end.coerceIn(from, length),
                            sizeScale = mergedScale
                        )
                        cursor = maxOf(cursor, run.end.coerceIn(from, length))
                    }
                    if (cursor < length && hasBaseScale) {
                        out += EpubRun(offset + cursor, offset + length, sizeScale = base)
                    }
                }
            }
            offset += length
        }
        return out
    }

    /**
     * 添加字符
     */
    private suspend fun addCharToLine(
        book: Book,
        absStartX: Int,
        textLine: TextLine,
        char: String,
        xStart: Float,
        xEnd: Float,
        isLineEnd: Boolean,
        srcList: LinkedList<String>?,
        clickList: LinkedList<String?>?
    ) {
        val column = when {
            !srcList.isNullOrEmpty() && (char == srcReplaceStr || char == reviewStr) -> {
                val src = srcList.removeFirst()
                /* 🔴 `removeFirst()` 在空表上抛 NoSuchElementException ——
                 * `clickList` 来自段落数据（可能被坏缓存截断），不能假设它和 `srcList` 等长。
                 * 少一个动作只是「这张图不可点」，比整章排版崩掉好得多。 */
                val click = if (clickList.isNullOrEmpty()) null else clickList.removeFirst()
                ImageProvider.cacheImage(book, src, ReadBook.bookSource)
                /* 排查探针（P4-37）：click 有没有真的装到这一列上。
                 * 只在「有动作」时打，图片多的书也不会刷屏。 */
                if (!click.isNullOrBlank()) {
                    FqProbe.log("装列 click=${click.take(70)}")
                }
                ImageColumn(
                    start = absStartX + xStart,
                    end = absStartX + xEnd,
                    src = src,
                    click = click
                )
            }

            else -> {
                TextColumn(
                    start = absStartX + xStart,
                    end = absStartX + xEnd,
                    charData = char
                )
            }
        }
        textLine.addColumn(column)
    }

    private suspend fun prepareNextPageIfNeed(requestHeight: Float = -1f) {
        if (requestHeight > visibleHeight || requestHeight == -1f) {
            val textPage = pendingTextPage
            // 双页的 durY 不正确，可能会小于实际高度
            if (textPage.height < durY) {
                textPage.height = durY
            }
            if (doublePage && absStartX < viewWidth / 2) {
                //当前页面左列结束
                textPage.leftLineSize = textPage.lineSize
                absStartX = viewWidth / 2 + paddingLeft
            } else {
                //当前页面结束,设置各种值
                if (textPage.leftLineSize == 0) {
                    textPage.leftLineSize = textPage.lineSize
                }
                textPage.text = stringBuilder.toString()
                currentCoroutineContext().ensureActive()
                onPageCompleted()
                //新建页面
                pendingTextPage = TextPage().also { it.chapterBackground = layoutBackground }
                stringBuilder.clear()
                absStartX = paddingLeft
            }
            durY = 0f
        }
    }

    private fun allocateFloatArray(size: Int): FloatArray {
        if (size > floatArray.size) {
            floatArray = FloatArray(size)
        }
        return floatArray
    }

}

/**
 * P0-2（2026-10-28）：簇切分提为文件级顶层函数（原 TextChapterLayout 私有成员）。
 *
 * 🔴 硬约束：字素簇语义的唯一真值。新断行器（A3）**必须复用本函数**，
 * 禁止自己写按码点切分的 tokenizer —— TextColumn ↔ 字符的一一对应被
 * 选择（ContentTextView 逐列遍历）、搜索高亮（searchResultColumnCount）、
 * chapterPosition 累积依赖，切分语义一旦分叉（如复刻已死的 TextMeasure 按
 * 码点切）会让 emoji ZWJ 序列/旗标/组合字符被拆开，以上全部静默错位。
 *
 * 切分规则：widthsArray[i]==0 的后继字符归并进前一簇（getTextWidths 语义：
 * 第二代理元宽度为 0 → 归入前一簇）；isZeroWidthChar 四个零宽字符显式豁免自成簇。
 *
 * 🔴 2026-10-29 补丁（真机 S13 暴露）：**ZWJ 豁免是个坑**。`👨‍👩‍👧‍👦` 的测量结果是
 * `[2em, 0(ZWJ), 0, 0(ZWJ), 0, 0(ZWJ), 0]` —— ZWJ 因为被豁免而结束前一簇，它后面的
 * 👩/👧/👦 宽度又是 0，于是各自成为**新簇的簇首**，产出 3 个宽 0 的簇。
 * 逐列绘制时这些簇按"实际字形宽 2em"画出去，却只占了 0 列 ⇒ 后面的字被 emoji 压住。
 * 所以切分完再做一次 [mergeContinuations]：ZWJ / 变体选择符 / 肤色修饰符打头的簇
 * 并回前一簇，宽度用 `paint.measureText(整体)` 重测（不能按码点求和：整体渲染 ≠ 各码点和）。
 */
internal fun measureTextSplit(
    text: String,
    widthsArray: FloatArray,
    start: Int = 0,
    /**
     * 用于重测 emoji 序列宽度。传 null 时退化成"宽度相加"（仅单测用；
     * 生产路径必须传，否则 ZWJ 序列的簇宽会偏大）。
     */
    paint: TextPaint? = null,
): Pair<ArrayList<String>, ArrayList<Float>> {
    val length = text.length
    var clusterCount = 0
    for (i in start..<start + length) {
        if (widthsArray[i] > 0) clusterCount++
    }
    val widths = ArrayList<Float>(clusterCount)
    val stringList = ArrayList<String>(clusterCount)
    var i = 0
    while (i < length) {
        val clusterBaseIndex = i++
        widths.add(widthsArray[start + clusterBaseIndex])
        while (i < length && widthsArray[start + i] == 0f && !isZeroWidthChar(text[i])) {
            i++
        }
        stringList.add(text.substring(clusterBaseIndex, i))
    }
    if (stringList.size > 1) mergeContinuations(stringList, widths, paint)
    return stringList to widths
}

/**
 * 把「以 ZWJ / 变体选择符 / 肤色修饰符打头」的簇并回前一簇（P0-3 的 emoji 原子化）。
 *
 * 只处理簇首字符，正常中文/拉丁段落一次都不进循环体（`stringList.size > 1` 之后
 * 第一个字符判负即 `continue`），开销可以忽略。
 *
 * 🔴 宽度必须**整体重测**：`👨‍👩‍👧‍👦` 各码点宽度之和是 4×2em，实际渲染是 2em。
 * 按码点求和会让行变短（每行少放字），按首码点取值会漏掉后续 —— 只有 measureText(整体) 是对的。
 */
private fun mergeContinuations(
    words: ArrayList<String>,
    widths: ArrayList<Float>,
    paint: TextPaint?,
) {
    var i = 1
    while (i < words.size) {
        val w = words[i]
        if (!joinsWithPrevious(words[i - 1], w)) {
            i++
            continue
        }
        val merged = words[i - 1] + w
        words[i - 1] = merged
        widths[i - 1] = if (paint != null) paint.measureText(merged) else widths[i - 1] + widths[i]
        words.removeAt(i)
        widths.removeAt(i)
        /* 不递增 i：新簇仍是"合并结果"，若后面还跟着续接簇要继续并进去 */
    }
}

/**
 * 当前簇是不是上一簇的「延续」（应当并回一簇）。
 *
 * 三条规则，覆盖真机暴露的全部形态：
 *
 * 1. **前簇以连接符结尾** ⇒ 本簇是它的后半：`👨\u200D` + `👩\u200D` + `👦` 逐级并成 `👨‍👩‍👧‍👦`。
 *    （`getTextWidths` 把 ZWJ 的 0 宽并进了前一簇，所以"续接标记"落在**前簇尾部**而不是本簇首部 ——
 *    上一版只判本簇首部，故 ZWJ 序列一条都没合上，真机 S13 的叠字照旧。）
 * 2. **本簇以修饰符开头** ⇒ 组合符：组合音标、变体选择符 VS15/VS16、肤色、emoji tag 字符。
 * 3. **区域指示符成对** ⇒ 国旗：`🇨🇳` = U+1F1E8 U+1F1F3，两个码点各 2em 宽，
 *    宽度规则永远合不上，必须显式配对（且只在**前簇是单个** RI 时配，`🇨🇳🇯🇵` 不会并成一簇）。
 *
 * 🔴 一律按**码点**判：肤色/RI 都在补充平面，`Char` 里是代理对，拿 `Char.code` 比区间恒 false。
 */
private fun joinsWithPrevious(prev: String, cur: String): Boolean {
    if (prev.isEmpty() || cur.isEmpty()) return false
    val prevLast = Character.codePointBefore(prev, prev.length)
    val curFirst = Character.codePointAt(cur, 0)
    if (isJoiner(prevLast)) return true
    if (isModifier(curFirst)) return true
    return isRegionalIndicator(curFirst) && isSingleRegionalIndicator(prev)
}

/** 连接符：ZWJ / VS15 / VS16 / 肤色修饰符 —— 出现在簇尾表示"还没完" */
private fun isJoiner(cp: Int): Boolean =
    cp == 0x200D || cp == 0xFE0E || cp == 0xFE0F || cp in 0x1F3FB..0x1F3FF

/** 组合修饰符：组合类（NSM/封闭/组合空格）+ 变体选择符 + 肤色 + emoji tag */
private fun isModifier(cp: Int): Boolean {
    val type = Character.getType(cp)
    if (type == Character.NON_SPACING_MARK.toInt() ||
        type == Character.ENCLOSING_MARK.toInt() ||
        type == Character.COMBINING_SPACING_MARK.toInt()
    ) {
        return true
    }
    return isJoiner(cp) || cp in 0xE0020..0xE007F
}

private fun isRegionalIndicator(cp: Int): Boolean = cp in 0x1F1E6..0x1F1FF

/** 前簇恰好是**单个**区域指示符（成对的一半） */
private fun isSingleRegionalIndicator(s: String): Boolean =
    Character.codePointCount(s, 0, s.length) == 1 &&
        isRegionalIndicator(Character.codePointAt(s, 0))

/**
 * 零宽字符豁免表（U+200B ZWSP / U+200C ZWNJ / U+200D ZWJ / U+2060 WJ）：
 * 它们宽度为 0 但语义独立，不归并进前一簇。
 */
internal fun isZeroWidthChar(char: Char): Boolean {
    val code = char.code
    return code == 8203 || code == 8204 || code == 8205 || code == 8288
}

/**
 * P0-4（2026-10-28）：行文本 ↔ 章节偏移守恒自检。仅 debug 包生效，零行为变更。
 *
 * 守恒三不变式（精排改造 A2+ 每步必须保持，违规 = 进度漂移/搜索错位/笔记锚点错/TTS 跳字）：
 *  1. 每个字符恰好出现在一行（行间不重叠）；
 *  2. 行文本拼接 + 段末 \n == 章节逻辑字符串（禁止插入字符；对齐只能改列坐标）；
 *  3. TextPage.text / getNeedReadAloud 随之自动正确。
 *
 * 自检口径（按 calcTextLinePosition 的真实记账模型）：
 *  - 页内：next.pagePosition == prev.pagePosition + prev.charSize + (isParagraphEnd?1:0)，
 *    允许 gap==1（纯图行尾补的占位空格，"确保翻页时索引计算正确"的既有行为）；
 *  - 跨页：nextPage 首行 chapterPosition == prevPage 末行 chapterPosition + charSize +
 *    (isParagraphEnd?1:0)，同样允许 gap==1（图行空格落在页尾时）；
 *  - 重叠（gap<0）在任何位置都是错误（字符重复绘制/重复计数）。
 *
 * 违规只记 AppLog 不抛异常——A2+ 改造期间它是回归 tripwire，不是运行时防护。
 */
private fun checkChapterConservation(pages: List<TextPage>) {
    if (!BuildConfig.DEBUG) return
    var prev: TextLine? = null
    var prevPage: TextPage? = null
    for (page in pages) {
        for (line in page.lines) {
            val p = prev
            val pp = prevPage
            if (p != null && pp === page) {
                // 页内 tiling
                val expected = p.pagePosition + p.charSize + if (p.isParagraphEnd) 1 else 0
                val gap = line.pagePosition - expected
                if (gap < 0) {
                    AppLog.putDebug(
                        "守恒自检-页内重叠: para=${line.paragraphNum} " +
                            "prev[pagePos=${p.pagePosition},size=${p.charSize},end=${p.isParagraphEnd}] " +
                            "cur[pagePos=${line.pagePosition},cp=${line.chapterPosition}] gap=$gap"
                    )
                } else if (gap > 1) {
                    AppLog.putDebug(
                        "守恒自检-页内断档: para=${line.paragraphNum} " +
                            "prev[pagePos=${p.pagePosition},size=${p.charSize},end=${p.isParagraphEnd}] " +
                            "cur[pagePos=${line.pagePosition},cp=${line.chapterPosition}] gap=$gap"
                    )
                }
            } else if (p != null && pp != null) {
                // 跨页 chapterPosition 连续性（pagePosition 每页清零，跨页只看 chapterPosition）
                val expected = p.chapterPosition + p.charSize + if (p.isParagraphEnd) 1 else 0
                val gap = line.chapterPosition - expected
                if (gap < 0 || gap > 1) {
                    AppLog.putDebug(
                        "守恒自检-跨页错位: prev[cp=${p.chapterPosition},size=${p.charSize},end=${p.isParagraphEnd}] " +
                            "cur[cp=${line.chapterPosition},pagePos=${line.pagePosition}] gap=$gap"
                    )
                }
            }
            prev = line
            prevPage = page
        }
    }
}

/**
 * 首字下沉的字面填充系数（P4-3）。
 *
 * 字号 → 视觉高度不是 1:1：汉字在 em 框里只占约 88%，行高又含 leading。
 * 0.86 是「2 行高的首字看起来正好压住 2 行正文」的经验值 ——
 * 取 1.0 会让首字探出障碍下边界，正文第二行从字的下半截穿过去。
 */
private const val LETTER_FILL = 0.86f

/** 首字外框宽度 = 字宽 × 该系数（留一点气口，右侧文字不会贴着笔画） */
private const val LETTER_WIDTH_FILL = 1.06f
