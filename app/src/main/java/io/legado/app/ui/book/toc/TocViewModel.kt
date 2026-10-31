package io.legado.app.ui.book.toc


import android.app.Application
import android.net.Uri
import androidx.lifecycle.MutableLiveData
import io.legado.app.R
import io.legado.app.base.BaseViewModel
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.book.isLocal
import io.legado.app.model.ReadBook
import io.legado.app.model.localBook.LocalBook
import io.legado.app.utils.FileDoc
import io.legado.app.utils.GSON
import io.legado.app.utils.createFileIfNotExist
import io.legado.app.utils.openOutputStream
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.writeText

class TocViewModel(application: Application) : BaseViewModel(application) {
    var bookUrl: String = ""
    var bookData = MutableLiveData<Book>()
    var chapterListCallBack: ChapterListCallBack? = null
    var bookMarkCallBack: BookmarkCallBack? = null
    var searchKey: String? = null

    fun initBook(bookUrl: String) {
        this.bookUrl = bookUrl
        execute {
            appDb.bookDao.getBook(bookUrl)?.let {
                bookData.postValue(it)
            }
        }
    }

    fun upBookTocRule(book: Book, complete: (Throwable?) -> Unit) {
        execute {
            appDb.bookDao.update(book)
            LocalBook.getChapterList(book).let {
                appDb.bookChapterDao.delByBook(book.bookUrl)
                appDb.bookChapterDao.insert(*it.toTypedArray())
                appDb.bookDao.update(book)
                ReadBook.onChapterListUpdated(book)
                bookData.postValue(book)
            }
        }.onSuccess {
            complete.invoke(null)
        }.onError {
            complete.invoke(it)
        }
    }

    fun reverseToc(success: (book: Book) -> Unit) {
        execute {
            bookData.value?.apply {
                setReverseToc(!getReverseToc())
                val toc = appDb.bookChapterDao.getChapterList(bookUrl)
                val newToc = toc.reversed()
                newToc.forEachIndexed { index, bookChapter ->
                    bookChapter.index = index
                }
                appDb.bookChapterDao.insert(*newToc.toTypedArray())
            }
        }.onSuccess {
            it?.let(success)
        }
    }

    fun startChapterListSearch(newText: String?) {
        chapterListCallBack?.upChapterList(newText)
    }

    fun startBookmarkSearch(newText: String?) {
        bookMarkCallBack?.upBookmark(newText)
    }

    fun upChapterListAdapter() {
        chapterListCallBack?.upAdapter()
    }

    /**
     * 老书补目录层级（P4-7c）。
     *
     * ## 为什么需要
     *
     * `variable[tocLevel]` 是解析目录时**顺手写下的**。功能上线之前就导入的书，
     * 数据库里的章节永远没有这个键 —— 目录一直是平的。用户看到的症状是
     * 「多级目录不支持」，但真正的状态是「这本书的目录还没被新版解析过」，
     * 而这件事从界面上完全看不出来（不刷新就不知道）。
     *
     * ## 为什么不能无条件重解析
     *
     * - 书源目录（[Book.isLocal] == false）自带层级规则，不走 `LocalBook`，重解析
     *   会去联网，绝不能在开目录时自动触发；
     * - **扁平目录是合法的**：txt、以及本来只有一层的 epub，补完之后仍然没有
     *   `tocLevel`。所以判据不能是「有没有层级」，必须是「有没有按新口径解析过」。
     *
     * 记在 [Book] 的 `variable` 上（`tocLevelChecked`）—— 与章节同款写法，
     * 不用加列，老书缺这个键就是「没查过」，天然向后兼容。
     *
     * @return 是否真的重解析了（调用方据此决定要不要刷列表）
     */
    fun upgradeTocLevelIfNeeded(book: Book) {
        if (!book.isLocal) return
        if (book.getVariable(TOC_LEVEL_CHECKED_KEY_V2) == "1") return
        // `execute` 的 block 跑在 IO，onSuccess 跑回 Main —— 刷新列表必须在 Main
        execute {
            val chapters = appDb.bookChapterDao.getChapterList(book.bookUrl)
            /* 🔴 P4-8 修复：`getVariable(key)` 缺键返回 `""`，**永远不是 null**
             * （见 `RuleDataInterface.getVariable`）。写成 `!= null` 判定恒真，
             * 「老书补目录层级」的重解析一次都不会触发 —— 这就是二级目录
             * 真机一直不生效的根因。缺键的口径是空串。 */
            val alreadyTagged = chapters.any {
                /* 🔴 直读 `variableMap`（同 `tocLevelOf` 的口径）：`getVariable` 缺键还会
                 * 去问 `getBigVariable` ⇒ 每章一次 md5 + 文件查询，而缺键恰恰是**常态**。 */
                it.variableMap[BookChapter.TOC_LEVEL_KEY]?.isNotEmpty() == true
            }
            if (!alreadyTagged && chapters.isNotEmpty()) {
                /* 重解析一次。与 [loadChapter] 同样口径：先删后插，
                 * 否则 `insert` 遇主键冲突是 REPLASE，会把旧行的 `variable` 一起带走。 */
                val fresh = LocalBook.getChapterList(book)
                appDb.bookChapterDao.delByBook(book.bookUrl)
                appDb.bookChapterDao.insert(*fresh.toTypedArray())
                ReadBook.onChapterListUpdated(book)
            }
            /* 不管这次有没有补出层级都打标记：解析口径已经跑过一遍了，
             * 下次开目录不必再来。放在 `execute` 内部而不是外面 —— 外面是 UI 线程。 */
            book.putVariable(TOC_LEVEL_CHECKED_KEY_V2, "1")
            appDb.bookDao.update(book)
        }.onError {
            AppLog.put("补目录层级失败\n${it.localizedMessage}", it)
        }.onSuccess {
            chapterListCallBack?.upChapterList(searchKey)
        }
    }

    companion object {
        /**
         * 这本书的目录是否已按「带层级」的口径解析过（存在 [Book] 的 variable 里）。
         */
        private const val TOC_LEVEL_CHECKED_KEY_V2 = "tocLevelCheckedV2"
    }

    fun saveBookmark(treeUri: Uri) {
        execute {
            val book = bookData.value
                ?: throw NoStackTraceException(context.getString(R.string.no_book))
            val fileName = "bookmark-${book.name} ${book.author}.json"
            val doc = FileDoc.fromUri(treeUri, true)
            doc.createFileIfNotExist(fileName).writeText(
                GSON.toJson(
                    appDb.bookmarkDao.getByBook(book.name, book.author)
                )
            )
        }.onError {
            AppLog.put("导出失败\n${it.localizedMessage}", it, true)
        }.onSuccess {
            context.toastOnUi("导出成功")
        }
    }

    fun saveBookmarkMd(treeUri: Uri) {
        execute {
            val book = bookData.value
                ?: throw NoStackTraceException(context.getString(R.string.no_book))
            val fileName = "bookmark-${book.name} ${book.author}.md"
            val treeDoc = FileDoc.fromUri(treeUri, true)
            val fileDoc = treeDoc.createFileIfNotExist(fileName)
                .openOutputStream()
                .getOrThrow()
            fileDoc.use { outputStream ->
                outputStream.write("## ${book.name} ${book.author}\n\n".toByteArray())
                appDb.bookmarkDao.getByBook(book.name, book.author).forEach {
                    outputStream.write("#### ${it.chapterName}\n\n".toByteArray())
                    outputStream.write("###### 原文\n ${it.bookText}\n\n".toByteArray())
                    outputStream.write("###### 摘要\n ${it.content}\n\n".toByteArray())
                }
            }
        }.onError {
            AppLog.put("导出失败\n${it.localizedMessage}", it, true)
        }.onSuccess {
            context.toastOnUi("导出成功")
        }
    }

    interface ChapterListCallBack {
        fun upChapterList(searchKey: String?)

        fun clearDisplayTitle()

        fun upAdapter()
    }

    interface BookmarkCallBack {
        fun upBookmark(searchKey: String?)
    }
}