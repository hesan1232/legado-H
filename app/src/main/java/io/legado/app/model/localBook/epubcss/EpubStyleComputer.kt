package io.legado.app.model.localBook.epubcss

import org.jsoup.nodes.Element
import java.util.IdentityHashMap
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 计算样式解析器：把「命中该元素的规则 + 父级计算样式 + inline style」合成一份 [EpubComputedStyle]。
 *
 * 来源：移植自 legado-Archive-main `epubcore/style/EpubStyleComputer.kt`（569 行），上游 GPL-3.0。
 *
 * 优先级（与 CSS 规范一致，靠 [EpubStyleValue.hasHigherPriorityThan] 四段比较实现）：
 * ```
 * inline !important  >  rule !important  >  inline  >  rule  >  标签默认  >  继承
 * ```
 *
 * 两个使用前提（P2 施工注意）：
 * 1. **必须按文档顺序自顶向下调用 [compute]**：继承靠传入 `parent` 实现，跳级会让
 *    `font-size:1.2em` 这类相对单位算错。
 * 2. [baseTextSizePx] 是 `em`/`rem` 的唯一锚点。正文 `font-size` 100% 的书里，
 *    所有 px 值都由它折算 —— 所以**换字号必须整章重算**，不能复用缓存。
 *
 * 🔴 相对原版唯一的机制改动是去掉了 `android.graphics.Color` 依赖（见 [EpubColor]）。
 */
class EpubStyleComputer(
    private val baseTextSizePx: Float,
    private val baseTextColor: Int,
    private val loadCss: (baseHref: String, href: String) -> String,
    private val resolveHref: (baseHref: String, href: String) -> String = EpubPath::resolve,
    /**
     * 样式表的**解析结果**来源（可选）。给定时优先用它，`loadCss` 只在缺省时兜底。
     *
     * 存在的理由：`EpubCss.parseRules` 每章都要重跑一遍正则与括号扫描，
     * 而同一本书的 `style.css` 是恒定不变的 —— 按 (书, 路径) 缓存解析结果能直接省掉这部分。
     * 缓存策略归调用方（进程内外、生命周期都由它知道），本层只负责「有就用」。
     */
    private val loadParsedCss: ((baseHref: String, href: String) -> List<EpubCss.Rule>)? = null
) {

    /** 取一本样式表的规则：优先走调用方的解析缓存，其次现解析 */
    private fun parsedCssOf(baseHref: String, href: String): List<EpubCss.Rule> =
        loadParsedCss?.invoke(baseHref, href) ?: EpubCss.parseRules(loadCss(baseHref, href))
    /**
     * 收集整章可见的规则：`<head>` 里的 `<style>`/`<link>` + 文档体内联的 `<style>`。
     *
     * 顺序即层叠顺序（`rule.order` 被就地重排为全局序号），所以后面的样式表压前面的，
     * 与浏览器一致。`loadCss` 由调用方提供（EPUB 的资源读取归 EpubFile 管，本层不碰 zip）。
     *
     * 🔴 **多看合成规则排在最前**（P2-7）：同特异度时作者规则必须赢
     * （书里写 `.duokan-image-subtitle{font-size:14px}` 就该用 14px），
     * 而 `p{text-indent:2em}` 这类**低特异度**标签规则会被合成规则的 `text-indent:0` 压过 ——
     * 这正是「图注要居中不缩进」需要的顺序。规则本身见 [EpubDuokanCompat]。
     */
    fun collectRules(root: Element, baseHref: String): List<EpubCss.Rule> {
        val rules = arrayListOf<EpubCss.Rule>()
        rules += EpubDuokanCompat.rules()
        root.ownerDocument()?.head()?.select("style")?.forEach { style ->
            rules += EpubCss.parseRules(style.data().ifBlank { style.html() })
        }
        root.ownerDocument()?.head()?.select("link[href][rel~=stylesheet]")?.forEach { link ->
            link.attr("href").trim().takeIf { it.isNotBlank() }?.let { href ->
                rules += parsedCssOf(baseHref, href)
            }
        }
        root.select("style").forEach { style ->
            rules += EpubCss.parseRules(style.data().ifBlank { style.html() })
        }
        root.select("link[href][rel~=stylesheet]").forEach { link ->
            link.attr("href").trim().takeIf { it.isNotBlank() }?.let { href ->
                rules += parsedCssOf(baseHref, href)
            }
        }
        return rules.mapIndexed { index, rule -> rule.copy(order = index) }
    }

    /**
     * 收集本章可用的 `@font-face`（P4-7）：`族名（归一） → 字体文件在 zip 内的绝对路径`。
     *
     * 只取 `url(...)`：`local(...)` 是系统字体名，`Typeface` 无法按名字取（除非系统真装了
     * 那款字体），`src: local("宋体")` 这种写法在 Android 上本来就该回退默认字体。
     *
     * 同一个族名声明多次时**先出现的赢** —— 与 CSS 一致（一个 @font-face 规则集里
     * family 唯一，不同文件重复声明同一 family 时，浏览器也是后面覆盖前面；
     * 这里取先出现的因为我们按 `head` → `body` 顺序扫，前面的通常是主样式表）。
     */
    fun collectFontFaces(root: Element, baseHref: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        fun eat(css: String) {
            runCatching {
                EpubCss.parseFontFaces(css).forEach { face ->
                    val url = face.urls.firstOrNull() ?: return@forEach
                    result.putIfAbsent(face.family, resolveHref(baseHref, url))
                }
            }
        }
        val doc = root.ownerDocument()
        doc?.head()?.select("style")?.forEach { eat(it.data().ifBlank { it.html() }) }
        doc?.head()?.select("link[href][rel~=stylesheet]")?.forEach { link ->
            link.attr("href").trim().takeIf { it.isNotBlank() }?.let { eat(loadCss(baseHref, it)) }
        }
        root.select("style").forEach { eat(it.data().ifBlank { it.html() }) }
        root.select("link[href][rel~=stylesheet]").forEach { link ->
            link.attr("href").trim().takeIf { it.isNotBlank() }?.let { eat(loadCss(baseHref, it)) }
        }
        return result
    }

    /**
     * 一次性算出「元素 → 命中规则」表。
     *
     * 复杂度是 `O(规则数 × 文档节点数)`，比逐元素 match 快得多（一章 300 规则 × 2000 节点 = 60 万次
     * jsoup 选择器调用，实测仍在几十毫秒级）。`runCatching` 兜住 jsoup 不认识的选择器 ——
     * 一条坏规则只失效自己，不能让整章没样式。
     */
    fun matchRules(
        root: Element,
        rules: List<EpubCss.Rule>
    ): IdentityHashMap<Element, MutableList<EpubCss.Rule>> {
        val matched = IdentityHashMap<Element, MutableList<EpubCss.Rule>>()
        rules.forEach { rule ->
            /* 🔴 `::first-letter` / `::first-line` 规则的选择器已被剥成宿主选择器
             * （`p::first-letter` → `p`），进普通匹配会把「首字 3em」套到整段上
             * （首行同理：会把「首行小字号」套到整段）。二者都由 builder 单独消费。 */
            if (rule.firstLetter || rule.firstLine) return@forEach
            runCatching {
                if (root.`is`(rule.selector)) matched.getOrPut(root) { arrayListOf() }.add(rule)
                root.select(rule.selector).forEach { element ->
                    matched.getOrPut(element) { arrayListOf() }.add(rule)
                }
            }
        }
        return matched
    }

    fun compute(
        element: Element,
        parent: EpubComputedStyle,
        rules: List<EpubCss.Rule>,
        baseHref: String
    ): EpubComputedStyle {
        val merged = linkedMapOf<String, EpubStyleValue>()
        // ① 继承：只有可继承属性从父级带下来，其余一律回到初始值（CSS 语义）
        parent.rawDeclarations
            .filterKeys { it in inheritableProperties }
            .forEach { (name, value) ->
                merged[name] = if (name == "font-size") {
                    inheritFontSize(value, parent)
                } else {
                    value.copy(sourceRank = -1, specificity = 0, ruleOrder = -1, declarationOrder = -1)
                }
            }
        // ② 标签默认样式（b 加粗、h1 放大、li 列表项……）
        element.tagDefaultDeclarations().forEach { declaration ->
            putDeclaration(merged, declaration, sourceRank = -1, specificity = 0, ruleOrder = -1)
        }
        // ③ 命中该元素的规则（order 决定同特异度谁胜）
        rules.forEach { rule ->
            rule.declarations.forEach { declaration ->
                putDeclaration(merged, declaration, sourceRank = 0, specificity = rule.specificity, ruleOrder = rule.order)
            }
        }
        // ④ inline style
        EpubCss.parseDeclarations(element.attr("style")).forEach { declaration ->
            putDeclaration(merged, declaration, sourceRank = 1, specificity = 1000, ruleOrder = Int.MAX_VALUE)
        }
        val resolved = merged.mapValues { (_, value) ->
            if (value.value.contains("url(", ignoreCase = true)) {
                value.copy(value = value.value.rewriteCssUrls { href -> resolveHref(baseHref, href) })
            } else {
                value
            }
        }
        return resolved.toComputedStyle(parent)
    }

    /**
     * 继承 `font-size` 时把**相对值折成父级已解析的 px**（P4-23b）。
     *
     * 🔴 为什么必须折：`rawDeclarations` 里存的是**原始文本**（`2em` / `120%`），
     * [toComputedStyle] 解析 `em` 时又要乘一次 `parent.fontSizePx`。若把父级的
     * `font-size:1.2em` 原样继承下来，子元素就是 `1.2 × 父级已放大的字号` ——
     * **指数级放大**。真机取证（《诡秘之主》制作说明页）：
     * - `<p class="book-author"><span style="font-size:1.2em">爱潜水的乌贼</span> 著</p>`
     *   作者名排成 `1.44em`，比多看大一整圈；
     * - `<sup><a><img note.png></a></sup>` 的脚注徽标成了 `0.75² = 0.5625em`，
     *   直径只剩半个字，看起来像一个小黑点；
     * - 任何 `div{font-size:1.4em}` 里再套一层带 em 字号的元素，字号都会翻倍。
     *
     * 继承的语义本来就是「父亲算完的那一个值」，所以只在这里写 px；
     * 子元素自己声明了 `font-size` 时，②③④ 会覆盖掉这条（优先级更高），
     * 那一次相对解析对着的仍是父级已解析的字号，只乘一次。
     */
    private fun inheritFontSize(value: EpubStyleValue, parent: EpubComputedStyle): EpubStyleValue {
        val parentSize = parent.fontSizePx
        val inherited = value.copy(
            sourceRank = -1, specificity = 0, ruleOrder = -1, declarationOrder = -1
        )
        if (parentSize == null || parentSize <= 0f) return inherited
        /* 🔴 P4-28：**不能**写回 `"${parentSize}px"` —— `px` 现在要按 `baseTextSizePx / 16`
         * 缩放，写回再解析会被放缩两次（`body{font-size:24px}` 在 base=20 时
         * 24 → 30 → 37.5）。`rem` 的系数就是 `baseTextSizePx`，用它等于「原样传递
         * 已解析的 px」，且天然不参与 px 缩放。 */
        return if (baseTextSizePx > 0f) {
            inherited.copy(value = "${parentSize / baseTextSizePx}rem")
        } else {
            inherited.copy(value = "${parentSize}px")
        }
    }

    private fun putDeclaration(
        merged: LinkedHashMap<String, EpubStyleValue>,
        declaration: EpubCss.Declaration,
        sourceRank: Int,
        specificity: Int,
        ruleOrder: Int
    ) {
        val value = EpubStyleValue(
            value = declaration.value,
            important = declaration.important,
            sourceRank = sourceRank + if (declaration.important) 2 else 0,
            specificity = specificity,
            ruleOrder = ruleOrder,
            declarationOrder = declaration.order
        )
        val current = merged[declaration.name]
        if (current == null || value.hasHigherPriorityThan(current)) {
            merged[declaration.name] = value
        }
    }

    private fun Map<String, EpubStyleValue>.toComputedStyle(parent: EpubComputedStyle): EpubComputedStyle {
        fun raw(name: String): String? = this[name]?.value
        val fontSize = raw("font-size").toFontSizePx(parent.fontSizePx ?: baseTextSizePx)
            ?: parent.fontSizePx
            ?: baseTextSizePx
        val lineHeight = raw("line-height").toLineHeightPx(fontSize)
            ?: parent.lineHeightPx
        return EpubComputedStyle(
            rawDeclarations = this,
            display = raw("display").toDisplay(),
            position = raw("position").toPosition(),
            /* float 不继承（CSS 规定），缺省 None —— 千万别写成 `?: parent.floatValue`，
             * 那会让容器上的 `float:left` 传染给整棵子树，整段正文缩成半边。 */
            floatValue = raw("float").toFloatSide(),
            width = raw("width").toSizeValue(fontSize),
            height = raw("height").toSizeValue(fontSize),
            minWidth = raw("min-width").toSizeValue(fontSize),
            maxWidth = raw("max-width").toSizeValue(fontSize),
            minHeight = raw("min-height").toSizeValue(fontSize),
            maxHeight = raw("max-height").toSizeValue(fontSize),
            margin = edgeValue("margin", fontSize),
            padding = edgeValue("padding", fontSize),
            /* P4-20：百分比部分单独存比例（见 [EpubComputedStyle.marginRatio]）。
             * `edgeValue` 遇到 `%` 直接返回 0，两处不重复。 */
            marginRatio = edgeRatio("margin"),
            paddingRatio = edgeRatio("padding"),
            border = borderValue(fontSize),
            borderRadius = borderRadiusValue(fontSize),
            fontFamily = raw("font-family")?.cleanFontFamily() ?: parent.fontFamily,
            fontSizePx = fontSize,
            fontWeight = raw("font-weight").toFontWeight() ?: parent.fontWeight,
            italic = raw("font-style")?.contains("italic", true) == true || parent.italic,
            underline = raw("text-decoration-line")?.contains("underline", true) == true ||
                raw("text-decoration")?.contains("underline", true) == true ||
                parent.underline,
            lineHeightPx = lineHeight,
            color = raw("color").toColorInt() ?: parent.color ?: baseTextColor,
            /* 🔴 `background-color` **不继承**（CSS 规范如此），这里不能写 `?: parent.…`。
             *
             * P4-7 之前它是继承的，后果被 P4-1 的盒子层放大了：`body.volume-bg{#030706}`
             * 会把深色底传给**每一个**段落，`EpubBox.of` 于是给每段都造一个可见盒子，
             * 整章变成一片黑块上的黑字。以前没人发现，是因为盒子层刚接上时大家只看
             * 「有没有底色」，没看「色从哪来」。 */
            backgroundColor = raw("background-color").toColorInt(),
            background = backgroundValue(parent),
            opacity = raw("opacity").toOpacity() ?: parent.opacity,
            letterSpacingPx = raw("letter-spacing").toSpacingPx(fontSize) ?: parent.letterSpacingPx,
            wordSpacingPx = raw("word-spacing").toSpacingPx(fontSize) ?: parent.wordSpacingPx,
            // P4-14：文字阴影（CSS 里这条是继承属性，所以走 parent 兜底）
            textShadow = raw("text-shadow").toTextShadow(fontSize) ?: parent.textShadow,
            textTransform = raw("text-transform").toTextTransform() ?: parent.textTransform,
            verticalAlign = raw("vertical-align").toVerticalAlign() ?: parent.verticalAlign,
            textAlign = raw("text-align").toTextAlign() ?: parent.textAlign,
            // text-indent 不继承：缺省即 0
            textIndentPx = raw("text-indent").toLengthPx(fontSize, fontSize) ?: 0f,
            whiteSpace = raw("white-space").toWhiteSpace() ?: parent.whiteSpace,
            listStyle = listStyleValue(parent),
            pageBreakBefore = raw("page-break-before").toBreak(),
            pageBreakAfter = raw("page-break-after").toBreak(),
            pageBreakInside = raw("page-break-inside").toBreakInside()
        ).sanitize()
    }

    /**
     * EPUB 不支持流外定位：`position:absolute/fixed` 一律降级为 `static`
     * （否则「按 CSS 该飘到页面左上角」的元素会在分页流里被当成独立块）。
     * `display:flex` 不做布局，但**保留枚举值**，让 P2-2 知道这里有个它不支持的东西。
     */
    private fun EpubComputedStyle.sanitize(): EpubComputedStyle {
        return copy(
            position = when (position) {
                EpubPosition.Fixed, EpubPosition.Absolute -> EpubPosition.Static
                else -> position
            }
        )
    }

    /**
     * 四边长度（px）。`%` **不在这里折算**，返回 0 —— 交给 [edgeRatio]。
     *
     * 为什么不在这一层按字号折：CSS 的百分比 `margin`/`padding` 相对的是
     * **包含块宽度**，四个方向都按宽度算（上下也是）。按字号折出来的数在
     * 「窄版心 + 大字号」和「宽版心 + 小字号」下偏离真值好几倍，
     * 《诡秘之主》制作说明卡片的 `margin:0 50% 0 0` 本该只占左半页，按字号折是 22px。
     */
    private fun Map<String, EpubStyleValue>.edgeValue(prefix: String, fontSizePx: Float): EpubEdgeValue {
        fun side(name: String): Float {
            val raw = this["$prefix-$name"]?.value?.trim() ?: return 0f
            if (raw.endsWith("%")) return 0f
            return raw.toLengthPx(fontSizePx, fontSizePx) ?: 0f
        }
        return EpubEdgeValue(
            leftPx = side("left"),
            topPx = side("top"),
            rightPx = side("right"),
            bottomPx = side("bottom")
        )
    }

    /** 四边百分比（0.5 = `50%`）。非百分比的边记 0。 */
    private fun Map<String, EpubStyleValue>.edgeRatio(prefix: String): EpubEdgeRatio {
        fun side(name: String): Float {
            val raw = this["$prefix-$name"]?.value?.trim() ?: return 0f
            if (!raw.endsWith("%")) return 0f
            return raw.dropLast(1).toFloatOrNull()?.div(100f) ?: 0f
        }
        return EpubEdgeRatio(
            left = side("left"),
            top = side("top"),
            right = side("right"),
            bottom = side("bottom")
        )
    }

    /**
     * 边框：统一值 + 四边覆盖（P4-10）+ **style 关掉的那一侧宽度为 0**（P4-54）。
     *
     * `border-left-width` 这类 key 由 [io.legado.app.model.localBook.epubcss.EpubCss]
     * 的简写展开产生 —— `border-left: 2px solid gray` 会拆成 width/style/color 三份，
     * 这里只读宽度与颜色（style 的虚线/点线形态不进 box 模型，绘制层统一画实线）。
     *
     * 🔴 **单边必须单独下限为 0**：CSS 的 `border-left:none`（或只写 `border-left-width:0`）
     * 在有统一 `border` 时表示「这一侧不画」。如果判断写成 `leftPx > 0f || width > 0f`
     * 就会把作者的取消意图盖掉。
     *
     * 🔴 **P4-54：style 才是「画不画」的开关，宽度只决定画多粗。**
     * CSS 的 `border-width` 与 `border-style` 是两个独立属性，`style` 的计算值是
     * `none` 时该侧宽度**算作 0**。制书模板里的分隔线正是这么写的：
     *
     * ```css
     * .fg { border-width: 1px; border-top-style: solid; }   /* 只有上边有线 */
     * ```
     *
     * 老实现只读宽度 ⇒ 四边都拿到统一值 1px，空段被画成一个**空心矩形**
     * （真机症状：「多了两个白框」）。显式写 `none/hidden` 或「有 style 声明但这一侧
     * 没写」（CSS 初始值就是 `none`）都归零，并**显式落成 `EpubBorderSide(0f)`** ——
     * 返回 null 会回退到统一宽度，等于没关掉。
     *
     * 🔴 兼容口径：全书**一个 style 都没写**时按老行为（有宽度就画）。
     * `border-width:1px` 不写 style 在浏览器里什么都不画，但这么写的作者本意
     * 基本都是要一条线（P2 起就按这个口径渲染），收紧会让一批线凭空消失。
     */
    private fun Map<String, EpubStyleValue>.borderValue(fontSizePx: Float): EpubBorderValue {
        fun widthOf(vararg names: String): Float? =
            names.firstNotNullOfOrNull { this[it]?.value.toLengthPx(fontSizePx, fontSizePx) }
        fun colorOf(vararg names: String): Int? =
            names.firstNotNullOfOrNull { this[it]?.value.toColorInt() }
        fun styleOf(name: String): String? = this[name]?.value
            ?.trim()?.lowercase()?.substringBefore(' ')?.takeIf { it.isNotEmpty() }

        val width = widthOf("border-width", "border-top-width") ?: 0f
        val color = colorOf("border-color", "border-top-color")

        val sides = listOf("top", "right", "bottom", "left")
        val unifiedStyle = styleOf("border-style")
        val anyStyleDeclared = unifiedStyle != null ||
            sides.any { styleOf("border-$it-style") != null }
        fun suppressed(name: String): Boolean {
            if (!anyStyleDeclared) return false
            val style = styleOf("border-$name-style") ?: unifiedStyle ?: return true
            return style == "none" || style == "hidden"
        }
        fun side(px: String, cx: String, name: String): EpubBorderSide? {
            val w = this[px]?.value.toLengthPx(fontSizePx, fontSizePx)
            val c = this[cx]?.value.toColorInt()
            if (suppressed(name)) return EpubBorderSide(0f, c)
            return if (w == null && c == null) null else EpubBorderSide(w ?: 0f, c)
        }
        return EpubBorderValue(
            color = color,
            widthPx = width,
            left = side("border-left-width", "border-left-color", "left"),
            top = side("border-top-width", "border-top-color", "top"),
            right = side("border-right-width", "border-right-color", "right"),
            bottom = side("border-bottom-width", "border-bottom-color", "bottom")
        )
    }

    private fun Map<String, EpubStyleValue>.borderRadiusValue(fontSizePx: Float): EpubBorderRadius {
        fun radius(name: String): Float = this[name]?.value
            ?.substringBefore('/')
            .toLengthPx(fontSizePx, fontSizePx)
            ?.coerceAtLeast(0f)
            ?: 0f
        return EpubBorderRadius(
            topLeftPx = radius("border-top-left-radius"),
            topRightPx = radius("border-top-right-radius"),
            bottomRightPx = radius("border-bottom-right-radius"),
            bottomLeftPx = radius("border-bottom-left-radius")
        )
    }

    private fun Map<String, EpubStyleValue>.backgroundValue(parent: EpubComputedStyle): EpubBackground {
        val image = this["background-image"]?.value.extractBackgroundUrl()
        return EpubBackground(
            imageHref = image,
            repeat = this["background-repeat"]?.value.toBackgroundRepeat() ?: EpubBackgroundRepeat.Repeat,
            size = this["background-size"]?.value.toBackgroundSize() ?: EpubBackgroundSize.Auto,
            position = this["background-position"]?.value.toBackgroundPosition() ?: EpubBackgroundPosition.Center
        )
    }

    private fun Map<String, EpubStyleValue>.listStyleValue(parent: EpubComputedStyle): EpubListStyle {
        return EpubListStyle(
            type = this["list-style-type"]?.value.toListStyleType() ?: parent.listStyle.type,
            position = this["list-style-position"]?.value.toListStylePosition() ?: parent.listStyle.position
        )
    }

    /**
     * 标签默认样式（浏览器 UA 样式表的极小子集）。
     *
     * 只留**会影响正文观感**的几条：`b/strong/i/em` 强调、`a` 下划线、`h1~h6` 字号与加粗、
     * `li` 列表项、`ul/ol` 列表符号。不写 `p{margin:1em 0}` 之类的块间距 ——
     * EPUB 的段距由阅读器设置决定，这里给了反而与用户设置打架。
     */
    private fun Element.tagDefaultDeclarations(): List<EpubCss.Declaration> {
        val declarations = arrayListOf<EpubCss.Declaration>()
        fun add(name: String, value: String) {
            declarations += EpubCss.Declaration(name, value, important = false, order = declarations.size)
        }
        when (normalName()) {
            "b", "strong" -> add("font-weight", "bold")
            "i", "em", "cite" -> add("font-style", "italic")
            "u", "a" -> add("text-decoration", "underline")
            /* P4-12：`<sup>` / `<sub>` 的浏览器默认行为 = 缩字号 + 基线偏移。
             * 真书里脚注标记几乎都是 `<sup><a href="#fn1">[1]</a></sup>`，
             * 少了这两条会排成「正文大小、压在字腰上」的一坨。
             * 作者写了 `sup{font-size:.8em}` 就按作者的（author 规则优先于本表）。 */
            "sup" -> {
                add("vertical-align", "super")
                add("font-size", "0.75em")
            }
            "sub" -> {
                add("vertical-align", "sub")
                add("font-size", "0.75em")
            }
            "center" -> add("text-align", "center")
            "h1" -> {
                add("font-size", "2em")
                add("font-weight", "bold")
            }
            "h2" -> {
                add("font-size", "1.5em")
                add("font-weight", "bold")
            }
            "h3" -> {
                add("font-size", "1.17em")
                add("font-weight", "bold")
            }
            "h4", "h5", "h6", "th" -> add("font-weight", "bold")
            "li" -> add("display", "list-item")
            "ul" -> add("list-style-type", "disc")
            "ol" -> add("list-style-type", "decimal")
        }
        // UA 默认 display（见 [inlineTags] 的长注释）：必须放在 when 之后，
        // 让 `li -> list-item` 之类的显式分支优先；作者规则仍能整体覆盖。
        if (normalName() in inlineTags) {
            add("display", "inline")
        }
        attr("align").trim().lowercase(Locale.ROOT).toTextAlign()?.let {
            add("text-align", it.name.lowercase(Locale.ROOT))
        }
        return declarations
    }

    private fun String?.toDisplay(): EpubDisplay {
        return when (this?.trim()?.lowercase(Locale.ROOT)) {
            "none" -> EpubDisplay.None
            "inline" -> EpubDisplay.Inline
            "inline-block" -> EpubDisplay.InlineBlock
            "flex", "inline-flex" -> EpubDisplay.Flex
            "table" -> EpubDisplay.Table
            "table-row" -> EpubDisplay.TableRow
            "table-cell" -> EpubDisplay.TableCell
            "list-item" -> EpubDisplay.ListItem
            "grid", "inline-grid" -> EpubDisplay.Block
            else -> EpubDisplay.Block
        }
    }

    private fun String?.toPosition(): EpubPosition {
        return when (this?.trim()?.lowercase(Locale.ROOT)) {
            "relative" -> EpubPosition.Relative
            "absolute" -> EpubPosition.Absolute
            "fixed" -> EpubPosition.Fixed
            else -> EpubPosition.Static
        }
    }

    /**
     * `float` 值解析（P4-3）。
     *
     * 只认 `left` / `right`：`none` 与非法值都回 [EpubFloatSide.None]。
     * `inline-start` / `inline-end` 是 CSS Logical 写法，EPUB 里极少见，
     * 但多看模板偶有导出 —— 按横排 LTR 语义映射成 left/right，成本为零。
     */
    private fun String?.toFloatSide(): EpubFloatSide {
        return when (this?.trim()?.lowercase(Locale.ROOT)) {
            "left", "inline-start", "start" -> EpubFloatSide.Left
            "right", "inline-end", "end" -> EpubFloatSide.Right
            else -> EpubFloatSide.None
        }
    }

    private fun String?.toTextAlign(): EpubTextAlign? {
        return when (this?.trim()?.lowercase(Locale.ROOT)) {
            "center", "middle", "-webkit-center" -> EpubTextAlign.Center
            "right", "end" -> EpubTextAlign.End
            "justify" -> EpubTextAlign.Justify
            "left", "start" -> EpubTextAlign.Start
            else -> null
        }
    }

    private fun String?.toWhiteSpace(): EpubWhiteSpace? {
        return when (this?.trim()?.lowercase(Locale.ROOT)) {
            "pre" -> EpubWhiteSpace.Pre
            "pre-wrap" -> EpubWhiteSpace.PreWrap
            "normal" -> EpubWhiteSpace.Normal
            else -> null
        }
    }

    private fun String?.toTextTransform(): EpubTextTransform? {
        return when (this?.trim()?.lowercase(Locale.ROOT)) {
            "uppercase" -> EpubTextTransform.Uppercase
            "lowercase" -> EpubTextTransform.Lowercase
            "capitalize" -> EpubTextTransform.Capitalize
            "none" -> EpubTextTransform.None
            else -> null
        }
    }

    private fun String?.toVerticalAlign(): EpubVerticalAlign? {
        return when (this?.trim()?.lowercase(Locale.ROOT)) {
            "sub" -> EpubVerticalAlign.Sub
            "super" -> EpubVerticalAlign.Super
            "top", "text-top" -> EpubVerticalAlign.Top
            "middle" -> EpubVerticalAlign.Middle
            "bottom", "text-bottom" -> EpubVerticalAlign.Bottom
            "baseline" -> EpubVerticalAlign.Baseline
            else -> null
        }
    }

    private fun String?.toOpacity(): Float? {
        val clean = this?.trim()?.lowercase(Locale.ROOT) ?: return null
        return clean.toFloatOrNull()?.coerceIn(0f, 1f)
    }

    /**
     * `text-shadow: dx dy blur color`（P4-14）。
     *
     * 三种写法都要认：`1px 1px 0 #fff`、`#fff 1px 1px 0`、**无单位 0**（`0 0 2px #000`）。
     * 做法是逐 token 试长度解释：能解释成长度的进「数值槽」，否则当颜色 ——
     * 比按位置取更稳，作者把颜色写在前面时不会把 `#fff` 喂给长度解析器。
     *
     * 🔴 **没有颜色就不出阴影**：CSS 里缺省色是 `currentColor`，而这里拿不到
     * 「本段最终算出的文字色」（在构造 `EpubComputedStyle` 的过程中），
     * 拍一个默认黑色上去会出现「书本来没阴影、现在黑乎乎一片」。宁缺勿错。
     */
    private fun String?.toTextShadow(fontSizePx: Float): EpubTextShadow? {
        /* P4-15：与 `box-shadow` 同口径 —— 用尊重括号的切法，
         * 否则 `text-shadow:0 1px 1px rgba(255, 255, 255, .8)` 会被切碎。 */
        val tokens = this?.let { EpubCss.splitCommaList(it).firstOrNull() }
            ?.let { EpubCss.splitValueList(it) }
            ?: return null
        val nums = ArrayList<Float>(3)
        var color: Int? = null
        for (token in tokens) {
            val len = token.toLengthPx(fontSizePx, fontSizePx) ?: token.toFloatOrNull()
            if (len != null && nums.size < 3) {
                nums.add(len)
            } else if (color == null) {
                color = token.toColorInt()
            }
        }
        val c = color ?: return null
        if (nums.size < 2) return null
        return EpubTextShadow(
            dxPx = nums[0],
            dyPx = nums[1],
            blurPx = nums.getOrElse(2) { 0f },
            color = c
        )
    }

    private fun String?.toSpacingPx(fontSizePx: Float): Float? {
        val clean = this?.trim()?.lowercase(Locale.ROOT) ?: return null
        if (clean == "normal") return 0f
        return clean.toLengthPx(fontSizePx, fontSizePx)
    }

    private fun String?.toBackgroundRepeat(): EpubBackgroundRepeat? {
        return when (this?.trim()?.lowercase(Locale.ROOT)) {
            "no-repeat" -> EpubBackgroundRepeat.NoRepeat
            "repeat-x" -> EpubBackgroundRepeat.RepeatX
            "repeat-y" -> EpubBackgroundRepeat.RepeatY
            "repeat" -> EpubBackgroundRepeat.Repeat
            else -> null
        }
    }

    private fun String?.toBackgroundSize(): EpubBackgroundSize? {
        val clean = this?.trim()?.lowercase(Locale.ROOT) ?: return null
        return when (clean) {
            "auto" -> EpubBackgroundSize.Auto
            "cover" -> EpubBackgroundSize.Cover
            "contain" -> EpubBackgroundSize.Contain
            else -> {
                val values = EpubCss.splitValueList(clean)
                val width = values.getOrNull(0).toSizeValue(1f)
                val height = values.getOrNull(1).toSizeValue(1f)
                if (width != EpubSizeValue.Auto || height != EpubSizeValue.Auto) {
                    EpubBackgroundSize.Explicit(width, height)
                } else {
                    null
                }
            }
        }
    }

    private fun String?.toBackgroundPosition(): EpubBackgroundPosition? {
        val clean = this?.trim()?.lowercase(Locale.ROOT) ?: return null
        val values = EpubCss.splitValueList(clean)
        if (values.isEmpty()) return null
        fun axisPercent(token: String, isX: Boolean): Float? {
            return when (token) {
                "left", "top" -> 0f
                "center" -> 0.5f
                "right", "bottom" -> 1f
                else -> token.removeSuffix("%").toFloatOrNull()
                    ?.takeIf { token.endsWith("%") }
                    ?.let { it / 100f }
            }?.takeIf { isX || token !in setOf("left", "right") }
        }
        val first = values.getOrNull(0).orEmpty()
        val second = values.getOrNull(1).orEmpty()
        val x = axisPercent(first, true) ?: axisPercent(second, true) ?: 0.5f
        val y = axisPercent(second, false) ?: axisPercent(first, false) ?: 0.5f
        return EpubBackgroundPosition(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
    }

    private fun String?.toListStyleType(): EpubListStyleType? {
        return when (this?.trim()?.lowercase(Locale.ROOT)) {
            "none" -> EpubListStyleType.None
            "disc" -> EpubListStyleType.Disc
            "circle" -> EpubListStyleType.Circle
            "square" -> EpubListStyleType.Square
            "decimal" -> EpubListStyleType.Decimal
            "lower-alpha", "lower-latin" -> EpubListStyleType.LowerAlpha
            "upper-alpha", "upper-latin" -> EpubListStyleType.UpperAlpha
            "lower-roman" -> EpubListStyleType.LowerRoman
            "upper-roman" -> EpubListStyleType.UpperRoman
            else -> null
        }
    }

    private fun String?.toListStylePosition(): EpubListStylePosition? {
        return when (this?.trim()?.lowercase(Locale.ROOT)) {
            "inside" -> EpubListStylePosition.Inside
            "outside" -> EpubListStylePosition.Outside
            else -> null
        }
    }

    private fun String?.toBreak(): EpubBreak {
        return when (this?.trim()?.lowercase(Locale.ROOT)) {
            "always", "page", "left", "right" -> EpubBreak.Always
            "avoid" -> EpubBreak.Avoid
            else -> EpubBreak.Auto
        }
    }

    private fun String?.toBreakInside(): EpubBreakInside {
        return when (this?.trim()?.lowercase(Locale.ROOT)) {
            "avoid" -> EpubBreakInside.Avoid
            else -> EpubBreakInside.Auto
        }
    }

    private fun String?.toFontWeight(): Int? {
        val clean = this?.trim()?.lowercase(Locale.ROOT) ?: return null
        return when (clean) {
            "bold", "bolder" -> 700
            "normal" -> 400
            "lighter" -> 300
            else -> clean.toIntOrNull()
        }
    }

    private fun String?.toFontSizePx(parentPx: Float): Float? {
        val clean = this?.trim()?.lowercase(Locale.ROOT) ?: return null
        return when {
            clean == "xx-small" -> parentPx * 0.58f
            clean == "x-small" -> parentPx * 0.68f
            clean == "small" -> parentPx * 0.82f
            clean == "medium" -> parentPx
            clean == "large" -> parentPx * 1.18f
            clean == "x-large" -> parentPx * 1.36f
            clean == "xx-large" -> parentPx * 1.55f
            clean == "smaller" -> parentPx * 0.85f
            clean == "larger" -> parentPx * 1.18f
            else -> clean.toLengthPx(parentPx, parentPx)
        }
    }

    private fun String?.toLineHeightPx(fontSizePx: Float): Float? {
        val clean = this?.trim()?.lowercase(Locale.ROOT) ?: return null
        if (clean == "normal") return fontSizePx * 1.35f
        if (clean.endsWith("%")) return clean.dropLast(1).toFloatOrNull()?.let { fontSizePx * it / 100f }
        clean.toFloatOrNull()?.let { return fontSizePx * it }
        return clean.toLengthPx(fontSizePx, fontSizePx)
    }

    /**
     * 长度换算（§移植差异 ⑦：`rem` 判定必须在 `em` 之前）。
     *
     * 🔴 原版把 `endsWith("em")` 写在 `endsWith("rem")` 前面 —— 而 `"1rem".endsWith("em")` 恒为
     * true，于是 `rem` 分支**永远走不到**，`dropLast(2)` 切出 `"1r"` 解析失败返回 null，
     * 最终所有 `rem` 长度静默变成 0（`margin`/`padding`/`font-size` 全中）。这是移植时
     * 被单测抓出来的原版 bug，不是我们引入的。
     */
    /**
     * CSS 绝对长度（`px`/`pt`/`thin`…）折算到本引擎排版用的 px 的比例。
     *
     * ## 为什么必须缩放
     *
     * CSS 的 `px` 是**绝对**单位，而它的锚点是浏览器默认的 16px 正文 ——
     * 读者调大字号时，浏览器里 `font-size` 变的是根字号，`width:35px` 跟着一起变大。
     * 我们的读者字号同理（[baseTextSizePx] 是当前 1em 的排版 px），
     * 但此前 `px` 被原样当成排版 px 用，于是：
     *
     * - 《诡秘之主》卷首 `h1.volume-title{font-size:1.3em; width:35px}` ——
     *   作者的意图是「35/20.8 ≈ 1.7 个字宽」，我们排出来只有 35px 内容宽，
     *   连半个字都放不下 ⇒ 真机上是「一条细白条 + 字全部溢到盒外」；
     * - `.box{border:2px}` 在 1320px 宽的屏上只有 2 个像素，等于一根发丝；
     *   `.box-note{padding:1.5px 10px}` 的 10px 也同样看不见。
     *
     * 除以 16 而不是除以「读者默认字号」，是为了让 `1px` 恒等于 `1/16 em`
     * —— 与作者写书时的坐标系一致（他写 `font-size:14px` 指的是 14/16 em）。
     * 传进来的 [baseTextSizePx] 本身已经是「当前 1em 的排版 px」，所以这个比例
     * 天然随读者字号变化，不需要额外的开关。
     */
    private val cssPxScale: Float
        get() = EpubCss.cssPxScale(baseTextSizePx)

    private fun String?.toLengthPx(fontSizePx: Float, relativeTo: Float): Float? {
        val clean = this?.trim()?.lowercase(Locale.ROOT) ?: return null
        return when {
            clean.endsWith("px") -> clean.dropLast(2).toFloatOrNull()?.let { it * cssPxScale }
            clean.endsWith("rem") -> clean.dropLast(3).toFloatOrNull()?.let { it * baseTextSizePx }
            clean.endsWith("em") -> clean.dropLast(2).toFloatOrNull()?.let { it * fontSizePx }
            clean.endsWith("pt") -> clean.dropLast(2).toFloatOrNull()?.let { it * 4f / 3f * cssPxScale }
            clean.endsWith("%") -> clean.dropLast(1).toFloatOrNull()?.let { relativeTo * it / 100f }
            clean == "thin" -> 1f * cssPxScale
            clean == "medium" -> 2f * cssPxScale
            clean == "thick" -> 4f * cssPxScale
            else -> clean.toFloatOrNull()?.let { it * cssPxScale }
        }
    }

    private fun String?.toSizeValue(fontSizePx: Float): EpubSizeValue {
        val clean = this?.trim()?.lowercase(Locale.ROOT) ?: return EpubSizeValue.Auto
        return when {
            clean == "auto" -> EpubSizeValue.Auto
            clean.endsWith("%") -> clean.dropLast(1).toFloatOrNull()
                ?.let { EpubSizeValue.Percent(it / 100f) } ?: EpubSizeValue.Auto
            else -> clean.toLengthPx(fontSizePx, fontSizePx)
                ?.let { EpubSizeValue.Px(it) } ?: EpubSizeValue.Auto
        }
    }

    private fun String?.toColorInt(): Int? {
        val clean = this?.trim() ?: return null
        return EpubColor.parse(clean)
    }

    /**
     * §移植差异 ⑤：**保留整条 fallback 链**（原版只取第一个 family）。
     *
     * 多看制书模板的典型写法是 `font-family: DK-SONGTI, 方正宋三, serif` —— 首个是平台内置
     * 字体别名（`DK-SONGTI/DK-HEITI/DK-KAITI/…`，见《多看兼容机制规格与迁移映射.md》§5.3），
     * 手机上没有就用后面的方正/系统字。只取第一个等于把作者的 fallback 全丢掉，
     * 结果是「书里指定了字体 → 阅读器找不到 → 静默回退默认字」，而且极难排查。
     *
     * 输出形如 `DK-SONGTI,方正宋三,serif`（去引号、去空格、保序），消费方用
     * [EpubComputedStyle.fontFamilyList] 取列表。
     */
    private fun String.cleanFontFamily(): String {
        return split(',')
            .map { it.trim().trim('\'', '"') }
            .filter { it.isNotEmpty() }
            .joinToString(",")
    }

    private fun String?.extractBackgroundUrl(): String? {
        val clean = this?.trim() ?: return null
        if (clean.equals("none", true)) return null
        return clean.substringAfter("url(", "")
            .substringBeforeLast(")", "")
            .trim()
            .trim('\'', '"')
            .takeIf { it.isNotBlank() }
    }

    private fun String.rewriteCssUrls(resolve: (String) -> String): String {
        val builder = StringBuilder(length)
        var index = 0
        while (index < length) {
            val start = indexOf("url(", index, ignoreCase = true)
            if (start < 0) {
                builder.append(substring(index))
                break
            }
            builder.append(substring(index, start))
            val end = indexOf(')', start + 4)
            if (end < 0) {
                builder.append(substring(start))
                break
            }
            val raw = substring(start + 4, end).trim().trim('\'', '"')
            val resolved = if (raw.startsWith("data:", true) ||
                raw.startsWith("http://", true) ||
                raw.startsWith("https://", true)
            ) {
                raw
            } else {
                resolve(raw)
            }
            builder.append("url('").append(resolved).append("')")
            index = end + 1
        }
        return builder.toString()
    }

    private companion object {
        private val inheritableProperties = setOf(
            "color", "font-family", "font-size", "font-style", "font-weight",
            "line-height", "text-align", "text-decoration", "text-decoration-line",
            "white-space"
        )

        /**
         * UA 默认 display 为 inline 的标签（见 [EpubInlineTags]）。
         * 用 `names` 引用而非本地常量，保证与 P2-2 `EpubParagraphBuilder` 的块级判据同源。
         */
        private val inlineTags get() = EpubInlineTags.names
    }
}

/**
 * UA 样式表里 `display:inline` 的标签集合。
 *
 * 🔴 单一事实来源：CSS 层（补默认声明）与 P2-2 分块层（判块级）**必须用同一张表**，
 * 否则会出现「CSS 认为 inline、分块认为 block」的自相矛盾，表现为正文被逐字切成一行一段。
 */
internal object EpubInlineTags {
    val names: Set<String> = setOf(
        "a", "abbr", "b", "bdi", "bdo", "big", "br", "cite", "code", "del", "dfn",
        "em", "font", "i", "img", "ins", "kbd", "label", "mark", "q", "rp", "rt",
        "ruby", "s", "samp", "small", "span", "strike", "strong", "sub", "sup",
        "time", "tt", "u", "var", "wbr"
    )
}

/**
 * 纯 Kotlin 的 ARGB 颜色解析（替代 `android.graphics.Color`）。
 *
 * 🔴 **为什么不用 `android.graphics.Color`**：`EpubCss`/`EpubStyleComputer` 是纯文本处理，
 * 放进 `src/test` 的 JVM 单测里跑，Android framework 类会抛
 * `RuntimeException: Method rgb in android.graphics.Color not mocked`。
 * 而这套 CSS 层的价值恰恰是「可以被单测钉死」（特异度、`!important`、简写展开、
 * 多看别名），所以必须斩断 Android 依赖。数值语义与 `android.graphics.Color` 逐位一致：
 * `rgb()` = `0xFF000000 | r<<16 | g<<8 | b`，8 位 hex 按 `#AARRGGBB` 解释。
 */
internal object EpubColor {

    const val TRANSPARENT: Int = 0
    const val BLACK: Int = 0xFF000000.toInt()
    const val WHITE: Int = 0xFFFFFFFF.toInt()
    const val RED: Int = 0xFFFF0000.toInt()
    const val GREEN: Int = 0xFF008000.toInt()
    const val BLUE: Int = 0xFF0000FF.toInt()
    const val GRAY: Int = 0xFF808080.toInt()
    const val SILVER: Int = 0xFFC0C0C0.toInt()
    const val YELLOW: Int = 0xFFFFFF00.toInt()
    const val CYAN: Int = 0xFF00FFFF.toInt()
    const val MAGENTA: Int = 0xFFFF00FF.toInt()
    const val ORANGE: Int = 0xFFFFA500.toInt()
    const val PURPLE: Int = 0xFF800080.toInt()

    fun rgb(r: Int, g: Int, b: Int): Int {
        return BLACK or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
    }

    fun argb(a: Int, r: Int, g: Int, b: Int): Int {
        return ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
    }

    /** `#rgb` / `#argb` / `#rrggbb` / `#aarrggbb` / `rgb(r,g,b)` / 具名色；不认识返回 null。 */
    fun parse(text: String): Int? {
        val clean = text.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return null
        return when {
            clean == "transparent" -> TRANSPARENT
            clean.startsWith("#") -> parseHex(clean.substring(1))
            clean.startsWith("rgb") -> parseRgbFunction(clean)
            else -> namedColors[clean]
        }
    }

    private fun parseHex(hex: String): Int? {
        if (hex.isEmpty() || hex.length !in setOf(3, 4, 6, 8)) return null
        if (hex.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
        fun byteAt(index: Int): Int = hex.substring(index, index + 2).toInt(16)
        fun nibbleAt(index: Int): Int = hex[index].digitToInt(16).let { it * 16 + it }
        return when (hex.length) {
            3 -> rgb(nibbleAt(0), nibbleAt(1), nibbleAt(2))
            4 -> argb(nibbleAt(0), nibbleAt(1), nibbleAt(2), nibbleAt(3))
            6 -> rgb(byteAt(0), byteAt(2), byteAt(4))
            else -> argb(byteAt(0), byteAt(2), byteAt(4), byteAt(6))
        }
    }

    /**
     * `rgb(r,g,b)` / `rgba(r,g,b,a)`。
     *
     * P4-15 之前**丢掉了 alpha**：那时 `rgba()` 只用在正文色上，alpha 确实不参与合成。
     * 但 `box-shadow` / `text-shadow` 靠它压淡（凡人 `rgba(33,33,33,0.6)`、
     * 道诡异仙 `rgba(25,25,112,0.1)`），丢掉会把淡影子画成一块黑。
     */
    private fun parseRgbFunction(clean: String): Int? {
        val inner = clean.substringAfter('(', "").substringBeforeLast(')', "")
        val parts = inner.split(',').map { it.trim().removeSuffix("%") }
        if (parts.size < 3) return null
        val r = parts[0].toFloatOrNull()?.roundToInt()?.coerceIn(0, 255) ?: return null
        val g = parts[1].toFloatOrNull()?.roundToInt()?.coerceIn(0, 255) ?: return null
        val b = parts[2].toFloatOrNull()?.roundToInt()?.coerceIn(0, 255) ?: return null
        /* P4-15：`rgba(33,33,33,0.6)` 的 **alpha 不能丢** —— 真书就靠它把阴影压淡
         * （凡人 `box-shadow:2% 2% 5% rgba(33,33,33,0.6)`、道诡异仙
         * `rgba(25,25,112,0.1)`）。丢掉会被当成全不透明，阴影糊成一块黑。 */
        val a = parts.getOrNull(3)?.toFloatOrNull()
        return if (a == null) {
            rgb(r, g, b)
        } else {
            argb((a.coerceIn(0f, 1f) * 255f).roundToInt(), r, g, b)
        }
    }

    private val namedColors = mapOf(
        "black" to BLACK,
        "white" to WHITE,
        "red" to RED,
        "green" to GREEN,
        "blue" to BLUE,
        "gray" to GRAY,
        "grey" to GRAY,
        "silver" to SILVER,
        "yellow" to YELLOW,
        "cyan" to CYAN,
        "aqua" to CYAN,
        "magenta" to MAGENTA,
        "fuchsia" to MAGENTA,
        "orange" to ORANGE,
        "purple" to PURPLE,
        "transparent" to TRANSPARENT
    )
}
