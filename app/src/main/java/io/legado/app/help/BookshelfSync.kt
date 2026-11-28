package io.legado.app.help

import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.BaseSource
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookGroup
import io.legado.app.help.book.isLocal
import io.legado.app.model.SourceCallBack
import io.legado.app.model.localBook.LocalBook
import io.legado.app.utils.GSON
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.fromJsonArray
import io.legado.app.utils.isMainThread
import com.google.gson.annotations.SerializedName

/**
 * 书源一键同步书架（B5，2026-10-28 用户定稿：分组内完全 CRUD + 进度同步）。
 *
 * 权限模型：分组名 = 信任单元。书源只能操作 groupName 对应分组的成员，且只动
 * bookUrl host 与书源同源的书（host 校验）；分组外零权限。用户不应手动往书源
 * 分组里混其他书。
 *
 * syncBookshelf 语义（webdav 同步问询制，进度三分类）：
 * - 云端有本地无 → 带进度入架（新书无本地进度可保护，无冲突）
 * - 本地落后 → 不静默跳转，进 behind 数组由书源报告面板逐本问询（跳转走
 *   Intent 契约，fqTapPull 同款），静默覆盖有翻页丢失风险
 * - 本地领先 → 保护不动（与 webdav、首开 BOOKINFO_INIT_JS 判据一致）
 * - 云端移除 → 进 removed 数组，书源确认后调 removeBooksFromShelf（不静默删除）
 *
 * 线程约定：调用方在 Rhino 执行（IO 线程），Room 同步调用合法；
 * 主线程调用直接抛错（与 BaseSource.refreshExplore 同款守卫）。
 */
object BookshelfSync {

    /** booksJson 条目（name+bookUrl 必填，其余可空）。
     *  🔴 必须逐字段 @SerializedName：本类不在 data.entities 包（无 keep 规则覆盖），
     *  R8 混淆字段名会让 Gson 静默丢键。 */
    data class ShelfBookItem(
        @SerializedName("name") val name: String? = null,
        @SerializedName("author") val author: String? = null,
        @SerializedName("bookUrl") val bookUrl: String? = null,
        @SerializedName("coverUrl") val coverUrl: String? = null,
        @SerializedName("intro") val intro: String? = null,
        @SerializedName("kind") val kind: String? = null,
        @SerializedName("durChapterIndex") val durChapterIndex: Int? = null,
        @SerializedName("durChapterPos") val durChapterPos: Int? = null,
    )

    data class ProgressDiff(
        @SerializedName("bookUrl") val bookUrl: String,
        @SerializedName("name") val name: String,
        @SerializedName("local") val local: Int,
        @SerializedName("cloud") val cloud: Int,
    )

    /**
     * 同步书架：增 + 进度差分 + 云端移除检测。
     * 返回 `{added:n, exists:n, behind:[{bookUrl,name,local,cloud}], ahead:[...],
     * removed:[{bookUrl,name}], groupId}`。
     */
    fun sync(booksJson: String, groupName: String, source: BaseSource): String {
        if (isMainThread) {
            error("syncBookshelf must be called on a background thread")
        }
        val items = parseItems(booksJson)
        val groupId = findOrCreateGroup(groupName)

        val behind = ArrayList<ProgressDiff>()
        val ahead = ArrayList<ProgressDiff>()
        var added = 0
        var exists = 0
        val seenUrls = HashSet<String>()

        for (item in items) {
            val bookUrl = item.bookUrl?.trim().orEmpty()
            val name = item.name?.trim().orEmpty()
            if (bookUrl.isEmpty() || name.isEmpty()) continue
            if (!hostAllowed(source, bookUrl)) continue   // host 校验：拦书源域名外的书
            if (!seenUrls.add(bookUrl)) continue          // 输入内查重

            // 🔴 三级查重：bookUrl 精确 > (name,author) > (name,origin) 兜底。
            // 书源一键同步常缺 author（番茄 silent 路径跳过了补全），此时 (name,"")
            // 查不到已正常入架的同名书 → 重复入架 → 两本同 name 的书进书补全作者后
            // 撞 unique(name,author)（2067）。origin 兜底能命中同书源已入架的书。
            val old = appDb.bookDao.getBook(bookUrl)
                ?: item.author?.takeIf { it.isNotBlank() }
                    ?.let { appDb.bookDao.getBook(name, it) }
                ?: appDb.bookDao.getBookByOrigin(name, source.getKey())
            if (old != null) {
                exists++
                // 🔴 自愈旧数据：B5 早期版本入架的书 tocUrl 为空，进书会触发
                // loadBookInfo 改写 name/author 进而撞唯一索引。二次同步时补齐。
                val needSelfHeal = old.tocUrl.isEmpty() && !old.isLocal
                if (needSelfHeal) old.tocUrl = old.bookUrl
                // 云端这次带了作者、本地却是空 ⇒ 顺手补上（首次 silent 同步可能缺作者）。
                // 仍 runCatching：极端情况下另一本同名书占着 (name, author) 唯一键。
                val cloudAuthor = item.author?.trim().orEmpty()
                val needAuthor = old.author.isEmpty() && cloudAuthor.isNotEmpty()
                if (needAuthor) old.author = cloudAuthor
                if (needSelfHeal || needAuthor) {
                    runCatching { appDb.bookDao.update(old) }
                }
                // 已入架：只做进度差分，不动分组、不改基本信息
                diffProgress(old, item, behind, ahead)
                continue
            }

            // 云端有本地无 → 带进度入架（无本地进度可保护，直接落）
            val book = Book()
            book.name = name
            book.author = item.author?.trim() ?: ""
            book.bookUrl = bookUrl
            // 🔴 tocUrl 必填：留空会让 ReadBookViewModel.initBook 走 loadBookInfo，
            // 详情页解析因 author 空而回填真实作者 → update 撞 unique(name,author)
            // （2067）+ 目录加载中断。番茄目录规则用 bookUrl 提取 book_id，
            // tocUrl 与 bookUrl 同值即可，不再触发详情页补全。
            book.tocUrl = bookUrl
            book.coverUrl = item.coverUrl
            book.intro = item.intro
            book.kind = item.kind
            book.origin = source.getKey()
            book.originName = source.getTag()
            book.group = groupId
            item.durChapterIndex?.let {
                book.durChapterIndex = it
                book.durChapterPos = item.durChapterPos ?: 0
                book.durChapterTime = System.currentTimeMillis()
            }
            appDb.bookDao.insert(book)
            added++
        }

        // 云端移除检测：组内（host 校验通过）但本次清单没有的书
        val removed = ArrayList<ProgressDiff>()
        if (items.isNotEmpty()) {
            appDb.bookDao.all.forEach { book ->
                if (book.group and groupId == 0L) return@forEach
                if (book.bookUrl in seenUrls) return@forEach
                if (!hostAllowed(source, book.bookUrl)) return@forEach
                removed.add(ProgressDiff(book.bookUrl, book.name, 0, 0))
            }
        }

        return GSON.toJson(
            mapOf(
                "added" to added,
                "exists" to exists,
                "behind" to behind,
                "ahead" to ahead,
                "removed" to removed,
                "groupId" to groupId,
            )
        )
    }

    /**
     * 删除：booksJson 列出要删的 bookUrl。只删「在该分组内 且 host 校验通过」的书。
     *
     * ## 删除语义（2026-11-01 用户改为「真删」）
     *
     * 旧实现（2026-10-28 定稿）是「书若同时属于其他分组则仅移出本分组」——
     * 动机是"别删掉用户手动放进别的分组的书"。用户实测后否掉了：
     * **云端没有了就是不想读了，直接删书 + 删进度**，只移出分组会让书残留在
     * 别处、下次同步又被算成 exists，越积越多。
     *
     * 所以现在**只在本分组内、host 校验通过**这两条准入不变，一旦准入成立就整本下架
     * （走引擎现有删除路径，含 DEL_BOOK_SHELF 回调与本地书文件删除），
     * 不再看它是否同时挂着别的分组。
     *
     * 🔴 返回值里的 `detached` 保留且**恒为 0**：书源侧脚本按这个键拼提示文案，
     * 删掉会让老书源读到 undefined（`parseInt(undefined)` = NaN，提示里出现 "NaN 本"）。
     */
    fun remove(booksJson: String, groupName: String, source: BaseSource): String {
        if (isMainThread) {
            error("removeBooksFromShelf must be called on a background thread")
        }
        val items = parseItems(booksJson)
        val group = appDb.bookGroupDao.getByName(groupName.trim())
            ?: return GSON.toJson(mapOf("removed" to 0, "detached" to 0, "groupId" to 0))
        var removed = 0
        /* 恒 0：见方法注释，只为兼容书源脚本的既有字段而保留。 */
        val detached = 0

        for (item in items) {
            val bookUrl = item.bookUrl?.trim().orEmpty()
            if (bookUrl.isEmpty()) continue
            if (!hostAllowed(source, bookUrl)) continue
            val book = appDb.bookDao.getBook(bookUrl) ?: continue
            if (book.group and group.groupId == 0L) continue

            /* 真删（2026-11-01）：不再判断「是否还挂在其他分组」。
             * 准入条件只有上面两条（本分组内 + host 同域），成立就整本下架。 */
            appDb.bookDao.delete(book)
            if (book.isLocal) {
                LocalBook.deleteBook(book, false)
            } else {
                val bs = appDb.bookSourceDao.getBookSource(book.origin)
                SourceCallBack.callBackBook(SourceCallBack.DEL_BOOK_SHELF, bs, book)
            }
            removed++
        }
        return GSON.toJson(mapOf("removed" to removed, "detached" to detached, "groupId" to group.groupId))
    }

    /* ---------------- 内部 ---------------- */

    private fun parseItems(booksJson: String): List<ShelfBookItem> {
        if (booksJson.isBlank()) return emptyList()
        return try {
            GSON.fromJsonArray<ShelfBookItem>(booksJson).getOrDefault(emptyList())
        } catch (e: Exception) {
            AppLog.put("书架同步 booksJson 解析失败\n${e.localizedMessage}", e)
            emptyList()
        }
    }

    /** 分组 find-or-create：同名复用（重复同步不炸组），否则取空闲位建组 */
    private fun findOrCreateGroup(groupName: String): Long {
        appDb.bookGroupDao.getByName(groupName.trim())?.let { return it.groupId }
        val group = BookGroup(groupId = appDb.bookGroupDao.getUnusedId(), groupName = groupName.trim())
        appDb.bookGroupDao.insert(group)
        return group.groupId
    }

    /** host 校验：bookUrl 的子域名必须与书源 bookSourceUrl 同域 */
    private fun hostAllowed(source: BaseSource, bookUrl: String): Boolean {
        val srcHost = NetworkUtils.getSubDomain(source.getKey())
        val bookHost = NetworkUtils.getSubDomain(bookUrl)
        if (srcHost.isEmpty() || bookHost.isEmpty()) return false
        return srcHost == bookHost
    }

    /** 进度三分类：落后进 behind（不静默跳转）、领先保护进 ahead、相等不计 */
    private fun diffProgress(
        book: Book,
        item: ShelfBookItem,
        behind: ArrayList<ProgressDiff>,
        ahead: ArrayList<ProgressDiff>,
    ) {
        val cloud = item.durChapterIndex ?: return
        val local = book.durChapterIndex
        when {
            cloud > local -> behind.add(ProgressDiff(book.bookUrl, book.name, local, cloud))
            local > cloud -> ahead.add(ProgressDiff(book.bookUrl, book.name, local, cloud))
        }
    }
}
