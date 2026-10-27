package io.legado.app.ui.rss.read

import android.webkit.JavascriptInterface
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.script.rhino.runScriptWithContext
import io.legado.app.constant.BookType
import io.legado.app.data.appDb
import io.legado.app.data.entities.BaseSource
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.RssReadRecord
import io.legado.app.data.entities.RssSource
import io.legado.app.help.JsExtensions
import io.legado.app.lib.dialogs.alert
import io.legado.app.model.AudioPlay
import io.legado.app.model.ReadBook
import io.legado.app.model.VideoPlay
import io.legado.app.model.analyzeRule.AnalyzeRule
import io.legado.app.model.analyzeRule.AnalyzeRule.Companion.setChapter
import io.legado.app.ui.association.AddToBookshelfDialog
import io.legado.app.ui.book.explore.ExploreShowActivity
import io.legado.app.ui.book.search.SearchActivity
import io.legado.app.ui.login.SourceLoginActivity
import io.legado.app.ui.rss.article.RssSortActivity
import io.legado.app.ui.widget.dialog.PhotoDialog
import io.legado.app.utils.isJsonObject
import io.legado.app.utils.openUrl
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.startActivity
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Dispatchers.Main
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.net.URL


@Suppress("unused")
open class RssJsExtensions(
    activity: AppCompatActivity?,
    source: BaseSource?,
    val bookType: Int = 0
) : JsExtensions {

    val activityRef: WeakReference<AppCompatActivity> = WeakReference(activity)
    val sourceRef: WeakReference<BaseSource?> = WeakReference(source)

    override fun getSource(): BaseSource? {
        return sourceRef.get()
    }

    override fun getTag(): String? {
        return getSource()?.getTag()
    }

    /**
     * 跳章（书源 JS 调用）：复刻 sureNewProgress 的确认弹窗交互。
     * 🔴 脚本经 RhinoClassShutter 封死了 Intent/Context/ActivityThread，JS 侧无法
     * 自行 startActivity，跳章必须走引擎内部 ReadBook.openChapter。
     * 脚本运行在 IO 协程，UI 操作（弹窗/跳章）必须回主线程。
     *
     * @param index  目标章节下标（0-based）
     * @param message 确认弹窗正文，null 时用默认文案
     * @return false = 当前无 Activity 引用（不在阅读页内），JS 侧据此提示
     */
    // 🔴 只用两个参数：Rhino 反射按签名精确匹配，Kotlin 默认参数不生成重载，
    // 多一个可选参数就会让 JS 的 two-arg 调用 NoSuchMethod。
    // 🔴 必须带 @JavascriptInterface：WebView 桥（BottomWebViewDialog 的 java=WebJsExtensions，
    // 继承本类）只暴露带注解的方法——正文点击端走 Rhino 反射不受影响，但番茄工具弹窗
    // （showBrowser → WebJsExtensions）里 java.jumpChapter 之前是 undefined ⇒ 拉取进度
    // 只能降级复制章名。加注解后弹窗内可直接确认跳章（2026-10-27）。
    @JavascriptInterface
    fun jumpChapter(index: Int, message: String?): Boolean {
        val activity = activityRef.get() ?: return false
        activity.runOnUiThread {
            activity.alert("跳转确认", message ?: "跳转到第 ${index + 1} 章？") {
                okButton { ReadBook.openChapter(index, 0) }
                noButton()
            }
        }
        return true
    }

    @JavascriptInterface
    fun put(key: String, value: String): String {
        getSource()?.put(key, value)
        return value
    }

    @JavascriptInterface
    fun get(key: String): String {
        return getSource()?.get(key) ?: ""
    }

    @JavascriptInterface
    @JvmOverloads
    fun searchBook(key: String, searchScope: String? = null) {
        activityRef.get()?.let {
            SearchActivity.start(it, key, searchScope)
        }
    }

    fun searchBook(key: String, source: BookSource) {
        activityRef.get()?.let {
            SearchActivity.start(it, source, key)
        }
    }

    @JavascriptInterface
    fun addBook(bookUrl: String) {
        activityRef.get()?.showDialogFragment(AddToBookshelfDialog(bookUrl))
    }

    @JavascriptInterface
    fun showPhoto(src: String) {
        activityRef.get()?.showDialogFragment(PhotoDialog(src, getSource()?.getKey()))
    }


    @JavascriptInterface
    @JvmOverloads
    fun open(name: String, url: String? = null, title: String? = null, origin: String? = null) {
        val activity = activityRef.get() ?: return
        activity.lifecycleScope.launch(IO) {
            val source = getSource() ?: return@launch
            when (name) {
                "login" -> {
                    if (activity is SourceLoginActivity) {
                        activity.toastOnUi("已在登录界面")
                        return@launch
                    }
                    val toSource = origin?.let { o ->
                        appDb.bookSourceDao.getBookSource(o)
                    } ?: source
                    if (toSource.loginUrl.isNullOrBlank()) {
                        activity.toastOnUi("源未配置登录")
                        return@launch
                    }
                    when (toSource) {
                        is BookSource -> {
                            withContext(Main) {
                                activity.startActivity<SourceLoginActivity> {
                                    putExtra("bookType", bookType)
                                    putExtra("type", "bookSource")
                                    putExtra("key", toSource.bookSourceUrl)
                                }
                            }
                        }

                        is RssSource -> {
                            withContext(Main) {
                                activity.startActivity<SourceLoginActivity> {
                                    putExtra("type", "rssSource")
                                    putExtra("key", toSource.sourceUrl)
                                }
                            }
                        }
                    }
                }

                "sort" -> {
                    val toSource = origin?.let { o ->
                        appDb.rssSourceDao.getByKey(o)
                    } ?: (source as? RssSource) ?: return@launch
                    val sortUrl = if (url.isJsonObject()) {
                        url
                    } else {
                        title?.let {
                            JSONObject().put(title, url).toString()
                        } ?: url
                    }
                    val sourceUrl = toSource.sourceUrl
                    RssSortActivity.start(activity, sortUrl, sourceUrl)
                }

                "rss" -> {
                    val toSource = origin?.let { o ->
                        appDb.rssSourceDao.getByKey(o)
                    } ?: (source as? RssSource) ?: return@launch
                    val title = title ?: toSource.sourceName
                    val sourceUrl = toSource.sourceUrl
                    val singleTop = sourceUrl == source.getKey()
                    if (url.isNullOrBlank()) {
                        if (toSource.singleUrl) {
                            if (sourceUrl.startsWith("http", true)) {
                                ReadRssActivity.start(
                                    activity,
                                    singleTop,
                                    sourceUrl,
                                    title
                                )
                            } else {
                                activity.openUrl(sourceUrl)
                            }
                            return@launch
                        }
                        val startHtml = toSource.startHtml?.let {
                            when {
                                it.startsWith("@js:") -> runScriptWithContext {
                                    toSource.evalJS(it.substring(4)).toString()
                                }

                                it.startsWith("<js>") -> runScriptWithContext {
                                    toSource.evalJS(it.substring(4, it.lastIndexOf("<"))).toString()
                                }

                                else -> it
                            }
                        }
                        if (startHtml.isNullOrBlank()) {
                            RssSortActivity.start(activity, null, sourceUrl)
                        } else {
                            ReadRssActivity.start(
                                activity,
                                singleTop,
                                sourceUrl,
                                title,
                                startHtml = startHtml
                            )
                        }
                        return@launch
                    }
                    val rss =appDb.rssStarDao.get(sourceUrl, url)?.toRecord() ?: appDb.rssArticleDao.getByLink(sourceUrl, url)?.toRecord()
                    val rssReadRecord = rss ?: RssReadRecord(
                        record = url,
                        title = title,
                        origin = sourceUrl,
                        readTime = System.currentTimeMillis()
                    )
                    appDb.rssReadRecordDao.insertRecord(rssReadRecord) //留下历史记录
                    withContext(Main) {
                        ReadRssActivity.start(
                            activity,
                            singleTop,
                            sourceUrl,
                            title,
                            url
                        )
                    }
                }

                "search" -> {
                    title?.let {
                        origin?.let { o  ->
                            appDb.bookSourceDao.getBookSource(o)?.let { s ->
                                searchBook(it, s)
                                return@launch
                            }
                        }
                        searchBook(it)
                    }
                }

                "explore" -> {
                    val toSource = origin?.let { o ->
                        appDb.bookSourceDao.getBookSource(o)
                    } ?: (source as? BookSource) ?: return@launch
                    val sourceUrl = toSource.bookSourceUrl
                    withContext(Main) {
                        activity.startActivity<ExploreShowActivity> {
                            putExtra("exploreName", title)
                            putExtra("sourceUrl", sourceUrl)
                            putExtra("exploreUrl", url)
                        }
                    }
                }
            }
        }
    }

    /** AnalyzeRule实现 **/
    private val bookAndChapter by lazy {
        var book: Book? = null
        var chapter: BookChapter? = null
        when (bookType) {
            BookType.text -> {
                book = ReadBook.book?.also {
                    chapter = appDb.bookChapterDao.getChapter(
                        it.bookUrl,
                        ReadBook.durChapterIndex
                    )
                }
            }

            BookType.audio -> {
                book = AudioPlay.book
                chapter = AudioPlay.durChapter
            }

            BookType.video -> {
                book = VideoPlay.book
                chapter = VideoPlay.chapter
            }
        }
        Pair(book, chapter)
    }
    private val book: Book? get() = bookAndChapter.first
    private val chapter: BookChapter? get() = bookAndChapter.second

    val analyzeRule by lazy {
        AnalyzeRule(book, source = getSource()).setChapter(chapter)
    }

    @JavascriptInterface
    @JvmOverloads
    fun setContent(content: Any?, baseUrl: String? = null): AnalyzeRule {
        return analyzeRule.setContent(content, baseUrl)
    }

    @JavascriptInterface
    fun setBaseUrl(baseUrl: String?): AnalyzeRule {
        return analyzeRule.setBaseUrl(baseUrl)
    }

    @JavascriptInterface
    fun setRedirectUrl(url: String): URL? {
        return analyzeRule.setRedirectUrl(url)
    }

    @JvmOverloads
    fun getStringList(rule: String?, mContent: Any? = null, isUrl: Boolean = false): List<String>? {
        return analyzeRule.getStringList(rule, mContent, isUrl)
    }

    @JvmOverloads
    fun getString(ruleStr: String?, mContent: Any? = null, isUrl: Boolean = false): String {
        return analyzeRule.getString(ruleStr, mContent, isUrl)
    }

    @JavascriptInterface
    fun getString(ruleStr: String?, unescape: Boolean): String {
        return analyzeRule.getString(ruleStr, unescape)
    }

    fun getElement(ruleStr: String): Any? {
        return analyzeRule.getElement(ruleStr)
    }

    fun getElements(ruleStr: String): List<Any> {
        return analyzeRule.getElements(ruleStr)
    }

}
