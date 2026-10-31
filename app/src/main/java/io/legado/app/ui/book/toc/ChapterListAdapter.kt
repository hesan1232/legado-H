package io.legado.app.ui.book.toc

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import io.legado.app.R
import io.legado.app.base.adapter.DiffRecyclerAdapter
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.databinding.ItemChapterListBinding
import io.legado.app.help.book.ContentProcessor
import io.legado.app.help.config.AppConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.lib.theme.ThemeUtils
import io.legado.app.lib.theme.accentColor
import io.legado.app.utils.getCompatColor
import io.legado.app.utils.gone
import io.legado.app.utils.longToastOnUi
import io.legado.app.utils.visible
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** 多级目录每一级的缩进（dp）。14dp 约一个字宽，两级之后仍能一眼看出层次 */
private const val TOC_INDENT_DP = 14

class ChapterListAdapter(context: Context, val callback: Callback) :
    DiffRecyclerAdapter<BookChapter, ItemChapterListBinding>(context) {

    val cacheFileNames = hashSetOf<String>()
    private val displayTitleMap = ConcurrentHashMap<String, String>()
    private val handler = Handler(Looper.getMainLooper())

    /* ---- P4-9：多级目录折叠 ----
     *
     * 层级只存在 `variable[tocLevel]` 里，列表本身是扁平的（正文要顺序翻页），
     * 所以「折叠」= **从显示列表里过滤掉**某个父节点之后所有层级更深的连续项，
     * 而不是真的树形数据结构。
     *
     * 🔴 状态按 `BookChapter.index` 记而不是列表下标：过滤之后下标会变，
     * 用下标会在展开兄弟节点时错折叠到别人身上。
     *
     * 只存内存（adapter 字段）：折叠是「看目录时的临时视图状态」，
     * 落库要为它加列 + 迁移，不值当。 */
    private var allItems: List<BookChapter> = emptyList()
    /** 哪些节点有子项（key = `BookChapter.index`），决定画不画展开箭头 */
    private val childFlags = hashMapOf<Int, Boolean>()
    private val collapsed = hashSetOf<Int>()

    /**
     * 装载目录。
     *
     * @param collapsible false = 搜索模式：搜索结果本来就是跨层级的散点，
     * 再按层级过滤会把「搜到了但恰好在被折叠的卷里」的项藏掉。
     */
    fun setAllItems(list: List<BookChapter>, collapsible: Boolean) {
        allItems = if (collapsible) list else emptyList()
        childFlags.clear()
        if (collapsible) {
            for (i in 0 until list.lastIndex) {
                val level = BookChapter.tocLevelOf(list[i])
                val nextLevel = BookChapter.tocLevelOf(list[i + 1])
                if (nextLevel > level) childFlags[list[i].index] = true
            }
        }
        setItems(if (collapsible) applyCollapse(list) else list)
    }

    /** 折叠过滤：跳过所有处于「已折叠父节点」子树里的项（层级更深即属于其子树） */
    private fun applyCollapse(list: List<BookChapter>): List<BookChapter> {
        if (collapsed.isEmpty() || list.isEmpty()) return list
        val out = ArrayList<BookChapter>(list.size)
        var skipDeeperThan = -1
        for (item in list) {
            val level = BookChapter.tocLevelOf(item)
            if (level > skipDeeperThan) continue
            skipDeeperThan = if (collapsed.contains(item.index)) level else -1
            out.add(item)
        }
        return out
    }

    private fun toggleCollapse(index: Int) {
        if (!collapsed.add(index)) collapsed.remove(index)
        setItems(applyCollapse(allItems))
    }

    override val diffItemCallback: DiffUtil.ItemCallback<BookChapter>
        get() = object : DiffUtil.ItemCallback<BookChapter>() {

            override fun areItemsTheSame(
                oldItem: BookChapter,
                newItem: BookChapter
            ): Boolean {
                return oldItem.index == newItem.index
            }

            override fun areContentsTheSame(
                oldItem: BookChapter,
                newItem: BookChapter
            ): Boolean {
                return oldItem.bookUrl == newItem.bookUrl
                        && oldItem.url == newItem.url
                        && oldItem.isVip == newItem.isVip
                        && oldItem.isPay == newItem.isPay
                        && oldItem.title == newItem.title
                        && oldItem.tag == newItem.tag
                        && oldItem.wordCount == newItem.wordCount
                        && oldItem.isVolume == newItem.isVolume
            }

        }

    private var upDisplayTileJob: Coroutine<*>? = null

    override fun onCurrentListChanged() {
        super.onCurrentListChanged()
        callback.onListChanged()
    }

    fun clearDisplayTitle() {
        upDisplayTileJob?.cancel()
        displayTitleMap.clear()
    }

    fun upDisplayTitles(startIndex: Int) {
        upDisplayTileJob?.cancel()
        upDisplayTileJob = Coroutine.async(callback.scope) {
            val book = callback.book ?: return@async
            val replaceRules = ContentProcessor.get(book.name, book.origin).getTitleReplaceRules()
            val replaceBook = book.toReplaceBook()
            val useReplace = AppConfig.tocUiUseReplace && book.getUseReplaceRule()
            val items = getItems()
            launch {
                for (i in startIndex until items.size) {
                    val item = items[i]
                    if (displayTitleMap[item.title] == null) {
                        ensureActive()
                        val displayTitle = item.getDisplayTitle(replaceRules, useReplace, replaceBook = replaceBook)
                        ensureActive()
                        displayTitleMap[item.title] = displayTitle
                        handler.post {
                            notifyItemChanged(i, true)
                        }
                    }
                }
            }
            launch {
                for (i in startIndex downTo 0) {
                    val item = items[i]
                    if (displayTitleMap[item.title] == null) {
                        ensureActive()
                        val displayTitle = item.getDisplayTitle(replaceRules, useReplace, replaceBook = replaceBook)
                        ensureActive()
                        displayTitleMap[item.title] = displayTitle
                        handler.post {
                            notifyItemChanged(i, true)
                        }
                    }
                }
            }
        }
    }

    private fun getDisplayTitle(chapter: BookChapter): String {
        return displayTitleMap[chapter.title] ?: chapter.title
    }

    /** P4-9：带折叠箭头的标题。无子项的原样返回，避免每行都做一次字符串拼接判断 */
    private fun getDisplayTitleWithArrow(chapter: BookChapter): String {
        if (childFlags[chapter.index] != true) return getDisplayTitle(chapter)
        return (if (collapsed.contains(chapter.index)) "▸ " else "▾ ") + getDisplayTitle(chapter)
    }

    override fun getViewBinding(parent: ViewGroup): ItemChapterListBinding {
        return ItemChapterListBinding.inflate(inflater, parent, false)
    }

    override fun convert(
        holder: ItemViewHolder,
        binding: ItemChapterListBinding,
        item: BookChapter,
        payloads: MutableList<Any>
    ) {
        binding.run {
            val isDur = callback.durChapterIndex() == item.index
            val cached = callback.isLocalBook
                    || item.isVolume
                    || cacheFileNames.contains(item.getFileName())
            if (payloads.isEmpty()) {
                if (isDur) {
                    tvChapterName.setTextColor(context.accentColor)
                } else {
                    tvChapterName.setTextColor(context.getCompatColor(R.color.primaryText))
                }
                tvChapterName.text = getDisplayTitleWithArrow(item)
                /* 多级目录缩进（P3-0c）。层级存在 `variable["tocLevel"]` 里，
                 * 0 = 顶层。基线 padding 存在 view 的 tag 上 —— 这里会被 RecyclerView
                 * 反复调用，用 adapter 级变量会把上一个 holder 的缩进带过来。 */
                val basePad = (tvChapterName.tag as? Int) ?: tvChapterName.paddingStart
                    .also { tvChapterName.tag = it }
                val level = BookChapter.tocLevelOf(item)
                val pad = if (level > 0) {
                    basePad + (level * TOC_INDENT_DP * context.resources.displayMetrics.density).toInt()
                } else {
                    basePad
                }
                tvChapterName.setPaddingRelative(
                    pad,
                    tvChapterName.paddingTop,
                    tvChapterName.paddingEnd,
                    tvChapterName.paddingBottom
                )
                if (item.isVolume) {
                    //卷名，如第一卷 突出显示
                    tvChapterItem.setBackgroundColor(context.getCompatColor(R.color.btn_bg_press))
                } else {
                    //普通章节 保持不变
                    tvChapterItem.background =
                        ThemeUtils.resolveDrawable(context, android.R.attr.selectableItemBackground)
                }

                //卷名不显示 去掉了 !item.isVolume，让卷名也显示
                if (!item.tag.isNullOrEmpty()) {
                    //更新时间规则
                    tvTag.text = item.tag
                    tvTag.visible()
                } else {
                    tvTag.gone()
                }
                if (AppConfig.tocCountWords && !item.wordCount.isNullOrEmpty() && !item.isVolume) {
                    //章节字数
                    tvWordCount.text = item.wordCount
                    tvWordCount.visible()
                } else {
                    tvWordCount.gone()
                }

                if (item.isVip && !item.isPay) {
                    ivLocked.visible()
                } else {
                    ivLocked.gone()
                }

                upHasCache(binding, isDur, cached)
            } else {
                tvChapterName.text = getDisplayTitleWithArrow(item)
                upHasCache(binding, isDur, cached)
            }
        }
    }

    override fun registerListener(holder: ItemViewHolder, binding: ItemChapterListBinding) {
        holder.itemView.setOnClickListener {
            getItem(holder.layoutPosition)?.let { item ->
                /* P4-9：有子项的节点先当开关用（展开/收起），叶子节点才是「打开章节」。
                 * 卷节点本身通常只有一行标题，点开没有阅读价值 —— 多看也是点卷名折叠。 */
                if (childFlags[item.index] == true) {
                    toggleCollapse(item.index)
                } else {
                    callback.openChapter(item)
                }
            }
        }
        holder.itemView.setOnLongClickListener {
            getItem(holder.layoutPosition)?.let { item ->
                context.longToastOnUi(getDisplayTitle(item))
            }
            true
        }
    }

    private fun upHasCache(binding: ItemChapterListBinding, isDur: Boolean, cached: Boolean) =
        binding.apply {
            ivChecked.setImageResource(R.drawable.ic_outline_cloud_24)
            ivChecked.visible(!cached)
            if (isDur) {
                ivChecked.setImageResource(R.drawable.ic_check)
                ivChecked.visible()
            }
        }

    interface Callback {
        val scope: CoroutineScope
        val book: Book?
        val isLocalBook: Boolean
        fun openChapter(bookChapter: BookChapter)
        fun durChapterIndex(): Int
        fun onListChanged()
    }

}