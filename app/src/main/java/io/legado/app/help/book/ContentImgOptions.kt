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

    /**
     * 属性值转义：`&` 必须先换，否则会把后面生成的实体再转一次
     */
    private fun escapeAttr(value: String): String {
        val sb = StringBuilder(value.length + 16)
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
