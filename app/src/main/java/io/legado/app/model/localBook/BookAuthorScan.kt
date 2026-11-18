package io.legado.app.model.localBook

import org.jsoup.Jsoup

/**
 * 本地书的作者兜底解析（EPUB 正文 / TXT 开头）。
 *
 * OPF（`content.opf`）里的 `dc:creator` 是唯一权威来源，但多看/自制书很常见
 * **整份 metadata 里一个作者字段都没有** —— 道诡异仙那本就是这样：
 *
 * ```xml
 * <metadata>
 *     <meta name="duokan-body-font" content="DK-SONGTI"/>
 *     <dc:language>zh-CN</dc:language>
 *     <dc:title>道诡异仙</dc:title>
 *     ...
 * </metadata>
 * ```
 *
 * 此时 `metadata.authors` 为空，`EpubFile.upBookInfo` 只能保留文件名分析出来的作者，
 * 而文件名往往只有书名 ⇒ 书架上只剩书名。真正的作者写在版权页正文里：
 *
 * ```html
 * <p class="zzsm2">狐尾的笔·著</p>
 * ```
 *
 * 所以这里补一条「正文兜底」：只在 OPF 完全没给出作者时才读，且只读书的前几页。
 *
 * 全部是纯函数，便于单测（[BookAuthorScanTest]）。
 */
object BookAuthorScan {

    /** 候选作者名长度上限，超了基本是把整段说明当成名字了 */
    private const val MAX_AUTHOR_LEN = 24

    /** 块级元素：只有叶子块的文本才是一「行」 */
    private const val BLOCK_SELECTOR =
        "h1,h2,h3,h4,h5,h6,p,div,li,td,dd,dt,blockquote,section,article"

    /** 明显不是人名/笔名的词，命中即丢 */
    private val NOISE_WORDS = arrayOf(
        "制作", "排版", "校对", "录入", "扫描", "整理", "声明", "版权", "出版", "发行",
        "编辑", "责编", "主编", "封面", "插图", "设计", "网站", "电子书", "isbn",
        "http", "www.", ".com", ".net", "出版社", "版权所有", "仅供", "转载",
        "anonymous"
    )

    /** 表示「没有作者」的占位词，要整串相等才算（否则「无衣」这种笔名会被误杀） */
    private val EMPTY_AUTHOR_WORDS = arrayOf("未知", "佚名", "暂无", "无", "作者", "n/a")

    /** `作者：xxx`（整行） */
    private val AUTHOR_LINE = Regex("""^作\s*者\s*[：:．.]\s*(.+)$""")

    /** 行内出现的 `作者：xxx`，名字里不能有空白和标点 */
    private val AUTHOR_INLINE = Regex(
        """作\s*者\s*[：:]\s*([^\s，,。；;、：:（）()\[\]【】<>《》\"“”']{1,24})"""
    )

    /** `xxx著` / `xxx·著`（整行，允许尾部带括注） */
    private val ZHU_LINE = Regex(
        """^([^\s，,。；;、：:（）()\[\]【】<>《》\"“”']{1,24})\s*[·・•‧⋅∙]?\s*著\s*(?:[（(].*)?$"""
    )

    /** 以「著」结尾的任意行（可能是「书名 作者 著」挤在一行） */
    private val ENDS_WITH_ZHU = Regex("""著\s*(?:[（(].*)?$""")

    /** 名字的分隔符（用于把「书名 作者 著」拆开） */
    private val NAME_SPLITTER = Regex("""[\s·・•‧⋅∙]+""")

    /**
     * 从 OPF 给的一堆候选里挑作者，返回清洗后的名字，全部不可用时返回 null。
     * 顺序即优先级：`dc:creator` → `dc:contributor` → `meta name="author"` → `property=*creator*`。
     */
    fun pickAuthor(candidates: List<String?>, bookName: String = ""): String? {
        for (candidate in candidates) {
            val cleaned = clean(candidate) ?: continue
            if (isBookName(cleaned, bookName)) continue
            return cleaned
        }
        return null
    }

    /**
     * 从正文行里找作者。命中返回名字，否则 null。
     *
     * 只认三种形态，避免把正文第一句当作者：
     * - `作者：xxx`
     * - `xxx 著` / `xxx·著`
     * - 行内 `作者：xxx`
     */
    fun fromLines(lines: List<String>, bookName: String = ""): String? {
        for (raw in lines) {
            val line = normalize(raw)
            if (line.isEmpty() || line.length > 60) continue
            AUTHOR_LINE.find(line)?.let { match ->
                clean(match.groupValues[1])?.takeIf { !isBookName(it, bookName) }?.let { return it }
            }
            ZHU_LINE.find(line)?.let { match ->
                clean(match.groupValues[1])?.takeIf { !isBookName(it, bookName) }?.let { return it }
            }
            if (ENDS_WITH_ZHU.containsMatchIn(line)) {
                // 「道诡异仙 狐尾的笔·著」这种一行写完的
                val tail = line.replace(ENDS_WITH_ZHU, "").trim()
                val seg = tail.split(NAME_SPLITTER).lastOrNull { it.isNotBlank() }
                clean(seg)?.takeIf { !isBookName(it, bookName) }?.let { return it }
            }
            AUTHOR_INLINE.find(line)?.let { match ->
                clean(match.groupValues[1])?.takeIf { !isBookName(it, bookName) }?.let { return it }
            }
        }
        return null
    }

    /**
     * 把一页 XHTML 拆成「行」：取叶子块级元素的文本，没有块级元素时退回整页文本。
     * 只保留短行，正文长段落对找作者没用，还能省内存。
     */
    fun linesFromHtml(html: String, maxLines: Int = 80): List<String> {
        if (html.isBlank() || html.length > 400_000) return emptyList()
        val doc = runCatching { Jsoup.parse(html) }.getOrNull() ?: return emptyList()
        doc.select("script,style,title").remove()
        val body = doc.body() ?: return emptyList()
        val result = ArrayList<String>(16)
        for (block in body.select(BLOCK_SELECTOR)) {
            /* 🔴 Jsoup 的 `Element.select()` **包含元素自身**（`p.select("p")` 返回 `[p]`），
             * 所以判「还有块级后代」必须把自己排除掉 —— 否则每个块都以为自己有子块、
             * 全被跳过，最后退化成整页一整行，作者和「制作排版：xxx」糊在一起。 */
            if (block.select(BLOCK_SELECTOR).any { it !== block }) continue
            val text = normalize(block.text())
            if (text.isEmpty()) continue
            result.add(text.take(120))
            if (result.size >= maxLines) return result
        }
        if (result.isEmpty()) {
            val text = normalize(body.text())
            if (text.isNotEmpty()) result.add(text.take(400))
        }
        return result
    }

    /** 一页 XHTML 里直接找作者 */
    fun fromHtml(html: String, bookName: String = ""): String? =
        fromLines(linesFromHtml(html), bookName)

    /**
     * 清洗候选作者：去 NBSP/全角空格、去 `作者：` 前缀、去 `·著` 尾巴、去首尾标点。
     * 清洗后为空或明显不是人名（含「制作」「排版」等）时返回 null。
     */
    fun clean(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        var s = normalize(raw)
        if (s.isEmpty()) return null
        s = s.replace(Regex("""^作\s*者\s*[：:．.\s]+"""), "")
        // epublib 的 Author.toString() 是 "lastname, firstname"；中文名没空格，
        // firstname 为空 ⇒ 拿到的是 "乌贼, "，把两侧多余的逗号去掉
        s = s.replace(Regex("""^[,\s]+"""), "").replace(Regex("""[,\s]+$"""), "")
        s = s.replace(Regex("""[\s·・•‧⋅∙]*(编著|主编|著|撰|译)$"""), "")
        s = s.trim(' ', ',', '，', '.', '。', '、', ';', '；', ':', '：', '·', '・')
        if (s.isEmpty() || s.length > MAX_AUTHOR_LEN) return null
        if (s.any { it == '<' || it == '>' || it == '\n' || it == '\t' }) return null
        if (s.toDoubleOrNull() != null) return null
        val lower = s.lowercase()
        if (NOISE_WORDS.any { lower.contains(it) }) return null
        if (EMPTY_AUTHOR_WORDS.any { lower == it }) return null
        return s
    }

    /** 全文空白归一：NBSP / 全角空格 / 零宽字符 / 制表换行都压成普通空格 */
    private fun normalize(raw: String): String {
        var s = raw
        for (ch in charArrayOf('\u00A0', '\u3000', '\uFEFF', '\u200B', '\u200C', '\u200D', '\t', '\n', '\r')) {
            s = s.replace(ch, ' ')
        }
        return s.trim().replace(Regex("""\s{2,}"""), " ")
    }

    private fun isBookName(author: String, bookName: String): Boolean {
        if (bookName.isBlank()) return false
        val a = author.trim()
        val b = bookName.trim()
        if (a.isEmpty() || b.isEmpty()) return false
        return a == b || (a.length >= 2 && b.contains(a)) || (b.length >= 2 && a.contains(b))
    }
}
