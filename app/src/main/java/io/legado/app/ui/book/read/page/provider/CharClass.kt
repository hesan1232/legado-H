package io.legado.app.ui.book.read.page.provider

/**
 * 字符分类（A4）—— 只服务**中西文间距**这一条规则，与禁则表（[PunctSets]）分工明确：
 * 禁则回答"能不能出现在行首/行尾"，分类回答"这对相邻字符之间要不要插 0.25em"。
 *
 * 为什么按码点而不是按 `Char`：增补平面汉字（U+20000 起）、emoji、以及组合符都会被
 * `Char` 判成代理对。`measureTextSplit` 已经按码点切簇，这里跟着走就不会分叉。
 *
 * 🔴 分类范围刻意收窄（见 W3C CLREQ §3.1.1 "中西文混排"）：
 * - 只有**汉字/假名**与**拉丁字母/数字**之间才加间距；
 * - 拉丁 ↔ 数字（`A1`）、拉丁词内的字母之间（`ab`）不加 —— 加了会把单词拆散；
 * - 全角数字（`０-９`）、全角字母（`Ａ-Ｚ`）算"宽"，与汉字同侧，不加间距。
 */
internal object CharClass {

    const val OTHER = 0

    /** 汉字（含扩展 A、兼容区、CJK 统一汉字） */
    const val HAN = 1

    /** 假名（平假名、片假名、片假名语音扩展） */
    const val KANA = 2

    /** 拉丁字母（含拉丁补充、全角字母不算 —— 全角与汉字同侧） */
    const val LATIN = 3

    /** 数字（仅半角；全角数字与汉字同侧） */
    const val DIGIT = 4

    /** 空白（半角空格、全角空格） */
    const val SPACE = 5

    fun of(codePoint: Int): Int = when {
        // 汉字：基本区 + 扩展 A + 兼容区 + 々/〇
        codePoint in 0x4E00..0x9FFF -> HAN
        codePoint in 0x3400..0x4DBF -> HAN
        codePoint in 0xF900..0xFAFF -> HAN
        codePoint in 0x20000..0x2FA1F -> HAN
        codePoint == 0x3005 || codePoint == 0x3007 -> HAN
        // 假名
        codePoint in 0x3040..0x30FF -> KANA
        codePoint in 0x31F0..0x31FF -> KANA
        // 拉丁字母
        codePoint in 0x0041..0x005A || codePoint in 0x0061..0x007A -> LATIN
        codePoint in 0x00C0..0x024F -> LATIN
        // 数字
        codePoint in 0x0030..0x0039 -> DIGIT
        // 空白
        codePoint == 0x20 || codePoint == 0x3000 -> SPACE
        else -> OTHER
    }

    /** 汉字/假名 —— 需要与拉丁、数字拉开间距的一侧 */
    fun isWide(codePoint: Int): Boolean {
        val c = of(codePoint)
        return c == HAN || c == KANA
    }

    /** 拉丁/数字 —— 需要与汉字拉开间距的另一侧 */
    fun isNarrowLetter(codePoint: Int): Boolean {
        val c = of(codePoint)
        return c == LATIN || c == DIGIT
    }
}

/**
 * 中西文间距（A4）—— Reeden §4.3「汉字 ↔ 拉丁/数字 0.25em，可拉伸」。
 *
 * 实现方式是**把间距并进前一个字符的 advance**，而不是在绘制层插空：
 * 1. 断行、压缩、绘制、两端对齐全都读同一份 `widths` ⇒ 不存在"断行以为有间距、画的时候没有"；
 * 2. 不产生额外列 ⇒ `chapterPosition` / 选择 / 搜索 / TTS 的字符偏移完全不变（P0-4 硬约束）；
 * 3. 对齐时它天然是可拉伸间隙（[Justify] 把它算进可拉伸集合）。
 *
 * 🔴 为什么记在**前一个字符**上：这样 `measureTextSplit` 的簇宽直接带上间距，
 * 后继簇起点自然右移；记在后一个字符上会让行首簇带上左侧间距（行首缩进会多 0.25em）。
 *
 * 🔴 占位符（`srcReplaceStr` / `reviewStr`）跳过：它们的宽度由 `reviewCharWidth` 单独定，
 * 加上间距会让图片占位/段评气泡的列宽与真实绘制宽度不一致。
 */
internal object CjkSpacing {

    /** 间距量（em）。Reeden §4.3 / 快看、多看都是 0.25em */
    const val EM = 0.25f

    /** 占位符码点（`袮` / `꧁`） */
    private val skipCodePoints = intArrayOf(
        ChapterProvider.srcReplaceStr.codePointAt(0),
        ChapterProvider.reviewStr.codePointAt(0),
    )

    /**
     * 在字符级宽度数组上叠加中西间距（原地修改）。
     *
     * @param text 段落原文（与 `widths` 一一对应，`widths.size >= text.length`）
     * @param widths `getTextWidthsCompat` 的输出，下标 = **字符**下标
     * @param em 全角字宽（`paint.textSize`）
     * @return 实际插入的间距个数（探针/单测用）
     */
    fun apply(text: CharSequence, widths: FloatArray, em: Float): Int {
        val length = text.length
        if (length < 2 || em <= 0f) return 0
        val gap = EM * em
        var count = 0
        var i = 0
        var prevCp = -1
        var prevCharIndex = -1
        while (i < length) {
            val cp = Character.codePointAt(text, i)
            if (prevCp >= 0 && needsGap(prevCp, cp)) {
                val at = prevCharIndex
                if (at in widths.indices) {
                    widths[at] += gap
                    count++
                }
            }
            prevCp = cp
            prevCharIndex = i
            i += Character.charCount(cp)
        }
        return count
    }

    /** 只判"这一对相邻码点之间要不要加间距"（单测直接打这里，不用造 widths） */
    fun needsGap(left: Int, right: Int): Boolean {
        if (left == right) {
            // 汉字挨汉字、拉丁挨拉丁都不加；同一占位符相邻也不加
            return false
        }
        if (left in skipCodePoints || right in skipCodePoints) return false
        val leftWide = CharClass.isWide(left)
        val rightWide = CharClass.isWide(right)
        if (leftWide == rightWide) return false
        // 宽的一侧必须是汉字/假名，窄的一侧必须是字母/数字（标点、符号不加）
        return if (leftWide) {
            CharClass.isNarrowLetter(right)
        } else {
            CharClass.isNarrowLetter(left)
        }
    }
}
