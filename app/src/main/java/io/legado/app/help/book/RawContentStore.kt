package io.legado.app.help.book

import io.legado.app.utils.NetworkUtils
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

/**
 * 书源原始 HTML 的净化与拼接（P3-0a，只采集不消费）。
 *
 * ## 为什么要有这一层
 *
 * 书源正文管道现在是一条**文本流**：`analyzeContent` 拿到 HTML 后立刻
 * `HtmlFormatter.formatKeepImg` 压平，`class` / `style=""` / `<style>` 全部消失，
 * 于是后面再也没有「可以让 CSS 命中的对象」。要接精排，就得在压平**之前**
 * 旁路留一份 DOM。
 *
 * 本批次**只负责留**：落盘 `00012-<md5>.rh`。排版层怎么用它属于 P3-0b，
 * 所以本类不改任何现有输出 —— 压平文本一个字符都不动，产品行为零变化。
 *
 * ## 三条净化，缺一条 raw 就不可用
 *
 * 1. **`<img>` 的相对路径必须绝对化**。raw 不走 `formatKeepImg`，那条路径里的
 *    `NetworkUtils.getAbsoluteURL` 不会执行，`<img src="/i/a.jpg">` 会全部 404。
 *    懒加载图优先取 `data-src` 一类属性 —— 与 `HtmlFormatter.formatImagePattern`
 *    的优先级保持一致（`data-*` 优先于 `src`），否则 raw 与压平路径指向不同的图。
 * 2. **`<a href>` 也要绝对化**，P3 的脚注点击要用；页内锚点 `#fn1` 原样保留。
 * 3. **`<script>` 删掉**：不进正文、白占体积。`<style>` **必须留着** ——
 *    那正是这一整套改造的输入。
 *
 * 🔴 不是所有 `@html` 都真的是 HTML。实测 2940 个有正文规则的书源里，
 * `@html` 占 56%，`@text/@textNodes` 占 20%，其余 24% 是 `$.data.content`
 * 这类 JSON API —— 返回的是**纯文本**。纯文本灌进 `Jsoup.parseBodyFragment`
 * 会被 builder 折叠成一个段落，整章塌成一段。所以进去之前先过 [looksLikeHtml]。
 */
object RawContentStore {

    /** 单页原始 HTML 上限（字符）。超过就放弃采集 —— 病态页面不值得为它卡一次解析 */
    const val MAX_PAGE_CHARS = 2 * 1024 * 1024

    /** 整章 raw 上限：多页拼接后仍要有个闸，防止翻页书拼出几十兆 */
    const val MAX_CHAPTER_CHARS = 8 * 1024 * 1024

    /**
     * 「像 HTML」的判据：至少出现一个**块级**标签。
     *
     * 不要求以 `<` 开头 —— 有些书源的正文是「纯文本 + `<br>`」，`<br>` 在压平路径是段界、
     * 在 builder 里也是段界，两边一致，属于可采集的情况。
     * 只认块级标签（不含 `span`/`font`/`a`）是因为纯文本里出现 `<` 时几乎不会构成这些词，
     * 而块级标签一旦出现，基本可以确定规则给的是 HTML。
     */
    private val BLOCK_TAG_REGEX = Regex(
        "</?(?:p|div|br|h[1-6]|li|ul|ol|dl|dd|dt|section|article|blockquote" +
            "|table|tbody|thead|tr|td|th|figure|figcaption|pre|hr)\\b",
        RegexOption.IGNORE_CASE
    )

    /** 懒加载图常用的「真地址」属性，顺序即优先级 */
    private val LAZY_SRC_ATTRS = arrayOf(
        "data-src", "data-original", "data-lazy-src", "data-actualsrc", "data-echo", "data-url"
    )

    fun looksLikeHtml(html: String): Boolean {
        if (html.length > MAX_PAGE_CHARS) return false
        return BLOCK_TAG_REGEX.containsMatchIn(html)
    }

    /**
     * 单页净化。返回 null 表示**这一页不能采**（不是 HTML / 太大 / 解析失败），
     * 调用方据此放弃整章的 raw —— 半份 raw 比没有更坏。
     *
     * @param baseUrl 该页最终的 URL（`redirectUrl`），用于解析相对路径
     */
    fun normalize(pageHtml: String, baseUrl: String?): String? {
        if (!looksLikeHtml(pageHtml)) return null
        return runCatching {
            /* P4-36：`<img src="url,{options}">` 的选项串必须在 **jsoup 解析之前**搬家。
             *
             * 段评气泡的写法带裸 `"`（`fqTap(java,…,chapter,"para","7443","1","72")`），
             * 按 HTML 规范属性值在第一个 `"` 就结束 ⇒ 直接解析会把选项串里的引号吞掉、
             * 把 `,` 换成空格，落盘成
             * `src="…chapter," para,744379…,1,72),style:text}"` 这种**不可逆**的残骸。
             * 之后读侧再想拆 `,{…}` 已经无从下手（JSON 早就不合法了）。
             *
             * 顺序反了就是 P4-35 白做的原因：读侧 normalize 看不到完整的选项串。 */
            val prepared = ContentImgOptions.normalize(pageHtml)
            val doc = Jsoup.parse(prepared, baseUrl.orEmpty())
            doc.select("script, noscript").remove()
            doc.select("img").forEach { fixImage(it, baseUrl) }
            doc.select("a[href]").forEach { fixLink(it, baseUrl) }
            doc.body().html()
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /**
     * 多页拼接。
     *
     * 用 `\n` 分隔而不是包一层 `<div>`：`parseBodyFragment` 本来就能处理多个根节点，
     * 而少一层容器就少一次「容器的 class 是否影响优先级」的疑问。
     */
    fun join(pages: List<String>): String? {
        val valid = pages.filter { it.isNotBlank() }
        if (valid.isEmpty()) return null
        val joined = valid.joinToString("\n")
        if (joined.length > MAX_CHAPTER_CHARS) return null
        return joined
    }

    private fun fixImage(img: Element, baseUrl: String?) {
        val src = LAZY_SRC_ATTRS.firstNotNullOfOrNull { name ->
            img.attr(name).trim().takeIf { it.isNotEmpty() }
        }
            ?: img.attr("src").trim().takeIf { it.isNotEmpty() }
            ?: img.attr("srcset").trim().substringBefore(',')
                .trim().substringBefore(' ').takeIf { it.isNotEmpty() }
            ?: return
        val absolute = NetworkUtils.getAbsoluteURL(baseUrl, src)
        if (absolute.isNotEmpty()) img.attr("src", absolute)
    }

    private fun fixLink(a: Element, baseUrl: String?) {
        val href = a.attr("href").trim()
        // 空 href 与页内锚点（`#fn1`）原样留着：脚注点击靠的就是锚点
        if (href.isEmpty() || href.startsWith("#")) return
        val absolute = NetworkUtils.getAbsoluteURL(baseUrl, href)
        if (absolute.isBlank()) a.removeAttr("href") else a.attr("href", absolute)
    }
}
