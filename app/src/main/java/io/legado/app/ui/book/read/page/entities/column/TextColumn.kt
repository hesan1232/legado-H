package io.legado.app.ui.book.read.page.entities.column

import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import androidx.annotation.Keep
import io.legado.app.help.PaintPool
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.model.localBook.EpubFontStore
import io.legado.app.ui.book.read.page.ContentTextView
import io.legado.app.ui.book.read.page.entities.TextLine
import io.legado.app.ui.book.read.page.entities.TextLine.Companion.emptyTextLine
import io.legado.app.ui.book.read.page.provider.ChapterProvider
import io.legado.app.ui.book.read.page.provider.EpubNightTint

/**
 * 文字列
 */
@Keep
data class TextColumn(
    override var start: Float,
    override var end: Float,
    override val charData: String,
) : TextBaseColumn {

    override var textLine: TextLine = emptyTextLine

    override var selected: Boolean = false
        set(value) {
            if (field != value) {
                textLine.invalidate()
            }
            field = value
        }
    override var isSearchResult: Boolean = false
        set(value) {
            if (field != value) {
                textLine.invalidate()
                if (value) {
                    textLine.searchResultColumnCount++
                } else {
                    textLine.searchResultColumnCount--
                }
            }
            field = value
        }

    /**
     * 本字的行内样式（P4-12 / #51）。null = 跟随整行 paint（绝大多数）。
     *
     * 🔴 非 null 会让**整行**退出快绘制（[TextLine.checkFastDraw]），
     * 所以只给「真有样式」的字符建对象 —— 多看模板爱给每个词套 `<span>`，
     * 把无样式的 run 也建出来等于让整本书都走慢绘制。
     */
    var runStyle: RunStyle? = null

    override fun draw(view: ContentTextView, canvas: Canvas) {
        val style = runStyle
        if (style != null && style.needsOwnPaint) {
            drawStyled(view, canvas, style)
            if (selected) {
                canvas.drawRect(start, 0f, end, textLine.height, view.selectedPaint)
            }
            return
        }
        val textPaint = if (textLine.isTitle) {
            ChapterProvider.titlePaint
        } else {
            ChapterProvider.contentPaint
        }
        val textColor = when {
            textLine.isReadAloud || isSearchResult -> ReadBookConfig.textAccentColor
            /* P4-21：书里显式声明的段落文字色（夜间已按通道反色）。
             * 优先级压在朗读/搜索之下 —— 那两个是交互反馈，必须压过一切。 */
            textLine.lineTextColor != 0 -> textLine.lineTextColor
            else -> ReadBookConfig.textColor
        }
        if (textPaint.color != textColor) {
            textPaint.color = textColor
        }
        /* P4-14：文字阴影。`textPaint` 是全局共享对象，
         * `setShadowLayer` 上去了必须在画完清掉 —— 否则后续每一行都带影子。
         * 这里用 try/finally 而不是「后面记得清」：中途抛异常时污染更难查。 */
        val y = textLine.lineBase - textLine.lineTop
        /* P4-7b：内嵌字体。这里用的 `textPaint` 是全局共享对象（长期就这么用的），
         * 所以按需切换后必须恢复 —— 否则下一行（可能是别的字体或系统字体）会继承它。 */
        val typeface = textLine.fontPath?.let { EpubFontStore.typefaceOf(it) }
        val oldTypeface = if (typeface != null) textPaint.typeface else null
        if (typeface != null) {
            textPaint.typeface = typeface
        }
        /* P4-26b：段级字号缩放（CSS `font-size:70%` 等）。断行按缩放后的字号排的
         * 列坐标，这里不缩放字形就是「列窄字大」→ 相邻字叠在一起。
         * 与 typeface 同一套「改共享 paint 必须 finally 恢复」的规矩。 */
        val scale = textLine.lineTextScale
        val oldTextSize = if (scale != 1f) textPaint.textSize else 0f
        if (scale != 1f) {
            textPaint.textSize = oldTextSize * scale
        }
        textLine.textShadow?.let {
            textPaint.setShadowLayer(it.blurPx, it.dxPx, it.dyPx, it.color)
        }
        try {
            drawChar(canvas, textPaint, y)
        } finally {
            if (textLine.textShadow != null) {
                textPaint.clearShadowLayer()
            }
            if (scale != 1f) {
                textPaint.textSize = oldTextSize
            }
        }
        if (typeface != null) {
            textPaint.typeface = oldTypeface
        }
        if (selected) {
            canvas.drawRect(start, 0f, end, textLine.height, view.selectedPaint)
        }
    }

    /**
     * 带行内样式的字（P4-12 / #51）：加粗、斜体、字号、颜色、下划线、链接。
     *
     * ## 为什么必须用临时 paint
     *
     * `ChapterProvider.contentPaint` 是全章共用对象，就地改 `isFakeBoldText`/`textSize`
     * 会让**后面所有字**都跟着变（改造前 `fontPath` 那种「改完再恢复」的写法在这里不够：
     * 一行的每个字样式都可能不同，恢复时机变成每字一次，出错就是整章变粗）。
     *
     * ## 各属性的画法
     *
     * - **加粗**：`isFakeBoldText`（描边加粗）而不是换 `Typeface.DEFAULT_BOLD` ——
     *   内嵌艺术字体多半没有 bold 变体，换家族会直接掉回系统字体，比「不粗」更糟；
     * - **斜体**：`textSkewX = -0.25`（浏览器 oblique 的经典值）。CJK 字体几乎都没有
     *   italic 变体，`Typeface.ITALIC` 同样会掉回系统字体；
     * - **字号**：`textSize * sizeScale`。断行期已经把这一列的字宽按同一比例缩放过，
     *   所以字形与列宽一致，不会压到相邻字；
     * - **颜色**：主题色 > `run.color`？**反过来** —— 朗读/搜索高亮必须压过书籍颜色，
     *   否则「读到哪儿」在红字上完全看不出来；
     * - **下划线**：`isUnderlineText`（`drawText` 会自己画，位置随字号走）。
     */
    private fun drawStyled(view: ContentTextView, canvas: Canvas, style: RunStyle) {
        val base = if (textLine.isTitle) {
            ChapterProvider.titlePaint
        } else {
            ChapterProvider.contentPaint
        }
        val paint = PaintPool.obtain()
        paint.set(base)
        textLine.fontPath?.let { EpubFontStore.typefaceOf(it) }?.let { paint.typeface = it }
        /* P4-26b：`style.sizeScale` 是**相对段落字号**的倍数，而 `base.textSize`
         * 是正文（1.0）字号 —— 段落自身还带着一层段级缩放（CSS 70% 段里的
         * `<b>` 是 0.7×1.0，不是 1.0）。不乘 [TextLine.lineTextScale] 就是
         * 行内带样式的字比周围无样式的字大一整圈。 */
        val combinedScale = textLine.lineTextScale * style.sizeScale
        if (kotlin.math.abs(style.sizeScale - 1f) > 0.001f ||
            kotlin.math.abs(textLine.lineTextScale - 1f) > 0.001f
        ) {
            paint.textSize = base.textSize * combinedScale
        }
        if (style.bold) paint.isFakeBoldText = true
        if (style.italic) paint.textSkewX = -0.25f
        if (style.underline) paint.isUnderlineText = true
        paint.color = when {
            textLine.isReadAloud || isSearchResult -> ReadBookConfig.textAccentColor
            /* P4-21：行内 span 的颜色（`<span style="color:#92EBA8">`）同样上屏，
             * 夜间按通道反色。此前这里只在 `style.color != null` 时用书色，
             * 段落级颜色根本没进 runStyle，所以「制作说明」的浅色字一直不显示 ——
             * 现在段落色走 [TextLine.lineTextColor]，这一层只管比段落更具体的区间。 */
            style.color != null -> EpubNightTint.apply(style.color, AppConfig.isNightTheme)
            textLine.lineTextColor != 0 -> textLine.lineTextColor
            else -> ReadBookConfig.textColor
        }
        /* P4-12：上下标的基线偏移。比例取自浏览器默认观感：
         * 上标抬 0.35em（配合 0.75 号字正好让下标数字的顶齐正文顶），
         * 下标降 0.18em（再低就会踩到下行的上缘）。 */
        var y = textLine.lineBase - textLine.lineTop
        when (style.script) {
            1 -> y -= paint.textSize * 0.35f
            2 -> y += paint.textSize * 0.18f
        }
        /* P4-14：这里的 paint 是从池里借的临时对象，画完即还，
         * 不像共享 paint 那样需要 `clearShadowLayer` 复原。 */
        textLine.textShadow?.let {
            paint.setShadowLayer(it.blurPx, it.dxPx, it.dyPx, it.color)
        }
        drawChar(canvas, paint, y)
        PaintPool.recycle(paint)
    }

    /**
     * 画这个字。
     *
     * API 35 起 `letterSpacing` 会把字形往右挤半个间距，`drawText` 的起点要左移补偿 ——
     * 这个补偿与字号成正比，所以用**当前 paint** 的 `textSize` 算，不能用全局 contentPaint 的。
     */
    private fun drawChar(canvas: Canvas, paint: Paint, y: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            val letterSpacing = paint.letterSpacing * paint.textSize
            canvas.drawText(charData, start + letterSpacing * 0.5f, y, paint)
        } else {
            canvas.drawText(charData, start, y, paint)
        }
    }

}
