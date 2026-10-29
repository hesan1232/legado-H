package io.legado.app.ui.book.read.page.provider

/**
 * 禁则字符表（禁首 / 禁尾）—— **断行、压缩、绘制三层共用的唯一真值来源**。
 *
 * A4（2026-10-28）按 W3C CLREQ（中文排版需求）重写为**码点表**：
 * - 闭标点（禁行首）35 个：、。，．：；？！）］｝〉》」』】〕〗〙〛”’»›…‥％‰℃々・･｡､ー
 * - 开标点（禁行尾）18 个：〈《「『【〔〖〘〚“ ‘ « ‹ （［｛｟｢
 * - 另含 11 个 ASCII 闭标点（, . : ; ? ! ) ] } > %）与 4 个 ASCII 开标点（( [ { <）
 *
 * 相比上游三处修正：
 * 1. 上游 `prePanc` 里 `"‘"` 重复两次、且缺 `『 〈 〔 ｛ ［ ﹃`；
 * 2. 上游 `postPanc` 缺 `』 〕 〉 » ％ ‰ ℃ … ‥ ー`—— `…` 断在行首极难看，属必修；
 * 3. 上游用 `Set<String>` 逐簇判等，现在以**码点**为键（`Set<Int>`）：多码点簇（组合符、
 *    零宽连接）不会再因为"整串不等"而漏判。
 *
 * 🔴 表只有这一份。断行（[LineBreaker]）、压缩（[LineCompressor]）、绘制适配
 * （[PaintLineMetrics]）、旧断行器（`ZhLayout`）全部读这里，别在别处再写一份。
 */
internal object PunctSets {

    /**
     * 禁行首（闭标点 / 后置标点）：不许出现在行首 ⇒ 只能押到上一行、收进或悬挂。
     *
     * 全角/中文标点（35）：
     * 、。，．：；？！ 这些是最基础的句读；）］｝〉》」』】〕〗〙〛 是成对符号的右半；
     * ”’ 是引号右半；» › 是西文引号右半；… ‥ 省略号（**上游缺失，最刺眼的一个**）；
     * ％ ‰ ℃ 是"后置单位符"（CLREQ 归入禁首）；々 叠字记号；・･ 中点；｡､ 半角句读；
     * ー 长音符号（JLREQ 禁首，中文书里偶尔出现，放进来无副作用）。
     */
    private val postCodePoints: Set<Int> = hashSetOf(
        // —— 中文句读 ——
        0x3001, // 、
        0x3002, // 。
        0xFF0C, // ，
        0xFF0E, // ．
        0xFF1A, // ：
        0xFF1B, // ；
        0xFF1F, // ？
        0xFF01, // ！
        // —— 成对符号右半 ——
        0xFF09, // ）
        0xFF3D, // ］
        0xFF5D, // ｝
        0x3009, // 〉
        0x300B, // 》
        0x300D, // 」
        0x300F, // 』
        0x3011, // 】
        0x3015, // 〕
        0x3017, // 〗
        0x3019, // 〙
        0x301B, // 〛
        // —— 引号右半 ——
        0x201D, // ”
        0x2019, // ’
        0x00BB, // »
        0x203A, // ›
        // —— 省略号 / 中点 / 叠字 / 半角 ——
        0x2026, // …
        0x2025, // ‥
        0x3005, // 々
        0x30FB, // ・
        0xFF65, // ･
        0xFF61, // ｡
        0xFF64, // ､
        0x30FC, // ー
        // —— 后置单位符 ——
        0xFF05, // ％
        0x2030, // ‰
        0x2103, // ℃
        // —— ASCII（直接来自上游表，一个没删）——
        0x002C, // ,
        0x002E, // .
        0x003A, // :
        0x003B, // ;
        0x003F, // ?
        0x0021, // !
        0x0029, // )
        0x005D, // ]
        0x007D, // }
        0x003E, // >
        0x0025, // %
    )

    /**
     * 禁行尾（开标点 / 前置标点）：不许出现在行尾 ⇒ 断行时连同它一起下移。
     *
     * 全角/中文（17）：〈《「『【〔〖〘〚 “ ‘ « ‹ （［｛｟｢ + ASCII（4）：( [ { <
     */
    private val preCodePoints: Set<Int> = hashSetOf(
        // —— 成对符号左半 ——
        0x3008, // 〈
        0x300A, // 《
        0x300C, // 「
        0x300E, // 『
        0x3010, // 【
        0x3014, // 〔
        0x3016, // 〖
        0x3018, // 〘
        0x301A, // 〚
        // —— 引号左半 ——
        0x201C, // “
        0x2018, // ‘
        0x00AB, // «
        0x2039, // ‹
        // —— 全角括号 / 半角括号 ——
        0xFF08, // （
        0xFF3B, // ［
        0xFF5B, // ｛
        0xFF5F, // ｟
        0xFF62, // ｢
        // —— ASCII ——
        0x0028, // (
        0x005B, // [
        0x007B, // {
        0x003C, // <
    )

    /**
     * 簇判定：**簇内任一码点命中即算**。
     *
     * 正常簇都是单码点（`measureTextSplit` 按字符切）；只有组合符、零宽连接符会把多个码点
     * 并进一簇（`…` + U+20DE 组合包围符）。上游用 `words[i] in postPanc` 整串匹配，这种簇
     * **永远判不上**（=> 省略号 + 组合符会漏禁首）。改成逐码点扫描后，判定与"簇里有几个码点"无关。
     *
     * 反例不存在：`measureTextSplit` 不会把两个基字符并进同一簇，所以一个簇里不可能同时
     * 出现开标点和闭标点。
     */
    fun isPost(cluster: String): Boolean {
        if (cluster.isEmpty()) return false
        var i = 0
        while (i < cluster.length) {
            val cp = cluster.codePointAt(i)
            if (postCodePoints.contains(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    fun isPre(cluster: String): Boolean {
        if (cluster.isEmpty()) return false
        var i = 0
        while (i < cluster.length) {
            val cp = cluster.codePointAt(i)
            if (preCodePoints.contains(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    fun isPostCodePoint(codePoint: Int): Boolean = postCodePoints.contains(codePoint)

    fun isPreCodePoint(codePoint: Int): Boolean = preCodePoints.contains(codePoint)

    /** 只读视图，供单测/探针核对覆盖度（A4 换表后用它锁条数） */
    val postClusters: Set<Int> get() = postCodePoints

    val preClusters: Set<Int> get() = preCodePoints

    /** 闭标点码点数（单测锁 46：35 中文 + 11 ASCII） */
    val postSize: Int get() = postCodePoints.size

    /** 开标点码点数（单测锁 22：18 中文 + 4 ASCII） */
    val preSize: Int get() = preCodePoints.size
}
