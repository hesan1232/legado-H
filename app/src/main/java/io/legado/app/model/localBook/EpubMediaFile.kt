package io.legado.app.model.localBook

import io.legado.app.data.entities.Book
import io.legado.app.utils.MD5Utils
import io.legado.app.utils.UrlUtil
import splitties.init.appCtx
import java.io.File

/**
 * 音视频资源落地（P4-11）。
 *
 * ## 为什么必须解到磁盘
 *
 * `MediaPlayer` / `VideoView` 只吃 **文件路径或 URL**，不能读 zip 流。
 * 书里的 `<audio src="../Media/bgm.mp3">` 是 zip 内的一个 entry，
 * 所以播放前必须先解出来（与 `EpubFontStore` 解字体、`ImageProvider.cacheImage`
 * 解图片是同一套思路）。
 *
 * 缓存键用 `md5(src)` + 真实后缀：同一个 href 在不同书里可能指向不同文件
 * （书内路径是相对的），所以目录里必须再按书分一层；后缀必须保留，
 * 因为 MediaPlayer 会按后缀猜容器格式（`mp3` 写成 `bin` 会播不出来）。
 */
object EpubMediaFile {

    private const val FOLDER = "epub_media"

    /**
     * @return 本地文件；拿不到（非 epub / entry 不存在）返回 null，
     *   调用方据此决定「用远程 URL 播」还是「提示播放失败」。
     */
    fun of(book: Book, src: String): File? {
        if (src.isBlank()) return null
        if (src.startsWith("http://", true) || src.startsWith("https://", true)) return null
        val suffix = UrlUtil.getSuffix(src, "mp3").ifBlank { "mp3" }
        val dir = File(appCtx.cacheDir, "$FOLDER/${book.getFolderName()}")
        val file = File(dir, "${MD5Utils.md5Encode16(src)}.$suffix")
        if (file.exists() && file.length() > 0) return file
        val bytes = runCatching { EpubFile.readResource(book, src) }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null
        return runCatching {
            if (!dir.exists()) dir.mkdirs()
            file.writeBytes(bytes)
            file
        }.getOrNull()
    }
}
