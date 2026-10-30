package io.legado.app.model.localBook.epubcss

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 结构化章节的落盘编码（P2-3）。
 *
 * ## 为什么不直接缓存「未压平的 HTML」
 *
 * 排版时再跑一遍 `collectRules` + `compute` 需要**同时**拿到 zip 里的 CSS 资源
 * 与阅读器当前字号 —— 前者要求 `EpubFile` 实例还活着（活动章节切换后经常不是），
 * 后者会随用户调字号变化。把已算好的 [EpubParagraph] 落盘，排版侧就只剩反序列化，
 * 不依赖 zip、不依赖 CSS 引擎，也不会因为换字号而反复重解析章节。
 *
 * ## 格式（行式，纯文本，可 grep）
 *
 * ```
 * #EPUBP2
 * #base=20.0
 * P|BODY|0|2.0|J|0.0|0.5|1.0|0|0|duokan-note||PLAIN|0|0.0|BODY_TEXT
 * 正文第一段
 * R|3|5|1|0|1.2||0|
 * P|HEADING|1|0.0|C|0.8|0.4|2.0|0|||PLAIN|0|0.0|BODY_TEXT
 * 第一章
 * ```
 *
 * - `P` 行是段落元数据；**紧随其后的一行固定是该段正文**（不靠前缀识别，正文里出现
 *   `R|` 也不会被误读）；再往后若干 `R` 行是该段的行内样式。
 * - 正文行不加任何转义 —— 它是给人看、给 `grep` 用的（验收判据就是「缓存里能 grep 到
 *   `duokan-` 与 class 值」）。前提是正文里没有换行，而 [EpubParagraphBuilder] 已经
 *   把一切空白折叠掉了。
 * - `cls`/`img`/`link` 三个自由文本字段做 URL 编码，避免 `|` 与换行破坏结构。
 *
 * 🔴 版本号在 [HEADER] 里。**改动段落语义（缩进/对齐/run 含义）必须升版本**，
 * 否则老缓存会被新代码按新语义解读，表现为「改了代码但真机没变」。
 * P2-7 新增 `kind|bleed|widthPct|role` 四个字段 ⇒ 版本 `#EPUBP1` → `#EPUBP2`
 * （老缓存直接读不出来 = 命中不到，自动重算，正是我们要的）。
 */
object EpubStructuredContent {

    const val HEADER = "#EPUBP2"

    private const val KIND_META = "P"
    private const val KIND_RUN = "R"

    /** 编码后的第一行之后必须跟一行 `#base=`，用于诊断「缓存是不是按另一个字号算的」 */
    private const val BASE_PREFIX = "#base="

    fun encode(paragraphs: List<EpubParagraph>, baseTextSizePx: Float): String {
        val sb = StringBuilder(paragraphs.size * 48)
        sb.append(HEADER).append('\n')
        sb.append(BASE_PREFIX).append(baseTextSizePx).append('\n')
        paragraphs.forEach { paragraph ->
            sb.append(KIND_META).append('|')
                .append(paragraph.type.name).append('|')
                .append(paragraph.level).append('|')
                .append(paragraph.indentEm.num()).append('|')
                .append(paragraph.align.name).append('|')
                .append(paragraph.spaceBeforeEm.num()).append('|')
                .append(paragraph.spaceAfterEm.num()).append('|')
                .append(paragraph.sizeScale.num()).append('|')
                .append(paragraph.color?.toString().orEmpty()).append('|')
                .append(if (paragraph.hardBreak) '1' else '0').append('|')
                .append(paragraph.className.enc()).append('|')
                .append(paragraph.imageSrc.enc()).append('|')
                // P2-7：图片块语义 / 出血边 / 宽度比例 / 段落角色
                .append(paragraph.imageKind.name).append('|')
                .append(paragraph.bleedEdges).append('|')
                .append(paragraph.widthPercent.num()).append('|')
                .append(paragraph.role.name)
                .append('\n')
            // 正文里的换行在 builder 阶段已被折叠掉；这里兜一道，避免破坏行式结构
            sb.append(paragraph.text.replace('\n', ' ').replace('\r', ' ')).append('\n')
            paragraph.runs.forEach { run ->
                sb.append(KIND_RUN).append('|')
                    .append(run.start).append('|')
                    .append(run.end).append('|')
                    .append(if (run.bold) '1' else '0').append('|')
                    .append(if (run.italic) '1' else '0').append('|')
                    .append(run.sizeScale.num()).append('|')
                    .append(run.color?.toString().orEmpty()).append('|')
                    .append(if (run.underline) '1' else '0').append('|')
                    .append(run.link.enc())
                    .append('\n')
            }
        }
        return sb.toString()
    }

    /**
     * 反序列化。**对坏数据必须容错到「能读多少读多少」** ——
     * 缓存文件可能被旧版本写入、可能被用户手动改过、也可能写到一半被 kill，
     * 抛异常会让整章打不开（连降级回静态排版的机会都没有）。
     */
    fun decode(raw: String): List<EpubParagraph> {
        // BOM / CRLF 防御：缓存文件可能被用户拷到 Windows 上编辑过（工具链、备份恢复）
        val normalized = raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        if (!normalized.startsWith(HEADER)) return emptyList()
        val lines = normalized.split('\n')
        val result = ArrayList<EpubParagraph>()
        var i = 1
        // 跳过 #base= 之类的元信息行
        while (i < lines.size && lines[i].startsWith('#')) i++
        while (i < lines.size) {
            val line = lines[i]
            if (!line.startsWith("$KIND_META|")) {
                i++
                continue
            }
            val fields = line.split('|')
            i++
            if (i >= lines.size) break
            val text = lines[i]
            i++
            val runs = ArrayList<EpubRun>()
            while (i < lines.size && lines[i].startsWith("$KIND_RUN|")) {
                parseRun(lines[i])?.let { runs += it }
                i++
            }
            parseParagraph(fields, text, runs)?.let { result += it }
        }
        return result
    }

    private fun parseParagraph(
        fields: List<String>,
        text: String,
        runs: List<EpubRun>
    ): EpubParagraph? {
        // fields[0] == "P"，之后 11 个字段（P2-7 起 15 个）
        if (fields.size < 16) return null
        return runCatching {
            EpubParagraph(
                type = EpubParaType.valueOf(fields[1]),
                level = fields[2].toIntOrNull() ?: 0,
                indentEm = fields[3].toFloatOrNull() ?: 0f,
                /* 🔴 align 无效**不能丢整段**：丢段等于丢正文（守恒直接破坏）。
                 * 枚举名一旦改名/加值，老缓存里的对齐字段就会失效 —— 那种情况该退化成
                 * 默认对齐继续显示，而不是让整章少几段。`type` 则必须严格：它决定绘制路径，
                 * 猜错了会画出错误的行（图片段当文本画、HR 段当正文画），宁可丢这一段。 */
                align = runCatching { EpubParaAlign.valueOf(fields[4]) }
                    .getOrDefault(EpubParaAlign.JUSTIFY),
                spaceBeforeEm = fields[5].toFloatOrNull() ?: 0f,
                spaceAfterEm = fields[6].toFloatOrNull() ?: 0f,
                sizeScale = fields[7].toFloatOrNull() ?: 1f,
                color = fields[8].toIntOrNull(),
                hardBreak = fields[9] == "1",
                className = fields[10].dec(),
                imageSrc = fields[11].dec(),
                /* 与 align 同理：`kind` 只影响「怎么画这张图」，无效值退化成普通图，
                 * `role` 只影响留白方向。**不能丢段** —— 一张图丢了就是丢内容。 */
                imageKind = runCatching { EpubImageKind.valueOf(fields[12]) }
                    .getOrDefault(EpubImageKind.PLAIN),
                bleedEdges = fields[13].toIntOrNull() ?: 0,
                widthPercent = fields[14].toFloatOrNull() ?: 0f,
                role = runCatching { EpubParaRole.valueOf(fields[15]) }
                    .getOrDefault(EpubParaRole.BODY_TEXT),
                text = text,
                runs = runs
            )
        }.getOrNull()
    }

    private fun parseRun(line: String): EpubRun? {
        val f = line.split('|')
        if (f.size < 9) return null
        return runCatching {
            EpubRun(
                start = f[1].toInt(),
                end = f[2].toInt(),
                bold = f[3] == "1",
                italic = f[4] == "1",
                sizeScale = f[5].toFloatOrNull() ?: 1f,
                color = f[6].toIntOrNull(),
                underline = f[7] == "1",
                link = f[8].dec()
            )
        }.getOrNull()
    }

    /**
     * 章节纯文本（用于守恒断言与搜索/朗读降级）。
     *
     * 语义与 `BookContent.textList.joinToString("")` 一致：段间不加分隔符 ——
     * 因为排版时每段末尾本来就吃掉一个 `\n`（`isParagraphEnd`），
     * 这里再加分隔符会让两边对不上。
     */
    fun joinText(paragraphs: List<EpubParagraph>): String =
        paragraphs.joinToString("") { it.text }

    /**
     * 缓存文件名后缀。
     *
     * 四个维度都必须进 key：
     * - **字号**：书里若用绝对 `px` 字号，`sizeScale` 与 `indentEm` 的折算基准会变；
     * - **样式来源**（[EpubLayoutSource.cacheTag]）：三态产出的 `indentEm`/`align`/
     *   `sizeScale` 互不兼容，共用缓存会出现「切了开关但排版不变」；
     * - **缩进**：`SETTINGS` 态的 `indentEm` 直接来自阅读器缩进设置，改设置不换桶
     *   就是读到旧缩进（用户视角 = 设置失效）；
     * - **对齐**：`SETTINGS` 态同理（两端对齐开关切到 `START` 也必须重新生成）。
     *
     * `BOOK`/`MIXED` 态缩进对齐来自书籍，值为常量，桶不会因此增多。
     * 字号取整到 px，避免小数抖动造出无数个桶。
     */
    fun cacheSuffix(
        baseTextSizePx: Float,
        source: EpubLayoutSource,
        defaultIndentEm: Float = 2f,
        defaultAlign: EpubParaAlign = EpubParaAlign.JUSTIFY,
        /**
         * 「删除注音」开关（`Book.getDelTag(Book.rubyTag)`）。
         *
         * 它直接改 builder 的输入（`<rt>/<rp>` 删不删），产出文本不同 ⇒ 必须进桶，
         * 否则用户关掉「删除注音」后仍读到删过注音的缓存，症状是「设置了没反应」。
         * 默认 false 时**不改变既有桶名**（老缓存的格式和当时一致，可继续命中）。
         */
        delRuby: Boolean = false
    ): String =
        "s${baseTextSizePx.toInt()}${source.cacheTag}" +
            "i${defaultIndentEm.toInt()}${defaultAlign.name.first()}" +
            (if (delRuby) "r" else "")

    /** 稳定输出：去掉浮点尾巴（`2.0` 而不是 `2.0000001`），也让缓存 diff 更可读 */
    private fun Float.num(): String {
        val rounded = Math.round(this * 1000f) / 1000f
        return if (rounded == rounded.toLong().toFloat()) {
            rounded.toLong().toString() + ".0"
        } else {
            rounded.toString()
        }
    }

    private fun String?.enc(): String {
        if (this.isNullOrEmpty()) return ""
        return URLEncoder.encode(this, "UTF-8")
    }

    private fun String.dec(): String? {
        if (isEmpty()) return null
        return runCatching { URLDecoder.decode(this, "UTF-8") }.getOrDefault(this)
    }
}
