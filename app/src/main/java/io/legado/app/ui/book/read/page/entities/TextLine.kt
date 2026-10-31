package io.legado.app.ui.book.read.page.entities

import android.annotation.SuppressLint
import android.graphics.BitmapShader
import android.graphics.Canvas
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
import io.legado.app.model.localBook.epubcss.EpubBoxFrame
import io.legado.app.model.localBook.epubcss.EpubFloatFrame
import io.legado.app.model.localBook.epubcss.EpubSizeValue
import io.legado.app.ui.book.read.page.ContentTextView
import io.legado.app.ui.book.read.page.entities.TextPage.Companion.emptyTextPage
import io.legado.app.ui.book.read.page.entities.column.BaseColumn
import io.legado.app.ui.book.read.page.entities.column.TextBaseColumn
import io.legado.app.ui.book.read.page.entities.column.TextColumn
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
        if (AppConfig.optimizeRender) {
            canvasRecorder.recordIfNeededThenDraw(canvas, view.width, height.toInt()) {
                drawTextLine(view, this)
            }
        } else {
            drawTextLine(view, canvas)
        }
    }

    private fun drawTextLine(view: ContentTextView, canvas: Canvas) {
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
        val textColor = if (isReadAloud) {
            ReadBookConfig.textAccentColor
        } else {
            ReadBookConfig.textColor
        }
        if (textPaint.color != textColor) {
            textPaint.color = textColor
        }
        val paint = PaintPool.obtain()
        paint.set(textPaint)
        /* P4-7b：内嵌字体。`set(textPaint)` 已经把全局 contentPaint 的字体拷进来了，
         * 这里只在本行声明了字体时覆盖 —— 改的还是临时 paint，不污染全局。 */
        fontPath?.let { EpubFontStore.typefaceOf(it) }?.let { paint.typeface = it }
        val letterSpacing = paint.letterSpacing * paint.textSize
        val letterSpacingHalf = letterSpacing * 0.5f
        if (extraLetterSpacing != 0f) {
            paint.letterSpacing += extraLetterSpacing
        }
        if (wordSpacing != 0f) {
            paint.wordSpacing = wordSpacing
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
        } else {
            ReadBookConfig.textColor
        }
        val fm = paint.fontMetrics
        val baseY = frame.height - fm.descent
        canvas.drawText(letter, left, baseY, paint)
        PaintPool.recycle(paint)
    }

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
     * `box-shadow`、`outline`、`background-clip` 不进白名单；
     * `float` 绕排属 P4-3（这里只画整行宽的盒子）。
     */
    private fun drawParagraphBox(canvas: Canvas) {
        val frame = boxFrame ?: return
        val box = frame.box
        if (!box.isVisible) return
        val left = frame.left
        val right = frame.right
        val h = height
        if (h <= 0f || right <= left + 0.5f) return

        /* P4-8：延伸区。容器盒子跨段连续的空隙（段距）由排版层记在 frame 上，
         * 背景与左右边框要画进这块空隙，上下边框/圆角仍按 first/last 只在真正的
         * 盒子端点画。非容器盒子（单段盒子）延伸为 0，行为与之前完全一致。 */
        val top = -frame.extendTop
        val bottom = h + frame.extendBottom

        val paint = PaintPool.obtain()
        paint.isAntiAlias = true
        val alpha = (box.opacity.coerceIn(0f, 1f) * 255f).toInt()

        val radius = box.borderRadius
        val rTL = if (frame.firstLine) radius.topLeftPx else 0f
        val rTR = if (frame.firstLine) radius.topRightPx else 0f
        val rBL = if (frame.lastLine) radius.bottomLeftPx else 0f
        val rBR = if (frame.lastLine) radius.bottomRightPx else 0f

        /* ---------------- 背景 ---------------- */
        val hasColor = box.backgroundColor != null
        val shader = if (!box.background.imageHref.isNullOrEmpty()) {
            backgroundShader(frame)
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
                    paint.alpha = alpha
                    canvas.drawPath(path, paint)
                    paint.shader = null
                } else if (hasColor) {
                    paint.color = box.backgroundColor!!
                    paint.alpha = alpha
                    canvas.drawPath(path, paint)
                }
            } else {
                paint.style = Paint.Style.FILL
                if (shader != null) {
                    paint.shader = shader
                    paint.alpha = alpha
                    canvas.drawRect(rect, paint)
                    paint.shader = null
                } else if (hasColor) {
                    paint.color = box.backgroundColor!!
                    paint.alpha = alpha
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
            val baseColor = border.color ?: 0xFF000000.toInt()
            /**
             * 画一条边。`@param x1/y1/x2/y2` 已含半线宽的居中修正。
             */
            fun side(widthPx: Float, color: Int?) {
                paint.strokeWidth = widthPx
                paint.color = color ?: baseColor
                paint.alpha = alpha
            }
            val lw = border.leftWidthPx
            if (lw > 0f) {
                side(lw, border.leftColor)
                val x = left + lw / 2f
                canvas.drawLine(x, top, x, bottom, paint)
            }
            val rw = border.rightWidthPx
            if (rw > 0f) {
                side(rw, border.rightColor)
                val x = right - rw / 2f
                canvas.drawLine(x, top, x, bottom, paint)
            }
            val tw = border.topWidthPx
            if (tw > 0f && frame.firstLine) {
                side(tw, border.topColor)
                val y = top + tw / 2f
                canvas.drawLine(left + lw / 2f, y, right - rw / 2f, y, paint)
            }
            val bhw = border.bottomWidthPx
            if (bhw > 0f && frame.lastLine) {
                side(bhw, border.bottomColor)
                val y = bottom - bhw / 2f
                canvas.drawLine(left + lw / 2f, y, right - rw / 2f, y, paint)
            }
            // 圆角弧：只有「构成这个角的两条边都画了」才有弧可补
            if (frame.firstLine) {
                if (rTL > 0f && lw > 0f && tw > 0f) {
                    side(kotlin.math.max(lw, tw), border.topColor)
                    canvas.drawArc(
                        left, top, left + rTL * 2f, top + rTL * 2f, 180f, 90f, false, paint
                    )
                }
                if (rTR > 0f && rw > 0f && tw > 0f) {
                    side(kotlin.math.max(rw, tw), border.topColor)
                    canvas.drawArc(
                        right - rTR * 2f, top, right, top + rTR * 2f, 270f, 90f, false, paint
                    )
                }
            }
            if (frame.lastLine) {
                if (rBL > 0f && lw > 0f && bhw > 0f) {
                    side(kotlin.math.max(lw, bhw), border.bottomColor)
                    canvas.drawArc(
                        left, bottom - rBL * 2f, left + rBL * 2f, bottom, 90f, 90f, false, paint
                    )
                }
                if (rBR > 0f && rw > 0f && bhw > 0f) {
                    side(kotlin.math.max(rw, bhw), border.bottomColor)
                    canvas.drawArc(
                        right - rBR * 2f, bottom - rBR * 2f, right, bottom, 0f, 90f, false, paint
                    )
                }
            }
        }

        PaintPool.recycle(paint)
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
    private fun backgroundShader(frame: EpubBoxFrame): BitmapShader? {
        val book = ReadBook.book ?: return null
        val href = frame.box.background.imageHref ?: return null
        /* P4-8：取样高度与定位都按含延伸区的完整盒子算 —— 背景图属于整个盒子，
         * 不属于「行」。 */
        val fullH = height + frame.extendTop + frame.extendBottom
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
        val scale = when (val size = frame.box.background.size) {
            is EpubBackgroundSize.Cover -> maxOf(boxW / bw, boxH / bh)
            is EpubBackgroundSize.Contain -> minOf(boxW / bw, boxH / bh)
            is EpubBackgroundSize.Explicit -> {
                val sw = (size.width as? EpubSizeValue.Px)?.value
                val sh = (size.height as? EpubSizeValue.Px)?.value
                when {
                    sw != null && sw > 0f -> sw / bw
                    sh != null && sh > 0f -> sh / bh
                    else -> 1f
                }
            }

            else -> 1f
        }
        matrix.setScale(scale, scale)
        val scaledW = bw * scale
        val scaledH = bh * scale
        val pos = frame.box.background.position
        /* 本行绘制坐标系的原点在 lineTop，延伸区往上多出 extendTop ——
         * 背景要按整个盒子定位，先抵消这段偏移。 */
        matrix.postTranslate(
            (boxW - scaledW) * pos.xPercent,
            (boxH - scaledH) * pos.yPercent - frame.extendTop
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
        if (wordSpacing != 0f && (!atLeastApi26 || !wordSpacingWorking)) {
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
