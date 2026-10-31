package io.legado.app.model.localBook.epubcss

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * 进程内 LRU（P2-10）的判据。
 *
 * 这一层的失败方式是**沉默的性能问题**：淘汰策略写错不会报错，只会让命中率变成 0
 * （等于没做）或者让键串了（把 A 章的内容当成 B 章显示 —— 那才是灾难）。
 * 所以键的每一维都要有独立用例。
 */
class EpubParagraphCacheTest {

    private val book = "file:///sdcard/book.epub"
    private val chapter1 = "OEBPS/Text/ch1.xhtml"
    private val chapter2 = "OEBPS/Text/ch2.xhtml"

    /** 缓存的值类型是 [StructuredChapter]（P4-7c），它实现 [List] 所以这些断言不用改 */
    private fun paras(text: String) = StructuredChapter(
        listOf(EpubParagraph(type = EpubParaType.BODY, text = text))
    )

    @Before
    fun setUp() {
        EpubParagraphCache.setCapacity(2)
        EpubParagraphCache.clear()
    }

    @After
    fun tearDown() {
        EpubParagraphCache.setCapacity(EpubParagraphCache.DEFAULT_CAPACITY)
        EpubParagraphCache.clear()
    }

    @Test
    fun putThenGet_returnsSameInstance() {
        val value = paras("第一段")
        EpubParagraphCache.put(book, chapter1, "s20bi2J", value)
        assertEquals(value, EpubParagraphCache.get(book, chapter1, "s20bi2J"))
    }

    @Test
    fun missing_returnsNull() {
        assertNull(EpubParagraphCache.get(book, chapter1, "s20bi2J"))
    }

    @Test
    fun evictsLeastRecentlyUsed() {
        EpubParagraphCache.put(book, chapter1, "a", paras("甲"))
        EpubParagraphCache.put(book, chapter2, "a", paras("乙"))
        // 读一次 chapter1 ⇒ 它的「最近使用」顺序被刷新
        assertNotNull(EpubParagraphCache.get(book, chapter1, "a"))
        // 第三个进来，该淘汰的是 chapter2 而不是 chapter1
        EpubParagraphCache.put(book, chapter1, "b", paras("丙"))
        assertEquals(2, EpubParagraphCache.size())
        assertNotNull(EpubParagraphCache.get(book, chapter1, "a"))
        assertNull(EpubParagraphCache.get(book, chapter2, "a"))
    }

    @Test
    fun bucketIsPartOfKey() {
        // 同一章不同桶（字号/三态/缩进/对齐不同）产出互不兼容，绝不能互相命中
        EpubParagraphCache.put(book, chapter1, "s20bi2J", paras("20号字"))
        EpubParagraphCache.put(book, chapter1, "s24bi2J", paras("24号字"))
        assertEquals("20号字", EpubParagraphCache.get(book, chapter1, "s20bi2J")!!.single().text)
        assertEquals("24号字", EpubParagraphCache.get(book, chapter1, "s24bi2J")!!.single().text)
    }

    @Test
    fun chapterIsPartOfKey() {
        EpubParagraphCache.put(book, chapter1, "a", paras("第一章"))
        EpubParagraphCache.put(book, chapter2, "a", paras("第二章"))
        assertEquals("第一章", EpubParagraphCache.get(book, chapter1, "a")!!.single().text)
        assertEquals("第二章", EpubParagraphCache.get(book, chapter2, "a")!!.single().text)
    }

    @Test
    fun bookIsPartOfKey() {
        // 两本书的 zip 内路径完全一样（`OEBPS/Text/ch1.xhtml` 是模板默认路径），
        // 键里少了 bookUrl 就会串书 —— 显示另一本书的正文
        EpubParagraphCache.put(book, chapter1, "a", paras("甲书"))
        EpubParagraphCache.put("file:///sdcard/other.epub", chapter1, "a", paras("乙书"))
        assertEquals("甲书", EpubParagraphCache.get(book, chapter1, "a")!!.single().text)
        assertEquals(
            "乙书",
            EpubParagraphCache.get("file:///sdcard/other.epub", chapter1, "a")!!.single().text
        )
    }

    @Test
    fun emptyList_notCached() {
        /* 空列表是「这一章没有内容」的降级信号，缓存它等于把降级固化下来。
         * 🔴 唯一例外：**空段但有页面背景**的章节必须缓存（P4-7c）——
         * 那是「整页只有一张底图」的合法章节，不缓存会让每次翻到都重读磁盘。 */
        EpubParagraphCache.put(book, chapter1, "a", StructuredChapter(emptyList()))
        assertEquals(0, EpubParagraphCache.size())
        assertNull(EpubParagraphCache.get(book, chapter1, "a"))

        EpubParagraphCache.put(
            book, chapter1, "b",
            StructuredChapter(emptyList(), EpubPageBackground(color = 0xFFFFFFFF.toInt()))
        )
        assertEquals("空章 + 背景必须入缓存", 1, EpubParagraphCache.size())
        assertNotNull(EpubParagraphCache.get(book, chapter1, "b"))
    }

    @Test
    fun removeChapter_dropsAllBucketsOfThatChapterOnly() {
        // 容量放大到 4：否则第三个 put 就把第一条挤掉了，测的会是淘汰而不是按章清空
        EpubParagraphCache.setCapacity(4)
        // 正文被重新获取时清的是「这一章的一切派生数据」，与用户当前用哪个桶无关
        EpubParagraphCache.put(book, chapter1, "a", paras("旧桶1"))
        EpubParagraphCache.put(book, chapter1, "b", paras("旧桶2"))
        EpubParagraphCache.put(book, chapter2, "a", paras("别的章"))
        EpubParagraphCache.removeChapter(book, chapter1)
        assertNull(EpubParagraphCache.get(book, chapter1, "a"))
        assertNull(EpubParagraphCache.get(book, chapter1, "b"))
        assertEquals("别的章", EpubParagraphCache.get(book, chapter2, "a")!!.single().text)
    }
}
