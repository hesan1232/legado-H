package io.legado.app.model.localBook.epubcss

/**
 * 结构化段落的**进程内 LRU**（P2-10）。
 *
 * ## 为什么还要一层内存缓存
 *
 * 磁盘缓存（`BookHelp.getStructuredCache`）解决的是「重启后不必重算」，但每次翻回
 * 读过的章节仍要：读文件 → UTF-8 解码 → 逐行 split → 逐段 `valueOf` 反序列化。
 * 一章几千段时这一串是几十毫秒级，正好压在翻页最敏感的地方（前后翻两页看注释）。
 *
 * ## 容量怎么定
 *
 * 按**章**计而不是按字节：一章 `EpubParagraph` 大约 0.3~1 MB（3000 段 × 每段若干对象），
 * 4 章 ≈ 2~4 MB，和一张大图或一屏 bitmap 同量级，对现在的机器可以忽略。
 * 再多意义也不大 —— 阅读器的章节缓存（`TextPage`）只覆盖当前章与前后各一章。
 *
 * ## 为什么不用 `android.util.LruCache`
 *
 * 因为这一层要能被 **JVM 单测**直接验（`android.util.LruCache` 在本地单测里是
 * "not mocked" 的空壳，一调就抛）。内容层依赖 Android 的教训在 P2-1 已经吃过一次。
 *
 * 🔴 线程：排版可能被多个协程并发触发（当前章 + 预读下一页），所有入口都 `@Synchronized`。
 */
object EpubParagraphCache {

    /** 默认容量（章）。改这个值不需要动别处 —— 只影响命中率，不影响正确性 */
    const val DEFAULT_CAPACITY = 4

    private val map = object : LinkedHashMap<String, StructuredChapter>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, StructuredChapter>
        ): Boolean = size > capacity
    }

    @Volatile
    private var capacity: Int = DEFAULT_CAPACITY

    /** 测试用：容量一旦改变，下一次写入就会按新容量淘汰 */
    @Synchronized
    fun setCapacity(newCapacity: Int) {
        capacity = newCapacity.coerceAtLeast(1)
    }

    @Synchronized
    fun get(bookUrl: String, chapterUrl: String, bucket: String): StructuredChapter? =
        map[key(bookUrl, chapterUrl, bucket)]

    @Synchronized
    fun put(
        bookUrl: String,
        chapterUrl: String,
        bucket: String,
        chapter: StructuredChapter
    ) {
        // 「整章只有一张底图」的章节段落数为 0 但必须缓存，否则每次翻到都重读磁盘
        if (chapter.paragraphs.isEmpty() && chapter.pageBackground == null) return
        map[key(bookUrl, chapterUrl, bucket)] = chapter
    }

    @Synchronized
    fun clear() {
        map.clear()
    }

    /**
     * 丢掉某一章的**全部桶**。
     *
     * 正文被重新获取或被手改时调用 —— 此时这一章的所有派生数据都过时了，
     * 但只清磁盘不够：本次运行里 `map` 还留着旧段落，翻回去照样是旧内容。
     *
     * 按前缀匹配而不是按桶：调用方不知道用户当前用的是哪个桶，
     * 而「这一章的 key 都以 `bookUrl\u0000chapterUrl\u0000` 开头」是结构事实。
     */
    @Synchronized
    fun removeChapter(bookUrl: String, chapterUrl: String) {
        val prefix = "$bookUrl\u0000$chapterUrl\u0000"
        map.keys.removeAll { it.startsWith(prefix) }
    }

    @Synchronized
    fun size(): Int = map.size

    /** 键用 `\u0000` 分隔：书 URL / 章节 URL 里都可能出现 `|`、`:`、`#`，只有 NUL 不会 */
    private fun key(bookUrl: String, chapterUrl: String, bucket: String): String =
        "$bookUrl\u0000$chapterUrl\u0000$bucket"
}
