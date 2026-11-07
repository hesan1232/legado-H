package io.legado.app.model.localBook.epubcss

import java.net.URLDecoder

/**
 * EPUB 内部路径工具（zip 内相对路径的规范化与解析）。
 *
 * 来源：移植自 legado-Archive-main（Lyc fork 的 `epubcore/archive/EpubPath.kt`，46 行），
 * 原文件无改动，仅换包名。上游本项目同为 GPL-3.0。
 *
 * 语义要点：
 * - [normalize] 丢掉 `.`、按 `..` 回退、统一 `/`、**剥离 `#fragment`**
 * - [resolve] 以 [basePath] 所在目录为基准解析 `href`，`href` 只带 fragment 时解析到 base 自身
 * - [fragment] / [stripFragment] 分离锚点
 *
 * 🔴 `..` 回退在 root 处静默忽略（不越出 zip 根），这是刻意的：书里偶有 `../Images/x.jpg`
 * 从 `OEBPS/Text/a.xhtml` 指向 `OEBPS/Images/x.jpg` 的正常写法，也有跨根越界的坏书，
 * 前者必须正确、后者不能抛异常。
 */
object EpubPath {

    fun normalize(path: String): String {
        val raw = path.replace('\\', '/').substringBefore('#')
        val parts = ArrayDeque<String>()
        raw.split('/').forEach { part ->
            when {
                part.isEmpty() || part == "." -> Unit
                part == ".." -> if (parts.isNotEmpty()) parts.removeLast()
                else -> parts.addLast(part)
            }
        }
        return parts.joinToString("/")
    }

    fun resolve(basePath: String, href: String): String {
        val fragment = fragment(href)
        val cleanHref = href.substringBefore('#')
        if (cleanHref.isBlank()) {
            return withFragment(normalize(basePath), fragment)
        }
        val baseDir = normalize(basePath).substringBeforeLast('/', "")
        val combined = if (baseDir.isBlank()) cleanHref else "$baseDir/$cleanHref"
        return withFragment(normalize(decodePath(combined)), fragment)
    }

    /**
     * 幂等解析：**仅当 [href] 仍是相对路径时**才按 [basePath] 解析；
     * 已经是 zip 内绝对路径时原样返回（一个字节都不改）。
     *
     * 🔴 为什么必须幂等（P4-31c，真机「封面修好了、正文插图却整片变成感叹号」）：
     * [io.legado.app.model.localBook.EpubFile.getBody] 是压平路径和结构化路径
     * **共用**的，它末尾无条件对每个 `<img src>` 做 `URI(res.href).resolve(src)`。
     * 也就是说结构化 `buildParagraphs` 拿到的 `attr("src")` 本来就是
     * `OEBPS/Images/volume-pic.jpg` 这种 zip 内绝对路径。
     *
     * P4-31b 曾在这里又无条件 [resolve] 一次 ⇒ 已绝对的路径被再次拼到 base
     * 目录上，得到 `OEBPS/Text/OEBPS/Images/volume-pic.jpg` **双前缀** ⇒
     * `Resources.getByHref` 精确匹配不到 ⇒ 正文图全部落成感叹号占位图。
     *
     * 唯一还需要解析的是 `svgImageHref` 读到的原始 `xlink:href`
     * （如 `../Images/cover.jpg`）：`getBody` 只改 `img[src]`，SVG 的
     * `xlink:href` 属性原封不动，仍是相对形态 —— 封面正是走这条路，所以它好了。
     *
     * 判据：`URI.resolve` 一定会消掉所有 `.` / `..` 段，所以结构化侧看到的
     * 「路径段里不含 `.`/`..`」的必然是已解析的绝对路径；含 `.`/`..` 段的
     * 才仍需解析。含 scheme / `data:` 的外链原样返回（书源网络图不走 zip 寻址）。
     *
     * 🔴 `cover.jpeg`（`getBody` 兜底产物）不含 `.`/`..` ⇒ 原样返回，
     * `EpubFile.getImage` 里那句 `if (href == "cover.jpeg")` 特判才不会失效。
     */
    fun resolveIfRelative(basePath: String, href: String): String {
        val clean = href.substringBefore('#').replace('\\', '/')
        if (clean.contains("://") || clean.startsWith("data:", true)) return href
        val relative = clean.split('/').any { it == ".." || it == "." }
        return if (relative) resolve(basePath, href) else href
    }

    fun fragment(href: String?): String? {
        if (href.isNullOrBlank()) return null
        val index = href.indexOf('#')
        return if (index >= 0 && index + 1 < href.length) href.substring(index + 1) else null
    }

    fun stripFragment(path: String): String = path.substringBefore('#')

    private fun withFragment(path: String, fragment: String?): String {
        return if (fragment.isNullOrBlank()) path else "$path#$fragment"
    }

    /**
     * 解码 `%20` 之类的转义（§移植差异：原版用 `URI(null, null, path, null).path`）。
     *
     * 🔴 原版那条路**解不了码**：`URI` 的多参构造会把路径里已有的 `%` 当字面量再转义一次
     * （`%20` → `%2520`），`getPath()` 解码回来仍是 `%20`。单测实测：输入 `a%20b.jpg`
     * 输出 `a%20b.jpg`，等于没做。改用 `URLDecoder`，但要先把 `+` 换成 `%2B` ——
     * `URLDecoder` 会把 `+` 解成空格，而 zip 内文件名里的 `+` 是字面量（`C++ Primer.epub`）。
     */
    private fun decodePath(path: String): String {
        if (path.indexOf('%') < 0) return path
        return runCatching {
            URLDecoder.decode(path.replace("+", "%2B"), "UTF-8")
        }.getOrDefault(path)
    }
}
