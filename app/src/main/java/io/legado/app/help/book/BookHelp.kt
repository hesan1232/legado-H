package io.legado.app.help.book

import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import androidx.documentfile.provider.DocumentFile
import com.script.rhino.runScriptWithContext
import io.legado.app.BuildConfig
import io.legado.app.constant.AppLog
import io.legado.app.constant.AppPattern
import io.legado.app.constant.EventBus
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookSource
import io.legado.app.help.config.AppConfig
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.model.localBook.LocalBook
import io.legado.app.model.localBook.epubcss.EpubParagraphCache
import io.legado.app.utils.ArchiveUtils
import io.legado.app.utils.FileUtils
import io.legado.app.utils.ImageUtils
import io.legado.app.utils.MD5Utils
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.StringUtils
import io.legado.app.utils.SvgUtils
import io.legado.app.utils.UrlUtil
import io.legado.app.utils.createFileIfNotExist
import io.legado.app.utils.exists
import io.legado.app.utils.externalFiles
import io.legado.app.utils.getFile
import io.legado.app.utils.isContentScheme
import io.legado.app.utils.onEachParallel
import io.legado.app.utils.postEvent
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.apache.commons.text.similarity.JaccardSimilarity
import splitties.init.appCtx
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

@Suppress("unused", "ConstPropertyName")
object BookHelp {
    private val downloadDir: File = appCtx.externalFiles
    private const val cacheFolderName = "book_cache"
    private const val cacheImageFolderName = "images"
    private const val cacheEpubFolderName = "epub"

    /**
     * 每章保留几个结构化缓存桶（见 [pruneStructuredBuckets]）。
     * 2 个 = 当前 + 上一次，够用户来回对比字号/三态，又不至于让缓存无上限增长。
     */
    private const val STRUCTURED_BUCKET_KEEP = 2

    /**
     * 原始 HTML 旁路的后缀（P3-0a），见 [saveRawContent]。
     *
     * 文件名形如 `00012-<md5>.rh`，与正文 `.nb`、结构化桶 `.st<四维>` 同目录并列。
     */
    private const val RAW_SUFFIX = "rh"
    private val downloadImages = ConcurrentHashMap<String, Mutex>()

    val cachePath = FileUtils.getPath(downloadDir, cacheFolderName)

    fun clearCache() {
        FileUtils.delete(
            FileUtils.getPath(downloadDir, cacheFolderName)
        )
    }

    fun clearCache(book: Book) {
        val filePath = FileUtils.getPath(downloadDir, cacheFolderName, book.getFolderName())
        FileUtils.delete(filePath)
    }

    fun updateCacheFolder(oldBook: Book, newBook: Book) {
        val oldFolderName = oldBook.getFolderNameNoCache()
        val newFolderName = newBook.getFolderNameNoCache()
        if (oldFolderName == newFolderName) return
        val oldFolderPath = FileUtils.getPath(
            downloadDir,
            cacheFolderName,
            oldFolderName
        )
        val newFolderPath = FileUtils.getPath(
            downloadDir,
            cacheFolderName,
            newFolderName
        )
        FileUtils.move(oldFolderPath, newFolderPath)
    }

    /**
     * 清除已删除书的缓存 解压缓存
     */
    suspend fun clearInvalidCache() {
        withContext(IO) {
            val bookFolderNames = hashSetOf<String>()
            val originNames = hashSetOf<String>()
            appDb.bookDao.all.forEach {
                clearComicCache(it)
                bookFolderNames.add(it.getFolderName())
                if (it.isEpub) originNames.add(it.originName)
            }
            downloadDir.getFile(cacheFolderName)
                .listFiles()?.forEach { bookFile ->
                    if (!bookFolderNames.contains(bookFile.name)) {
                        FileUtils.delete(bookFile.absolutePath)
                    }
                }
            downloadDir.getFile(cacheEpubFolderName)
                .listFiles()?.forEach { epubFile ->
                    if (!originNames.contains(epubFile.name)) {
                        FileUtils.delete(epubFile.absolutePath)
                    }
                }
            FileUtils.delete(ArchiveUtils.TEMP_PATH)
            val filesDir = appCtx.filesDir
            FileUtils.delete("$filesDir/shareBookSource.json")
            FileUtils.delete("$filesDir/shareRssSource.json")
            FileUtils.delete("$filesDir/books.json")
        }
    }

    //清除已经看过的漫画数据
    private fun clearComicCache(book: Book) {
        //只处理漫画
        //为0的时候，不清除已缓存数据
        if (!book.isImage || AppConfig.imageRetainNum == 0) {
            return
        }
        //向前保留设定数量，向后保留预下载数量
        val startIndex = book.durChapterIndex - AppConfig.imageRetainNum
        val endIndex = book.durChapterIndex + AppConfig.preDownloadNum
        val chapterList = appDb.bookChapterDao.getChapterList(book.bookUrl, startIndex, endIndex)
        val imgNames = hashSetOf<String>()
        //获取需要保留章节的图片信息
        chapterList.forEach {
            val content = getContent(book, it)
            if (content != null) {
                val matcher = AppPattern.imgPattern.matcher(content)
                while (matcher.find()) {
                    val src = matcher.group(1) ?: continue
                    val mSrc = NetworkUtils.getAbsoluteURL(it.url, src)
                    imgNames.add("${MD5Utils.md5Encode16(mSrc)}.${getImageSuffix(mSrc)}")
                }
            }
        }
        downloadDir.getFile(
            cacheFolderName,
            book.getFolderName(),
            cacheImageFolderName
        ).listFiles()?.forEach { imgFile ->
            if (!imgNames.contains(imgFile.name)) {
                imgFile.delete()
            }
        }
    }

    suspend fun saveContent(
        bookSource: BookSource,
        book: Book,
        bookChapter: BookChapter,
        content: String,
        rawHtml: String? = null
    ) {
        try {
            saveText(book, bookChapter, content)
            /* P3-0a：正文一刷新，旧 raw 必然过时 —— 采到新的就覆盖，没采到就删掉。
             * 漏掉这一条的话，「重新获取正文」只改 `.nb`、`.rh` 与 `.st` 仍是旧的，
             * 结构化路径会继续显示旧章节，用户以为修好了却看不到变化。 */
            if (rawHtml != null) {
                saveRawContent(book, bookChapter, rawHtml)
            } else {
                delRawContent(book, bookChapter)
            }
            //saveImages(bookSource, book, bookChapter, content)
            postEvent(EventBus.SAVE_CONTENT, Pair(book, bookChapter))
        } catch (e: Exception) {
            e.printStackTrace()
            AppLog.put("保存正文失败 ${book.name} ${bookChapter.title}", e)
        }
    }

    fun saveText(
        book: Book,
        bookChapter: BookChapter,
        content: String
    ) {
        if (content.isEmpty()) return
        //保存文本
        FileUtils.createFileIfNotExist(
            downloadDir,
            cacheFolderName,
            book.getFolderName(),
            bookChapter.getFileName(),
        ).writeText(content)
        if (book.isOnLineTxt && AppConfig.tocCountWords) {
            val wordCount = StringUtils.wordCountFormat(content.length)
            bookChapter.wordCount = wordCount
            appDb.bookChapterDao.upWordCount(bookChapter.bookUrl, bookChapter.url, wordCount)
        }
    }

    /**
     * 结构化章节缓存（P2-3）。
     *
     * 文件名后缀带**字号桶**（`st s20`）：书里若用绝对 `px` 字号，
     * `sizeScale` 会随阅读字号变化，不分桶就会出现「调了字号但标题比例还是旧的」。
     */
    fun getStructuredCache(book: Book, bookChapter: BookChapter, bucket: String): String? {
        val file = downloadDir.getFile(
            cacheFolderName,
            book.getFolderName(),
            bookChapter.getFileName("st$bucket")
        )
        if (!file.exists()) return null
        val string = file.readText()
        return string.ifEmpty { null }
    }

    fun saveStructuredCache(
        book: Book,
        bookChapter: BookChapter,
        bucket: String,
        content: String
    ) {
        if (content.isEmpty()) return
        runCatching {
            FileUtils.createFileIfNotExist(
                downloadDir,
                cacheFolderName,
                book.getFolderName(),
                bookChapter.getFileName("st$bucket")
            ).writeText(content)
            pruneStructuredBuckets(book, bookChapter)
        }.onFailure {
            // 缓存写不进去只影响下次启动速度，不能影响这次阅读
            AppLog.put("保存结构化章节缓存失败 ${book.name} ${bookChapter.title}", it)
        }
    }

    /**
     * 原始 HTML 旁路（P3-0a）：`<folder>/00012-<md5>.rh`。
     *
     * 只做存取，不做任何加工 —— 净化在 [RawContentStore] 里，选哪一页采也在调用方。
     * 后缀用 `rh` 而不是塞进 `.nb`：正文 `.nb` 是搜索/朗读/导出的唯一来源，
     * 两者必须能各自单独失效（见 [delContent]）。
     */
    fun saveRawContent(book: Book, bookChapter: BookChapter, raw: String) {
        if (raw.isEmpty()) return
        runCatching {
            FileUtils.createFileIfNotExist(
                downloadDir,
                cacheFolderName,
                book.getFolderName(),
                bookChapter.getFileName(RAW_SUFFIX)
            ).writeText(raw)
            /* 一行摘要：真机验「这个源到底有没有值得吃的 CSS」只能靠它。
             *
             * 🔴 不要套 `BuildConfig.DEBUG`。之前套了，结果是 release 包上**一条都没有** ——
             * 用户装的就是 release，于是「验证采集」这件事在真机上根本无从下手。
             * `putDebug` 自己受 `recordLog` 控制，默认不写、开了才写，本来就够安全。 */
            // 不用 split/windowed：100KB 的章节会造出十万个临时字符串
            fun count(needle: String) = raw.indices.count { raw.startsWith(needle, it) }
            AppLog.putDebug(
                "原始HTML ${book.name}/${bookChapter.title} ${raw.length}B" +
                    " style=${count("<style")} class=${count("class=")}"
            )
        }.onFailure {
            // 采不到 raw 只是精排降级，不能影响这次阅读
            AppLog.put("保存原始正文失败 ${book.name} ${bookChapter.title}", it)
        }
    }

    /**
     * 这一章有没有原始 HTML（P3-0b 的数据源门禁）。
     *
     * 只判文件存在、不读内容：结构化加载入口每章都会问一次，为了一次存在性判断
     * 把整章几百 KB 读进内存不值得。`saveRawContent` 在 raw 为空时直接不写文件，
     * 所以「文件存在」等价于「有一份非空 raw」。
     */
    fun hasRawContent(book: Book, bookChapter: BookChapter): Boolean =
        downloadDir.getFile(
            cacheFolderName,
            book.getFolderName(),
            bookChapter.getFileName(RAW_SUFFIX)
        ).exists()

    fun getRawContent(book: Book, bookChapter: BookChapter): String? {
        val file = downloadDir.getFile(
            cacheFolderName,
            book.getFolderName(),
            bookChapter.getFileName(RAW_SUFFIX)
        )
        if (!file.exists()) return null
        return file.readText().ifEmpty { null }
    }

    fun delRawContent(book: Book, bookChapter: BookChapter) {
        runCatching {
            downloadDir.getFile(
                cacheFolderName,
                book.getFolderName(),
                bookChapter.getFileName(RAW_SUFFIX)
            ).delete()
        }
    }

    /**
     * 手改正文后同步 raw（P3-0b）。
     *
     * 压平文本与 DOM 是两份数据，默认必须同生同死 —— 所以手改之后一律删 raw，
     * 让精排退化成压平路径（否则会出现「上半章有样式、下半章没有」的章节）。
     *
     * 但用户贴进来的内容**本身就是 HTML** 时（`<p>` / `<div>` / `<style>`…），
     * 它恰好就是作者意图的 DOM，采下来当 raw 比删掉更对。这也让
     * 「编辑正文 → 贴一段带样式的 HTML → 保存」成为一条可用的精排测试通路，
     * 不必依赖某个真实书源。
     *
     * 判据用 [RawContentStore.looksLikeHtml]，与抓取路径同一个闸 —— 那里拦的是
     * 「JSON API 返回的纯文本灌进 Jsoup 会塌成一段」，这里拦的是同一件事。
     */
    fun syncRawAfterEdit(book: Book, bookChapter: BookChapter, editedContent: String) {
        if (RawContentStore.looksLikeHtml(editedContent)) {
            val raw = RawContentStore.normalize(editedContent, bookChapter.url) ?: editedContent
            saveRawContent(book, bookChapter, raw)
        } else {
            delRawContent(book, bookChapter)
        }
    }

    /**
     * 删掉**该章**所有结构化缓存桶。
     *
     * 与 [pruneStructuredBuckets] 用同一个前缀，但这里不保留任何桶：
     * 调用它的场景（正文被重新获取/被手改）意味着「这一章的一切派生数据都过时了」。
     */
    private fun delStructuredCache(book: Book, bookChapter: BookChapter) {
        runCatching {
            val dir = downloadDir.getFile(cacheFolderName, book.getFolderName())
            if (!dir.isDirectory) return
            val prefix = bookChapter.getFileName("st")
            dir.listFiles()
                ?.asSequence()
                ?.filter { it.isFile && it.name.startsWith(prefix) }
                ?.forEach { it.delete() }
        }
    }

    /**
     * 清理某本书的全部结构化原料与产物（`.rh` + `.st`）。
     *
     * raw 是纯文本的 3~5 倍，2000 章的书能到几十兆，必须给用户一个「我不用精排了，
     * 把空间还给我」的出口。UI 入口在 P3-0d，这里先把能力备好。
     */
    fun clearStructuredCache(book: Book) {
        runCatching {
            val dir = downloadDir.getFile(cacheFolderName, book.getFolderName())
            if (!dir.isDirectory) return
            dir.listFiles()
                ?.asSequence()
                ?.filter { it.isFile && (it.name.endsWith(".$RAW_SUFFIX") || it.name.contains(".st")) }
                ?.forEach { it.delete() }
        }.onFailure {
            AppLog.put("清理结构化缓存失败 ${book.name}", it)
        }
    }

    /**
     * 桶回收：同一章只保留最近 [STRUCTURED_BUCKET_KEEP] 个。
     *
     * 桶名是四维（字号 + 三态 + 缩进 + 对齐），读者试几次字号就能堆出十几套**全章**缓存，
     * 而原来只在删书时清目录 —— 用户看不到、也删不掉，只能看着存储一直涨。
     *
     * 保留 2 个而不是 1 个：来回切字号/三态是常见操作（对比两种排版），留一个就意味着
     * 每次切换都全章重算。按 `lastModified` 排序，「最近用过的两个」正好覆盖 A/B 对比。
     *
     * 🔴 只删**同一章**的兄弟文件（前缀 `00012-<md5>.st`），正文缓存 `<md5>.nb` 与
     * 别的章节一个都不碰 —— 这里的匹配一旦放宽就是删用户的正文，不是删缓存。
     */
    private fun pruneStructuredBuckets(book: Book, bookChapter: BookChapter) {
        runCatching {
            val dir = downloadDir.getFile(cacheFolderName, book.getFolderName())
            if (!dir.isDirectory) return
            // `getFileName("st")` = "00012-<md5>.st"，正是所有桶的公共前缀
            val prefix = bookChapter.getFileName("st")
            dir.listFiles()
                ?.asSequence()
                ?.filter { it.isFile && it.name.startsWith(prefix) }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(STRUCTURED_BUCKET_KEEP)
                ?.forEach { it.delete() }
        }
    }

    fun flowImages(bookChapter: BookChapter, content: String): Flow<String> {
        return flow {
            val matcher = AppPattern.imgPattern.matcher(content)
            while (matcher.find()) {
                val src = matcher.group(1) ?: continue
                val mSrc = NetworkUtils.getAbsoluteURL(bookChapter.url, src)
                emit(mSrc)
            }
        }
    }

    suspend fun saveImages(
        bookSource: BookSource,
        book: Book,
        bookChapter: BookChapter,
        content: String,
        concurrency: Int = AppConfig.threadCount
    ) = coroutineScope {
        flowImages(bookChapter, content).onEachParallel(concurrency) { mSrc ->
            saveImage(bookSource, book, mSrc, bookChapter)
        }.collect()
    }

    suspend fun saveImage(
        bookSource: BookSource?,
        book: Book,
        src: String,
        chapter: BookChapter? = null
    ) {
        if (isImageExist(book, src)) {
            return
        }
        val mutex = synchronized(this) {
            downloadImages.getOrPut(src) { Mutex() }
        }
        mutex.lock()
        try {
            if (isImageExist(book, src)) {
                return
            }
            val analyzeUrl = AnalyzeUrl(
                src, source = bookSource, coroutineContext = currentCoroutineContext()
            )
            val bytes = analyzeUrl.getByteArrayAwait()
            //某些图片被加密，需要进一步解密
            runScriptWithContext {
                ImageUtils.decode(
                    src, bytes, isCover = false, bookSource, book
                )
            }?.let {
                if (!checkImage(it)) {
                    // 如果部分图片失效，每次进入正文都会花很长时间再次获取图片数据
                    // 所以无论如何都要将数据写入到文件里
                    // throw NoStackTraceException("数据异常")
                    AppLog.put("${book.name} ${chapter?.title} 图片 $src 下载错误 数据异常")
                }
                writeImage(book, src, it)
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            val msg = "${book.name} ${chapter?.title} 图片 $src 下载失败\n${e.localizedMessage}"
            AppLog.put(msg, e)
        } finally {
            downloadImages.remove(src)
            mutex.unlock()
        }
    }

    fun getImage(book: Book, src: String): File {
        return downloadDir.getFile(
            cacheFolderName,
            book.getFolderName(),
            cacheImageFolderName,
            "${MD5Utils.md5Encode16(src)}.${getImageSuffix(src)}"
        )
    }

    @Synchronized
    fun writeImage(book: Book, src: String, bytes: ByteArray) {
        getImage(book, src).createFileIfNotExist().writeBytes(bytes)
    }

    @Synchronized
    fun isImageExist(book: Book, src: String): Boolean {
        return getImage(book, src).exists()
    }

    fun getImageSuffix(src: String): String {
        return UrlUtil.getSuffix(src, "jpg")
    }

    @Throws(IOException::class, FileNotFoundException::class)
    fun getEpubFile(book: Book): ZipFile {
        val uri = book.getLocalUri()
        if (uri.isContentScheme()) {
            FileUtils.createFolderIfNotExist(downloadDir, cacheEpubFolderName)
            val path = FileUtils.getPath(downloadDir, cacheEpubFolderName, book.originName)
            val file = File(path)
            val doc = DocumentFile.fromSingleUri(appCtx, uri)
                ?: throw IOException("文件不存在")
            if (!file.exists() || doc.lastModified() > book.latestChapterTime) {
                LocalBook.getBookInputStream(book).use { inputStream ->
                    FileOutputStream(file).use { outputStream ->
                        inputStream.copyTo(outputStream)
                    }
                }
            }
            return ZipFile(file)
        }
        return ZipFile(uri.path)
    }

    /**
     * 获取本地书籍文件的ParcelFileDescriptor
     *
     * @param book
     * @return
     */
    @Throws(IOException::class, FileNotFoundException::class)
    fun getBookPFD(book: Book): ParcelFileDescriptor? {
        val uri = book.getLocalUri()
        return if (uri.isContentScheme()) {
            appCtx.contentResolver.openFileDescriptor(uri, "r")
        } else {
            ParcelFileDescriptor.open(File(uri.path!!), ParcelFileDescriptor.MODE_READ_ONLY)
        }
    }

    fun getChapterFiles(book: Book): HashSet<String> {
        val fileNames = hashSetOf<String>()
        if (book.isLocalTxt) {
            return fileNames
        }
        FileUtils.createFolderIfNotExist(
            downloadDir,
            subDirs = arrayOf(cacheFolderName, book.getFolderName())
        ).list()?.let {
            fileNames.addAll(it)
        }
        return fileNames
    }

    /**
     * 检测该章节是否下载
     */
    fun hasContent(book: Book, bookChapter: BookChapter): Boolean {
        return if (book.isLocalTxt ||
            (bookChapter.isVolume && bookChapter.url.startsWith(bookChapter.title))
        ) {
            true
        } else {
            downloadDir.exists(
                cacheFolderName,
                book.getFolderName(),
                bookChapter.getFileName()
            )
        }
    }

    /**
     * 检测图片是否下载
     */
    fun hasImageContent(book: Book, bookChapter: BookChapter): Boolean {
        if (!hasContent(book, bookChapter)) {
            return false
        }
        var ret = true
        val op = BitmapFactory.Options()
        op.inJustDecodeBounds = true
        getContent(book, bookChapter)?.let {
            val matcher = AppPattern.imgPattern.matcher(it)
            while (matcher.find()) {
                val src = matcher.group(1)!!
                val image = getImage(book, src)
                if (!image.exists()) {
                    ret = false
                    continue
                }
                BitmapFactory.decodeFile(image.absolutePath, op)
                if (op.outWidth < 1 && op.outHeight < 1) {
                    if (SvgUtils.getSize(image.absolutePath) != null) {
                        continue
                    }
                    ret = false
                    image.delete()
                }
            }
        }
        return ret
    }

    private fun checkImage(bytes: ByteArray): Boolean {
        val op = BitmapFactory.Options()
        op.inJustDecodeBounds = true
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, op)
        if (op.outWidth < 1 && op.outHeight < 1) {
            return SvgUtils.getSize(ByteArrayInputStream(bytes)) != null
        }
        return true
    }

    /**
     * 读取章节内容
     */
    fun getContent(book: Book, bookChapter: BookChapter): String? {
        val file = downloadDir.getFile(
            cacheFolderName,
            book.getFolderName(),
            bookChapter.getFileName()
        )
        if (file.exists()) {
            val string = file.readText()
            if (string.isEmpty()) {
                return null
            }
            return string
        }
        if (book.isLocal) {
            val string = LocalBook.getContent(book, bookChapter)
            if (string != null && book.isEpub) {
                saveText(book, bookChapter, string)
            }
            return string
        }
        return null
    }

    /**
     * 删除章节内容
     */
    /**
     * 删除章节内容。
     *
     * 🔴 三件套必须一起删：正文 `.nb`、原始 HTML `.rh`、结构化桶 `.st*`。
     * 只删 `.nb` 的话，「重新获取正文」后结构化路径仍然读旧 `.rh` 与旧桶 ——
     * 表现为「点了重新获取，正文没变」，比显示脏数据更难查。
     */
    fun delContent(book: Book, bookChapter: BookChapter) {
        FileUtils.createFileIfNotExist(
            downloadDir,
            cacheFolderName,
            book.getFolderName(),
            bookChapter.getFileName()
        ).delete()
        delRawContent(book, bookChapter)
        delStructuredCache(book, bookChapter)
        // 进程内 LRU 也要清：否则本次运行里翻回这一章还会拿到旧段落
        EpubParagraphCache.removeChapter(book.bookUrl, bookChapter.url)
    }

    /**
     * 设置是否禁用正文的去除重复标题,针对单个章节
     */
    fun setRemoveSameTitle(book: Book, bookChapter: BookChapter, removeSameTitle: Boolean) {
        val fileName = bookChapter.getFileName("nr")
        val contentProcessor = ContentProcessor.get(book)
        if (removeSameTitle) {
            val path = FileUtils.getPath(
                downloadDir,
                cacheFolderName,
                book.getFolderName(),
                fileName
            )
            contentProcessor.removeSameTitleCache.remove(fileName)
            File(path).delete()
        } else {
            FileUtils.createFileIfNotExist(
                downloadDir,
                cacheFolderName,
                book.getFolderName(),
                fileName
            )
            contentProcessor.removeSameTitleCache.add(fileName)
        }
    }

    /**
     * 获取是否去除重复标题
     */
    fun removeSameTitle(book: Book, bookChapter: BookChapter): Boolean {
        val path = FileUtils.getPath(
            downloadDir,
            cacheFolderName,
            book.getFolderName(),
            bookChapter.getFileName("nr")
        )
        return !File(path).exists()
    }

    /**
     * 格式化书名
     */
    fun formatBookName(name: String): String {
        return name
            .replace(AppPattern.nameRegex, "")
            .trim { it <= ' ' }
    }

    /**
     * 格式化作者
     */
    fun formatBookAuthor(author: String): String {
        return author
            .replace(AppPattern.authorRegex, "")
            .trim { it <= ' ' }
    }

    private val jaccardSimilarity by lazy {
        JaccardSimilarity()
    }

    /**
     * 根据目录名获取当前章节
     */
    fun getDurChapter(
        oldDurChapterIndex: Int,
        oldDurChapterName: String?,
        newChapterList: List<BookChapter>,
        oldChapterListSize: Int = 0
    ): Int {
        if (oldDurChapterIndex <= 0) return 0
        if (newChapterList.isEmpty()) return oldDurChapterIndex
        val oldChapterNum = getChapterNum(oldDurChapterName)
        val oldName = getPureChapterName(oldDurChapterName)
        val newChapterSize = newChapterList.size
        val durIndex =
            if (oldChapterListSize == 0) oldDurChapterIndex
            else oldDurChapterIndex * oldChapterListSize / newChapterSize
        val min = max(0, min(oldDurChapterIndex, durIndex) - 10)
        val max = min(newChapterSize - 1, max(oldDurChapterIndex, durIndex) + 10)
        var nameSim = 0.0
        var newIndex = 0
        var newNum = 0
        if (oldName.isNotEmpty()) {
            for (i in min..max) {
                val newName = getPureChapterName(newChapterList[i].title)
                val temp = jaccardSimilarity.apply(oldName, newName)
                if (temp > nameSim) {
                    nameSim = temp
                    newIndex = i
                }
            }
        }
        if (nameSim < 0.96 && oldChapterNum > 0) {
            for (i in min..max) {
                val temp = getChapterNum(newChapterList[i].title)
                if (temp == oldChapterNum) {
                    newNum = temp
                    newIndex = i
                    break
                } else if (abs(temp - oldChapterNum) < abs(newNum - oldChapterNum)) {
                    newNum = temp
                    newIndex = i
                }
            }
        }
        return if (nameSim > 0.96 || abs(newNum - oldChapterNum) < 1) {
            newIndex
        } else {
            min(max(0, newChapterList.size - 1), oldDurChapterIndex)
        }
    }

    fun getDurChapter(
        oldBook: Book,
        newChapterList: List<BookChapter>
    ): Int {
        return oldBook.run {
            getDurChapter(durChapterIndex, durChapterTitle, newChapterList, totalChapterNum)
        }
    }

    private val chapterNamePattern1 by lazy {
        Pattern.compile(
            ".*?第([\\d零〇一二两三四五六七八九十百千万壹贰叁肆伍陆柒捌玖拾佰仟]+)[章节篇回集话]"
        )
    }

    @Suppress("RegExpSimplifiable")
    private val chapterNamePattern2 by lazy {
        Pattern.compile(
            "^(?:[\\d零〇一二两三四五六七八九十百千万壹贰叁肆伍陆柒捌玖拾佰仟]+[,:、])*([\\d零〇一二两三四五六七八九十百千万壹贰叁肆伍陆柒捌玖拾佰仟]+)(?:[,:、]|\\.[^\\d])"
        )
    }

    private val regexA by lazy {
        return@lazy "\\s".toRegex()
    }

    private fun getChapterNum(chapterName: String?): Int {
        chapterName ?: return -1
        val chapterName1 = StringUtils.fullToHalf(chapterName).replace(regexA, "")
        return StringUtils.stringToInt(
            (
                    chapterNamePattern1.matcher(chapterName1).takeIf { it.find() }
                        ?: chapterNamePattern2.matcher(chapterName1).takeIf { it.find() }
                    )?.group(1)
                ?: "-1"
        )
    }

    private val regexOther by lazy {
        // 所有非字母数字中日韩文字 CJK区+扩展A-F区
        @Suppress("RegExpDuplicateCharacterInClass")
        return@lazy "[^\\w\\u4E00-\\u9FEF〇\\u3400-\\u4DBF\\u20000-\\u2A6DF\\u2A700-\\u2EBEF]".toRegex()
    }

    @Suppress("RegExpUnnecessaryNonCapturingGroup", "RegExpSimplifiable")
    private val regexB by lazy {
        //章节序号，排除处于结尾的状况，避免将章节名替换为空字串
        return@lazy "^.*?第(?:[\\d零〇一二两三四五六七八九十百千万壹贰叁肆伍陆柒捌玖拾佰仟]+)[章节篇回集话](?!$)|^(?:[\\d零〇一二两三四五六七八九十百千万壹贰叁肆伍陆柒捌玖拾佰仟]+[,:、])*(?:[\\d零〇一二两三四五六七八九十百千万壹贰叁肆伍陆柒捌玖拾佰仟]+)(?:[,:、](?!$)|\\.(?=[^\\d]))".toRegex()
    }

    private val regexC by lazy {
        //前后附加内容，整个章节名都在括号中时只剔除首尾括号，避免将章节名替换为空字串
        return@lazy "(?!^)(?:[〖【《〔\\[{(][^〖【《〔\\[{()〕》】〗\\]}]+)?[)〕》】〗\\]}]$|^[〖【《〔\\[{(](?:[^〖【《〔\\[{()〕》】〗\\]}]+[〕》】〗\\]})])?(?!$)".toRegex()
    }

    private fun getPureChapterName(chapterName: String?): String {
        return if (chapterName == null) "" else StringUtils.fullToHalf(chapterName)
            .replace(regexA, "")
            .replace(regexB, "")
            .replace(regexC, "")
            .replace(regexOther, "")
    }

}
