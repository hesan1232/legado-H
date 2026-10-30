package io.legado.app.model.webBook

import io.legado.app.R
import io.legado.app.constant.AppPattern
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.rule.ContentRule
import io.legado.app.exception.ContentEmptyException
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.RawContentStore
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.model.Debug
import io.legado.app.model.analyzeRule.AnalyzeRule
import io.legado.app.model.analyzeRule.AnalyzeRule.Companion.setChapter
import io.legado.app.model.analyzeRule.AnalyzeRule.Companion.setCoroutineContext
import io.legado.app.model.analyzeRule.AnalyzeRule.Companion.setNextChapterUrl
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.utils.HtmlFormatter
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.mapAsync
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.flow
import org.apache.commons.text.StringEscapeUtils
import splitties.init.appCtx
import io.legado.app.help.book.isAudio
import io.legado.app.help.book.isOnLineTxt
import io.legado.app.help.book.isVideo
import kotlinx.coroutines.currentCoroutineContext

/**
 * 获取正文
 */
object BookContent {

    /**
     * 单页解析结果。
     *
     * 原来是 `Pair<String, List<String>>`，P3-0a 要多带一份原始 HTML，于是收成一个
     * 具名类型 —— 位置参数 `first`/`second` 再加第三个就没人读得懂了。
     *
     * [rawHtml] 为 null 表示**这一页不采**（音频/视频/在线TXT/开关未开/不像 HTML）。
     * 调用方据此决定整章是否成对：半份 raw 比没有更坏，会产出一半有结构一半没有的章节。
     */
    private data class ParsedPage(
        val content: String,
        val nextUrls: List<String>,
        val rawHtml: String? = null
    )

    @Throws(Exception::class)
    suspend fun analyzeContent(
        bookSource: BookSource,
        book: Book,
        bookChapter: BookChapter,
        baseUrl: String,
        redirectUrl: String,
        body: String?,
        nextChapterUrl: String?,
        needSave: Boolean = true
    ): String {
        body ?: throw NoStackTraceException(
            appCtx.getString(R.string.error_get_web_content, baseUrl)
        )
        Debug.log(bookSource.bookSourceUrl, "≡获取成功:${baseUrl}")
        Debug.log(bookSource.bookSourceUrl, body, state = 40)
        val mNextChapterUrl = if (nextChapterUrl.isNullOrEmpty()) {
            appDb.bookChapterDao.getChapter(book.bookUrl, bookChapter.index + 1)?.url
                ?: appDb.bookChapterDao.getChapter(book.bookUrl, 0)?.url
        } else {
            nextChapterUrl
        }
        val contentList = arrayListOf<String>()
        /* P3-0a：原始 HTML 旁路。与 [contentList] 一一对应；任何一页没采到就不写整章
         * （见 [RawContentStore.join] 的调用点）。 */
        val rawList = arrayListOf<String>()
        val nextUrlList = arrayListOf(redirectUrl)
        val contentRule = bookSource.getContentRule()
        val analyzeRule = AnalyzeRule(book, bookSource)
        analyzeRule.setContent(body, baseUrl)
        analyzeRule.setRedirectUrl(redirectUrl)
        analyzeRule.setCoroutineContext(currentCoroutineContext())
        analyzeRule.setChapter(bookChapter)
        analyzeRule.setNextChapterUrl(mNextChapterUrl)
        currentCoroutineContext().ensureActive()
        var contentData = analyzeContent(
            book, baseUrl, redirectUrl, body, contentRule, bookChapter, bookSource, mNextChapterUrl
        )
        contentList.add(contentData.content)
        contentData.rawHtml?.let { rawList.add(it) }
        if (contentData.nextUrls.size == 1) {
            val webJs = contentRule.webJs
            var nextUrl = contentData.nextUrls[0]
            while (nextUrl.isNotEmpty() && !nextUrlList.contains(nextUrl)) {
                if (!mNextChapterUrl.isNullOrEmpty()
                    && NetworkUtils.getAbsoluteURL(redirectUrl, nextUrl)
                    == NetworkUtils.getAbsoluteURL(redirectUrl, mNextChapterUrl)
                ) break
                nextUrlList.add(nextUrl)
                currentCoroutineContext().ensureActive()
                val analyzeUrl = AnalyzeUrl(
                    mUrl = nextUrl,
                    source = bookSource,
                    ruleData = book,
                    coroutineContext = currentCoroutineContext()
                )
                val res = analyzeUrl.getStrResponseAwait(jsStr = webJs) //控制并发访问
                res.body?.let { nextBody ->
                    contentData = analyzeContent(
                        book, nextUrl, res.url, nextBody, contentRule,
                        bookChapter, bookSource, mNextChapterUrl,
                        printLog = false
                    )
                    nextUrl =
                        if (contentData.nextUrls.isNotEmpty()) contentData.nextUrls[0] else ""
                    contentList.add(contentData.content)
                    contentData.rawHtml?.let { rawList.add(it) }
                    Debug.log(bookSource.bookSourceUrl, "第${contentList.size}页完成")
                }
            }
            Debug.log(bookSource.bookSourceUrl, "◇本章总页数:${nextUrlList.size}")
        } else if (contentData.nextUrls.size > 1) {
            Debug.log(bookSource.bookSourceUrl, "◇并发解析正文,总页数:${contentData.nextUrls.size}")
            flow {
                for (urlStr in contentData.nextUrls) {
                    emit(urlStr)
                }
            }.mapAsync(AppConfig.threadCount) { urlStr ->
                val analyzeUrl = AnalyzeUrl(
                    mUrl = urlStr,
                    source = bookSource,
                    ruleData = book,
                    coroutineContext = currentCoroutineContext()
                )
                val res = analyzeUrl.getStrResponseAwait() //控制并发访问
                analyzeContent(
                    book, urlStr, res.url, res.body!!, contentRule,
                    bookChapter, bookSource, mNextChapterUrl,
                    getNextPageUrl = false,
                    printLog = false
                )
            }.collect {
                /* `mapAsync` 保序（send async 后按顺序 await），所以 `rawList` 与
                 * `contentList` 的下标仍然一一对应 —— 这是下面按 size 成对判断的前提。 */
                currentCoroutineContext().ensureActive()
                contentList.add(it.content)
                it.rawHtml?.let { raw -> rawList.add(raw) }
            }
        }
        val subContentRule = contentRule.subContent
        if (!subContentRule.isNullOrBlank()) { //副内容
            analyzeRule.getString(subContentRule).let { rawContent ->
                runCatching {
                    if (book.isOnLineTxt) {
                        contentList.add(rawContent)
                        return@let
                    }
                    val subContent = rawContent.trim().let {
                        if (it.startsWith("http", true)) {
                            AnalyzeUrl(
                                mUrl = it,
                                source = bookSource,
                                ruleData = book,
                                coroutineContext = currentCoroutineContext()
                            ).getStrResponseAwait().body
                        } else {
                            it
                        }
                    }
                    when {
                        book.isAudio -> {
                            bookChapter.putLyric(subContent)
                            Debug.log(bookSource.bookSourceUrl, "┌获取副文歌词")
                            Debug.log(bookSource.bookSourceUrl, "└\n$subContent")
                        }

                        book.isVideo -> {
                            bookChapter.putDanmaku(subContent)
                            Debug.log(bookSource.bookSourceUrl, "┌获取副文弹幕")
                            Debug.log(bookSource.bookSourceUrl, "└\n$subContent")
                        }
                    }
                }.onFailure { e ->
                    Debug.log(bookSource.bookSourceUrl, "获取副文出错, ${e.localizedMessage}")
                }
            }
        }
        var contentStr = contentList.joinToString("\n")
        //全文替换
        val replaceRegex = contentRule.replaceRegex
        if (!replaceRegex.isNullOrEmpty()) {
            contentStr = contentStr.split(AppPattern.LFRegex).joinToString("\n") { it.trim() }
            contentStr = analyzeRule.getString(replaceRegex, contentStr)
            if (book.isOnLineTxt) {
                contentStr = contentStr.split(AppPattern.LFRegex).joinToString("\n") { "　　$it" }
            }
        }
        val titleRule = contentRule.title //先正文再章节名称
        if (!titleRule.isNullOrBlank()) {
            var title = analyzeRule.runCatching {
                getString(titleRule)
            }.onFailure {
                Debug.log(bookSource.bookSourceUrl, "获取标题出错, ${it.localizedMessage}")
            }.getOrNull()
            if (!title.isNullOrBlank()) {
                val matchResult = AppPattern.imgRegex.find(title)
                if (matchResult != null) {
                    matchResult.groupValues[1]
                    val (group1,group2) = matchResult.destructured
                    title = if (group1 != "") {
                        group1
                    } else {
                        bookChapter.title
                    }
                    bookChapter.imgUrl = group2
                }
                bookChapter.title = title
                bookChapter.titleMD5 = null
                bookChapter.update()
            }
        }
        Debug.log(bookSource.bookSourceUrl, "┌获取章节名称")
        Debug.log(bookSource.bookSourceUrl, "└${bookChapter.title}")
        Debug.log(bookSource.bookSourceUrl, "┌获取正文内容")
        Debug.log(bookSource.bookSourceUrl, "└\n$contentStr")
        if (!bookChapter.isVolume && contentStr.isBlank()) {
            throw ContentEmptyException("内容为空")
        }
        /* P3-0a：raw 只在「每一页都采到了」时才成立。
         * 半份 raw（第 3 页是纯文本、前两页是 HTML）会让结构化路径上半章有样式、
         * 下半章没有，比整体降级更难看。视频/音频/在线TXT 的 rawList 恒为空 ⇒ 这里自然是 null。
         * 注意 `contentList` 可能多出副内容那一条，size 不等就自动放弃 —— 正是我们想要的。 */
        val rawHtml = if (rawList.size == contentList.size) {
            RawContentStore.join(rawList)
        } else {
            null
        }
        if (needSave) {
            BookHelp.saveContent(bookSource, book, bookChapter, contentStr, rawHtml)
        }
        return contentStr
    }

    @Throws(Exception::class)
    private suspend fun analyzeContent(
        book: Book,
        baseUrl: String,
        redirectUrl: String,
        body: String,
        contentRule: ContentRule,
        chapter: BookChapter,
        bookSource: BookSource,
        nextChapterUrl: String?,
        getNextPageUrl: Boolean = true,
        printLog: Boolean = true
    ): ParsedPage {
        val analyzeRule = AnalyzeRule(book, bookSource)
        analyzeRule.setContent(body, baseUrl)
        analyzeRule.setCoroutineContext(currentCoroutineContext())
        val rUrl = analyzeRule.setRedirectUrl(redirectUrl)
        analyzeRule.setNextChapterUrl(nextChapterUrl)
        val nextUrlList = arrayListOf<String>()
        analyzeRule.setChapter(chapter)
        //获取正文
        var content = analyzeRule.getString(contentRule.content, unescape = false)
        var rawHtml: String? = null
        if (!book.isAudio && !book.isVideo) { //音频和视频获取的是链接，不需要html格式化
            val useHtmlMap = mutableMapOf<String, String>()
            if (AppConfig.adaptSpecialStyle) {
                content = AppPattern.useHtmlRegex.replace(content) { matchResult ->
                    val placeholder = "{usehtml_${useHtmlMap.size}}"
                    useHtmlMap[placeholder] = matchResult.value
                    placeholder
                }
            }
            /* P3-0a：在压平**之前**留一份 DOM。
             * 这里拿到的 `content` 是「`<usehtml>` 已换成占位符」的状态，必须先还原成
             * 真 DOM（并剥掉 `<usehtml>` 这层壳，它只是给压平路径看的标记），
             * 否则 raw 里会出现 `{usehtml_0}` 这种占位串。 */
            if (shouldCaptureRaw(book)) {
                rawHtml = RawContentStore.normalize(
                    restoreUseHtml(content, useHtmlMap),
                    rUrl?.toString()
                )
            }
            content = HtmlFormatter.formatKeepImg(content, rUrl) //内置净化格式化
            if (content.indexOf('&') > -1) {
                content = StringEscapeUtils.unescapeHtml4(content)
            }
            useHtmlMap.forEach { (placeholder, originalContent) ->
                content = content.replace(placeholder, originalContent)
            }
        }
        //获取下一页链接
        if (getNextPageUrl) {
            val nextUrlRule = contentRule.nextContentUrl
            if (!nextUrlRule.isNullOrEmpty()) {
                Debug.log(bookSource.bookSourceUrl, "┌获取正文下一页链接", printLog)
                analyzeRule.getStringList(nextUrlRule, isUrl = true)?.let {
                    nextUrlList.addAll(it)
                }
                Debug.log(bookSource.bookSourceUrl, "└" + nextUrlList.joinToString("，"), printLog)
            }
        }
        return ParsedPage(content, nextUrlList, rawHtml)
    }

    /**
     * 这一章要不要采原始 HTML（P3-0a）。
     *
     * 三类排除，各有各的理由：
     * - 音频/视频：正文规则给的是播放地址，没有 DOM；
     * - 在线 TXT（`isOnLineTxt`）：正文本来就是纯文本，`<p>` 一个都没有，
     *   采集只会存一份和 `.nb` 等价的副本；
     * - 开关没开：raw 是纯文本的 3~5 倍，默认不开就不该悄悄占磁盘。
     *
     * 开关复用「按书籍样式排版」而不是新加一项：用户开这个开关的意图就是
     * 「我要精排」，而 raw 是精排的唯一原料 —— 两者必须同生同灭，否则会出现
     * 「开关开了但没有数据、要等重新获取」的哑状态。
     */
    private fun shouldCaptureRaw(book: Book): Boolean {
        if (book.isAudio || book.isVideo) return false
        if (book.isOnLineTxt) return false
        return ReadBookConfig.useStructuredEpub
    }

    /**
     * 把 `{usehtml_N}` 占位符换回原文，同时剥掉 `<usehtml>` 这层壳。
     *
     * 为什么必须剥壳：`<usehtml>` 是**给压平路径看的标记**（`TextChapterLayout` 见到它
     * 就转 `setTypeHtml` 走 Span 渲染），它不是 HTML 里的真实元素。留着的话 Jsoup 会
     * 造出一个未知元素，`EpubParagraphBuilder.isBlockElement` 按「不在 inline 名单里」
     * 判它是块 ⇒ 白白多一层段。
     */
    private fun restoreUseHtml(content: String, useHtmlMap: Map<String, String>): String {
        if (useHtmlMap.isEmpty()) return content
        var restored = content
        useHtmlMap.forEach { (placeholder, original) ->
            restored = restored.replace(
                placeholder,
                original.removeSurrounding("<usehtml>", "</usehtml>")
            )
        }
        return restored
    }
}
