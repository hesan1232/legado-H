package io.legado.app.help.book

import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.model.analyzeRule.AnalyzeRule
import io.legado.app.model.analyzeRule.AnalyzeRule.Companion.setChapter
import io.legado.app.model.localBook.epubcss.EpubLayoutSource
import io.legado.app.model.localBook.epubcss.EpubParaAlign
import io.legado.app.model.localBook.epubcss.EpubParagraph
import io.legado.app.model.localBook.epubcss.EpubParagraphBuilder
import io.legado.app.model.localBook.epubcss.EpubStyleComputer
import io.legado.app.model.localBook.epubcss.StructuredChapter
import org.jsoup.Jsoup

/**
 * 书源侧的「原始 HTML → 结构化段落」（P3-0b）。
 *
 * ## 它是什么，不是什么
 *
 * 不是一套新排版：**原样复用** EPUB 那条已经跑了几百个单测的链路
 * （[EpubStyleComputer] 算样式 → [EpubParagraphBuilder] 出段落）。
 * 那两个类不依赖 zip，只要给它一个 jsoup 的 `Element` 和一个读样式表的回调就能跑，
 * 所以这里唯一的活是「把 `.rh` 变成一个 body」。
 *
 * ## 三个必须在这里定的事
 *
 * 1. **书源级 `<style>` 拼在最后**。层叠顺序定成
 *    `多看合成规则 → 原始 HTML 里的 <style> → 书源 ruleContent.css`：
 *    多看的合成规则由 [EpubStyleComputer.collectRules] 前置，站点内联的 `<style>`
 *    按文档顺序收，书源 css 追加在 body 末尾 ⇒ 同特异度时书源赢。
 *    这是书源作者唯一能改排版的地方，必须压得住站点的.
 * 2. **`loadCss` 返回空**。书源没有「可解析的相对样式表文件」——原始 HTML 里就算有
 *    `<link rel=stylesheet href=...>`，那个 href 指向远程站点，抓它会让排版随网络、
 *    防盗链、UA 判定随机变化，而且会和书源自己的净化规则打架。刻意不做。
 * 3. **baseHref 用章节 URL**。`RawContentStore.normalize` 已经把 `img[src]` / `a[href]`
 *    绝对化过了，这里的 baseHref 只是给「漏网的相对路径」兜底，以及让
 *    `resolveHref` 有个合理起点。
 *
 * ## 与压平路径的关系
 *
 * 这条路径**不产生** `.nb`：搜索、朗读、导出、进度都还认 `.nb`。所以两套文本会并存，
 * 段落数可能不同 ⇒ 切换开关时当前进度会偏几行。这是已知代价，见任务清单 §11.5.5。
 */
object SourceStructuredLoader {

    /**
     * @return 本章产物（段落 + 页面背景）；`null` 表示「这本书没有可用的原始 HTML」，
     *   调用方应降级成压平文本。
     */
    fun build(
        book: Book,
        chapter: BookChapter,
        baseTextSizePx: Float,
        baseTextColor: Int,
        defaultIndentEm: Float,
        defaultAlign: EpubParaAlign,
        layoutSource: EpubLayoutSource,
        /* P4-13：css 允许动态求值（每章不同样式）。调用方通常会**先算一次**再传进来，
         * 因为 [StructuredContentLoader] 还要拿它算缓存桶指纹 —— 不传就等于每章算两遍 JS。 */
        css: String? = null
    ): StructuredChapter? {
        val raw = BookHelp.getRawContent(book, chapter) ?: return null
        if (raw.isBlank()) return null
        return buildFromHtml(
            raw = raw,
            css = css ?: resolveCss(book, chapter),
            baseHref = chapter.url,
            baseTextSizePx = baseTextSizePx,
            baseTextColor = baseTextColor,
            defaultIndentEm = defaultIndentEm,
            defaultAlign = defaultAlign,
            layoutSource = layoutSource
        )
    }

    /**
     * 纯函数核心：`raw HTML + 书源 css → 段落`。
     *
     * 从 [build] 里分出来只为一件事：**能被单测直接喂字符串**。
     * [build] 那半边要读磁盘、查数据库，在 JVM 单测里跑不起来 ——
     * 而真正需要验证的（层叠顺序、css 追加位置、块语义）全在这个函数里。
     */
    fun buildFromHtml(
        raw: String,
        css: String?,
        baseHref: String,
        baseTextSizePx: Float,
        baseTextColor: Int,
        defaultIndentEm: Float,
        defaultAlign: EpubParaAlign,
        layoutSource: EpubLayoutSource
    ): StructuredChapter? {
        if (raw.isBlank()) return null
        /* 书源 css 里的 `url(...)` 必须先绝对化：CSS 的相对地址基准是「样式表文件」，
         * 而书源 css 没有文件 —— 它只存在于数据库里。不处理的话
         * `background:url(bg.jpg)` 会被 `ImageProvider` 当成一个不存在的相对路径，
         * 表现为「书源作者写了背景图，阅读器一片空白」。 */
        val absoluteCss = absolutizeCssUrls(css, baseHref)
        /* P4-35：`src="url,{options}"` 必须在 **jsoup 解析之前**拆成 `data-img-*`。
         *
         * 书源写的 `<img src="…,{'click':'fqTap(…,"para","25")'}">` 里带裸 `"`，
         * 按 HTML 规范属性值在第一个 `"` 就结束了 ⇒ jsoup 会把后半截当成别的属性，
         * 地址被砍成 `…,{'click':'fqTap(java,cache,source,book,chapter,`。
         * 压平路径不受影响是因为它用 `AppPattern.imgPattern` 这个**宽容正则**直接扫原文
         * （`[^"]*(?:"[^>]+\})?` 允许属性值里出现引号）。
         *
         * [ContentImgOptions.normalize] 就是对这套写法做的字符串级搬家（且已被 Web 端
         * 用了很久），复用它 → 结构化路径拿到的是干净、合规的 HTML，顺带把
         * `click`/`width` 保留在属性上。 */
        val normalizedRaw = ContentImgOptions.normalize(
            /* P4-36：先抢救**旧版本采坏的** `.rh`（选项串引号被吞、JSON 不合法）。
             * 顺序不能反：损坏形态下 `normalize` 的宽松正则匹配不到整个 `<img>`，
             * 因为属性值已经缺了收尾引号。 */
            ContentImgOptions.repairMangledFqTap(raw)
        )
        val html = if (absoluteCss.isNullOrBlank()) normalizedRaw
        else "$normalizedRaw\n<style>\n$absoluteCss\n</style>"

        /* `parseBodyFragment`：raw 本来就只是正文片段（`normalize` 取的是 `doc.body().html()`），
         * 用 `parse` 会造出 `<html><head><body>` 三层容器，builder 会给它多算一层块。 */
        val doc = runCatching { Jsoup.parseBodyFragment(html, baseHref) }.getOrNull()
            ?: return null
        // 关掉 prettyPrint：它会往 `<pre>` 和行内元素之间补换行/缩进，直接改坏正文
        doc.outputSettings().prettyPrint(false)
        val body = doc.body()
        if (body.childrenSize() == 0 && body.text().isBlank()) return null

        return runCatching {
            val computer = EpubStyleComputer(
                baseTextSizePx = baseTextSizePx,
                baseTextColor = baseTextColor,
                // 见类注释第 2 条：书源不解析任何外部样式表
                loadCss = { _, _ -> "" },
                loadParsedCss = { _, _ -> emptyList() }
            )
            val builder = EpubParagraphBuilder(
                baseTextSizePx = baseTextSizePx,
                baseTextColor = baseTextColor,
                defaultIndentEm = defaultIndentEm,
                defaultAlign = defaultAlign,
                layoutSource = layoutSource
            )
            val paragraphs = builder.build(body, computer, baseHref)
            if (paragraphs.isEmpty()) null
            else StructuredChapter(paragraphs, builder.pageBackground)
        }.getOrNull()
    }

    /**
     * 书源级样式表。空串与 null 等价。
     *
     * 取不到书源（书源被删、书是本地导入的）时返回 null，不影响正文 ——
     * 只是没有书源 css 这一层。
     */
    fun sourceCssOf(book: Book): String? = runCatching {
        val origin = book.origin
        if (origin.isNullOrBlank()) return@runCatching null
        appDb.bookSourceDao.getBookSource(origin)?.getContentRule()?.css
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /**
     * 本书**本章**生效的样式表（P4-13 动态 css）。
     *
     * ## 为什么需要动态
     *
     * 出版书里「这一章是正文、那一章是版权页/卷首/插图页」很常见，各章需要的规则
     * 完全不同；也有书源想让样式跟着书的分类/源变量走。一条静态 `css` 表达不了，
     * 而堆一份「全书通用」的大样式表又会误伤。
     *
     * ## 出参约定（书源侧）
     *
     * - 普通 CSS 文本 ⇒ 原样使用（**老行为，零改动**）；
     * - `@js:` 或 `<js>` 开头 ⇒ 当成规则求值，作用域里有 `book` / `chapter` /
     *   `java` / `cache` / `cookie`，返回 CSS 文本。
     *
     * 例：`@js: java.ajax(book.getVariable("cssUrl"))` 或者
     *     `@js: book.name.indexOf("画集")>=0 ? ".zw{text-align:center}" : ""`
     *
     * ## 三条硬约束
     *
     * 1. **求值失败一律返回 null**（= 本章没有书源 css），绝不把 `@js:` 原文当 CSS 用
     *    —— 那会变成一条非法声明，把整张样式表搞崩。
     * 2. **求值发生在读章时**，所以规则里的网络请求会直接计入翻章耗时。书源侧该
     *    自己用 `cache` 缓存（整本一致就返回同一份，别每章重拉）。
     * 3. **结果参与缓存桶指纹**（见 [cssCacheTag]）：每章不同的 css 会各自形成
     *    独立桶，不会互相污染。
     */
    fun resolveCss(book: Book, chapter: BookChapter?): String? {
        val rule = sourceCssOf(book) ?: return null
        if (!isDynamicCss(rule)) return rule
        if (chapter == null) return null
        return runCatching {
            val source = appDb.bookSourceDao.getBookSource(book.origin) ?: return@runCatching null
            val analyzeRule = AnalyzeRule(book, source)
            analyzeRule.setChapter(chapter)
            analyzeRule.getString(rule).takeIf { it.isNotBlank() }
        }.onFailure {
            AppLog.put("书源动态 css 求值失败（本章按无样式处理）\n${it.localizedMessage}", it)
        }.getOrNull()
    }

    /** `@js:` / `<js>` 开头即视为规则。注意 `@css:` 之类前缀**不**在此列，保持原样。 */
    fun isDynamicCss(css: String): Boolean {
        val text = css.trimStart()
        return text.startsWith("@js:", true) || text.startsWith("<js>", true)
    }


    /** `url(...)` / `url('...')` / `url("...")` */
    private val cssUrlRegex = Regex(
        """url\(\s*(['"]?)([^'")]+)\1\s*\)""",
        setOf(RegexOption.IGNORE_CASE)
    )

    /**
     * 把书源 css 里的 `url(...)` 绝对化（P3-0b 补强）。
     *
     * 四种情况：
     * - `data:` ⇒ 原样（内联图片，没有地址可拼）
     * - `http(s)://` ⇒ 原样
     * - `//host/path` ⇒ 补 `https:`（协议相对地址，站点里很常见）
     * - 其余 ⇒ 以章节 URL 为基准解析（`url(bg.jpg)` 相对章节页）
     *
     * 解析失败就原样返回，绝不因为一条背景图把整章 css 丢掉。
     */
    fun absolutizeCssUrls(css: String?, baseHref: String): String? {
        if (css.isNullOrBlank()) return css
        return runCatching {
            val base = java.net.URL(baseHref)
            cssUrlRegex.replace(css) { match ->
                val raw = match.groupValues[2].trim()
                val absolute = when {
                    raw.isEmpty() -> raw
                    raw.startsWith("data:", true) -> raw
                    raw.startsWith("http://", true) || raw.startsWith("https://", true) -> raw
                    raw.startsWith("//") -> "https:$raw"
                    else -> java.net.URL(base, raw).toString()
                }
                "url($absolute)"
            }
        }.getOrDefault(css)
    }

    /**
     * 书源 css 的缓存桶指纹。
     *
     * 用户改了书源 css 后，`.st` 缓存的桶名不变就会一直读到旧排版，
     * 症状是「改了没反应」。把 css 的散列拼进桶名即可，长度固定 8 位。
     */
    fun cssCacheTag(css: String?): String {
        if (css.isNullOrBlank()) return ""
        return "c" + Integer.toHexString(css.hashCode())
    }
}
