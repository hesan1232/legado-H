package io.legado.app.ui.book.read.page.provider

/**
 * 把书籍 CSS 的字距 / 词距折进**字符级宽度数组**（P4-14 / P4-16）。
 *
 * ## 为什么必须折进宽度数组
 *
 * 排版层的所有几何都从 `widthsArray` 长出来：断行（`buildLineSpecs`）、
 * 两端对齐（`Justify`）、列坐标（`addCharsToLine*`）、行宽校验（`checkLineWidth`）。
 * 在绘制阶段才加间距，等于「按不含间距的宽度断行、按含间距的宽度绘制」——
 * 行尾溢出、行尾提前折行、对齐的右边缘对不上，全是这一个根因。
 *
 * 同一个坑在项目里出现过三次：`letter-spacing`、行内 `sizeScale`、`::first-line`
 * 的 `font-size`。凡是**改变字宽**的东西，都必须在这一步之前落定。
 *
 * ## 两个函数的差别
 *
 * - [applyLetterSpacing]：加在**每个**字符上（`letter-spacing` 语义）
 * - [applyWordSpacing]：只加在**空格字符 U+0020** 上（`word-spacing` 语义）
 *
 * 🔴 词距只认 `' '`：Android 的 `Paint.wordSpacing` 就是按空格字形加宽的，
 * 多折一个全角空格（U+3000）或不断行空格（U+00A0）会让绘制与列坐标脱钩 ——
 * 那两种字符在中文书里很常见（首行缩进、制表对齐），一旦脱钩就是整行偏出去。
 *
 * 🔴 首行缩进的占位字符（`indentChars` 个）**一律不加**：它们是占位不是字形。
 * 加宽会让首行起点比预期更靠右，看起来像「多缩进了一点」。
 */
internal object ParagraphSpacing {

    /**
     * 叠加字距。**原地修改** [widths]。
     *
     * @param text 段落原文（与 [widths] 按下标一一对应）
     * @param indentChars 开头有几个缩进占位字符要跳过
     * @param px 作者写的 `letter-spacing`（px，可为负）
     */
    fun applyLetterSpacing(
        text: CharSequence,
        widths: FloatArray,
        indentChars: Int,
        px: Float
    ) {
        if (px == 0f) return
        for (i in indentChars.coerceAtLeast(0) until minOf(text.length, widths.size)) {
            widths[i] = (widths[i] + px).coerceAtLeast(0f)
        }
    }

    /**
     * 叠加词距（只作用于空格）。**原地修改** [widths]。
     *
     * @param px 作者写的 `word-spacing`（px，可为负）
     */
    fun applyWordSpacing(
        text: CharSequence,
        widths: FloatArray,
        indentChars: Int,
        px: Float
    ) {
        if (px == 0f) return
        for (i in indentChars.coerceAtLeast(0) until minOf(text.length, widths.size)) {
            if (text[i] == ' ') {
                widths[i] = (widths[i] + px).coerceAtLeast(0f)
            }
        }
    }
}
