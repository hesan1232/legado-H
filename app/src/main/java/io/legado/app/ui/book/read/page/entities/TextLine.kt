package io.legado.app.ui.book.read.page.entities

import android.annotation.SuppressLint
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Paint.FontMetrics
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.text.TextPaint
import androidx.annotation.Keep
import io.legado.app.help.PaintPool
import io.legado.app.help.book.isImage
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.model.ImageProvider
import io.legado.app.model.ReadBook
import io.legado.app.model.localBook.EpubFontStore
import io.legado.app.model.localBook.epubcss.EpubBackgroundRepeat
import io.legado.app.model.localBook.epubcss.EpubBackgroundSize
import io.legado.app.model.localBook.epubcss.EpubBox
import io.legado.app.model.localBook.epubcss.EpubBoxFrame
import io.legado.app.model.localBook.epubcss.EpubFloatFrame
import io.legado.app.model.localBook.epubcss.EpubSizeValue
import io.legado.app.model.localBook.epubcss.EpubTextShadow
import io.legado.app.model.localBook.epubcss.scaleOf
import io.legado.app.ui.book.read.page.ContentTextView
import io.legado.app.ui.book.read.page.entities.TextPage.Companion.emptyTextPage
import io.legado.app.ui.book.read.page.entities.column.BaseColumn
import io.legado.app.ui.book.read.page.entities.column.TextBaseColumn
import io.legado.app.ui.book.read.page.entities.column.TextColumn
import io.legado.app.ui.book.read.page.provider.BoxAlpha
import io.legado.app.ui.book.read.page.provider.BoxBorderGeometry
import io.legado.app.ui.book.read.page.provider.BoxGroup
import io.legado.app.ui.book.read.page.provider.BoxSeam
import io.legado.app.ui.book.read.page.provider.EpubNightTint
import io.legado.app.ui.book.read.page.provider.ChapterProvider
import io.legado.app.utils.canvasrecorder.CanvasRecorderFactory
import io.legado.app.utils.canvasrecorder.recordIfNeededThenDraw
import io.legado.app.utils.dpToPx

/**
 * 行信息
 */
@Keep
@Suppress("unused", "MemberVisibilityCanBePrivate")
data class TextLine(
    var text: String = "",
    private val textColumns: ArrayList<BaseColumn> = arrayListOf(),
    var lineTop: Float = 0f,
    var lineBase: Float = 0f,
    var lineBottom: Float = 0f,
    var indentWidth: Float = 0f,
    var paragraphNum: Int = 0,
    var chapterPosition: Int = 0,
    var pagePosition: Int = 0,
    val isTitle: Boolean = false,
    var isParagraphEnd: Boolean = false,
    var isImage: Boolean = false,
    var isHtml: Boolean = false,
    var startX: Float = 0f,
    var indentSize: Int = 0,
    var extraLetterSpacing: Float = 0f,
    var extraLetterSpacingOffsetX: Float = 0f,
    var wordSpacing: Float = 0f,
    /**
     * A5：快绘制的**分段边界**（列下标，含 0，升序）。null = 整行等距（单段）。
     *
     * 行内标点折叠 / 行尾退字会让"列间距"在行中变化，整行一次 `drawText`（等距
     * letterSpacing）画不出来。A2 的解法是"有压缩就整行逐列慢绘制"，A5 改成按段绘制：
     * 段内等距（一次 drawText），段间换 letterSpacing ⇒ 绝大多数压缩行仍然是 1~3 次绘制调用。
     *
     * 🔴 行尾收进（只压最后一簇）不产生分段：它不改任何"间隙"，只改行末的声明宽度。
     */
    var runStarts: IntArray? = null,
    /**
     * A5：这一行能不能走快绘制。false = 必须逐列慢绘制。
     *
     * 只有一种情况会置 false：行内既有压缩、又有词间距（`wordSpacing`）——
     * 那时"间隙"由两套机制共同决定（词间距只作用在空格上），无法用单一 letterSpacing 表达，
     * 宁可逐列画也不要把字画错位。
     */
    var fastDrawSafe: Boolean = true,
    var onlyTextColumn: Boolean = true,
) {

    val columns: List<BaseColumn> get() = textColumns
    val charSize: Int get() = text.length
    val lineStart: Float get() = textColumns.firstOrNull()?.start ?: 0f
    val lineEnd: Float get() = textColumns.lastOrNull()?.end ?: 0f
    val chapterIndices: IntRange get() = chapterPosition..chapterPosition + charSize
    val height: Float inline get() = lineBottom - lineTop
    val canvasRecorder = CanvasRecorderFactory.create()
    var searchResultColumnCount = 0
    var isReadAloud: Boolean = false
        set(value) {
            if (field != value) {
                invalidate()
            }
            if (value) {
                textPage.hasReadAloudSpan = true
            }
            field = value
        }
    var textPage: TextPage = emptyTextPage
    var isLeftLine = true

    /**
     * 段落盒子帧（P4-2）。
     *
     * 一个盒子通常跨多行，每行只持有「自己覆盖到的那一段」：
     * [EpubBoxFrame.firstLine] / [lastLine] 决定这一行画不画上下边框与上下圆角。
     * null = 这一段没有盒子（绝大多数正文段），绘制直接短路。
     *
     * 🔴 只能是 `var`，不能进构造参数：行是断行阶段逐个造出来的，
     * 造出来之后才知道自己是盒子的第几行。
     */
    var boxFrame: EpubBoxFrame? = null

    /**
     * 书里为这段显式声明的文字色（ARGB，P4-21）。0 = 书里没写，跟随阅读主题色。
     *
     * 存的是**白天原色**：夜间要按「每通道 255 - 原值」反色（用户实测的多看行为），
     * 而夜间开关是运行时状态 —— 若在排版期就把反色结果写进来，切回白天要整章重排。
     */
    var bookColor: Int = 0

    /**
     * 本行实际该用的「书籍文字色」（已按当前日夜状态反色）。0 = 用主题色。
     *
     * 与 [bookColor] 分开的理由与 [cardTextColor] 那版相同：绘制是逐字的
     * （一个行几十列，每列都会问一次颜色），反色虽便宜也没必要每字算一遍。
     * 每次 [draw] 开头重算一次。
     */
    var lineTextColor: Int = 0

    /**
     * 本行要用的内嵌字体文件路径（P4-7b）。
     *
     * null = 用阅读器设置的正文字体（绝大多数书）。
     *
     * 🔴 存路径而不是 `Typeface` 对象：`TextLine` 会随章节对象一起被重建、
     * 也可能被 `@Keep` 的反射路径碰到，持有一个 native 对象既没好处也不安全。
     * 绘制时经 `EpubFontStore.typefaceOf`（带 LRU）取，命中只是一次 Map 查询。
     */
    var fontPath: String? = null

    /**
     * 本行是否有带行内样式的字（P4-12 / #51）。
     *
     * 有就必须退出快绘制：`drawText` 一次只带一个 paint，画不出「一半加粗一半红色」。
     * 判据是**本行有没有带样式的列**，不是「本段有没有 runs」—— 一段的斜体只在前三个字时，
     * 后面几十行都该继续走快路径。
     */
    var hasRunStyle: Boolean = false

    /**
     * 绕排障碍（P4-3）：浮动图片 / 首字下沉。
     *
     * 只有**段落首行**持有它 —— 障碍跨 N 行，但绘制对象只有一个。
     * 后面 N−1 行的可用宽度已经被排版层收窄，它们不需要知道自己旁边有东西。
     *
     * 🔴 用 List 而不是单个：一段里可以同时有左浮动图 + `::first-letter` 大字，
     * 排版层按两个障碍扣了行宽，绘制却只画一个的话，正文会莫名其妙缩成半栏。
     */
    var floatFrames: List<EpubFloatFrame> = emptyList()

    /**
     * 版心内容区的绝对左边缘（px，相对页面左边缘）；障碍的 x = 它 + `frame.left`。
     *
     * 🔴 必须单独存：`TextPage.drawPage` 已经把画布平移到本行顶部，
     * 行内坐标的 y 起点是 0，但 **x 原点仍是页面左缘**（列坐标也是绝对 x）。
     * [EpubFloatFrame.left] 是「相对版心左缘」，与列坐标不同口径，不能直接用。
     */
    var floatContentStartX: Int = 0

    fun addColumn(column: BaseColumn) {
        if (column !is TextColumn) {
            onlyTextColumn = false
        }
        column.textLine = this
        textColumns.add(column)
    }

    fun addColumns(columns: Collection<BaseColumn>) {
        onlyTextColumn = false
        columns.forEach { column ->
            column.textLine = this
        }
        textColumns.addAll(columns)
    }

    fun getColumn(index: Int): BaseColumn {
        return textColumns.getOrElse(index) {
            textColumns.last()
        }
    }

    fun getColumnReverseAt(index: Int, offset: Int = 0): BaseColumn {
        return textColumns[textColumns.lastIndex - offset - index]
    }

    fun getColumnsCount(): Int {
        return textColumns.size
    }

    fun upTopBottom(durY: Float, textHeight: Float, fontMetrics: FontMetrics) {
        lineTop = ChapterProvider.paddingTop + durY
        lineBottom = lineTop + textHeight
        lineBase = lineBottom - fontMetrics.descent
    }

    fun isTouch(x: Float, y: Float, relativeOffset: Float): Boolean {
        return y > lineTop + relativeOffset
                && y < lineBottom + relativeOffset
                && x >= lineStart
                && x <= lineEnd + 20.dpToPx()
    }

    fun isTouchY(y: Float, relativeOffset: Float): Boolean {
        return y > lineTop + relativeOffset
                && y < lineBottom + relativeOffset
    }

    fun isVisible(relativeOffset: Float): Boolean {
        val top = lineTop + relativeOffset
        val bottom = lineBottom + relativeOffset
        val width = bottom - top
        val visibleTop = ChapterProvider.paddingTop
        val visibleBottom = ChapterProvider.visibleBottom
        val visible = when {
            // 完全可视
            top >= visibleTop && bottom <= visibleBottom -> true
            top <= visibleTop && bottom >= visibleBottom -> true
            // 上方第一行部分可视
            top < visibleTop && bottom > visibleTop && bottom < visibleBottom -> {
                if (isImage) {
                    true
                } else {
                    val visibleRate = (bottom - visibleTop) / width
                    visibleRate > 0.6
                }
            }
            // 下方第一行部分可视
            top > visibleTop && top < visibleBottom && bottom > visibleBottom -> {
                if (isImage) {
                    true
                } else {
                    val visibleRate = (visibleBottom - top) / width
                    visibleRate > 0.6
                }
            }
            // 不可视
            else -> false
        }
        return visible
    }

    fun draw(view: ContentTextView, canvas: Canvas) {
        /* 🔴 P4-43：整块盒子的绘制范围**不是一行**，不能塞进「一行高」的录制位图。
         *
         * `CanvasRecorder.beginRecording(w, h)` 出来的画布被**裁到 (0,0,w,h)**
         * （`Picture.beginRecording` 与 `RenderNode.setPosition` 都是这个语义），
         * 而 [boxSpan] 在 `BoxGroup.Role.WHOLE` 下是「整个卡片相对本行」的矩形 ——
         * 一张跨 10 段的卡片在 owner 行上的 `bottom` 是好几百像素。
         *
         * 于是开启「优化渲染」时，卡片只剩**最上面一行高**的一条背景/边框，
         * 下面的背景、下边框、下圆角全部被裁掉 —— 真机表现就是
         * 「制作说明下面少一部分」。关掉优化渲染（默认）时不进录制器，所以看不见。
         *
         * 修法：绘制范围越出本行的行直接画到主画布，不进录制器。
         * 代价是这些行每帧重绘（卡片的数量远小于正文行，可接受）；
         * 反过来把位图放大到整张卡片高会让每张卡片吃掉一页大小的内存，不划算。
         * 文字依旧「后画」——整块背景先落盘、后续行的文字再压上去，层级不变。 */
        val overflowsLine = boxSpan?.let { it.top < -1f || it.bottom > height + 1f } == true
        if (AppConfig.optimizeRender && !overflowsLine) {
            canvasRecorder.recordIfNeededThenDraw(canvas, view.width, height.toInt()) {
                drawTextLine(view, this)
            }
        } else {
            drawTextLine(view, canvas)
        }
    }

    private fun drawTextLine(view: ContentTextView, canvas: Canvas) {
        /* P4-21：书里写的文字色在夜间按通道取反。必须在画字**之前**算好 ——
         * 逐列绘制时 [TextColumn.draw] 直接读这个字段。 */
        lineTextColor = if (bookColor == 0) {
            0
        } else {
            EpubNightTint.apply(bookColor, AppConfig.isNightTheme)
        }
        /* P4-2：先画底再画字。盒子背景必须压在文字下面，
         * 且要在 `canvasRecorder` 录制范围内 —— 放在 `draw()` 外面会让滚动时
         * 盒子参与每帧重绘（背景图还要重新算 shader）。 */
        drawParagraphBox(canvas)
        /* P4-3：绕排障碍（浮动图 / 首字大字）压在盒子之上、文字之下。
         * 绕排区内本来就没有文字，层级其实无所谓，但按「装饰在底、正文在上」的
         * 一贯顺序放，避免将来加行内图时两层打架。 */
        drawParagraphFloat(canvas)

        if (checkFastDraw()) {
            fastDrawTextLine(view, canvas)
        } else {
            for (i in columns.indices) {
                columns[i].draw(view, canvas)
            }
        }

        // 墨水屏模式下的朗读和搜索下划线
        if (AppConfig.isEInkMode && (isReadAloud || searchResultColumnCount > 0)) {
            val underlinePaint = PaintPool.obtain()
            underlinePaint.set(ChapterProvider.contentPaint)
            underlinePaint.strokeWidth = 1.dpToPx().toFloat()
            val lineY = height - 1.dpToPx()
            canvas.drawLine(lineStart + indentWidth, lineY, lineEnd, lineY, underlinePaint)
            PaintPool.recycle(underlinePaint)
        }

        val underlineMode = ReadBookConfig.underlineMode
        if (underlineMode == 0) return
        /* P4-11：媒体块行不能画下划线。`MediaColumn` 是一整条圆角「播放条」，
         * 行首到行尾拉一条下划线看起来像「这个块被划掉了」。判据用「有没有文字列」——
         * 图集页那一行同样是 0 列，也一起被挡掉（它的 lineStart/lineEnd 都是 0）。 */
        val hasTextColumn = columns.any { it is TextBaseColumn }
        if (!isImage && !isHtml && hasTextColumn && ReadBook.book?.isImage != true) {
            drawUnderline(canvas, underlineMode)
        }
    }

    @SuppressLint("NewApi")
    private fun fastDrawTextLine(view: ContentTextView, canvas: Canvas) {
        val textPaint = if (isTitle) {
            ChapterProvider.titlePaint
        } else {
            ChapterProvider.contentPaint
        }
        val textColor = when {
            isReadAloud -> ReadBookConfig.textAccentColor
            /* P4-21：书里写了颜色的行按书色（夜间已反色）——
             * 快绘制一条 drawText 画完整行，到不了 [TextColumn.draw]，这里必须补。 */
            lineTextColor != 0 -> lineTextColor
            else -> ReadBookConfig.textColor
        }
        if (textPaint.color != textColor) {
            textPaint.color = textColor
        }
        val paint = PaintPool.obtain()
        paint.set(textPaint)
        /* P4-7b：内嵌字体。`set(textPaint)` 已经把全局 contentPaint 的字体拷进来了，
         * 这里只在本行声明了字体时覆盖 —— 改的还是临时 paint，不污染全局。 */
        fontPath?.let { EpubFontStore.typefaceOf(it) }?.let { paint.typeface = it }
        /* P4-26b：段级字号缩放必须先进 textSize —— 下面的 letterSpacing 补偿与
         * CSS 字距折算都按 `paint.textSize` 成比例，顺序反了就按未缩放字号算。 */
        if (lineTextScale != 1f) {
            paint.textSize = textPaint.textSize * lineTextScale
        }
        val letterSpacing = paint.letterSpacing * paint.textSize
        val letterSpacingHalf = letterSpacing * 0.5f
        if (extraLetterSpacing != 0f) {
            paint.letterSpacing += extraLetterSpacing
        }
        /* P4-16：书籍 CSS 的字距/词距。**必须补进 paint**，否则「列坐标按含间距算、
         * 字形按不含间距推进」⇒ 整行画窄，两端对齐的右边缘差一截。 */
        if (cssLetterSpacingPx != 0f) {
            paint.letterSpacing += cssLetterSpacingPx / paint.textSize
        }
        if (wordSpacing != 0f) {
            paint.wordSpacing = wordSpacing
        }
        if (cssWordSpacingPx != 0f) {
            paint.wordSpacing += cssWordSpacingPx
        }
        val offsetX = if (atLeastApi35) letterSpacingHalf else extraLetterSpacingOffsetX
        val y = lineBase - lineTop
        val runs = runStarts
        if (runs == null) {
            canvas.drawText(text, indentSize, text.length, startX + offsetX, y, paint)
        } else {
            /* A5 按段绘制：段内等距（一次 drawText），段间换 baseline 起点。
               起点取该段首列的 start —— 列坐标是断行/压缩/对齐算出来的真值，比累加更稳。 */
            var col = 0
            var charIndex = 0
            for (k in runs.indices) {
                val fromCol = runs[k]
                val toCol = if (k + 1 < runs.size) runs[k + 1] else columns.size
                while (col < fromCol) {
                    charIndex += charLengthOf(col)
                    col++
                }
                val fromChar = charIndex
                while (col < toCol) {
                    charIndex += charLengthOf(col)
                    col++
                }
                /* 首行缩进列不参与正文绘制（上游整行 drawText 也是从 indentSize 开始的） */
                if (fromCol < indentSize || fromChar >= charIndex) continue
                canvas.drawText(text, fromChar, charIndex, columns[fromCol].start + offsetX, y, paint)
            }
        }
        PaintPool.recycle(paint)
        for (i in columns.indices) {
            val column = columns[i] as TextColumn
            if (column.selected) {
                canvas.drawRect(column.start, 0f, column.end, height, view.selectedPaint)
            }
        }
    }

    /**
     * 绘制绕排障碍（P4-3）：浮动图片 / 首字下沉大字。
     *
     * ## 坐标系
     *
     * 与 [drawParagraphBox] 不同：盒子的 `left/right` 是「相对版心」的，
     * 而这里用的是排版层算好的**绝对左边缘** = [floatContentStartX] + `frame.left` ——
     * 因为首字/图片要落到具体像素上，中间再转一次只会多一个出错点。
     *
     * ## 垂直位置
     *
     * 障碍从**本行顶部**开始向下画 [EpubFloatFrame.height]（已按整行对齐）。
     * 行内 y 起点是 0（画布已平移到本行顶部），所以直接 `top = 0`。
     *
     * ## 首字下沉的字号
     *
     * 用 [EpubFloatFrame.letterSizePx]（排版层算的实测值），**不是**段落字号 ——
     * 「占 2 行」这种声明形态下 `EpubFloat.letterSizePx` 还是 0。
     * 基线取「字符底缘贴障碍底部」：`top + height - descent`，
     * 这样 2 行高的首字看起来正好压住两行正文，不会浮在中间。
     */
    private fun drawParagraphFloat(canvas: Canvas) {
        if (floatFrames.isEmpty()) return
        floatFrames.forEach { frame ->
            if (frame.width > 0.5f && frame.height > 0.5f) {
                drawOneFloat(canvas, frame, floatContentStartX + frame.left)
            }
        }
    }

    private fun drawOneFloat(canvas: Canvas, frame: EpubFloatFrame, left: Float) {
        val float = frame.float

        val src = float.imageSrc
        if (!src.isNullOrEmpty()) {
            val book = ReadBook.book ?: return
            val bitmap = runCatching {
                ImageProvider.getImage(book, src, frame.width.toInt(), frame.height.toInt())
            }.getOrNull() ?: return
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return
            val paint = PaintPool.obtain()
            paint.isFilterBitmap = true
            val dst = RectF(left, 0f, left + frame.width, frame.height)
            canvas.drawBitmap(bitmap, null, dst, paint)
            PaintPool.recycle(paint)
            return
        }

        val letter = float.letter ?: return
        if (letter.isEmpty()) return
        val paint = PaintPool.obtain()
        paint.set(ChapterProvider.contentPaint)
        paint.textSize = if (frame.letterSizePx > 0f) {
            frame.letterSizePx
        } else {
            frame.height * 0.8f
        }
        paint.color = if (isReadAloud) {
            ReadBookConfig.textAccentColor
        } else if (lineTextColor != 0) {
            /* P4-21：首字下沉与正文同色（书里若显式声明了颜色）。 */
            lineTextColor
        } else {
            ReadBookConfig.textColor
        }
        val fm = paint.fontMetrics
        val baseY = frame.height - fm.descent
        canvas.drawText(letter, left, baseY, paint)
        PaintPool.recycle(paint)
    }

    /**
     * 相邻行之间的实际行距（P4-14），绘制盒子背景时用。
     *
     * 「每行画一块矩形」在**有行距**时会露出缝：`lineBottom` 到下一行 `lineTop`
     * 之间那段（含行距、缩进差异、行内大字号撑高）不属于任何一行，
     * 于是愚者途径那种整块卡片看起来是「一条条白块」。
     *
     * 解决办法不是重组绘制结构，而是**逐行矩形向上下各外扩半个行距**
     * （等价于 `includeLineSpacingMiddle` 的语义）：相邻行的盒子恰好在行距中点相接，
     * 接缝落在行距正中的空白里，视觉上就是一整块。
     *
     * 🔴 必须是**实际测得的行距**，不能用配置的 `lineSpacingExtra` ——
     * 段首缩进、行内混排大字号、段间距都会让两者对不上。
     * 由 `TextPage.drawPage` 在绘制前据相邻行填好，0 = 不外扩。
     */
    var boxGapBefore: Float = 0f
    var boxGapAfter: Float = 0f

    /**
     * 书籍 CSS 写的 `letter-spacing` / `word-spacing`（px，P4-16）。0 = 没写。
     *
     * ## 为什么要单独存一份，而不是直接并进 [extraLetterSpacing] / [wordSpacing]
     *
     * 后两个是**排版算出来的**（两端对齐把余量摊给字距或空格），每行都不一样，
     * 由 `addCharsToLineJustify` 赋值（不是累加）。CSS 这两份是**作者意图**，
     * 每行都一样、且与对齐余量**相加**关系。混在一个字段里，任何一处「赋值」都会把
     * 作者意图抹掉，而赋值点有四五个、分散在三个函数里 —— 漏一个就是「有的行有字距、
     * 有的行没有」。
     *
     * ## 为什么绘制必须补上
     *
     * 排版层把这两份折进了 `widthsArray`（断行、列宽、对齐都跟着走），而快绘制是
     * **一次 `drawText` 画整行**，字形推进完全由 paint 决定。paint 里没有这两份，
     * 画出来的行就比列坐标**窄**一截 —— 表现是「两端对齐的最后一行左边缘到了、
     * 右边缘差一截」，字距一多就非常明显。
     */
    var cssLetterSpacingPx: Float = 0f
    var cssWordSpacingPx: Float = 0f

    /**
     * 本行的段级字号缩放（P4-26b）。1f = 与正文字号一致（绝大多数行）。
     *
     * 来源是结构化段落的 [EpubParagraph.sizeScale]（书籍 CSS `font-size:70%` /
     * `0.9em` 折算成相对正文字号的倍数）。断行早已按缩放后的字号量宽
     * （`setTypeStyledText` 里 `paint.textSize = contentPaint.textSize * scale`），
     * 但绘制层此前**从未消费**这个值 —— 列坐标按 0.7 排、字形按 1.0 画，
     * 正好叠字 30%（真机取证：龙族 CIP 版权页、道诡异仙制作说明，凡
     * 「自定义字体 + 非默认字号」的段落全部叠字，100% 字号段正常）。
     *
     * 快绘制（[fastDrawTextLine]）与逐列绘制（[TextColumn.draw]）都要按它
     * 缩放 paint 的 textSize；行内 run 的 sizeScale 是**相对段落**的倍数，
     * `drawStyled` 里要乘上这一份才是相对正文的完整缩放。
     */
    var lineTextScale: Float = 1f

    /**
     * 本行负责画整个盒子的 `box-shadow`（P4-15）。
     *
     * 🔴 **一个盒子只许有一行画阴影**：阴影是半透明的，逐行各画一次会在相邻行的
     * 模糊重叠区叠加 —— 表现为卡片右侧/下方出现一道道横向深带。所以
     * `TextPage.prepareBoxGroups` 在绘制前只把「同一盒子在本页的第一行」标成 owner。
     *
     * 跨页盒子的每一页各有一个 owner（下一页的第一行也是 owner），
     * 这样翻页时才不会出现「第二页的卡片没有影子」。
     *
     * P4-26：阴影用的矩形就是 [boxSpan]（或逐行时的本行矩形），不再另存一份
     * 「盒子总高」—— 两份高度一旦不一致，影子就会比背景高/矮一截。
     */
    var boxShadowOwner: Boolean = false

    /**
     * 本行在盒子绘制里的角色（P4-26 / 未做项清单 #37）。
     *
     * 由 `TextPage.prepareBoxGroups` 在绘制前填好。见 [BoxGroup.Role]：
     * [BoxGroup.Role.WHOLE] 的行一次性画完整个盒子，组内其余行是
     * [BoxGroup.Role.NONE]（什么都不画）—— 这样盒子内部不再有任何拼缝与叠印。
     */
    var boxRole: BoxGroup.Role = BoxGroup.Role.NONE

    /**
     * 整盒矩形（P4-26），**相对本行 `lineTop` 的局部坐标** —— 绘制发生在
     * `canvas.withTranslation(0f, lineTop)` 之下，所以存局部值直接用。
     *
     * 只有 [boxRole] 非 [BoxGroup.Role.NONE] 时有值。
     */
    var boxSpan: BoxGroup.Span? = null

    /**
     * 本行的文字阴影（P4-14）。来自段落让的 `text-shadow`，整行共用一个。
     *
     * 挂在行上而不是列上：[TextColumn.draw] 的默认分支用的是全局共享 paint，
     * 阴影必须「画完就恢复」，否则同一页后面的行都会带上。把它放在行上，
     * 列只需要在绘制时问一句「这一行有没有阴影」。
     */
    var textShadow: EpubTextShadow? = null

    /**
     * 绘制段落盒子（P4-2）：背景色 / 背景图 / 边框 / 圆角 / 透明度。
     *
     * ## 坐标系
     *
     * `TextPage.drawPage` 已经把画布平移到本行顶部，所以行内坐标是
     * `x ∈ [frame.left, frame.right]`、`y ∈ [0, height]`。
     * 盒子在**行间是无缝的**：上一行的 `lineBottom` 就是下一行的 `lineTop`，
     * 所以「每行各画一块矩形」拼出来的就是完整盒子 —— 这也是为什么
     * 不需要为盒子单独建一个绘制对象。
     *
     * ## 圆角怎么跨行
     *
     * 背景用 [Path.addRoundRect] 的**分角半径**版本：首行给上两角、末行给下两角、
     * 中间行全 0。这样每行各自是合法的圆角矩形，拼起来视觉连续。
     * 单行盒子（首行即末行）四个角都生效，等价于普通 `drawRoundRect`。
     *
     * 边框不能这么干（`Style.STROKE` 会把每行的上下边都描一遍，行间出现横线），
     * 所以逐边画直线：左右每行都画，上边只在首行、下边只在末行，
     * 圆角处额外补 90° 圆弧。
     *
     * ## 明确不画
     *
     * `outline`、`background-clip` 不进白名单；
     * `float` 绕排属 P4-3（这里只画整行宽的盒子）。
     * P4-15 起 `box-shadow` 会画（[drawBoxShadow]），但只画**外阴影**：
     * `inset` 在书里没见过，且要 `clip` + 反向绘制，性价比低。
     */
    private fun drawParagraphBox(canvas: Canvas) {
        val frame = boxFrame ?: return
        val box = frame.box
        /* P4-21：夜间把书里写死的颜色按通道取反（实测的多看行为）。
         * 每一行都重读 —— 切夜间不需要重排版，下一次绘制就换过来。 */
        val night = AppConfig.isNightTheme
        /* P4-15：只有阴影、没有背景也没有边框的盒子也要进绘制分支（影子得画出来）。
         * [EpubBox.isVisible] 故意不把 shadow 算进去 —— 它被 `TextPage.adjacentGap`
         * 用作「有没有底色可外扩」的判据，一个纯阴影盒子不该触发背景外扩。 */
        if (!box.isVisible && box.shadow == null) return
        val left = frame.left
        val right = frame.right
        val h = height
        if (h <= 0f || right <= left + 0.5f) return

        /* ---------------- P4-26：一个盒子只画一次 ----------------
         * 分组由 `TextPage.prepareBoxGroups` 用 [BoxGroup.plan] 算好挂在行上：
         * - [BoxGroup.Role.WHOLE]：本行是 owner，用 [boxSpan] 一次画完整个盒子，
         *   组内其余行是 [BoxGroup.Role.NONE] 直接返回 ⇒ 盒子内部再没有拼缝与叠印；
         * - [BoxGroup.Role.PER_LINE]：盒子不是矩形（float 绕排让各行宽度不同），
         *   退回原来的逐行画法（含叠缝），行为与 P4-26 之前完全一致。 */
        if (boxRole == BoxGroup.Role.NONE) return
        if (boxRole == BoxGroup.Role.WHOLE) {
            val span = boxSpan ?: return
            drawOneBox(
                canvas = canvas,
                frame = frame,
                box = box,
                night = night,
                left = span.left,
                right = span.right,
                top = span.top,
                bottom = span.bottom,
                firstLine = span.firstLine,
                lastLine = span.lastLine
            )
            return
        }

        /* P4-8：延伸区。容器盒子跨段连续的空隙（段距）由排版层记在 frame 上，
         * 背景与左右边框要画进这块空隙，上下边框/圆角仍按 first/last 只在真正的
         * 盒子端点画。非容器盒子（单段盒子）延伸为 0，行为与之前完全一致。
         *
         * 🔴 P4-16 复核修的两点（都是「半透明底色才看得见」的叠印）：
         *
         * 1. **叠缝只在底色不透明时才加**。相邻两行各向外多吃 `BoxSeam.OVERLAP_PX`，
         *    中间就有一段 `2 × BoxSeam.OVERLAP_PX` 被画两遍。不透明色画两遍看不出来；
         *    半透明（真书：诡秘 `.box` rgba(92,92,73,0.57)、道诡异仙 `.zzsm`
         *    rgba(247,250,249,0.8)）画两遍就是**每条行界一道更深 1px 的横带**。
         *
         * 2. **延伸与半行距外扩取 `maxOf` 而不是相加**。两者覆盖的是同一段空隙
         *    （P4-8 从 padding 算、P4-14 从实测行距算），相加会让交界处再叠一层。
         *    `maxOf` 保证「够长即可」：谁覆盖得多用谁，不叠加。
         */
        val seam = BoxSeam.overlapPx(
            backgroundColorAlpha = box.backgroundColor?.let { BoxAlpha.of(it, 1f) },
            opacity = box.opacity,
            /* P4-22：有边框的半透明卡片也要叠缝 —— 详情见 [BoxSeam.overlapPx] */
            hasBorder = box.border.hasAnySide
        )
        val top = -BoxSeam.extendPx(frame.extendTop, boxGapBefore, seam)
        val bottom = h + BoxSeam.extendPx(frame.extendBottom, boxGapAfter, seam)
        drawOneBox(
            canvas = canvas,
            frame = frame,
            box = box,
            night = night,
            left = left,
            right = right,
            top = top,
            bottom = bottom,
            firstLine = frame.firstLine,
            lastLine = frame.lastLine
        )
    }

    /**
     * 画**一个**盒子矩形（阴影 + 背景 + 四边边框 + 四个圆角）。
     *
     * P4-26 抽出来的理由：整块画（[BoxGroup.Role.WHOLE]）与逐行画
     * （[BoxGroup.Role.PER_LINE]）要的是同一套画法，只是矩形与端点标记不同。
     * 不抽出来就得把下面这 150 行抄两遍。
     *
     * @param top/bottom **局部坐标**（相对本行 `lineTop`）
     * @param firstLine/lastLine 决定画不画上下边框与上下圆角
     */
    private fun drawOneBox(
        canvas: Canvas,
        frame: EpubBoxFrame,
        box: EpubBox,
        night: Boolean,
        left: Float,
        right: Float,
        top: Float,
        bottom: Float,
        firstLine: Boolean,
        lastLine: Boolean
    ) {
        if (bottom <= top) return
        val paint = PaintPool.obtain()
        paint.isAntiAlias = true
        /* 🔴 P4-17：`paint.alpha` 是**赋值**语义 —— `setAlpha()` 把颜色自带的 alpha
         * 整个换掉，不是相乘。此前这里写 `opacity * 255`，于是所有 `rgba()` 底色
         * 的 alpha 都被抹成 255：《诡秘之主》`.box{background-color:rgba(92,92,73,0.57)}`
         * 叠在白底上本该是浅暖灰，真机画成不透明的深橄榄（用户反馈「制作说明的
         * 背景色没有生效」）。最终 alpha = 颜色 alpha × opacity，见 [BoxAlpha]。 */
        val shaderAlpha = BoxAlpha.ofOpaque(box.opacity)

        val radius = box.borderRadius
        val rTL = if (firstLine) radius.topLeftPx else 0f
        val rTR = if (firstLine) radius.topRightPx else 0f
        val rBL = if (lastLine) radius.bottomLeftPx else 0f
        val rBR = if (lastLine) radius.bottomRightPx else 0f

        /* ---------------- 阴影（P4-15） ----------------
         * 必须在背景之前：CSS 外阴影画在盒子底下，且**被盒子自身裁掉**
         * （border-box 内部不显示影子）。 */
        if (boxShadowOwner) {
            /* P4-26：[bottom] 在整块模式下就是盒子的末行落脚点（已含延伸），
             * 逐行模式下是「本行 + 延伸」—— 两种都直接拿来用。
             * 此前另存了一份 `boxShadowSpan`（只到末行 lineBottom、没算延伸），
             * 于是影子会比背景矮一截；删掉那份，影子与背景共用同一个矩形。 */
            drawBoxShadow(
                canvas = canvas,
                box = box,
                left = left,
                right = right,
                top = top,
                bottom = bottom,
                firstLine = firstLine,
                lastLine = lastLine,
                rTL = rTL,
                rTR = rTR,
                rBL = rBL,
                rBR = rBR
            )
        }

        /* ---------------- 背景 ---------------- */
        val hasColor = box.backgroundColor != null
        val shader = if (!box.background.imageHref.isNullOrEmpty()) {
            /* P4-26：背景图属于**整个盒子**，取样高度必须按这次真正画的矩形算，
             * 不能按「本行 + 本行的 extend」算（整块模式下那是错的）。
             * 定位偏移同理：矩形顶边相对 `lineTop` 就是 [top] 本身。 */
            backgroundShader(frame, boxHeight = bottom - top, boxTopOffset = top)
        } else {
            null
        }
        if (hasColor || shader != null) {
            val rect = RectF(left, top, right, bottom)
            if (rTL > 0f || rTR > 0f || rBL > 0f || rBR > 0f) {
                val path = Path()
                path.addRoundRect(
                    rect,
                    floatArrayOf(rTL, rTL, rTR, rTR, rBR, rBR, rBL, rBL),
                    Path.Direction.CW
                )
                paint.style = Paint.Style.FILL
                if (shader != null) {
                    paint.shader = shader
                    paint.alpha = shaderAlpha
                    canvas.drawPath(path, paint)
                    paint.shader = null
                } else if (hasColor) {
                    val bg = EpubNightTint.apply(box.backgroundColor, night)
                    paint.color = bg
                    paint.alpha = BoxAlpha.of(bg, box.opacity)
                    canvas.drawPath(path, paint)
                }
            } else {
                paint.style = Paint.Style.FILL
                if (shader != null) {
                    paint.shader = shader
                    paint.alpha = shaderAlpha
                    canvas.drawRect(rect, paint)
                    paint.shader = null
                } else if (hasColor) {
                    val bg = EpubNightTint.apply(box.backgroundColor, night)
                    paint.color = bg
                    paint.alpha = BoxAlpha.of(bg, box.opacity)
                    canvas.drawRect(rect, paint)
                }
            }
        }

        /* ---------------- 边框 ----------------
         * P4-10：**逐边**画。作者可以只写一边（`p.cr{border-left:2px solid #999}`
         * 的引用竖线），此时另外三边宽度为 0 ⇒ 一条线都不画。
         * 旧实现取统一的 `border.widthPx` —— 单边声明会被当成「这一侧也有那么宽」，
         * 真机表现是「想要的竖线没有、不想要的另外三边多出来」。 */
        val border = box.border
        if (border.hasAnySide) {
            paint.style = Paint.Style.STROKE
            val baseColor = EpubNightTint.apply(border.color ?: 0xFF000000.toInt(), night)
            /**
             * 画一条边。`@param x1/y1/x2/y2` 已含半线宽的居中修正。
             */
            fun side(widthPx: Float, color: Int?) {
                /* P4-21：夜间按通道反色 —— 诡秘 `.box{border:2px solid #20F2f0}`
                 * 在夜间是 `#DF0D0F`（青 → 红），与多看实测一致。 */
                val sideColor = color?.let { EpubNightTint.apply(it, night) } ?: baseColor
                paint.strokeWidth = widthPx
                paint.color = sideColor
                /* 边框色也可能是 rgba（诡秘 `.box` 的 `#20F2f0` 不透明，但
                 * `.zzsm1{border:1px solid rgba(0,0,0,.2)}` 这类写法不少）——
                 * 同样不能把颜色自带的 alpha 抹掉。 */
                paint.alpha = BoxAlpha.of(sideColor, box.opacity)
            }
            val lw = border.leftWidthPx
            val rw = border.rightWidthPx
            val tw = border.topWidthPx
            val bhw = border.bottomWidthPx
            /* 🔴 P4-42：边框几何全部交给 [BoxBorderGeometry]。
             *
             * 此前四条边按**整宽/整高**画：上边线从 `left` 直冲 `right`、左右竖线从
             * `top` 直冲 `bottom`，随后再补一段 90° 圆弧。弧在角落里向内拐弯，直线却
             * 一路画到角尖 —— 两条直线的端头在圆弧**外侧**相交，四个角各留下一个 L 形
             * 直角。真机表现就是《道诡异仙》制作说明卡片上的「里面是圆角，外面还有
             * 一条直角边线」。
             *
             * 几何抽成纯函数是为了可测：这类错位只有几像素，靠肉眼看代码发现不了
             * （判据见 `BoxBorderGeometryTest`：直线端点必须落在圆角圆心）。 */
            val geo = BoxBorderGeometry.of(
                left = left,
                right = right,
                top = top,
                bottom = bottom,
                leftWidth = lw,
                rightWidth = rw,
                topWidth = tw,
                bottomWidth = bhw,
                rTL = rTL,
                rTR = rTR,
                rBL = rBL,
                rBR = rBR,
                firstLine = firstLine,
                lastLine = lastLine
            )
            geo.left?.let {
                side(lw, border.leftColor)
                canvas.drawLine(it.x1, it.y1, it.x2, it.y2, paint)
            }
            geo.right?.let {
                side(rw, border.rightColor)
                canvas.drawLine(it.x1, it.y1, it.x2, it.y2, paint)
            }
            geo.top?.let {
                side(tw, border.topColor)
                canvas.drawLine(it.x1, it.y1, it.x2, it.y2, paint)
            }
            geo.bottom?.let {
                side(bhw, border.bottomColor)
                canvas.drawLine(it.x1, it.y1, it.x2, it.y2, paint)
            }
            /* 圆角弧：只有「构成这个角的两条边都画了」才有。按半线宽内缩，
             * 让弧的中线与直线的中线在端点重合（否则圆角处有半个线宽的错台）。 */
            geo.corners.forEach { c ->
                side(c.strokeWidth, if (c.upper) border.topColor else border.bottomColor)
                val half = c.strokeWidth / 2f
                canvas.drawArc(
                    c.cx - c.radius + half, c.cy - c.radius + half,
                    c.cx + c.radius - half, c.cy + c.radius - half,
                    c.startAngle, 90f, false, paint
                )
            }
        }

        PaintPool.recycle(paint)
    }

    /**
     * 绘制 `box-shadow`（P4-15）。
     *
     * ## 画法
     *
     * 用 `Paint.setShadowLayer` 画一个**比盒子大 spread 的圆角矩形**，再把这个矩形
     * 本身从画布上裁掉 —— 剩下的就是 CSS 语义里的外阴影（盒子内部不显示影子）。
     *
     * 🔴 **必须挖洞**：`setShadowLayer` 会「先画影子、再画形状本体」，形状本体是用
     * [Paint.color] 画的不透明色。不挖洞的话，`background` 为空的盒子（书里很常见，
     * 很多卡片只有 `border` + `box-shadow`）会被填成一整块黑 —— 比不画还糟。
     *
     * ## 挖洞的 API 门槛
     *
     * `Canvas.clipOutPath` 要 API 26。更低的版本只能靠「之后画的不透明背景盖住本体」，
     * 而那只在这盒子确实有不透明底色/底图时才成立 —— 否则**宁可整条不画**：
     * 少一个影子只是观感差一点，多一块黑矩形是明显的错误。
     *
     * ## 为什么整段进出 `save/restore`
     *
     * `clipOutPath` 改的是全局裁剪区，不还原会连后面的正文一起裁掉。
     * `PaintPool` 的 paint 是复用的，`clearShadowLayer()` 必须在归还前调用。
     */
    @SuppressLint("NewApi")
    private fun drawBoxShadow(
        canvas: Canvas,
        box: EpubBox,
        left: Float,
        right: Float,
        top: Float,
        bottom: Float,
        firstLine: Boolean,
        lastLine: Boolean,
        rTL: Float,
        rTR: Float,
        rBL: Float,
        rBR: Float
    ) {
        val shadow = box.shadow ?: return
        if (bottom <= top + 0.5f || right <= left + 0.5f) return
        /* 三个量全为 0 时这个「阴影」什么也看不见（影子与本体重合、又被裁掉），
         * 直接省掉一次 save/clip/draw。 */
        if (shadow.blurPx <= 0f && shadow.dxPx == 0f && shadow.dyPx == 0f &&
            shadow.spreadPx == 0f
        ) return

        val coverOpaque = box.backgroundColor?.let { Color.alpha(it) == 0xFF } == true ||
            !box.background.imageHref.isNullOrEmpty()
        if (!atLeastApi26 && !coverOpaque) return

        val spread = shadow.spreadPx
        val alpha = (box.opacity.coerceIn(0f, 1f) * Color.alpha(shadow.color)).toInt()
            .coerceIn(0, 255)
        if (alpha == 0) return
        /* P4-21：影子颜色也跟书色一起反色（`box-shadow:4px 4px 5px #a49d9d`
         * 在夜间应是浅底上的深影，不反就成了「黑底上的黑影」= 没有影子）。 */
        val tinted = EpubNightTint.apply(shadow.color, AppConfig.isNightTheme)
        val shadowColor = Color.argb(
            alpha,
            Color.red(tinted),
            Color.green(tinted),
            Color.blue(tinted)
        )

        val hole = RectF(left, top, right, bottom)
        val shape = RectF(
            left - spread,
            top - spread,
            right + spread,
            bottom + spread
        )
        /* CSS：外扩 spread 之后圆角半径同样加 spread（不然影子四个角会是尖的）。 */
        val radii = floatArrayOf(
            if (firstLine) rTL + spread else 0f, if (firstLine) rTL + spread else 0f,
            if (firstLine) rTR + spread else 0f, if (firstLine) rTR + spread else 0f,
            if (lastLine) rBR + spread else 0f, if (lastLine) rBR + spread else 0f,
            if (lastLine) rBL + spread else 0f, if (lastLine) rBL + spread else 0f
        )
        val holeRadii = floatArrayOf(
            if (firstLine) rTL else 0f, if (firstLine) rTL else 0f,
            if (firstLine) rTR else 0f, if (firstLine) rTR else 0f,
            if (lastLine) rBR else 0f, if (lastLine) rBR else 0f,
            if (lastLine) rBL else 0f, if (lastLine) rBL else 0f
        )

        val save = canvas.save()
        if (atLeastApi26) {
            val holePath = Path()
            holePath.addRoundRect(hole, holeRadii, Path.Direction.CW)
            canvas.clipOutPath(holePath)
        }
        val paint = PaintPool.obtain()
        paint.isAntiAlias = true
        paint.style = Paint.Style.FILL
        /* 形状本体用什么颜色无所谓（会被裁掉/被背景盖住），但**必须不透明** ——
         * 模糊遮罩的形状 alpha 取自绘制的覆盖率 × paint alpha，透明就什么都画不出。 */
        paint.color = Color.BLACK
        paint.setShadowLayer(shadow.blurPx, shadow.dxPx, shadow.dyPx, shadowColor)
        val shapePath = Path()
        shapePath.addRoundRect(shape, radii, Path.Direction.CW)
        canvas.drawPath(shapePath, paint)
        paint.clearShadowLayer()
        PaintPool.recycle(paint)
        canvas.restoreToCount(save)
    }

    /**
     * 背景图 shader。
     *
     * 图片走 [ImageProvider.getImage]，和正文插图共用同一个 LRU 与同一套
     * 「epub zip / 书源缓存目录」寻址 —— 不新开缓存，也不在这里做网络请求。
     * 首次未命中会返回内置的错误占位图，下一次绘制（用户翻回来）就能命中。
     *
     * 🔴 拿不到 book 时返回 null（不画背景图），不要抛异常：
     * 预览/排版探针等场景下 `ReadBook.book` 可能为空，抛出去会整页白屏。
     */
    /**
     * @param boxHeight 这次真正要画的矩形高度（局部坐标）。P4-26 之前写死成
     *        「本行高 + 本行 extend」，整块模式下（一个盒子一次画完）那个数是错的
     *        —— 背景图属于整个盒子，取样与定位都该按整盒来。
     * @param boxTopOffset 矩形顶边相对 `lineTop` 的偏移（通常是 `-extendTop`），
     *        用于把背景图按整个盒子定位。
     */
    private fun backgroundShader(
        frame: EpubBoxFrame,
        boxHeight: Float,
        boxTopOffset: Float = -frame.extendTop
    ): BitmapShader? {
        val book = ReadBook.book ?: return null
        val href = frame.box.background.imageHref ?: return null
        /* P4-8：取样高度与定位都按含延伸区的完整盒子算 —— 背景图属于整个盒子，
         * 不属于「行」。 */
        val fullH = boxHeight
        val w = frame.width.toInt().coerceAtLeast(1)
        val hh = fullH.toInt().coerceAtLeast(1)
        val bitmap = runCatching { ImageProvider.getImage(book, href, w, hh) }.getOrNull()
            ?: return null
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null

        val repeat = when (frame.box.background.repeat) {
            EpubBackgroundRepeat.NoRepeat -> Shader.TileMode.CLAMP
            EpubBackgroundRepeat.RepeatX -> Shader.TileMode.REPEAT
            EpubBackgroundRepeat.RepeatY -> Shader.TileMode.REPEAT
            EpubBackgroundRepeat.Repeat -> Shader.TileMode.REPEAT
        }
        /* 横向平铺、纵向不平铺时用 CLAMP 会拉出竖条，所以 RepeatX/RepeatY
         * 只能近似成 REPEAT —— 中文字里这两者在正文盒子上几乎不出现，
         * 为了不引入第二种绘制路径（逐块 drawBitmap），这里选择近似。 */
        val shader = BitmapShader(bitmap, repeat, repeat)
        val matrix = Matrix()
        val bw = bitmap.width.toFloat()
        val bh = bitmap.height.toFloat()
        val boxW = frame.width
        val boxH = fullH
        val (sx, sy) = frame.box.background.size.scaleOf(bw, bh, boxW, boxH)
        matrix.setScale(sx, sy)
        val scaledW = bw * sx
        val scaledH = bh * sy
        val pos = frame.box.background.position
        /* 本行绘制坐标系的原点在 lineTop，延伸区往上多出 extendTop ——
         * 背景要按整个盒子定位，先抵消这段偏移。 */
        matrix.postTranslate(
            (boxW - scaledW) * pos.xPercent,
            (boxH - scaledH) * pos.yPercent + boxTopOffset
        )
        shader.setLocalMatrix(matrix)
        return shader
    }

    /**
     * 绘制下划线
     */
    private fun drawUnderline(canvas: Canvas, underlineMode: Int) {
        val paint = ChapterProvider.contentPaint
        val distance = (ChapterProvider.lineSpacingExtra * 10 - 11).coerceIn(-1f, 10f)
        val lineY = height + distance.dpToPx()
        if (underlineMode == 1) {
            canvas.drawLine(
                lineStart + indentWidth,
                lineY,
                lineEnd,
                lineY,
                paint
            )
        } else if (underlineMode == 2) { // 虚线
            val dashPathEffect = DashPathEffect(floatArrayOf(10f, 10f), 0f)
            val dashPath = TextPaint(paint)
            dashPath.pathEffect = dashPathEffect
            canvas.drawLine(
                lineStart + indentWidth,
                lineY,
                lineEnd,
                lineY,
                dashPath
            )
        }
    }

    /** 第 `col` 列在 `text` 里占几个字符（簇可能是多码点组合，不能一律按 1 算） */
    private fun charLengthOf(col: Int): Int {
        val column = columns.getOrNull(col) ?: return 0
        return (column as? TextBaseColumn)?.charData?.length ?: 1
    }

    /**
     * A5：快绘制判据（P1-4 的"漏改=静默错位"就在这一行）。
     *
     * 从上游的"无溢出（`!exceed`）"改成"**能按段表达列间距**"：
     * - `runStarts != null` ⇒ 段内等距，可以按段 drawText；
     * - `runStarts == null` ⇒ 整行等距，一次 drawText；
     * - `fastDrawSafe == false` ⇒ 压缩与词间距混用，退回逐列。
     *
     * 🔴 `exceed` 已随 A5 删除（溢出在断行期解决）。保留它是没意义的：
     * 它只是"A2 均缩兜底跑过了"的标记，而均缩本身会把墨迹挪出列坐标（与选择高亮错位）。
     */
    fun checkFastDraw(): Boolean {
        if (!AppConfig.optimizeRender || !fastDrawSafe || !onlyTextColumn || textPage.isMsgPage) {
            return false
        }
        /* P4-12：有行内样式的行只能逐列画（一次 drawText 只有一个 paint）。 */
        if (hasRunStyle) return false
        /* P4-14：文字阴影同理 —— 快绘制是一次 drawText 喂整行字符串，
         * 阴影层只能通过单独的 paint 生效。 */
        if (textShadow != null) return false
        /* P4-16：书籍 CSS 的词距同样依赖 `Paint.wordSpacing`（API 26+ 且要真能生效），
         * 老系统上它是个空操作 ⇒ 快绘制会「按含词距的列坐标画、按不含词距的字形推进」，
         * 退回逐列才不会错位。 */
        if ((wordSpacing != 0f || cssWordSpacingPx != 0f) &&
            (!atLeastApi26 || !wordSpacingWorking)
        ) {
            return false
        }
        return searchResultColumnCount == 0
    }

    fun invalidate() {
        invalidateSelf()
        textPage.invalidate()
    }

    fun invalidateSelf() {
        canvasRecorder.invalidate()
    }

    fun recycleRecorder() {
        canvasRecorder.recycle()
    }

    @SuppressLint("NewApi")
    companion object {
        val emptyTextLine = TextLine()
        /**
         * 相邻两块盒子背景相接处的**重叠量**（px）。
         *
         * 半行距外扩让两块边界正好落在同一点，两次抗锯齿各吃掉半个像素 ⇒
         * 中间露出一条发丝缝。多叠 0.5px 的成本远小于接缝可见的代价。
         */
        private val atLeastApi26 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
        val atLeastApi28 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        private val atLeastApi35 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM
        private val wordSpacingWorking by lazy {
            // issue 3785 3846
            val paint = PaintPool.obtain()
            val text = "一二 三"
            val width1 = paint.measureText(text)
            try {
                paint.wordSpacing = 10f
                val width2 = paint.measureText(text)
                width2 - width1 == 10f
            } catch (e: NoSuchMethodError) {
                false
            } finally {
                PaintPool.recycle(paint)
            }
        }
    }

}
