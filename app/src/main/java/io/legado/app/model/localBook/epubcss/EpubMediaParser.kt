package io.legado.app.model.localBook.epubcss

import org.jsoup.nodes.Element
import java.net.URLDecoder

/**
 * 音视频块识别（P4-11）。
 *
 * ## 三种真实写法
 *
 * ```html
 * <!-- ① 标准 EPUB3 -->
 * <audio src="../Media/bgm.mp3" title="背景音乐"/>
 * <video src="../Media/clip.mp4" poster="../Images/poster.jpg" title="演示"/>
 * <!-- ② 带 <source> 子元素（多格式回退） -->
 * <video poster="../Images/p1.jpg"><source src="../Media/a.mp4" type="video/mp4"/></video>
 * <!-- ③ 多看私有：一行小喇叭 -->
 * <div class="duokan-audio"><a href="../Media/note1.mp3">▶ 点击播放</a></div>
 * ```
 *
 * ## 为什么必须专门识别
 *
 * 压平路径（`HtmlFormatter.formatKeepImg`）与结构化 walk 都只认文本与 `img`：
 * `<audio>` 落到「未知标签 ⇒ 递归子节点」，子节点只有 `<source>`（无正文）⇒
 * 整段产出**零内容**。用户看到的是「这一页下半部分是空白」，而书上明明有个播放控件。
 * 真机没法靠 CSS 补救 —— 控件是阅读器画的原生视图，不是文字。
 *
 * ## 与 `duokan-audio` 的关系
 *
 * 多看的「行内小喇叭」在正文里是 `<a class="duokan-audio" href="…mp3">`，视觉上是
 * 一个图标；这里统一收成**块**（居中一行），比行内图标更容易点中，也便于显示标题。
 */
object EpubMediaParser {

    private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "ogg", "oga", "wav", "flac", "opus")

    private val VIDEO_EXT = setOf("mp4", "m4v", "webm", "mov", "3gp", "mkv", "ogv")

    /** 多看系 的音频类名（走 class 而不是标签） */
    private val AUDIO_CLASS_MARKERS = listOf(
        "duokan-audio", "legado-audio", "duokan-media-audio"
    )

    /**
     * @param baseHref 本章所在资源的 zip 内路径（`OEBPS/Text/ch1.xhtml`），
     *   相对 href 由它解析成 zip 内绝对路径 —— 媒体 src **不会**像 `<img>` 那样
     *   被 `getBody` 提前绝对化（那里只处理 img），所以必须在这里做。
     * @return null = 不是音视频块
     */
    fun of(element: Element, baseHref: String): EpubMedia? {
        val tag = element.normalName()
        if (tag in NON_CONTENT_TAGS) return null
        val rawSrc: String
        val kind: EpubMedia.Kind
        when (tag) {
            "audio", "video" -> {
                rawSrc = mediaSrcOf(element) ?: return null
                kind = if (tag == "video") EpubMedia.Kind.VIDEO else EpubMedia.Kind.AUDIO
            }

            else -> {
                /* `duokan-audio`：类名在 a/div/p/span 上都出现过。 */
                if (!hasAudioClass(element)) return null
                rawSrc = mediaSrcOf(element) ?: return null
                kind = if (extensionOf(rawSrc) in VIDEO_EXT) {
                    EpubMedia.Kind.VIDEO
                } else {
                    EpubMedia.Kind.AUDIO
                }
            }
        }
        val src = resolve(baseHref, rawSrc)
        if (src.isEmpty()) return null
        val poster = if (kind == EpubMedia.Kind.VIDEO) {
            element.attr("poster").trim().takeIf { it.isNotEmpty() }?.let { resolve(baseHref, it) }
        } else {
            null
        }
        return EpubMedia(
            kind = kind,
            src = src,
            poster = poster,
            label = labelOf(element, kind, src)
        )
    }

    /**
     * 从对账克隆里摘掉音视频。
     *
     * 与 [EpubGalleryParser.strip] 同理：结构化侧把播放块收成一个**文本为空**的段落
     * （`<a class="duokan-audio">▶ 点击播放</a>` 的链接文字搬进了
     * [EpubMedia.label]），压平侧却会把「▶ 点击播放」当正文拼进去 ⇒ 守恒对账误报丢字。
     */
    fun strip(root: Element) {
        root.select("audio, video").remove()
        root.select("a, div, p, span").forEach { element ->
            if (hasAudioClass(element)) element.remove()
        }
    }

    private val NON_CONTENT_TAGS = setOf("script", "style", "head", "title", "html")

    /**
     * 取媒体地址：自身 `src` → `source[src]` → 内部链接的 `href`。
     *
     * 🔴 只取**直接子元素**里的 `source`：嵌套的 `<audio>`（极少见）由它自己那层
     * walk 处理，这里抢过来会把两个播放块合成一个。
     */
    private fun mediaSrcOf(element: Element): String? {
        element.attr("src").trim().takeIf { it.isNotEmpty() }?.let { return it }
        element.children().firstOrNull { it.normalName() == "source" }?.let { source ->
            source.attr("src").trim().takeIf { it.isNotEmpty() }?.let { return it }
        }
        element.children().firstOrNull { it.normalName() == "a" }?.let { anchor ->
            anchor.attr("href").trim().takeIf { it.isNotEmpty() }?.let { return it }
        }
        element.attr("href").trim().takeIf { it.isNotEmpty() }?.let { return it }
        /* 「div.duokan-audio 里套 a，a 里再套 img」这种写法：链接在 a 上，且 a 可能
         * 是孙子辈 —— 用后代选择器兜一次，但仍要求像媒体文件（见 [looksLikeMedia]）。 */
        return element.selectFirst("a[href]")?.attr("href")?.trim()
            ?.takeIf { it.isNotEmpty() && looksLikeMedia(it) }
    }

    private fun hasAudioClass(element: Element): Boolean {
        val names = element.classNames().map { it.lowercase() }
        return names.any { name -> AUDIO_CLASS_MARKERS.any { name.contains(it) } }
    }

    private fun looksLikeMedia(href: String): Boolean {
        val ext = extensionOf(href)
        return ext in AUDIO_EXT || ext in VIDEO_EXT
    }

    private fun extensionOf(href: String): String =
        href.substringBefore('#').substringAfterLast('.', "").lowercase()

    /**
     * `title` 属性 → 链接/自身文字 → 文件名。
     *
     * 文字要过滤掉「▶」「♪」这类符号：多看模板的链接文字常常只有一个播放三角，
     * 直接当标题会显示成「▶」这种毫无信息量的一行。
     */
    private fun labelOf(element: Element, kind: EpubMedia.Kind, src: String): String {
        element.attr("title").trim().takeIf { it.isNotEmpty() }?.let { return it }
        val text = element.text().trim()
        if (text.length > 1 && text.any { it.isLetterOrDigit() }) return text
        val name = src.substringBefore('#').substringAfterLast('/')
        return name.ifEmpty { if (kind == EpubMedia.Kind.VIDEO) "视频" else "音频" }
    }

    /** 相对 href → zip 内绝对路径（顺带解 `%20` 这类转义，与图片同一口径） */
    private fun resolve(baseHref: String, href: String): String {
        val clean = href.trim()
        if (clean.isEmpty()) return ""
        if (clean.startsWith("http://", true) || clean.startsWith("https://", true)) return clean
        val resolved = EpubPath.resolve(baseHref, clean)
        return runCatching { URLDecoder.decode(resolved, "UTF-8") }.getOrDefault(resolved)
    }
}
