package io.legado.app.model.localBook.epubcss

/**
 * P2-5：结构化段落与压平文本的**字符守恒对账**（P0-4 不变式）。
 *
 * ## 为什么不能「逐字节相等」
 *
 * 两条路径的出口本来就不同：
 *
 * | | 压平路径（`HtmlFormatter.formatKeepImg`） | 结构化路径 |
 * |---|---|---|
 * | 缩进 | 每个 `\n` 后插 `　　` | [EpubParagraph.indentEm]，排版时再拼 |
 * | `<img>`（独立） | 保留成 `<img src>` 标签 | 独立 `IMAGE` 段（text 为空） |
 * | `<img>`（行内） | 保留成 `<img src>` 标签 | 占位字符 `袮`（P4-5） |
 * | `<br>` | `\n` | `\n`（`hardBreak`） |
 * | 注音（开了「删除注音」时） | 保留 `<rt>` 文本 | 删掉 `<rt>` |
 *
 * 所以「守恒」必须定义成**可判定的不变量**，而不是字节相等：
 *
 * 🔴 **硬判据**：两侧的「非空白字符序列」完全一致 —— 一个不差、顺序不变。
 * 这是搜索命中、TTS 偏移、进度定位全部依赖的东西；缩进空格与段边界都是排版产物，
 * 不参与这条判据。行内图的占位字符两侧也都剔除（压平侧剥标签、结构化侧剥占位符）。
 *
 * 🔵 **软诊断**：段数差异。内联图若被误判成独立图会让结构化侧多断一段，
 * 属可疑信号，只记进日志供人工判断。
 *
 * 但段数**变少**是可疑的：结构化只会把东西切得更碎（内联图、`<br>`），
 * 不会把两段合成一段。所以 [Report.blockDelta] < 0 单列为 [Report.Level.NOTICE] ——
 * 「两段被吞成一段」在删空白后是查不出来的，只能靠这一条。
 *
 * ## 使用约定
 *
 * 纯 Kotlin、无 Android 依赖（同 P2-1 的取舍：能测才敢用）。调用方负责限频与落日志；
 * 这里只回答「一致不一致、第一处不同在哪」。
 */
object EpubConservation {

    /** 上下文各取多少字符 —— 太少定位不到，太多淹没日志 */
    private const val CONTEXT = 24

    /** 压平 HTML 里唯一会残留的标签就是 `<img>`（`format` 已把其余标签清光） */
    private val imgTagRegex = Regex("<img\\b[^>]*>", RegexOption.IGNORE_CASE)

    /** 首处差异 */
    data class Diff(
        /** 第几个**非空白字符**（按码点计，0 基） */
        val index: Int,
        /** 压平侧（原文）在该位置的字符；空串 = 原文本已结束 */
        val expected: String,
        /** 结构化侧在该位置的字符；空串 = 结构化文本已结束 */
        val actual: String,
        /** 压平侧上下文（参照物） */
        val before: String,
        /** 结构化侧同区间上下文 */
        val after: String
    ) {
        override fun toString(): String = buildString {
            append("第 ").append(index).append(" 个非空白字符处：压平侧 '")
            append(expected.ifEmpty { "<end>" }).append("' vs 结构化侧 '")
            append(actual.ifEmpty { "<end>" }).append("'\n  前文…").append(before)
            append("\n  后文…").append(after)
        }
    }

    /**
     * 对账结论。
     *
     * 刻意分三级而不是布尔：段数变少有**良性来源**（`<p>` 内的源码裸换行，压平路径
     * 会把它当段界而结构化折叠成空格），如果和「丢字」共用同一个"异常"级别，
     * 真问题会被天天刷屏的良性差异淹没。
     */
    enum class Level {
        /** 字符一致、段数也一致 */
        OK,

        /** 字符一致，但结构化侧段数更少 —— 多看观感差异，不是丢字 */
        NOTICE,

        /** 🔴 字符不一致：结构化真的吞了或造了字，搜索/TTS/进度会偏 */
        BROKEN
    }

    data class Report(
        val textEqual: Boolean,
        val structuredChars: Int,
        val flatChars: Int,
        val structuredBlocks: Int,
        val flatBlocks: Int,
        val firstDiff: Diff?
    ) {
        val ok: Boolean get() = textEqual

        /** 段数差（正数 = 结构化切得更碎，内联图会这样） */
        val blockDelta: Int get() = structuredBlocks - flatBlocks

        val level: Level
            get() = when {
                !textEqual -> Level.BROKEN
                blockDelta < 0 -> Level.NOTICE
                else -> Level.OK
            }

        /** 需要人工看的报告（BROKEN 或 NOTICE） */
        val suspicious: Boolean get() = level != Level.OK

        /** 一行摘要，够直接进心跳日志 */
        fun summary(): String = buildString {
            append(if (textEqual) "守恒" else "破坏")
            append(" 字").append(structuredChars)
            if (!textEqual) append("/").append(flatChars)
            append(" 段").append(structuredBlocks)
            if (blockDelta != 0) {
                append("(").append(if (blockDelta > 0) "+" else "").append(blockDelta).append(")")
            }
        }
    }

    /**
     * 对账入口：结构化段落列表 vs 压平后的 HTML。
     *
     * @param flatHtml `HtmlFormatter.formatKeepImg(body.outerHtml())` 的结果
     */
    fun compare(structured: List<EpubParagraph>, flatHtml: String): Report {
        // 段间补 `\n`：不补的话「两段被合成一段」这类错误在删空白后查不出来
        /* 🔴 用 `fullText` 而不是 `text`：首字下沉的字符被摘到
         * [EpubParagraph.floats] 里单独绘制，`text` 里没有它 ——
         * 拿 `text` 对账会把「首字下沉」判成丢字（P4-3）。 */
        val structuredText = structured.joinToString("\n") { it.fullText }
        return compareText(structuredText, stripImgTags(flatHtml))
    }

    /**
     * 纯文本对账（单测直接打这里）。
     *
     * 两边都会先做「空白归一」：`\n` 之外的空白全部剔除，`\n` 保留用于段数诊断。
     */
    fun compareText(structuredText: String, flatText: String): Report {
        val a = nonSpaceCodePoints(structuredText)
        val b = nonSpaceCodePoints(flatText)
        val limit = minOf(a.size, b.size)
        var diffIndex = -1
        for (i in 0 until limit) {
            if (a[i] != b[i]) {
                diffIndex = i
                break
            }
        }
        if (diffIndex < 0 && a.size != b.size) diffIndex = limit
        val firstDiff = if (diffIndex < 0) null else buildDiff(diffIndex, a, b)
        return Report(
            textEqual = firstDiff == null,
            structuredChars = a.size,
            flatChars = b.size,
            structuredBlocks = blockCount(structuredText),
            flatBlocks = blockCount(flatText),
            firstDiff = firstDiff
        )
    }

    /**
     * 剥掉 `<img>` 标签。
     *
     * 压平侧保留 img 是为了让排版层能换成分页图片；结构化侧把它变成 `IMAGE` 段（text 为空）。
     * 不剥的话每张图都会让两侧错开一整个 `<img src="…">` 的字符数，
     * 报出来的差异全是图片路径 —— 淹没真正要找的「丢字」。
     */
    fun stripImgTags(flatHtml: String): String = imgTagRegex.replace(flatHtml, "")

    private fun buildDiff(index: Int, a: IntArray, b: IntArray): Diff {
        val actual = a.getOrNull(index)?.let { String(Character.toChars(it)) }.orEmpty()
        val expected = b.getOrNull(index)?.let { String(Character.toChars(it)) }.orEmpty()
        val from = (index - CONTEXT).coerceAtLeast(0)
        val to = (index + CONTEXT + 1)
        return Diff(
            index = index,
            expected = expected,
            actual = actual,
            before = slice(b, from, minOf(to, b.size)),
            after = slice(a, from, minOf(to, a.size))
        )
    }

    private fun slice(points: IntArray, from: Int, to: Int): String {
        if (from >= to) return ""
        val sb = StringBuilder(to - from)
        for (i in from until to) sb.appendCodePoint(points[i])
        return sb.toString()
    }

    /** 剔除一切排版空白（含全角空格、NBSP、零宽字符），保留码点顺序 */
    private fun nonSpaceCodePoints(s: String): IntArray {
        val out = IntArray(s.codePointCount(0, s.length))
        var i = 0
        var k = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            i += Character.charCount(cp)
            /* P4-5：行内图占位符不是正文，压平侧对应的 `<img>` 标签已被
             * [stripImgTags] 剥掉 ⇒ 这里也必须跳过，否则每张行内图都会
             * 让结构化侧"多一个字"，报出来的全是假差异。 */
            if (isLayoutSpace(cp) || cp == EpubParagraph.INLINE_IMAGE_PLACEHOLDER_CHAR.code) continue
            out[k++] = cp
        }
        return if (k == out.size) out else out.copyOf(k)
    }

    /**
     * 是否为「排版空白」。
     *
     * 🔴 不能只用 `Character.isWhitespace`：U+00A0（NBSP）、U+200B（零宽空格）、
     * U+FEFF（BOM）在 Java 里都**不是** whitespace，但它们出现在正文里同样是噪音，
     * 而且压平路径与结构化路径对它们的处理并不一致（前者原样留，后者折叠）。
     */
    private fun isLayoutSpace(cp: Int): Boolean = when (cp) {
        ' '.code, '\t'.code, '\n'.code, '\r'.code, 0x0B, 0x0C, 0x85 -> true
        0x00A0, 0x1680, 0x2000, 0x2001, 0x2002, 0x2003, 0x2004, 0x2005, 0x2006,
        0x2007, 0x2008, 0x2009, 0x200A, 0x200B, 0x2028, 0x2029, 0x202F, 0x205F,
        0x3000, 0xFEFF -> true
        else -> Character.isSpaceChar(cp)
    }

    /** 段数：按 `\n` 切，只数非空段（压平侧每段带前导全角空格，`isBlank` 认它） */
    private fun blockCount(s: String): Int = s.split('\n').count { it.isNotBlank() }
}
