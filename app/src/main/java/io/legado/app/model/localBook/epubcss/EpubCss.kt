package io.legado.app.model.localBook.epubcss

import java.util.Locale

/**
 * 书籍 CSS 的最小解析器：文本 → [Rule] → [Declaration]（含简写展开）。
 *
 * 来源：移植自 legado-Archive-main `epubcore/style/EpubCss.kt`（465 行，Lyc fork 自研 EPUB
 * 引擎的 CSS 层），上游同为 GPL-3.0。**本文件相对原版有 3 处刻意改动**，见文末 §移植差异。
 *
 * 能力边界（刻意不做完整 CSS）：
 * - ✅ 选择器匹配**全部外包给 jsoup**（`Element.is()` / `select()`），后代/子/类/id/属性/
 *   结构伪类白送 —— 我们没有自己写匹配器，这是移植这套代码最大的价值。
 * - ✅ 特异度 `ids*100 + classes*10 + tags`（单整数近似）
 * - ✅ `!important`（在 [EpubStyleValue] 里以 `sourceRank + 2` 表达）
 * - ✅ 简写展开：`font` / `margin` / `padding` / `border[-side]` / `border-radius` /
 *   `background` / `list-style` / `text-decoration`
 * - ✅ `@media` / `@supports` 内联展开（不判条件，取并集）；`@font-face` 在此丢弃（由 font 层单独解析）
 * - ❌ 完整级联（`inherit`/`initial`/`unset` 关键字、CSS 变量、`calc()`）—— 明确不做
 *
 * 与 P2 的关系：本类只回答「这条 CSS 里有哪些规则」，命中与计算在 [EpubStyleComputer]。
 */
object EpubCss {

    /**
     * 一条规则。
     *
     * @param selector 已规整的选择器（伪元素规则已被丢弃，见 §移植差异 ②；
     *   **例外**：`::first-letter` 保留，见 [firstLetter]）
     * @param specificity `ids*100 + classes*10 + tags`，见 [cssSpecificity]
     * @param order 规则在**整本书样式表合并后**的序号，后者胜（由 [EpubStyleComputer.collectRules] 重排）
     * @param firstLetter 这条规则来自 `::first-letter`（P4-3）。
     * @param firstLine 这条规则来自 `::first-line`（P4-14）。同样是 `matchRules`
     *   要跳过的伪元素规则，由 `EpubParagraphBuilder` 单独折成「首行样式」。
     *
     *   🔴 它**不能参与普通元素匹配** —— `selector` 已经被剥成宿主选择器（`p::first-letter`
     *   → `p`），直接进 [EpubStyleComputer.matchRules] 会把「首字大字」套到整段上，
     *   整段正文变成 3 倍字号。所以 `matchRules` 显式跳过它，
     *   由 `EpubParagraphBuilder` 在落地段落时单独消费。
     */
    data class Rule(
        val selector: String,
        val declarations: List<Declaration>,
        val specificity: Int,
        val order: Int,
        val firstLetter: Boolean = false,
        val firstLine: Boolean = false
    )

    data class Declaration(
        val name: String,
        val value: String,
        val important: Boolean,
        val order: Int
    )

    /**
     * 一条 `@font-face`（P4-7）。
     *
     * @param family 归一后的族名（小写、去引号、去首尾空白）。CSS 里
     *   `font-family:"zdy1"` 与 `@font-face{font-family:zdy1}` 必须能对上，
     *   而书里两种写法混用很常见。
     * @param urls `src` 里所有 `url(...)`（保持书写顺序；调用方取第一个能打开的）
     * @param locals `src` 里所有 `local(...)` —— 只有系统字体名，无法用来加载内嵌文件，
     *   保留仅供诊断（「这本书只声明了系统字体」是常见形态，不该当成缺字体）
     */
    data class FontFace(
        val family: String,
        val urls: List<String> = emptyList(),
        val locals: List<String> = emptyList()
    )

    /**
     * 解析 `@font-face` 块（P4-7）。
     *
     * [parseRules] 会把它当普通选择器丢掉（`@font-face` 不是合法选择器），所以字体
     * 必须单独走一遍。**只做一件事**：把 `family → url` 挖出来，加载交给上层
     * （`EpubFontStore`：解 zip 到缓存目录 + `Typeface.createFromFile`）。
     *
     * 容错口径：任何解析异常都返回已解析到的部分 —— 少一个字体只是少数几段回退系统字，
     * 不能因此让整章没有样式。
     */
    fun parseFontFaces(css: String): List<FontFace> {
        if (css.isBlank() || !css.contains("@font-face", ignoreCase = true)) return emptyList()
        val clean = css.replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
        val result = arrayListOf<FontFace>()
        var index = 0
        while (true) {
            val at = clean.indexOf("@font-face", index, ignoreCase = true)
            if (at < 0) break
            val start = clean.indexOf('{', at)
            if (start < 0) break
            val end = clean.findMatchingCssBrace(start)
            if (end < 0) break
            index = end + 1
            val body = clean.substring(start + 1, end)
            val declarations = runCatching { parseDeclarations(body) }.getOrNull() ?: continue
            val family = declarations.firstOrNull { it.name == "font-family" }?.value ?: continue
            val src = declarations.firstOrNull { it.name == "src" }?.value ?: continue
            result += FontFace(
                family = normalizeFontFamily(family),
                urls = CSS_URL.findAll(src).map { it.groupValues[1].trim() }
                    .filter { it.isNotEmpty() }.toList(),
                locals = CSS_LOCAL.findAll(src).map { it.groupValues[1].trim() }
                    .filter { it.isNotEmpty() }.toList()
            )
        }
        return result
    }

    /** 族名归一：去引号（`parseDeclarations` 已把 `"` 换成 `'`）、小写、压空白 */
    fun normalizeFontFamily(name: String): String =
        name.trim().trim('\'', '"').replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)

    /**
     * CSS 绝对长度（`px`/`pt`）折算到本引擎排版 px 的比例（P4-28）。
     *
     * 🔴 这是**全链路唯一的一份**：`EpubStyleComputer`（样式表声明）与
     * `EpubParagraphBuilder`（`::first-line` / `::first-letter` 自己解析的那两条）
     * 必须用同一个系数，否则同一本书里 `letter-spacing:2px` 会在正文段按 1.25 放大、
     * 在 `::first-line` 里原样 2px —— 首行与其余行字距不一致，且没人会想到去查两处。
     */
    fun cssPxScale(baseTextSizePx: Float): Float =
        if (baseTextSizePx > 0f) baseTextSizePx / 16f else 1f

    private val CSS_URL = Regex("""url\(\s*['"]?([^'")]+)['"]?\s*\)""", RegexOption.IGNORE_CASE)
    private val CSS_LOCAL = Regex("""local\(\s*['"]?([^'")]+)['"]?\s*\)""", RegexOption.IGNORE_CASE)

    fun parseRules(css: String): List<Rule> {
        if (css.isBlank()) return emptyList()
        val cleanCss = css.replace(Regex("/\\*[\\s\\S]*?\\*/"), "").expandSupportedAtRules()
        val rules = arrayListOf<Rule>()
        var order = 0
        var index = 0
        while (index < cleanCss.length) {
            val start = cleanCss.indexOf('{', index)
            if (start < 0) break
            val end = cleanCss.findMatchingCssBrace(start)
            if (end < 0) break
            val declarations = parseDeclarations(cleanCss.substring(start + 1, end))
                .filter { it.name in supportedProperties }
            if (declarations.isNotEmpty()) {
                cleanCss.substring(index, start)
                    .split(',')
                    .map { it.trim() }
                    .mapNotNull { it.toSupportedSelector() }
                    .forEach { (selector, firstLetter, firstLine) ->
                        rules += Rule(
                            selector, declarations, selector.cssSpecificity(),
                            order, firstLetter, firstLine
                        )
                    }
                order++
            }
            index = end + 1
        }
        return rules
    }

    /**
     * 解析 `name: value` 声明序列，并把简写展开成等价的长期形式。
     *
     * 顺序有意义：每个 `expandXxx` 都**保留原声明**再追加展开项，且 `order` 取追加时的
     * 新下标 —— 所以「简写在前、具体属性在后」的 CSS 天然由后者胜出，不需要额外排序。
     */
    fun parseDeclarations(style: String): List<Declaration> {
        val declarations = arrayListOf<Declaration>()
        splitDeclarations(style).forEach { item ->
            val index = item.indexOf(':')
            if (index <= 0) return@forEach
            val name = item.substring(0, index).trim().lowercase(Locale.ROOT)
            val rawValue = item.substring(index + 1)
            val importantIndex = rawValue.indexOf("!important", ignoreCase = true)
            val value = (if (importantIndex >= 0) rawValue.substring(0, importantIndex) else rawValue)
                .trim()
                .replace("\"", "'")
            if (name.isBlank() || value.isBlank()) return@forEach
            val normalizedName = propertyAliases[name] ?: name
            declarations += Declaration(normalizedName, value, importantIndex >= 0, declarations.size)
        }
        return declarations
            .expandFontShorthand()
            .expandBoxShorthand()
            .expandBorderShorthand()
            .expandBorderRadiusShorthand()
            .expandBackgroundShorthand()
            .expandListStyleShorthand()
            .expandTextDecorationShorthand()
    }

    /** 按空白切值列表，尊重括号与引号（`url(a b.png)` 不切）。 */
    fun splitValueList(value: String): List<String> {
        val result = arrayListOf<String>()
        var quote: Char? = null
        var parenDepth = 0
        var start = 0
        for (index in value.indices) {
            val char = value[index]
            if (quote != null) {
                if (char == quote && value.getOrNull(index - 1) != '\\') quote = null
                continue
            }
            when (char) {
                '\'', '"' -> quote = char
                '(' -> parenDepth++
                ')' -> if (parenDepth > 0) parenDepth--
                ' ', '\t', '\r', '\n' -> if (parenDepth == 0) {
                    value.substring(start, index).trim().takeIf { it.isNotBlank() }?.let(result::add)
                    start = index + 1
                }
            }
        }
        value.substring(start).trim().takeIf { it.isNotBlank() }?.let(result::add)
        return result
    }

    /**
     * 按逗号切**顶层**值列表，尊重括号（P4-15）。
     *
     * 多重阴影 `box-shadow:0 0 2px #000, 0 1px 4px #333` 必须按顶层逗号切开 ——
     * 直接按空白切会把第一条的颜色 `#000,` 和 `0` 混在一起，解析出来的影子是错的。
     * `rgba(33,33,33,0.6)` 内部的逗号在括号里，不切。
     */
    fun splitCommaList(value: String): List<String> {
        val result = arrayListOf<String>()
        var quote: Char? = null
        var parenDepth = 0
        var start = 0
        for (index in value.indices) {
            val char = value[index]
            if (quote != null) {
                if (char == quote && value.getOrNull(index - 1) != '\\') quote = null
                continue
            }
            when (char) {
                '\'', '"' -> quote = char
                '(' -> parenDepth++
                ')' -> if (parenDepth > 0) parenDepth--
                ',' -> if (parenDepth == 0) {
                    result += value.substring(start, index)
                    start = index + 1
                }
            }
        }
        result += value.substring(start)
        return result.map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun splitDeclarations(style: String): List<String> {
        val result = arrayListOf<String>()
        var quote: Char? = null
        var parenDepth = 0
        var start = 0
        for (index in style.indices) {
            val char = style[index]
            if (quote != null) {
                if (char == quote && style.getOrNull(index - 1) != '\\') quote = null
                continue
            }
            when (char) {
                '\'', '"' -> quote = char
                '(' -> parenDepth++
                ')' -> if (parenDepth > 0) parenDepth--
                ';' -> if (parenDepth == 0) {
                    result += style.substring(start, index)
                    start = index + 1
                }
            }
        }
        if (start <= style.lastIndex) result += style.substring(start)
        return result
    }

    private fun String.expandSupportedAtRules(): String {
        val builder = StringBuilder(length)
        var index = 0
        while (index < length) {
            val at = indexOf('@', index)
            if (at < 0) {
                builder.append(substring(index))
                break
            }
            builder.append(substring(index, at))
            val nameEnd = indexOfAny(charArrayOf(' ', '\t', '\r', '\n', '{', ';'), at + 1)
                .takeIf { it >= 0 } ?: length
            val name = substring(at + 1, nameEnd).trim().lowercase(Locale.ROOT)
            val blockStart = indexOf('{', nameEnd)
            val semicolon = indexOf(';', nameEnd).takeIf { it >= 0 }
            if (blockStart < 0 || (semicolon != null && semicolon < blockStart)) {
                index = (semicolon ?: nameEnd) + 1
                continue
            }
            val blockEnd = findMatchingCssBrace(blockStart)
            if (blockEnd < 0) break
            if (name == "media" || name == "supports") {
                builder.append(substring(blockStart + 1, blockEnd))
            }
            index = blockEnd + 1
        }
        return builder.toString()
    }

    private fun String.findMatchingCssBrace(start: Int): Int {
        var depth = 0
        var quote: Char? = null
        for (index in start until length) {
            val char = this[index]
            if (quote != null) {
                if (char == quote && getOrNull(index - 1) != '\\') quote = null
                continue
            }
            when (char) {
                '\'', '"' -> quote = char
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return index
                }
            }
        }
        return -1
    }

    /**
     * @return `(选择器, 是否来自 ::first-letter)`；null = 整条选择器作废。
     */
    private fun String.toSupportedSelector(): Triple<String, Boolean, Boolean>? {
        val (normalized, firstLetter, firstLine) = normalizeSelectorPseudo() ?: return null
        val replaced = normalized.replace("|", "\\:")
        val selector = if (replaced.isBlank()) {
            /* `::first-letter{...}` 单独成规则（没有宿主选择器）⇒ 等价于 `*::first-letter`。
             * 普通规则走到这里是病态输入，只能作废。 */
            if (firstLetter || firstLine) "*" else return null
        } else {
            replaced
        }
        if (selector.indexOfAny(charArrayOf('{', '}', ';')) >= 0) return null
        return Triple(selector, firstLetter, firstLine)
    }

    /**
     * 伪类/伪元素规整（§移植差异 ②）。
     *
     * - 伪元素（`::before` / `:before`）→ **整条选择器作废**。
     *   原版把这些剥掉后把 `p::before` 变成 `p`，等于把装饰规则套到正文段落上。
     * - **`::first-letter` 例外**（P4-3）与 **`::first-line` 例外**（P4-14）：
     *   剥掉伪元素但**保留规则并打标记**。首字下沉、首行特殊样式的 libro 写法
     *   就只此一种，丢掉等于不支持；打标记是为了不让它们进普通匹配
     *   （否则整段变成大字 / 整段都变小字号）。
     * - jsoup 支持的结构伪类 → 原样保留（含括号参数），让 `p:first-child{text-indent:0}`
     *   真的只命中首段 —— 这条对「首段不缩进」的书是可见排版差异。
     * - 其余动态伪类（`:hover`/`:link`/`:visited`）→ 丢弃（剥成基础选择器，行为等价）。
     *
     * @return `(规整后的选择器, 是否 ::first-letter, 是否 ::first-line)`；null = 作废
     */
    private fun String.normalizeSelectorPseudo(): Triple<String, Boolean, Boolean>? {
        val builder = StringBuilder(length)
        var firstLetter = false
        var firstLine = false
        var index = 0
        var bracketDepth = 0
        while (index < length) {
            val char = this[index]
            when {
                char == '[' -> {
                    bracketDepth++
                    builder.append(char)
                    index++
                }
                char == ']' -> {
                    if (bracketDepth > 0) bracketDepth--
                    builder.append(char)
                    index++
                }
                char == ':' && bracketDepth == 0 -> {
                    val pseudoElement = getOrNull(index + 1) == ':'
                    index += if (pseudoElement) 2 else 1
                    val nameStart = index
                    while (index < length && (this[index].isLetterOrDigit() || this[index] == '-' || this[index] == '_')) index++
                    val name = substring(nameStart, index).lowercase(Locale.ROOT)
                    var args: String? = null
                    if (index < length && this[index] == '(') {
                        val end = findMatchingParenthesis(index)
                        if (end < 0) return null
                        args = substring(index + 1, end)
                        index = end + 1
                    }
                    when {
                        /* 单冒号写法 `:first-letter` 在 CSS2 里也是伪元素，两种都认 */
                        name == "first-letter" -> firstLetter = true
                        /* P4-14：首行样式。 `:first-line` 是 CSS2 的老写法，两种都认。 */
                        name == "first-line" -> firstLine = true
                        pseudoElement -> return null
                        name in supportedPseudoClasses -> {
                            builder.append(':').append(name)
                            if (args != null) builder.append('(').append(args).append(')')
                        }
                        else -> Unit
                    }
                }
                else -> {
                    builder.append(char)
                    index++
                }
            }
        }
        return Triple(builder.toString().trim(), firstLetter, firstLine)
    }

    private fun String.findMatchingParenthesis(start: Int): Int {
        var depth = 0
        var quote: Char? = null
        for (index in start until length) {
            val char = this[index]
            if (quote != null) {
                if (char == quote && getOrNull(index - 1) != '\\') quote = null
                continue
            }
            when (char) {
                '\'', '"' -> quote = char
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) return index
                }
            }
        }
        return -1
    }

    /**
     * 特异度近似：`ids*100 + classes*10 + tags`。
     *
     * 已知偏差（可接受，P2-2 施工时不必修）：
     * - 伪类不单独计权（`:first-child` 应 +10，这里只按 tag 计 1）
     * - 属性选择器里的值若含 `.`/`#` 会被误计（`[class~="a.b"]`）
     * - `:not(.x)` 的 `.x` 反而被计入 class（结果偏大，方向安全）
     * 真值来源参考：CSS Selectors Level 4 §17。这里保持整数近似是因为
     * [EpubStyleValue] 只做单调比较，不做四段字典序。
     *
     * §移植差异 ④：tag 计数排除以 `[` 开头的片段。原版把 `[class]` 既算一个 class（+10）
     * 又算一个 tag（+1）= 11，正确值是 10 —— 差 1 会让 `p[class]`(11) 与 `p.c`(11) 平手，
     * 本该 p[class] 略低，进而在「同特异度后者胜」的规则下随机翻盘。
     */
    private fun String.cssSpecificity(): Int {
        val ids = count { it == '#' }
        val classes = count { it == '.' } + count { it == '[' }
        val tags = split(Regex("[\\s>+~]+")).count { part ->
            part.isNotBlank() && part != "*" &&
                !part.startsWith(".") && !part.startsWith("#") && !part.startsWith("[")
        }
        return ids * 100 + classes * 10 + tags
    }

    private fun List<Declaration>.expandBoxShorthand(): List<Declaration> {
        val expanded = arrayListOf<Declaration>()
        forEach { declaration ->
            expanded += declaration
            if (declaration.name != "margin" && declaration.name != "padding") return@forEach
            val values = splitValueList(declaration.value).takeIf { it.isNotEmpty() } ?: return@forEach
            val top = values.getOrNull(0).orEmpty()
            val right = values.getOrNull(1) ?: top
            val bottom = values.getOrNull(2) ?: top
            val left = values.getOrNull(3) ?: right
            expanded += declaration.copy(name = "${declaration.name}-top", value = top, order = expanded.size)
            expanded += declaration.copy(name = "${declaration.name}-right", value = right, order = expanded.size)
            expanded += declaration.copy(name = "${declaration.name}-bottom", value = bottom, order = expanded.size)
            expanded += declaration.copy(name = "${declaration.name}-left", value = left, order = expanded.size)
        }
        return expanded
    }

    private fun List<Declaration>.expandBorderShorthand(): List<Declaration> {
        val expanded = arrayListOf<Declaration>()
        forEach { declaration ->
            expanded += declaration
            val sides = when (declaration.name) {
                "border" -> listOf("top", "right", "bottom", "left")
                "border-top" -> listOf("top")
                "border-right" -> listOf("right")
                "border-bottom" -> listOf("bottom")
                "border-left" -> listOf("left")
                else -> emptyList()
            }
            val tokens = splitValueList(declaration.value)
            val width = tokens.firstOrNull { it.isCssLengthToken() || it in borderWidthKeywords }
            val style = tokens.firstOrNull { it.lowercase(Locale.ROOT) in borderStyles }
            val color = tokens.firstOrNull { it.isCssColorToken() }
            sides.forEach { side ->
                width?.let { expanded += declaration.copy(name = "border-$side-width", value = it, order = expanded.size) }
                style?.let { expanded += declaration.copy(name = "border-$side-style", value = it, order = expanded.size) }
                color?.let { expanded += declaration.copy(name = "border-$side-color", value = it, order = expanded.size) }
            }
        }
        return expanded
    }

    private fun List<Declaration>.expandBackgroundShorthand(): List<Declaration> {
        val expanded = arrayListOf<Declaration>()
        forEach { declaration ->
            expanded += declaration
            if (declaration.name != "background") return@forEach
            val tokens = splitValueList(declaration.value)
            declaration.value.extractCssColor()?.let {
                expanded += declaration.copy(name = "background-color", value = it, order = expanded.size)
            }
            declaration.value.extractCssUrl()?.let {
                expanded += declaration.copy(name = "background-image", value = "url('$it')", order = expanded.size)
            }
            tokens.firstOrNull { it.lowercase(Locale.ROOT) in backgroundRepeatTokens }?.let {
                expanded += declaration.copy(name = "background-repeat", value = it, order = expanded.size)
            }
            tokens.indexOf("/").takeIf { it >= 0 && it + 1 < tokens.size }?.let { slash ->
                expanded += declaration.copy(
                    name = "background-size",
                    value = tokens.drop(slash + 1).joinToString(" "),
                    order = expanded.size
                )
            }
        }
        return expanded
    }

    private fun List<Declaration>.expandBorderRadiusShorthand(): List<Declaration> {
        val expanded = arrayListOf<Declaration>()
        forEach { declaration ->
            expanded += declaration
            if (declaration.name != "border-radius") return@forEach
            val values = splitValueList(declaration.value.substringBefore('/')).takeIf { it.isNotEmpty() } ?: return@forEach
            val topLeft = values.getOrNull(0).orEmpty()
            val topRight = values.getOrNull(1) ?: topLeft
            val bottomRight = values.getOrNull(2) ?: topLeft
            val bottomLeft = values.getOrNull(3) ?: topRight
            expanded += declaration.copy(name = "border-top-left-radius", value = topLeft, order = expanded.size)
            expanded += declaration.copy(name = "border-top-right-radius", value = topRight, order = expanded.size)
            expanded += declaration.copy(name = "border-bottom-right-radius", value = bottomRight, order = expanded.size)
            expanded += declaration.copy(name = "border-bottom-left-radius", value = bottomLeft, order = expanded.size)
        }
        return expanded
    }

    private fun List<Declaration>.expandListStyleShorthand(): List<Declaration> {
        val expanded = arrayListOf<Declaration>()
        forEach { declaration ->
            expanded += declaration
            if (declaration.name != "list-style") return@forEach
            val tokens = splitValueList(declaration.value)
            tokens.firstOrNull { it.lowercase(Locale.ROOT) in listStyleTypes }?.let {
                expanded += declaration.copy(name = "list-style-type", value = it, order = expanded.size)
            }
            tokens.firstOrNull { it.lowercase(Locale.ROOT) in listStylePositions }?.let {
                expanded += declaration.copy(name = "list-style-position", value = it, order = expanded.size)
            }
        }
        return expanded
    }

    private fun List<Declaration>.expandTextDecorationShorthand(): List<Declaration> {
        val expanded = arrayListOf<Declaration>()
        forEach { declaration ->
            expanded += declaration
            if (declaration.name != "text-decoration") return@forEach
            val tokens = splitValueList(declaration.value)
            val line = tokens.filter { it.lowercase(Locale.ROOT) in textDecorationLines }
                .joinToString(" ")
                .takeIf { it.isNotBlank() }
            line?.let { expanded += declaration.copy(name = "text-decoration-line", value = it, order = expanded.size) }
        }
        return expanded
    }

    private fun List<Declaration>.expandFontShorthand(): List<Declaration> {
        val expanded = arrayListOf<Declaration>()
        forEach { declaration ->
            expanded += declaration
            if (declaration.name != "font") return@forEach
            val tokens = splitValueList(declaration.value)
            var sizeIndex = -1
            tokens.forEachIndexed { index, token ->
                val lower = token.lowercase(Locale.ROOT)
                when {
                    lower == "italic" || lower == "oblique" ->
                        expanded += declaration.copy(name = "font-style", value = lower, order = expanded.size)
                    lower == "bold" || lower == "bolder" || lower == "lighter" || lower.toIntOrNull() != null ->
                        expanded += declaration.copy(name = "font-weight", value = lower, order = expanded.size)
                    sizeIndex < 0 && lower.containsFontSizeToken() -> {
                        sizeIndex = index
                        val parts = lower.split('/', limit = 2)
                        expanded += declaration.copy(name = "font-size", value = parts[0], order = expanded.size)
                        parts.getOrNull(1)?.takeIf { it.isNotBlank() }?.let {
                            expanded += declaration.copy(name = "line-height", value = it, order = expanded.size)
                        }
                    }
                }
            }
            if (sizeIndex >= 0 && sizeIndex + 1 < tokens.size) {
                expanded += declaration.copy(
                    name = "font-family",
                    value = tokens.drop(sizeIndex + 1).joinToString(" "),
                    order = expanded.size
                )
            }
        }
        return expanded
    }

    fun String.extractCssUrl(): String? {
        val start = indexOf("url(", ignoreCase = true)
        if (start < 0) return null
        val end = indexOf(')', start + 4)
        if (end < 0) return null
        return substring(start + 4, end).trim().trim('\'', '"')
            .takeIf { it.isNotBlank() && !it.equals("none", true) }
    }

    /**
     * 从简写值里摘出颜色（§移植差异 ⑥）。
     *
     * 原版是 `if (clean.startsWith("#")) return clean` —— 对 `background: #fff url(x) no-repeat`
     * 会把整串当颜色返回。改为按值列表逐个判定：`splitValueList` 尊重括号，所以
     * `rgb(1, 2, 3)` 不会被空格切开，而 `url(a b.png)` 也不会被误当颜色。
     */
    private fun String.extractCssColor(): String? {
        return splitValueList(trim()).firstOrNull { it.isCssColorToken() }
    }

    private fun String.containsFontSizeToken(): Boolean {
        val sizePart = substringBefore('/')
        return sizePart.isCssLengthToken() ||
            sizePart.endsWith("%") ||
            sizePart in fontSizeKeywords ||
            sizePart.toFloatOrNull() != null
    }

    private fun String.isCssLengthToken(): Boolean {
        val lower = lowercase(Locale.ROOT)
        return lower.endsWith("px") || lower.endsWith("em") || lower.endsWith("rem") ||
            lower.endsWith("pt") || lower.endsWith("pc") || lower.endsWith("in") ||
            lower.endsWith("cm") || lower.endsWith("mm") || lower.endsWith("vw") ||
            lower.endsWith("vh")
    }

    private fun String.isCssColorToken(): Boolean {
        val lower = lowercase(Locale.ROOT)
        return lower.startsWith("#") ||
            lower.startsWith("rgb") ||
            lower == "transparent" ||
            lower in namedColorTokens
    }

    /**
     * 属性别名（§移植差异 ①）。多看给自家引擎开的私有属性，语义等同于标准属性：
     *
     * | 多看私有 | 归一为 | 出处 |
     * |---|---|---|
     * | `duokan-text-indent` | `text-indent` | 制书方用来绕开各引擎 text-indent 差异，常写 `0em` 双保险 |
     * | `duokan-text-decoration-color` | `text-decoration-color` | 下划线颜色 |
     * | `legado-page-break-after` | `page-break-after` | 私有别名（池 L49314） |
     *
     * `duokan-bleed` / `duokan-wavyline` **不归一**（语义是出血边组合、波浪线装饰，
     * 标准属性无等价物），只留在 [EpubComputedStyle.rawDeclarations] 里等 P2-7 消费。
     * `duokan-drop-caps-style` / `vertical-align: duokan-middle-line` **直接丢弃**（多看书
     * 里的首字下沉与行内图标对齐写法，参考实现也不识别）；首字下沉照标准
     * `float:left`（见《多看兼容机制规格与迁移映射.md》§5.3）。
     */
    private val propertyAliases = mapOf(
        "duokan-text-indent" to "text-indent",
        "duokan-text-decoration-color" to "text-decoration-color",
        /* P4-14：本引擎私有前缀统一改成 `legado-*`（不再保留旧别名）。 */
        "legado-page-break-after" to "page-break-after"
    )

    private val supportedPseudoClasses = setOf(
        "first-child", "last-child", "only-child",
        "nth-child", "nth-last-child",
        "first-of-type", "last-of-type", "only-of-type",
        "nth-of-type", "nth-last-of-type",
        "not", "is", "has", "empty", "root"
    )

    /**
     * 属性白名单。分四段：
     *
     * 1. **本层会算成数值的**（`font-*`/`text-*`/`margin`/`line-height`/…）→ 进 [EpubComputedStyle] 字段
     * 2. **本层只留原值、下游消费的**（`float`/`writing-mode`/`text-emphasis*`/`break-*`/`orphans`）
     *    → 只出现在 `rawDeclarations`，P2-2 分块、P4 竖排/绕排时读
     * 3. **多看私有**（`duokan-*`/`legado-*`）→ 不归一，留原值
     * 4. 明确**不收**的：`-webkit-font-smoothing` 等纯渲染提示、flex/grid 布局、动画
     *
     * 🔴 第 2 段是 2026-10-30 依《多看兼容机制规格与迁移映射.md》§5.2/§6.1 新增的：
     * 多看制书模板里大量 `duokan-*` 惯例类（`duokan-note`/`duokan-olist`/`duokan-float-left`…）
     * **没有私有属性**，全靠标准 CSS 生效；白名单漏一个，那批书的排版就塌一块。
     */
    private val supportedProperties = setOf(
        // ① 本层计算
        "display", "visibility", "position", "float",
        "text-align", "text-indent", "text-decoration", "text-decoration-line",
        "text-decoration-color", "text-transform", "letter-spacing", "word-spacing",
        // P4-14：文字阴影。制书模板常用它给标题做描边/浮雕，
        // 解析落在 EpubComputedStyle.textShadow，由绘制层额外画一层。
        "text-shadow",
        // P4-15：盒子阴影。落在 EpubBox.shadow，绘制层先画影子再画背景。
        "box-shadow",
        "vertical-align", "color", "opacity",
        "background", "background-color", "background-image", "background-repeat",
        "background-size", "background-position",
        "font", "font-family", "font-size", "font-style", "font-weight", "line-height",
        "white-space", "margin", "margin-left", "margin-right", "margin-top", "margin-bottom",
        "padding", "padding-left", "padding-right", "padding-top", "padding-bottom",
        "border", "border-left", "border-right", "border-top", "border-bottom",
        "border-width", "border-style", "border-color",
        "border-left-width", "border-right-width", "border-top-width", "border-bottom-width",
        "border-left-style", "border-right-style", "border-top-style", "border-bottom-style",
        "border-left-color", "border-right-color", "border-top-color", "border-bottom-color",
        "border-radius", "border-top-left-radius", "border-top-right-radius",
        "border-bottom-right-radius", "border-bottom-left-radius",
        "width", "height", "min-width", "max-width", "min-height", "max-height",
        "list-style", "list-style-type", "list-style-position",
        // ② 只留原值，下游消费（P2-2 / P3 / P4）
        "page-break-before", "page-break-after", "page-break-inside",
        "break-before", "break-after", "break-inside",
        "orphans", "widows", "hanging-punctuation",
        "writing-mode", "-epub-writing-mode", "-webkit-writing-mode",
        "text-orientation", "text-combine-upright", "glyph-orientation-vertical",
        "text-emphasis", "-epub-text-emphasis", "text-emphasis-style",
        "text-emphasis-position", "text-emphasis-color", "-webkit-text-emphasis-color",
        "text-align-last", "text-justify", "line-break", "word-break",
        "overflow-wrap", "word-wrap",
        "ruby-font-family", "ruby-font-size",
        // ③ 多看私有：不归一，只保留原值供 P2-7（出血图 / 波浪线）消费
        "duokan-bleed", "legado-bleed", "duokan-wavyline"
    )

    private val borderStyles = setOf(
        "none", "hidden", "dotted", "dashed", "solid",
        "double", "groove", "ridge", "inset", "outset"
    )
    private val borderWidthKeywords = setOf("thin", "medium", "thick")
    private val backgroundRepeatTokens = setOf("repeat", "no-repeat", "repeat-x", "repeat-y")
    private val listStylePositions = setOf("inside", "outside")
    private val listStyleTypes = setOf(
        "none", "disc", "circle", "square", "decimal",
        "lower-alpha", "upper-alpha", "lower-latin", "upper-latin",
        "lower-roman", "upper-roman"
    )
    private val textDecorationLines = setOf("none", "underline", "overline", "line-through")
    private val fontSizeKeywords = setOf(
        "xx-small", "x-small", "small", "medium",
        "large", "x-large", "xx-large", "smaller", "larger"
    )
    private val namedColorTokens = setOf(
        "black", "white", "red", "green", "blue", "cyan", "aqua", "magenta", "fuchsia",
        "yellow", "gray", "grey", "silver", "maroon", "purple", "teal", "navy", "orange"
    )
}

/*
 * ---- §移植差异（相对 legado-Archive-main 原版，共 5 处；另 2 处在 EpubStyleComputer）----
 *
 * ① `duokan-text-indent` 的硬编码 if 改成 [propertyAliases] 表，并新增
 *    `duokan-text-decoration-color` / `legado-page-break-after` 别名；白名单补 3 个多看私有属性
 *    （不归一，留给 P2-7）+ 一批东亚排版/断页控制属性（§5.2/§6.1）。
 * ② 伪类规整 `normalizeSelectorPseudo` 重写（原版 `dropUnsupportedSelectorPseudo`）：
 *    - 原版把所有伪类一律剥掉 ⇒ `p::before` 退化成 `p`（装饰规则污染正文）、
 *      `p:first-child{text-indent:0}` 退化成 `p`（**全段不缩进**，可见排版错）。
 *    - 新版：伪元素整条作废；jsoup 支持的结构伪类原样保留；动态伪类仍丢弃。
 * ③ 去 `android.graphics.Color` 依赖（见 EpubStyleComputer 的 [EpubColor]），本文件无 Android 依赖。
 * ④ 特异度里 tag 计数排除 `[attr]` 片段（原版把 `[class]` 算成 11，正确值 10）。
 * ⑤ `extractCssColor` 按值列表逐个判定（原版 `startsWith("#")` 会把
 *    `#fff url(x) no-repeat` 整串当颜色）。
 *
 * 另外两处在 [EpubStyleComputer]：⑥ `font-family` 保留整条 fallback 链（原版只取第一个）、
 * ⑦ `rem` 判定提到 `em` 之前（原版 `rem` 分支永远走不到，长度静默变 0）。
 *
 * 原版其余逻辑（简写展开、at-rule 展开、括号匹配、特异度近似）**逐行保留**，连注释里的
 * 经验取舍也保留，方便日后与上游 diff。
 */
