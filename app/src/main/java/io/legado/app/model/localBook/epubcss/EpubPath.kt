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
