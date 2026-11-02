package io.legado.app.ui.book.read.page.entities.column

import android.graphics.Canvas
import android.os.Build
import android.text.TextPaint
import androidx.annotation.Keep
import io.legado.app.help.TextViewTagHandler.Companion.HR_PLACE_CHAR
import io.legado.app.help.TextViewTagHandler.Companion.HR_PLACE_STR
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.ui.book.read.page.ContentTextView
import io.legado.app.ui.book.read.page.entities.TextLine
import io.legado.app.ui.book.read.page.entities.TextLine.Companion.emptyTextLine
import io.legado.app.ui.book.read.page.provider.ChapterProvider

/**
 * 带html样式的文字列
 */
@Keep
data class TextHtmlColumn(
    override var start: Float,
    override var end: Float,
    override val charData: String,
    val mTextSize: Float,
    val mTextColor: Int?,
    val linkUrl: String?,
    /* P4-13：`<usehtml>` 这条 Span 通路此前只认字号/字色/链接三种 span，
     * `<b>/<i>/<u>` 在 androidx 里是 StyleSpan / UnderlineSpan，被整条丢掉
     * ⇒ 书源按「老版本也能看的写法」输出 `**粗体**` 结构，读者却看不到粗细差别。
     * 三个标志都由 [TextChapterLayout.setTypeHtml] 逐字判定（整行无 span 时零开销）。 */
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    /* P4-28：结构化 `<hr>` 自己的样子。
     *
     * 旧实现固定画 `drawRect(start, 0, end, 3f, textPaint)` —— 线宽 3px 写死、颜色跟着
     * 正文文字色走。制作说明页 `.box-line{border: dotted #A2906A; border-width:1px 0 0 0}`
     * 于是被画成一根 3px 的近黑实线（夜间还会反成白色）。
     *
     * 现在由排版层把 `<hr>` **自己的盒子**上的 `border-top` 宽度与颜色传进来；
     * 压平路径（`setTypeHtml`）不传，保持旧行为。 */
    val hrWidthPx: Float = 3f,
    val hrColor: Int? = null
) : TextBaseColumn {

    override var textLine: TextLine = emptyTextLine

    private val textPaint: TextPaint by lazy {
        TextPaint(ChapterProvider.contentPaint).apply {
            textSize = mTextSize
            /* 粗体/斜体是**列常量**，建 paint 时设一次即可。
             * 斜体用 skew 而不是 Typeface.ITALIC：中文字体大多没有真斜体字形，
             * Typeface.ITALIC 会退化成「没有效果」，skew 至少能看出倾斜。 */
            isFakeBoldText = bold
            textSkewX = if (italic) -0.25f else 0f
        }
    }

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

    override fun draw(view: ContentTextView, canvas: Canvas) {
        val y = textLine.lineBase - textLine.lineTop
        if (linkUrl != null) {
            textPaint.run {
                color = ReadBookConfig.textAccentColor
                isUnderlineText = true
            }
            drawText(view, canvas, y, textPaint)
            return
        }
        textPaint.run {
            color = if (textLine.isReadAloud || isSearchResult) {
                ReadBookConfig.textAccentColor
            } else {
                mTextColor ?: ReadBookConfig.textColor
            }
            /* 链接分支直接 return 了，所以这里只处理 `<u>`：
             * 两者视觉相同（下划线 + 强调色），但 `<u>` 不该被当成链接着色。 */
            isUnderlineText = underline
        }
        drawText(view, canvas, y, textPaint)
    }

    private fun drawText(view: ContentTextView, canvas: Canvas, y: Float, textPaint: TextPaint) {
        if (charData == HR_PLACE_STR) {
            /* P4-28：分隔线用 `<hr>` 自己盒子上的 `border-top`（宽度 + 颜色）。
             * 书里没写就退回旧的「3px + 文字色」。 */
            textPaint.color = hrColor ?: textPaint.color
            canvas.drawRect(start, 0f, end, hrWidthPx.coerceAtLeast(1f), textPaint)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            val letterSpacing = textPaint.letterSpacing * textPaint.textSize
            val letterSpacingHalf = letterSpacing * 0.5f
            canvas.drawText(charData, start + letterSpacingHalf, y, textPaint)
        } else {
            canvas.drawText(charData, start, y, textPaint)
        }
        if (selected) {
            canvas.drawRect(start, 0f, end, textLine.height, view.selectedPaint)
        }
    }

}
