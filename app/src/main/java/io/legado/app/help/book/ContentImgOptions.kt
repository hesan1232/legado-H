package io.legado.app.help.book

import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.model.localBook.epubcss.EpubParagraph
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonObject
import java.util.regex.Pattern

/**
 * 把正文里 `<img src="url,{...}">` 的**选项串**从 `src` 搬到 `data-img-*` 属性上。
 *
 * 🔴 为什么必须搬：`,{'click':'fqTap(…)','style':'text'}` 不是 URL 的一部分。
 *   - 浏览器会把它当成地址的一部分去请求；`data:` URI 更惨，URL 解析到第一个逗号就停，
 *     整条 `<img>` 变成一段 base64 明文铺在正文里（Web 端「段评角标完全不出」的根因）。
 *   - App 侧不受影响：`TextChapterLayout` 用 `AppPattern.imgPattern` + `paramPattern`
 *     自己把选项串拆出来了，所以这里**只在 API 出参**搬，不动任何缓存
 *     （缓存里必须保留原样，否则 App 的段评点击就没了）。
 *
 * 出参形如：
 * ```
 * <img src="data:image/svg+xml;base64,PHN2…" data-img-click="fqTap(&quot;…&quot;)"
 *      data-img-style="text" data-img-width="120">
 * ```
 * 属性值里的 `"` 走 `&quot;`，浏览器 `getAttribute` 会还原成 `"`。
 */
object ContentImgOptions {

    /** 与 `AppPattern.imgPattern` 同构（多认了 `src =` 两边空白），专给 Web 出参用 */
    private val doubleQuoted = Pattern.compile(
        "<img[^>]*?\\ssrc\\s*=\\s*\"([^\"]*(?:\"[^>]+\\})?)\"[^>]*>"
    )

    /** 单引号 `src`：书源 / `<usehtml>` 段落里偶尔会出现 */
    private val singleQuoted = Pattern.compile(
        "<img[^>]*?\\ssrc\\s*=\\s*'([^']*(?:'[^>]+\\})?)'[^>]*>"
    )

    /**
     * 属性名与 [EpubParagraph] 共用（P4-35）：结构化路径的 builder 读同一套名字。
     *
     * 一个字符串两处写，迟早有一处忘记改 ⇒ 表现为「Web 端点评测好的点击，App 里没有」。
     */
    private const val ATTR_CLICK = EpubParagraph.IMG_CLICK_ATTR
    private const val ATTR_STYLE = EpubParagraph.IMG_STYLE_ATTR
    private const val ATTR_WIDTH = EpubParagraph.IMG_WIDTH_ATTR

    /**
     * @return 新 HTML；没有可搬的选项就原样返回（连字符串都不重建）
     */
    fun normalize(html: String): String {
        if (!html.contains("<img")) return html
        return normalizeBy(html, doubleQuoted).let { normalizeBy(it, singleQuoted) }
    }

    private fun normalizeBy(html: String, pattern: Pattern): String {
        val matcher = pattern.matcher(html)
        var appendPos = 0
        var sb: StringBuilder? = null
        while (matcher.find()) {
            val tag = matcher.group()
            val srcValue = matcher.group(1) ?: continue
            val replaced = rewriteTag(tag, srcValue) ?: continue
            if (sb == null) sb = StringBuilder(html.length + 64)
            sb.append(html, appendPos, matcher.start()).append(replaced)
            appendPos = matcher.end()
        }
        if (sb == null) return html
        return sb.append(html, appendPos, html.length).toString()
    }

    /**
     * 单条 `<img>` 重写，没有选项串时返回 null（表示"不用动"）
     */
    private fun rewriteTag(tag: String, srcValue: String): String? {
        val urlMatcher = AnalyzeUrl.paramPattern.matcher(srcValue)
        if (!urlMatcher.find()) return null
        // paramPattern 是 `\s*,\s*(?=\{)`：end() 正好落在 `{` 上
        val cleanUrl = srcValue.substring(0, urlMatcher.start())
        val optionStr = srcValue.substring(urlMatcher.end())
        val options = GSON.fromJsonObject<Map<String, String>>(optionStr).getOrNull() ?: return null
        if (options.isEmpty()) return null

        val attrs = StringBuilder(64)
        options.forEach { (key, value) ->
            if (value.isEmpty()) return@forEach
            val name = when (key) {
                "click" -> ATTR_CLICK
                "style" -> ATTR_STYLE
                "width" -> ATTR_WIDTH
                else -> return@forEach
            }
            attrs.append(' ').append(name).append("=\"").append(escapeAttr(value)).append('"')
        }
        if (attrs.isEmpty()) return null

        // 只替换 src 属性值那一段，保留 width/style/class 等其它属性
        val srcIndex = tag.indexOf(srcValue)
        if (srcIndex < 0) return null
        val newTag = StringBuilder(tag.length + attrs.length)
        newTag.append(tag, 0, srcIndex).append(cleanUrl)
            .append(tag, srcIndex + srcValue.length, tag.length)
        val close = newTag.lastIndexOf(">")
        if (close < 0) return null
        val insertAt = if (close > 0 && newTag[close - 1] == '/') close - 1 else close
        newTag.insert(insertAt, attrs)
        return newTag.toString()
    }

    /** 老 `.rh` 被 jsoup 弄坏的标志：选项串还在，但引号已被吞、JSON 不再合法 */
    private const val MANGLED_MARK = ",{'click':"

    /** `fqTap(...)` 整体调用（参数里没有嵌套括号，番茄书源也只有这一种点击函数） */
    private val fqTapCall = Pattern.compile("fqTap\\(([^)]*)\\)")

    /**
     * 抢救**已被旧版本弄坏**的 `.rh`（P4-36）。
     *
     * ## 为什么需要
     *
     * P4-35 之前在采集层直接用 `Jsoup.parse` 解析正文，段评气泡的
     * `<img src="…,{'click':'fqTap(…,"para","1","72")','style':'text'}">` 会在第一个
     * `"` 处截断，落盘成
     * ```
     * src="…chapter," para,7443794004249936408,1,72),style:text}"
     * ```
     * —— 引号被吞、逗号变空格，JSON 永久损坏。光修采集层只能救**以后**的章节，
     * 用户书架上已经缓存的章节仍然点不动，而重新获取正文对 200 章的连载书
     * 不现实。所以这里按 `fqTap(...)` 的**调用形态**把参数重建出来。
     *
     * ## 重建规则
     *
     * `fqTap(java, cache, source, book, chapter, …)` 的前 5 个参数是裸标识符，
     * 从第 6 个起全是字符串字面量（书源生成时一律加引号）。损坏只丢了引号、
     * 插入了空格，参数**顺序与内容**都还在 ⇒ 去掉首尾引号与空白后重新加引号即可。
     *
     * 只动「含 `,{'click':` 且没有 [EpubParagraph.IMG_CLICK_ATTR]」的 `<img>`：
     * 正常 `.rh`（采集层已搬家）不会命中，重复调用也是幂等的。
     */
    fun repairMangledFqTap(html: String): String {
        if (!html.contains(MANGLED_MARK) || !html.contains("fqTap(")) return html
        val matcher = fqTapCall.matcher(html)
        var appendPos = 0
        var sb: StringBuilder? = null
        while (matcher.find()) {
            val tagStart = html.lastIndexOf("<img", matcher.start())
            if (tagStart < 0 || tagStart < appendPos) continue
            val tagEnd = html.indexOf('>', matcher.end())
            if (tagEnd < 0) continue
            val tag = html.substring(tagStart, tagEnd + 1)
            if (tag.contains(EpubParagraph.IMG_CLICK_ATTR)) continue
            val src = cleanedSrcOf(tag) ?: continue
            val click = rebuiltFqTap(matcher.group(1) ?: continue) ?: continue
            if (sb == null) sb = StringBuilder(html.length + 64)
            sb.append(html, appendPos, tagStart)
                .append("<img src=\"").append(src).append('"')
                .append(' ').append(EpubParagraph.IMG_CLICK_ATTR).append("=\"")
                .append(escapeAttr(click)).append("\">")
            appendPos = tagEnd + 1
        }
        if (sb == null) return html
        return sb.append(html, appendPos, html.length).toString()
    }

    /** 从损坏的 `<img>` 里取出干净地址：`src="` 到 `,{` 之间（base64 里没有引号，一定完整） */
    private fun cleanedSrcOf(tag: String): String? {
        val srcIdx = tag.indexOf("src=")
        if (srcIdx < 0) return null
        val quote = tag.indexOf('"', srcIdx)
        if (quote < 0) return null
        val opts = tag.indexOf(",{", quote)
        if (opts < 0) return null
        return tag.substring(quote + 1, opts).trim().ifEmpty { null }
    }

    /**
     * 用损坏的参数表重建 `fqTap(...)`：前 5 个裸参原样，其余全部加引号。
     * 参数不足 6 个视为无法确定形态，返回 null（宁可不接，也不要接一个错的动作）。
     */
    private fun rebuiltFqTap(inner: String): String? {
        val args = inner.split(',').map {
            it.trim().removePrefix("\"").trim().removeSuffix("\"")
        }
        if (args.size < 6) return null
        val head = args.take(5).joinToString(",")
        val tail = args.drop(5).joinToString("") { ",\"$it\"" }
        return "fqTap($head$tail)"
    }

    /**
     * 属性值转义：`&` 必须先换，否则会把后面生成的实体再转一次
     */
    private fun escapeAttr(value: String): String {        val sb = StringBuilder(value.length + 16)
        value.forEach { c ->
            when (c) {
                '&' -> sb.append("&amp;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&#39;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    /** 书源自建页面（段评整页 HTML）里的绝对图链，浏览器直连会被防盗链挡掉 */
    private val absSrc = Pattern.compile(
        "<img[^>]*?\\ssrc\\s*=\\s*\"(https?://[^\"]+)\"",
        Pattern.CASE_INSENSITIVE
    )

    /**
     * 把整页 HTML 里的 `http(s)` 图链改写成 `/image?path=&url=&width=` 代理。
     *
     * 用途：段评弹层用 `iframe[srcdoc]` 渲染（书源给的是完整文档），里面头像/评论图
     * 是番茄 CDN 的绝对地址，直连会 403。`/image` 走 App 同一套
     * `ImageProvider.cacheImage`（带书源 UA / Cookie），也顺带吃本地缓存。
     *
     * @param html 书源返回的整页 HTML
     * @param bookUrl 用于让 `/image` 反查书源
     */
    fun proxyImages(html: String, bookUrl: String, width: Int = 640): String {
        if (!html.contains("http")) return html
        val matcher = absSrc.matcher(html)
        val sb = StringBuilder(html.length + 256)
        var appendPos = 0
        while (matcher.find()) {
            val url = matcher.group(1) ?: continue
            val proxy = "/image?path=" + enc(url) + "&url=" + enc(bookUrl) + "&width=" + width
            sb.append(html, appendPos, matcher.start(1)).append(proxy)
            appendPos = matcher.end(1)
        }
        if (appendPos == 0) return html
        return sb.append(html, appendPos, html.length).toString()
    }

    private fun enc(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8")
}
