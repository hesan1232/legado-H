package io.legado.app.help.book

import io.legado.app.constant.AppLog
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.model.localBook.EpubFile
import io.legado.app.model.localBook.epubcss.EpubLayoutSource
import io.legado.app.model.localBook.epubcss.EpubParaAlign
import io.legado.app.model.localBook.epubcss.EpubParagraph
import io.legado.app.model.localBook.epubcss.EpubStructuredContent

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
    ): List<EpubParagraph>? {
        if (!book.isEpub) return null
        if (baseTextSizePx <= 0f) return null
        return runCatching {
            val bucket = EpubStructuredContent.cacheSuffix(
                baseTextSizePx, layoutSource, defaultIndentEm, defaultAlign
            )

            // ① 缓存命中（decode 对坏数据返回空列表 ⇒ 视为未命中，重新生成）
            BookHelp.getStructuredCache(book, chapter, bucket)?.let { raw ->
                val decoded = EpubStructuredContent.decode(raw)
                if (decoded.isNotEmpty()) return decoded
            }

            // ② 从 zip 现算
            val built = EpubFile.getStructuredContent(
                book, chapter, baseTextSizePx, baseTextColor,
                defaultIndentEm, defaultAlign, layoutSource
            ) ?: return null
            if (built.isEmpty()) return null

            // ③ 回写（失败不影响本次阅读）
            BookHelp.saveStructuredCache(
                book, chapter, bucket,
                EpubStructuredContent.encode(built, baseTextSizePx)
            )
            built
        }.onFailure {
            AppLog.put("加载结构化章节失败，降级为压平文本\n${it.localizedMessage}", it)
        }.getOrNull()
    }
}
