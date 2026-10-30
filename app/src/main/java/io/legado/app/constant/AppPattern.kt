package io.legado.app.constant

import java.util.regex.Pattern

@Suppress("RegExpRedundantEscape", "unused")
object AppPattern {
    val JS_PATTERN: Pattern =
        Pattern.compile("<js>([\\w\\W]*?)</js>|@js:([\\w\\W]*)", Pattern.CASE_INSENSITIVE)
    val WebJS_PATTERN: Pattern =
        Pattern.compile("@webjs:([\\w\\W]{5,})", Pattern.CASE_INSENSITIVE)
    val EXP_PATTERN: Pattern = Pattern.compile("\\{\\{([\\w\\W]*?)\\}\\}")

    //匹配格式化后的图片格式
    val imgPattern: Pattern = Pattern.compile("<img[^>]*src=\"([^\"]*(?:\"[^>]+\\})?)\"[^>]*>")

    //匹配自定义html格式字符串
    val useHtmlRegex = Regex("<usehtml>.*?</usehtml>", RegexOption.DOT_MATCHES_ALL) //.包含换行

    /**
     * `<style>`/`<script>` **整块**（含内容）。
     *
     * 🔴 为什么必须整块删：`HtmlFormatter` 的格式化只剥标签、不剥文本
     * （`notImgHtmlRegex` 只匹配 `<...>`），所以正文里内联的
     * `<style>p{text-indent:2em}</style>` 会变成正文里的一行
     * `p{text-indent:2em}` —— 用户看到的是「书源返回的 CSS 变成乱码」。
     * 有的书源用 `@html:` 取整段 HTML，或者站点把样式写在正文容器里，都会踩到。
     *
     * 反向引用 `\1` 保证开闭标签同名（`<style>…</script>` 这种畸形串不乱删）。
     * 惰性量词 + `[\s\S]` 是因为 CSS 常带换行，`.` 默认不匹配换行。
     */
    val styleScriptRegex = Regex(
        "<(style|script)\\b[^>]*>[\\s\\S]*?</\\1\\s*>",
        RegexOption.IGNORE_CASE
    )

    //dataURL图片类型
    val dataUriRegex = Regex("^data:.*?;base64,(.*)")
    //提取标题中的段评
    val imgRegex = Regex("(.*)((?:data|https?):[\\s\\S]+)$")
    //匹配章节信息中的字数
    val wordCountRegex = Regex("(?:^|字数[：:、]?|\\s+)([0-9万千百\\.]{1,6}字)")

    //正文不计入字数的字符
    val noWordCountRegex = Regex("[\\s\\u200B-\\u200F\\uFEFF]")

    //提取链接中的域名
    val domainRegex = Regex("^https?://([^:/]+)",RegexOption.IGNORE_CASE)

    val nameRegex = Regex("\\s+作\\s*者.*|\\s+\\S+\\s+著")
    val authorRegex = Regex("^\\s*作\\s*者[:：\\s]+|\\s+著")
    val fileNameRegex = Regex("[\\\\/:*?\"<>|.]")
    val fileNameRegex2 = Regex("[\\\\/:*?\"<>|]")
    val splitGroupRegex = Regex("[,;，；]")
    val titleNumPattern: Pattern = Pattern.compile("(第)(.+?)(章)")

    //书源调试信息中的各种符号
    val debugMessageSymbolRegex = Regex("[⇒◇┌└≡]")

    //本地书籍支持类型
    val bookFileRegex = Regex(".*\\.(txt|epub|umd|pdf|mobi|azw3|azw)", RegexOption.IGNORE_CASE)
    //压缩文件支持类型
    val archiveFileRegex = Regex(".*\\.(zip|rar|7z)$", RegexOption.IGNORE_CASE)

    /**
     * 所有标点
     */
    val bdRegex = Regex("(\\p{P})+")

    /**
     * 换行
     */
    val rnRegex = Regex("[\\r\\n]")

    /**
     * 不发音段落判断
     */
    val notReadAloudRegex = Regex("^(\\s|\\p{C}|\\p{P}|\\p{Z}|\\p{S})+$")

    val xmlContentTypeRegex = "(application|text)/\\w*\\+?xml.*".toRegex()

    val semicolonRegex = ";".toRegex()

    val equalsRegex = "=".toRegex()

    val spaceRegex = "\\s+".toRegex()

    val regexCharRegex = "[{}()\\[\\].+*?^$\\\\|]".toRegex()

    val LFRegex = "\n".toRegex()
}
