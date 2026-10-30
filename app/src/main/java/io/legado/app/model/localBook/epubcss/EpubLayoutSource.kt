package io.legado.app.model.localBook.epubcss

/**
 * 书籍样式的优先来源（P2-6），对标 Reeden 的 `ReaderLayoutSource`。
 *
 * ## 为什么需要三态而不是一个开关
 *
 * 结构化的目的是「让书按作者的设计排」。但中文 EPUB 有两类完全相反的读者：
 *
 * - 一类读多看/出版社精排书，希望**完全尊重书籍样式**（缩进、居中、标题字号差）；
 * - 一类读网文转 EPUB，书里根本没有样式，希望**完全按自己的偏好**（统一 2 字符缩进、
 *   统一字号），换个字号不该让章节标题跟着变成 3 倍大。
 *
 * 只有两态时，"全跟书"会让第二类用户的书塌成一片（网文转 EPUB 常常 `p{}` 都没有，
 * 但 `<h1>` 有 `font-size:2em`），"全跟设置"会让第一类用户失去精排的意义。
 * 所以中间态是必须的：**版式（缩进/对齐）跟书，字号跟设置** ——
 * 版式决定"读起来像不像这本书"，字号决定"我看不看得清"，后者永远是阅读器的职责。
 *
 * ## 三态对 [EpubParagraph] 各字段的作用
 *
 * | 字段 | BOOK | MIXED | SETTINGS |
 * |---|---|---|---|
 * | `indentEm` | 书籍 `text-indent` | 书籍 | 阅读器缩进 |
 * | `align` | 书籍 `text-align` | 书籍 | 阅读器对齐 |
 * | `spaceBefore/AfterEm` | 书籍 `margin` | 书籍 | 0（交给全局段距） |
 * | `sizeScale` | 书籍 `font-size` | **1.0** | **1.0** |
 *
 * 🔴 三态产出的段落**互不兼容**，所以缓存桶必须带 [cacheTag]（见
 * `EpubStructuredContent.cacheSuffix`）。不带的话，用户从「跟随书籍」切到
 * 「跟随设置」会读到旧的 `sizeScale=2.0`，表现为「开关点了但标题还是大」。
 */
enum class EpubLayoutSource {

    /** 全跟书籍：缩进/对齐/段距/字号都取书籍 CSS（多看精排书的最佳观感） */
    BOOK,

    /** 全跟设置：忽略书籍的缩进/对齐/段距/字号，一切以阅读器偏好为准 */
    SETTINGS,

    /** 混合：缩进/对齐/段距跟书籍，**字号跟设置** */
    MIXED;

    /** 字号是否取书籍 CSS（`sizeScale` 是否生效） */
    val useBookFontSize: Boolean get() = this == BOOK

    /** 缩进与对齐是否取书籍 CSS */
    val useBookFlow: Boolean get() = this != SETTINGS

    /** 段前/段后距是否取书籍 CSS */
    val useBookSpacing: Boolean get() = this != SETTINGS

    /** 缓存桶后缀。必须是单个字符 —— 它要拼进缓存文件名 `st s20b` */
    val cacheTag: Char
        get() = when (this) {
            BOOK -> 'b'
            SETTINGS -> 's'
            MIXED -> 'm'
        }

    companion object {

        /**
         * 从偏好存储的整数还原。
         *
         * 🔴 越界值必须落到 [BOOK] 而不是抛异常：这个值存在 SharedPreferences 里，
         * 用户可能装过别的分支/回滚过版本，越界不该让阅读界面崩在排版协程里。
         */
        fun of(value: Int): EpubLayoutSource = when (value) {
            SETTINGS.ordinal -> SETTINGS
            MIXED.ordinal -> MIXED
            else -> BOOK
        }

        /**
         * 从偏好设置里的**字符串**还原。
         *
         * 与 `layoutMode` 同一个坑：`NameListPreference` 只能存字符串，而
         * `Context.getPrefInt` 读字符串会抛 `ClassCastException` —— 那会崩在排版协程里
         * （用户看到的是白屏），所以读侧必须用 `getPrefString` + 本方法。
         *
         * 兼容两种历史写法：枚举名（`BOOK`/`SETTINGS`/`MIXED`）与序号（`0`/`1`/`2`）。
         * 认不出来一律落 [BOOK]，理由同 [of]。
         */
        fun fromPref(value: String?): EpubLayoutSource {
            if (value.isNullOrBlank()) return BOOK
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) }?.let { return it }
            return of(value.trim().toIntOrNull() ?: BOOK.ordinal)
        }
    }
}
