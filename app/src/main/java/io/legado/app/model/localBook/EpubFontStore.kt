package io.legado.app.model.localBook

import android.graphics.Typeface
import android.util.LruCache
import splitties.init.appCtx
import java.io.File
import java.security.MessageDigest

/**
 * EPUB 内嵌字体的落地与加载（P4-7b）。
 *
 * ## 为什么必须落地到文件
 *
 * `Typeface.createFromFile` 只认文件路径，而字体在 zip 里。每章都解压一遍 3~5 MB 的
 * ttf 显然不可接受，所以：
 * - 文件名取 **zip 内路径的 MD5** ⇒ 同一本书同一字体只写一次，后续直接命中；
 * - 放在 `cacheDir/epub_fonts/`（系统可回收，不占用户存储配额）；
 * - 路径写进结构化缓存（`FN|` 行），跨进程仍然有效。
 *
 * ## 为什么不做「按 web font 语义的 font-weight/style 变体」
 *
 * `@font-face` 可以给同一个 family 声明 normal/bold/italic 三套。多看制书里几乎只声明
 * normal 一套（zdy1..zdy7 各是一个独立的 display 字体），按 family 取第一个可用的
 * 就够用。真遇到的粗体变体，会落到系统字体加粗 —— 观感可接受，不值得为它把
 * 字体表做成四维索引。
 */
object EpubFontStore {

    /** 已加载的 Typeface（按文件路径）。字体对象不能跨路径复用，但同一路径重复 `createFromFile` 很浪费。 */
    private val typefaceCache = LruCache<String, Typeface>(8)

    /** 文件是否已经落地过（避免每章都做一次 MD5 + 存在性判断的开销，意义不大但顺手） */
    private val written = HashSet<String>()

    private val fontDir: File
        get() = File(appCtx.cacheDir, "epub_fonts").apply { if (!exists()) mkdirs() }

    /**
     * 把 zip 里的字体解出来，返回本机绝对路径。
     *
     * 任何一步失败都返回 null（= 这一段用系统字体）。字体缺失只影响观感，
     * 不能让它把整章结构化解析拖垮 —— 上层本来就包在 `runCatching` 里，但这里提前吞掉
     * 更省事，也避免日志被「某个字体坏了」刷屏。
     */
    fun materialize(epubFile: EpubFile, href: String): String? {
        if (href.isBlank()) return null
        return runCatching {
            /* 🔴 名字里带版本前缀 `d02`：D-02 之前落盘的字体是**混淆态**（头 1040 字节
             * 是噪声），那批文件永远加载失败。不带前缀的话，升级后仍然命中旧文件，
             * 表现就是「改了代码字体还是不生效，除非清缓存」。 */
            val name = md5("d02\u0000${epubFile.book.bookUrl}\u0000$href") + ".ttf"
            val file = File(fontDir, name)
            if (file.exists() && file.length() > 0) return file.absolutePath
            if (name in written) return null
            /* D-02：`readFontBytes` 会在字体被 IDPF/Adobe 混淆过时先解出干净的字节。
             * 用 `readResourceBytes` 的话，落盘的是一个「头 1040 字节是噪声」的 ttf：
             * `createFromFile` 不报错、直接返回默认字体 —— 「内嵌字体不生效」的经典成因。 */
            val bytes = epubFile.readFontBytes(href) ?: return null
            if (bytes.size < 1024) return null
            val tmp = File(fontDir, "$name.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) {
                tmp.delete()
                return null
            }
            written += name
            file.absolutePath
        }.getOrNull()
    }

    /**
     * 按路径取 Typeface（带缓存）。
     *
     * 🔴 `createFromFile` 遇到损坏字体不抛异常而是返回默认字体（部分 ROM 上），
     * 所以额外判一次 `file.length()`：0 字节的文件直接给 null，让调用方走默认字体，
     * 而不是拿到一个「看起来正常但其实是宋体」的对象。
     */
    fun typefaceOf(path: String): Typeface? {
        typefaceCache[path]?.let { return it }
        val file = File(path)
        if (!file.isFile || file.length() <= 0) return null
        val typeface = runCatching { Typeface.createFromFile(file) }.getOrNull() ?: return null
        typefaceCache.put(path, typeface)
        return typeface
    }

    private fun md5(text: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(text.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }
}
