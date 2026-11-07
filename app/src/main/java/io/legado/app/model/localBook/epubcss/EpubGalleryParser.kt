package io.legado.app.model.localBook.epubcss

import org.jsoup.nodes.Element

/**
 * 图集识别（P4-11）。
 *
 * ## 真实标的（诡秘之主插图版 `OEBPS/Text/gallery.xhtml`）
 *
 * ```html
 * <div class="duokan-image-gallery gallery-pic">
 *   <div class="duokan-image-gallery-cell">
 *     <img src="../Images/00.jpg"/>
 *     <p class="duokan-image-maintitle">22全途径魔药徽章UI设计</p>
 *   </div>
 *   <div class="duokan-image-gallery-cell">
 *     <img src="../Images/01.jpg"/>
 *     <p class="duokan-image-maintitle">占卜家</p>
 *     <p class="duokan-image-subtitle">“半个象征隐秘的无瞳之眼…”</p>
 *   </div>
 *   …共 23 格
 * </div>
 * ```
 *
 * ## 判据为什么要用「整 token 相等」而不是 `contains`
 *
 * `duokan-image-gallery-cell`.contains(`duokan-image-gallery`) == **true**。
 * 用 `contains` 判容器，会把每一个 cell 也当成容器 ⇒ `of(cell)` 递归判成 1 帧的图集，
 * 整个画廊被切成 23 个单帧页（正是要修的那个现象）。所以容器判据是
 * 「class 分词后有一项**等于**容器名」。
 *
 * ## 一格一帧的兜底
 *
 * 少数书把 cell 包了一层 `<div>`，或用 `<a>` 包图片。容器判据通过后，
 * 找 cell 的顺序是：直接子元素 → 后代（再不行就退化成「容器里所有 img」）。
 * 都不满足（少于 2 张图）时返回 null —— 单张图交给普通图片段，别为了「图集」丢掉
 * 独占页/出血这些已经调好的语义。
 */
object EpubGalleryParser {

    private val CONTAINER_NAMES = setOf("duokan-image-gallery", "legado-image-gallery")

    private val CELL_MARKERS = listOf(
        "duokan-image-gallery-cell", "legado-image-gallery-cell"
    )

    private val MAINTITLE_MARKERS = listOf(
        "duokan-image-maintitle", "duokan-image-main-title", "legado-image-main-title"
    )

    private val SUBTITLE_MARKERS = listOf(
        "duokan-image-subtitle", "legado-image-subtitle"
    )

    /**
     * @return null = 不是图集 / 帧数不足 2
     *
     * 🔴 图片 `src` 用 [EpubPath.resolveIfRelative] **幂等**解析。
     *
     * 原注释「`EpubFile.getBody` 已经把 `<img src>` 绝对化过，再 resolve 会得到
     * 双前缀」其实是**对的** —— `getBody` 压平/结构化共用，无条件对每个 img 做
     * `URI(res.href).resolve(src)`。P4-31b 误判它只作用于压平路径，改成无条件
     * resolve，反而把已绝对的路径拼出 `OEBPS/Text/OEBPS/Images/...`。
     *
     * 这里保留 `baseHref` 参数只是为了让「仍是相对形态的 src」（例如 `<image>`
     * 的 `xlink:href`）也能被正确解析；已绝对的 `attr("src")` 原样放行。
     */
    fun of(element: Element, baseHref: String): EpubGallery? {
        if (!isContainer(element)) return null
        val cells = cellsOf(element)
        if (cells.size < 2) return null
        val frames = cells.mapNotNull { cell -> frameOf(cell, baseHref) }
        if (frames.size < 2) return null
        return EpubGallery(frames)
    }

    /**
     * 从对账克隆里摘掉整个图集。
     *
     * 结构化侧把图集收成一个**文本为空**的段落（图题/图注都搬进了
     * [EpubGalleryFrame]），而压平侧会把 23 个图题当正文拼进去 ⇒ 守恒对账会报
     * 「结构化丢字」，可这两段文字根本没丢、只是换了载体。摘掉才是苹果对苹果。
     */
    fun strip(root: Element) {
        root.select("div").forEach { element ->
            if (isContainer(element)) element.remove()
        }
    }

    /** 容器判据：class 分词后有一项**等于**容器名（见类注释，不能用 contains） */
    fun isContainer(element: Element): Boolean {
        val names = element.classNames()
        return names.any { it.lowercase() in CONTAINER_NAMES }
    }

    /** 容器里有哪些 cell；找不到就退化到「容器内所有 `<img>` 的父元素」 */
    private fun cellsOf(container: Element): List<Element> {
        val direct = container.children().filter { isCell(it) }
        if (direct.isNotEmpty()) return direct
        val nested = container.select("div, li, td").filter { isCell(it) && it !== container }
        if (nested.isNotEmpty()) return nested
        return container.select("img, image").mapNotNull { it.parent() }.distinct()
    }

    private fun isCell(element: Element): Boolean {
        val names = element.classNames().map { it.lowercase() }
        return names.any { name -> CELL_MARKERS.any { name.contains(it) } }
    }

    private fun frameOf(cell: Element, baseHref: String): EpubGalleryFrame? {
        val image = cell.selectFirst("img") ?: cell.selectFirst("image") ?: return null
        val src = image.attr("src").trim()
            .ifEmpty { image.attr("xlink:href").trim() }
            .ifEmpty { image.attr("href").trim() }
        if (src.isEmpty()) return null
        return EpubGalleryFrame(
            src = EpubPath.resolveIfRelative(baseHref, src),
            title = textByMarkers(cell, MAINTITLE_MARKERS),
            subtitle = textByMarkers(cell, SUBTITLE_MARKERS)
        )
    }

    private fun textByMarkers(cell: Element, markers: List<String>): String? {
        val hit = cell.children().firstOrNull { child ->
            val names = child.classNames().map { it.lowercase() }
            names.any { name -> markers.any { name.contains(it) } }
        } ?: return null
        return hit.text().trim().ifEmpty { null }
    }
}
