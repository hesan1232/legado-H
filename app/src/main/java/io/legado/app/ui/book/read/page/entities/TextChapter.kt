package io.legado.app.ui.book.read.page.entities


import androidx.annotation.Keep
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.ReplaceRule
import io.legado.app.help.book.BookContent
import io.legado.app.ui.book.read.page.provider.LayoutProgressListener
import io.legado.app.ui.book.read.page.provider.TextChapterLayout
import io.legado.app.utils.fastBinarySearchBy
import kotlinx.coroutines.CoroutineScope
import kotlin.math.abs
import kotlin.math.min

/**
 * 章节信息
 */
@Keep
@Suppress("unused")
data class TextChapter(
    val chapter: BookChapter,
    val position: Int,
    val title: String,
    val chaptersSize: Int,
    val sameTitleRemoved: Boolean,
    val isVip: Boolean,
    val isPay: Boolean,
    //起效的替换规则
    val effectiveReplaceRules: List<ReplaceRule>?
) : LayoutProgressListener {

    private val textPages = arrayListOf<TextPage>()
    val pages: List<TextPage> get() = textPages

    /**
     * 本章的页面背景（P4-7，来自 `body` 的 background）。
     *
     * 不做成构造参数：`TextChapter` 有十几个构造点（绑定章节、模拟翻页、目录跳转…），
     * 加一个只有画布关心的字段会把它们全改一遍。排版时由 [TextChapterLayout] 赋值，
     * 绘制时 [io.legado.app.ui.book.read.page.ContentTextView] 读一次。
     *
     * null = 这一章没有页面背景（绝大多数正文章），绘制层直接短路。
     */
    var pageBackground: io.legado.app.model.localBook.epubcss.EpubPageBackground? = null

    /**
     * 一章多文件时**每个文件各自的**页面背景（P4-30），按起始段落下标升序。
     *
     * 只留 [pageBackground] 一个值时，《诡秘之主》「制作说明」章
     * （`illustration.xhtml` 白底 + `introduction.xhtml` 土黄底）会被白底占住，
     * 简介页的 `bgcolor` 永远画不出来 —— 用户看到的是「整页纯白」。
     *
     * 绘制时按**当前页首段的段号**选（见 `ContentTextView.drawPageBackground`），页内不切换。
     * 空列表 = 没有分区间的背景，退回 [pageBackground]。
     */
    var chapterBackgrounds: List<io.legado.app.model.localBook.epubcss.EpubChapterBackground> =
        emptyList()

    /**
     * 某一页该用哪个页面背景（P4-30）。
     *
     * 按**页首行的段号**在 [chapterBackgrounds] 里找最后一个起点不超过它的区间 ——
     * 与浏览器一致：不同 xhtml 是不同页，页内不换背景。
     *
     * 页首行段号为 0（章节标题行 / 空页）或区间表为空时退回 [pageBackground]。
     */
    fun pageBackgroundOf(page: TextPage): io.legado.app.model.localBook.epubcss.EpubPageBackground? {
        val paragraphNum = page.lines.firstOrNull { it.paragraphNum > 0 }?.paragraphNum ?: 0
        return io.legado.app.model.localBook.epubcss.EpubChapterBackground.pick(
            chapterBackgrounds, pageBackground, paragraphNum
        )
    }

    private var layout: TextChapterLayout? = null

    val layoutChannel get() = layout!!.channel

    fun getPage(index: Int): TextPage? {
        return pages.getOrNull(index)
    }

    fun getPageByReadPos(readPos: Int): TextPage? {
        return getPage(getPageIndexByCharIndex(readPos))
    }

    val lastPage: TextPage? get() = pages.lastOrNull()

    val lastIndex: Int get() = pages.lastIndex

    val lastReadLength: Int get() = getReadLength(lastIndex)

    val pageSize: Int get() = pages.size

    var listener: LayoutProgressListener? = null

    var isCompleted = false

    val paragraphs by lazy {
        paragraphsInternal
    }

    val pageParagraphs by lazy {
        pageParagraphsInternal
    }

    val paragraphsInternal: ArrayList<TextParagraph>
        get() {
            val paragraphs = arrayListOf<TextParagraph>()
            for (i in pages.indices) {
                val lines = pages[i].lines
                for (a in lines.indices) {
                    val line = lines[a]
                    if (line.paragraphNum <= 0) continue
                    if (paragraphs.lastIndex < line.paragraphNum - 1) {
                        paragraphs.add(TextParagraph(line.paragraphNum))
                    }
                    paragraphs[line.paragraphNum - 1].textLines.add(line)
                }
            }
            return paragraphs
        }

    val pageParagraphsInternal: List<TextParagraph>
        get() {
            val paragraphs = arrayListOf<TextParagraph>()
            for (i in pages.indices) {
                paragraphs.addAll(pages[i].paragraphs)
            }
            for (i in paragraphs.indices) {
                paragraphs[i].num = i + 1
            }
            return paragraphs
        }

    /**
     * @param index 页数
     * @return 是否是最后一页
     */
    fun isLastIndex(index: Int): Boolean {
        return isCompleted && index >= pages.size - 1
    }

    fun isLastIndexCurrent(index: Int): Boolean {
        return index >= pages.size - 1
    }

    /**
     * @param pageIndex 页数
     * @return 已读长度
     */
    fun getReadLength(pageIndex: Int): Int {
        if (pageIndex < 0 || pages.isEmpty()) return 0
        return pages[min(pageIndex, lastIndex)].chapterPosition
        /*
        var length = 0
        val maxIndex = min(pageIndex, pages.size)
        for (index in 0 until maxIndex) {
            length += pages[index].charSize
        }
        return length
        */
    }

    /**
     * @param length 当前页面文字在章节中的位置
     * @return 下一页位置,如果没有下一页返回-1
     */
    fun getNextPageLength(length: Int): Int {
        val pageIndex = getPageIndexByCharIndex(length)
        if (pageIndex + 1 >= pageSize) {
            return -1
        }
        return getReadLength(pageIndex + 1)
    }

    /**
     * @param length 当前页面文字在章节中的位置
     * @return 上一页位置,如果没有上一页返回-1
     */
    fun getPrevPageLength(length: Int): Int {
        val pageIndex = getPageIndexByCharIndex(length)
        if (pageIndex - 1 < 0) {
            return -1
        }
        return getReadLength(pageIndex - 1)
    }

    /**
     * 获取内容
     */
    fun getContent(): String {
        val stringBuilder = StringBuilder()
        pages.forEach {
            stringBuilder.append(it.text)
        }
        return stringBuilder.toString()
    }

    /**
     * @return 获取未读文字
     */
    fun getUnRead(pageIndex: Int): String {
        val stringBuilder = StringBuilder()
        if (pages.isNotEmpty()) {
            for (index in pageIndex..pages.lastIndex) {
                stringBuilder.append(pages[index].text)
            }
        }
        return stringBuilder.toString()
    }

    /**
     * @return 需要朗读的文本列表
     * @param pageIndex 起始页
     * @param pageSplit 是否分页
     * @param startPos 从当前页什么地方开始朗读
     */
    fun getNeedReadAloud(
        pageIndex: Int,
        pageSplit: Boolean,
        startPos: Int,
        pageEndIndex: Int = pages.lastIndex
    ): String {
        val stringBuilder = StringBuilder()
        if (pages.isNotEmpty()) {
            for (index in pageIndex..min(pageEndIndex, pages.lastIndex)) {
                stringBuilder.append(pages[index].text.replace(Regex("[袮꧁]"), " "))
                if (pageSplit && !stringBuilder.endsWith("\n")) {
                    stringBuilder.append("\n")
                }
            }
        }
        return stringBuilder.substring(startPos).toString()
    }

    fun getParagraphNum(
        position: Int,
        pageSplit: Boolean,
    ): Int {
        val paragraphs = getParagraphs(pageSplit)
        paragraphs.forEach { paragraph ->
            /* 🔴 P4-25：空段落必须跳过。`chapterIndices` 是
             * `firstLine.chapterPosition..lastLine.chapterPosition + …`，而
             * `firstLine/lastLine` 就是 `textLines.first()/last()` —— 空列表会抛
             * `NoSuchElementException`。真机「翻到制作说明报错」：`TextPage.paragraphsInternal`
             * 会先 `add(TextParagraph(0))` 占位，极短章节（版权页）有可能留下没接到行的段落。 */
            if (paragraph.textLines.isEmpty()) return@forEach
            if (position in paragraph.chapterIndices) {
                return paragraph.num
            }
        }
        return -1
    }

    fun getParagraphs(pageSplit: Boolean): List<TextParagraph> {
        return if (pageSplit) {
            if (isCompleted) pageParagraphs else pageParagraphsInternal
        } else {
            if (isCompleted) paragraphs else paragraphsInternal
        }
    }

    fun getLastParagraphPosition(): Int {
        /* 🔴 P4-25：同理 `getParagraphNum` —— 空页/空段落时 `last()` 会抛
         * `NoSuchElementException`，而 `chapterPosition` 又是 `firstLine.chapterPosition`。
         * 朗读服务拿到 0 只会从头读，比整章崩掉好。 */
        val last = pageParagraphs.lastOrNull { it.textLines.isNotEmpty() } ?: return 0
        return last.chapterPosition
    }

    /**
     * @return 根据索引位置获取所在页
     */
    fun getPageIndexByCharIndex(charIndex: Int): Int {
        val pageSize = pages.size
        if (pageSize == 0) {
            return -1
        }
        val bIndex = pages.fastBinarySearchBy(charIndex, 0, pageSize) {
            it.chapterPosition
        }
        val index = abs(bIndex + 1) - 1
        // 判断是否已经排版到 charIndex ，没有则返回 -1
        if (!isCompleted && index == pageSize - 1) {
            val page = pages[index]
            val pageEndPos = page.chapterPosition + page.charSize
            if (charIndex > pageEndPos) {
                return -1
            }
        }
        return index
        /*
        var length = 0
        for (i in pages.indices) {
            val page = pages[i]
            length += page.charSize
            if (length > charIndex) {
                return page.index
            }
        }
        return pages.lastIndex
        */
    }

    fun clearSearchResult() {
        for (i in pages.indices) {
            val page = pages[i]
            page.searchResult.forEach {
                it.selected = false
                it.isSearchResult = false
            }
            page.searchResult.clear()
        }
    }

    fun createLayout(scope: CoroutineScope, book: Book, bookContent: BookContent) {
        if (layout != null) {
            throw IllegalStateException("已经排版过了")
        }
        layout = TextChapterLayout(
            scope,
            this,
            textPages,
            book,
            bookContent,
        )
    }

    fun setProgressListener(l: LayoutProgressListener?) {
        if (isCompleted) {
            // no op
        } else if (layout?.exception != null) {
            l?.onLayoutException(layout?.exception!!)
        } else {
            listener = l
        }
    }

    override fun onLayoutPageCompleted(index: Int, page: TextPage) {
        listener?.onLayoutPageCompleted(index, page)
    }

    override fun onLayoutCompleted() {
        isCompleted = true
        listener?.onLayoutCompleted()
        listener = null
    }

    override fun onLayoutException(e: Throwable) {
        listener?.onLayoutException(e)
        listener = null
    }

    fun cancelLayout() {
        layout?.cancel()
        listener = null
    }

    companion object {
        val emptyTextChapter = TextChapter(
            BookChapter(), -1, "emptyTextChapter", -1,
            sameTitleRemoved = false,
            isVip = false,
            isPay = false,
            null
        ).apply { isCompleted = true }
    }

}
