package io.legado.app.help.book

import io.legado.app.constant.AppLog
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.model.localBook.EpubFile
import io.legado.app.model.localBook.epubcss.EpubLayoutSource
import io.legado.app.model.localBook.epubcss.EpubParaAlign
import io.legado.app.model.localBook.epubcss.EpubParagraph
import io.legado.app.model.localBook.epubcss.EpubParagraphCache
import io.legado.app.model.localBook.epubcss.EpubStructuredContent
import io.legado.app.model.localBook.epubcss.StructuredChapter

/**
 * 结构化章节的「取」逻辑：先缓存、后生成、再回写（P2-3 的收口处）。
 *
 * ## 为什么整体包在 `runCatching` 里
 *
 * 这层要读磁盘（缓存文件）和解压 zip，两条都可能抛 `IOException`。它被调用时
 * 已经处在**排版协程**里，异常会直接让整章排版失败 —— 用户看到的是白屏/报错，
 * 而不是「这本没有精排」。结构化是**可选增强**，任何失败都必须静默降级成压平文本：
 * 读缓存失败 → 重新生成；生成失败 → 返回 null；回写失败 → 下次再算一遍。
 */
object StructuredContentLoader {

    fun load(
        book: Book,
        chapter: BookChapter,
        baseTextSizePx: Float,
        baseTextColor: Int,
        defaultIndentEm: Float,
        defaultAlign: EpubParaAlign,
        layoutSource: EpubLayoutSource
    ): StructuredChapter? {
        /* 数据源门禁（P3-0b 从「必须是 EPUB」放宽）：
         * - EPUB：正文就在 zip 里，随时能算；
         * - 书源：只有 P3-0a 采到过 `.rh` 才有原料，没有就老实走压平路径。
         * 用 `hasRawContent` 而不是 `getRawContent`：门禁只想知道「有没有」，
         * 别为了判一下存在性就把整章几百 KB 读进内存。 */
        if (!book.isEpub && !BookHelp.hasRawContent(book, chapter)) {
            /* 排查探针（P4-37）：书源章节没有 `.rh` ⇒ 本章走压平。
             * 段评点不动的第一嫌疑就是「以为在走精排，其实早就降级了」。 */
            AppLog.put("[FQCLICK] 无 .rh 降级压平 ${chapter.title}")
            return null
        }
        if (baseTextSizePx <= 0f) return null
        return runCatching {
            /* P4-13：书源 css 现在可能是动态的（`@js:`），**只求值一次**：
             * 既要进桶指纹，又要喂给 builder。求值两遍等于每章跑两次 JS。 */
            val sourceCss = if (book.isEpub) null else {
                SourceStructuredLoader.resolveCss(book, chapter)
            }
            val bucket = EpubStructuredContent.cacheSuffix(
                baseTextSizePx, layoutSource, defaultIndentEm, defaultAlign,
                /* 「删除注音」直接改 builder 的输入（`<rt>/<rp>` 删不删），产出文本不同 ⇒
                 * 必须进桶。否则改这个设置后仍命中旧桶，表现为「设置了没反应」。 */
                delRuby = book.getDelTag(Book.rubyTag)
            ) + SourceStructuredLoader.cssCacheTag(sourceCss)

            // ⓪ 进程内 LRU：翻回读过的章节不必再读文件 + 反序列化
            EpubParagraphCache.get(book.bookUrl, chapter.url, bucket)?.let { return it }

            // ① 磁盘缓存命中（decode 对坏数据返回空列表 ⇒ 视为未命中，重新生成）
            BookHelp.getStructuredCache(book, chapter, bucket)?.let { raw ->
                val decoded = EpubStructuredContent.decode(raw)
                /* 「有段落」**或**「有页面背景」都算命中。只判段落会把「整章只有一张
                 * 底图」的章节判成未命中，每次翻到都重算一遍（解 zip + 跑 CSS 引擎）。 */
                if (decoded.isNotEmpty() || decoded.pageBackground != null) {
                    EpubParagraphCache.put(book.bookUrl, chapter.url, bucket, decoded)
                    /* 排查探针（P4-37）：命中的是**旧缓存**——它的 click 是上一版
                     * 解析出来的。这一行能把「缓存没刷新」和「解析/排版丢 click」分开。 */
                    runCatching {
                        val imgParas = decoded.paragraphs.count { it.imageSrcs.isNotEmpty() }
                        if (imgParas > 0) {
                            val clickCount = decoded.paragraphs.sumOf { p -> p.imageClicks.count { it.isNotEmpty() } }
                            AppLog.put(
                                "[FQCLICK] 缓存命中 ${chapter.title} 带图段=$imgParas 带click=$clickCount"
                            )
                        }
                    }
                    return decoded
                }
            }
            /* 🔴 空章**不能**在这里被当成「没解析出来」而降级：道诡异仙的「内容简介」
             * 「第壹卷」整页只有一张 body 底图，正文是 `display:none` 的标题 ⇒ 段落数
             * 恰好为 0。降级走压平路径会：① 丢掉页面背景；② 插一行阅读器章节标题，
             * 正好压在底图上。只要「结构化通道成功返回」就该用它，空的也用。 */

            // ② 现算：EPUB 解 zip，书源读 `.rh`
            val built = if (book.isEpub) {
                EpubFile.getStructuredContent(
                    book, chapter, baseTextSizePx, baseTextColor,
                    defaultIndentEm, defaultAlign, layoutSource
                )
            } else {
                SourceStructuredLoader.build(
                    book, chapter, baseTextSizePx, baseTextColor,
                    defaultIndentEm, defaultAlign, layoutSource,
                    css = sourceCss
                )
            } ?: return null
            /* 只有「既没段落又没背景」才降级：空章 + 有底图是合法的（整页就是一张图），
             * 降级会同时丢背景并插一行阅读器标题。 */
            if (built.isEmpty() && built.pageBackground == null) return null
            EpubParagraphCache.put(book.bookUrl, chapter.url, bucket, built)

            // ③ 回写（失败不影响本次阅读）
            BookHelp.saveStructuredCache(
                book, chapter, bucket,
                EpubStructuredContent.encodeChapter(built, baseTextSizePx)
            )
            /* 排查探针（P4-37）：这一章结构化出来的「带图段 / 带 click 数」。
             * 三个数字一起看就能分清断点在哪一层：
             *   有图无 click ⇒ 解析层没接上；都有 ⇒ 问题在排版/派发。 */
            runCatching {
                val imgParas = built.paragraphs.count { it.imageSrcs.isNotEmpty() }
                if (imgParas > 0) {
                    val clickCount = built.paragraphs.sumOf { p -> p.imageClicks.count { it.isNotEmpty() } }
                    val first = built.paragraphs.asSequence()
                        .flatMap { it.imageClicks.asSequence() }
                        .firstOrNull { it.isNotEmpty() }
                    AppLog.put(
                        "[FQCLICK] 结构化 ${chapter.title} 段=${built.paragraphs.size}" +
                            " 带图段=$imgParas 带click=$clickCount" +
                            " 首个=${first?.take(70) ?: "无"}"
                    )
                }
            }
            built
        }.onFailure {
            AppLog.put("加载结构化章节失败，降级为压平文本\n${it.localizedMessage}", it)
        }.getOrNull()
    }
}
