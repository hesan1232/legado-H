package io.legado.app.ui.book.read.page.entities

import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import androidx.annotation.Keep
import androidx.core.graphics.withTranslation
import io.legado.app.R
import io.legado.app.help.PaintPool
import io.legado.app.help.book.FqProbe
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.ui.book.read.page.ContentTextView
import io.legado.app.ui.book.read.page.entities.TextChapter.Companion.emptyTextChapter
import io.legado.app.ui.book.read.page.entities.column.TextBaseColumn
import io.legado.app.ui.book.read.page.entities.column.TextColumn
import io.legado.app.model.localBook.epubcss.EpubBox
import io.legado.app.ui.book.read.page.provider.BoxAlpha
import io.legado.app.ui.book.read.page.provider.BoxGroup
import io.legado.app.ui.book.read.page.provider.BoxSeam
import io.legado.app.ui.book.read.page.provider.ChapterProvider
import io.legado.app.ui.book.read.page.provider.PageRenderShift
import io.legado.app.utils.canvasrecorder.CanvasRecorderFactory
import io.legado.app.utils.canvasrecorder.recordIfNeeded
import io.legado.app.utils.dpToPx
import splitties.init.appCtx
import java.text.DecimalFormat
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * 页面信息
 */
@Keep
@Suppress("unused", "MemberVisibilityCanBePrivate")
data class TextPage(
    var index: Int = 0,
    var text: String = appCtx.getString(R.string.data_loading),
    var title: String = appCtx.getString(R.string.data_loading),
    private val textLines: ArrayList<TextLine> = arrayListOf(),
    var chapterSize: Int = 0,
    var chapterIndex: Int = 0,
    var height: Float = 0f,
    var leftLineSize: Int = 0,
    var renderHeight: Int = 0
) {

    companion object {
        val readProgressFormatter = DecimalFormat("0.0%")
        val emptyTextPage = TextPage()
    }

    val lines: List<TextLine> get() = textLines
    val lineSize: Int get() = textLines.size
    val charSize: Int get() = text.length.coerceAtLeast(1)
    /* P4-9：空页（0 段落 + 只有页面背景的章，如道诡异仙「第壹卷」）没有任何行，
     * 所有 `first()` / `last()` 都是 `NoSuchElementException`。这里统一用 `firstOrNull`
     * 取「没有行就是 0 号位」，而不是让调用方各自判空——调用点太多，漏一处就是崩溃。 */
    val chapterPosition: Int get() = textLines.firstOrNull()?.chapterPosition ?: 0
    val searchResult = hashSetOf<TextBaseColumn>()
    var isMsgPage: Boolean = false
    var canvasRecorder = CanvasRecorderFactory.create(true)
    var doublePage = false
    var paddingTop = ChapterProvider.paddingTop
    var isCompleted = false
    var hasReadAloudSpan = false

    /**
     * 本页录制区**向上**多出来的高度（px，P4-32）。
     *
     * 出血图（`duokan-bleed:lefttopright` 这类，多看制书的卷首大图）与
     * `duokan-page-fullscreen` 全屏图的 `lineTop` 是 `-contentTopInset` ——
     * 也就是画进页眉/状态栏那一带，正文坐标系里是**负值**。
     *
     * 而 [render] 把整页录进 `canvasRecorder` 时是从正文坐标 `y = 0` 起算的，
     * 负的那一截直接落在录制区外 ⇒ 真机上出血图顶部被削掉，缺口高度正好是
     * 「状态栏 + 页眉」，看上去就像「图被页眉切了一刀」。
     *
     * 取值 = `ceil(-min(lineTop))`（没有负行就是 0）。正常页恒为 0，
     * 除了多占一点录制高度什么也不改；只有出血页会变大。
     */
    var renderTop: Int = 0

    /**
     * 本页内容**超出正文区域下沿**的高度（px，P4-32）。
     *
     * 下出血图 / 全屏图会画进页脚与导航栏那一带，正文区域的反向指标就是这里 ——
     * 绘制层（[PageView]）据此把页脚信息淡出，否则页脚那行字会压在图上。
     * 正常页 <= 0。
     */
    val renderBottomOverflow: Int
        get() = renderHeight - (paddingTop + height.toInt())

    /**
     * 本页的页面底色（P4-30b）。
     *
     * 一章跨多个 xhtml 时每个文件背景不同（《诡秘之主》「制作说明」章 =
     * `illustration` 白底 + `introduction` 土黄），排版时**按段落下标**精确落位，
     * 落在每一页上。绘制时直接取这里，不再回头去猜「本页首段是第几段」。
     *
     * 🔴 为什么不按 `TextLine.paragraphNum` 反查：段落列表的**下标**与 `paragraphNum`
     * 不是一回事 —— 图片段「不产生文本行」，也就不会让 `paragraphNum` 递增
     * （见 `setTypeStructured` 的 IMAGE 分支）。一章里每出现一张图，
     * 下标就比 `paragraphNum` 多 1，按它取背景会整体**滞后一页**，
     * 真机症状正是「简介页分成两页，第二页底色对、第一页还是上一页的白」。
     *
     * null = 本页没有页面底色（用阅读器背景）；章节完全没有分区间背景时，
     * 绘制层会退回 `TextChapter.pageBackground`。
     */
    var chapterBackground: io.legado.app.model.localBook.epubcss.EpubPageBackground? = null

    /**
     * 图集（P4-11）：非空 = 本页是一张图集页（一帧一屏 + 页内翻帧）。
     *
     * 与 [TextLine] 的关系：图集页仍然有**一行**（`isImage = true`，占据整页高度），
     * 但那一行没有任何列 —— 图、图题、圆点全由 [gallery] 自己画。
     * 这样做是为了让「行 → 字符」的既有结构不动：`renderHeight`、页码、
     * `containsPos` 全都按行算，凭空少一行会让上下几页的偏移塌掉。
     */
    var gallery: GalleryPage? = null

    @JvmField
    var textChapter = emptyTextChapter
    val pageSize get() = textChapter.pageSize

    val paragraphs by lazy {
        paragraphsInternal
    }

    val paragraphsInternal: ArrayList<TextParagraph>
        get() {
            val paragraphs = arrayListOf<TextParagraph>()
            val lines = textLines.filter { it.paragraphNum > 0 }
            if (lines.isEmpty()) return arrayListOf()
            val offset = lines.first().paragraphNum - 1
            lines.forEach { line ->
                if (paragraphs.lastIndex < line.paragraphNum - offset - 1) {
                    paragraphs.add(TextParagraph(0))
                }
                paragraphs[line.paragraphNum - offset - 1].textLines.add(line)
            }
            return paragraphs
        }

    fun addLine(line: TextLine) {
        line.textPage = this
        textLines.add(line)
    }

    fun getLine(index: Int): TextLine {
        if (textLines.isEmpty()) return TextLine()
        return textLines.getOrElse(index) {
            textLines.last()
        }
    }

    /**
     * 底部对齐更新行位置
     */
    fun upLinesPosition() {
        if (!ReadBookConfig.textBottomJustify) return
        if (textLines.size <= 1) return
        if (leftLineSize == 0) {
            leftLineSize = lineSize
        }
        ChapterProvider.run {
            val lastLine = textLines[leftLineSize - 1]
            if (lastLine.isImage) return@run
            val lastLineHeight = with(lastLine) { lineBottom - lineTop }
            val pageHeight = lastLine.lineBottom + contentPaintTextHeight * lineSpacingExtra
            if (visibleHeight - pageHeight >= lastLineHeight) return@run
            val surplus = (visibleBottom - lastLine.lineBottom)
            if (surplus == 0f) return@run
            height += surplus
            val tj = surplus / (leftLineSize - 1)
            for (i in 1 until leftLineSize) {
                val line = textLines[i]
                line.lineTop += tj * i
                line.lineBase += tj * i
                line.lineBottom += tj * i
            }
        }
        if (leftLineSize == lineSize) return
        ChapterProvider.run {
            val lastLine = textLines.last()
            if (lastLine.isImage) return@run
            val lastLineHeight = with(lastLine) { lineBottom - lineTop }
            val pageHeight = lastLine.lineBottom + contentPaintTextHeight * lineSpacingExtra
            if (visibleHeight - pageHeight >= lastLineHeight) return@run
            val surplus = (visibleBottom - lastLine.lineBottom)
            if (surplus == 0f) return@run
            val tj = surplus / (textLines.size - leftLineSize - 1)
            for (i in leftLineSize + 1 until textLines.size) {
                val line = textLines[i]
                val surplusIndex = i - leftLineSize
                line.lineTop += tj * surplusIndex
                line.lineBase += tj * surplusIndex
                line.lineBottom += tj * surplusIndex
            }
        }
    }

    /**
     * 计算文字位置,只用作单页面内容
     */
    @Suppress("DEPRECATION")
    fun format(): TextPage {
        if (textLines.isEmpty()) isMsgPage = true
        if (isMsgPage && ChapterProvider.viewWidth > 0) {
            textLines.clear()
            val visibleWidth = ChapterProvider.visibleRight - ChapterProvider.paddingLeft
            val paint = ChapterProvider.contentPaint
            val layout = StaticLayout(
                text, paint, visibleWidth,
                Layout.Alignment.ALIGN_NORMAL, 1f, 0f, false
            )
            val letterSpacing = paint.letterSpacing * paint.textSize
            var y = (ChapterProvider.visibleHeight - layout.height) / 2f
            if (y < 0) y = 0f
            for (lineIndex in 0 until layout.lineCount) {
                val textLine = TextLine()
                textLine.lineTop = ChapterProvider.paddingTop + y + layout.getLineTop(lineIndex)
                textLine.lineBase =
                    ChapterProvider.paddingTop + y + layout.getLineBaseline(lineIndex)
                textLine.lineBottom =
                    ChapterProvider.paddingTop + y + layout.getLineBottom(lineIndex)
                var x = ChapterProvider.paddingLeft +
                        (visibleWidth - layout.getLineMax(lineIndex)) / 2
                textLine.text =
                    text.substring(layout.getLineStart(lineIndex), layout.getLineEnd(lineIndex))
                for (i in textLine.text.indices) {
                    val char = textLine.text[i].toString()
                    var cw = StaticLayout.getDesiredWidth(char, paint)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                        cw += letterSpacing
                    }
                    val x1 = x + cw
                    textLine.addColumn(
                        TextColumn(start = x, end = x1, char)
                    )
                    x = x1
                }
                addLine(textLine)
            }
            height = ChapterProvider.visibleHeight.toFloat()
            upRenderHeight()
            invalidate()
            isCompleted = true
        }
        return this
    }

    /**
     * 移除朗读标志
     */
    fun removePageAloudSpan(): TextPage {
        if (!hasReadAloudSpan) {
            return this
        }
        hasReadAloudSpan = false
        for (i in textLines.indices) {
            textLines[i].isReadAloud = false
        }
        return this
    }

    /**
     * 更新朗读标志
     * @param aloudSpanStart 朗读文字开始位置
     */
    fun upPageAloudSpan(aloudSpanStart: Int) {
        removePageAloudSpan()
        var lineStart = 0
        for (index in textLines.indices) {
            val textLine = textLines[index]
            val lineLength = textLine.text.length + if (textLine.isParagraphEnd) 1 else 0
            if (aloudSpanStart >= lineStart && aloudSpanStart < lineStart + lineLength) {
                for (i in index - 1 downTo 0) {
                    if (textLines[i].isParagraphEnd) {
                        break
                    } else {
                        textLines[i].isReadAloud = true
                    }
                }
                for (i in index until textLines.size) {
                    if (textLines[i].isParagraphEnd) {
                        textLines[i].isReadAloud = true
                        break
                    } else {
                        textLines[i].isReadAloud = true
                    }
                }
                break
            }
            lineStart += lineLength
        }
    }

    /**
     * 阅读进度
     */
    val readProgress: String
        get() {
            val df = readProgressFormatter
            if (chapterSize == 0 || pageSize == 0 && chapterIndex == 0) {
                return "0.0%"
            } else if (pageSize == 0) {
                return df.format((chapterIndex + 1.0f) / chapterSize.toDouble())
            }
            var percent =
                df.format(chapterIndex * 1.0f / chapterSize + 1.0f / chapterSize * (index + 1) / pageSize.toDouble())
            if (percent == "100.0%" && (chapterIndex + 1 != chapterSize || index + 1 != pageSize)) {
                percent = "99.9%"
            }
            return percent
        }

    /**
     * 根据行和列返回字符在本页的位置
     * @param lineIndex 字符在第几行
     * @param columnIndex 字符在第几列
     * @return 字符在本页位置
     */
    fun getPosByLineColumn(lineIndex: Int, columnIndex: Int): Int {
        var length = 0
        val maxIndex = min(lineIndex, lineSize - 1)
        for (index in 0 until maxIndex) {
            length += textLines[index].charSize
            if (textLines[index].isParagraphEnd) {
                length++
            }
        }
        val columns = textLines[maxIndex].columns
        for (index in 0 until columnIndex) {
            val column = columns[index]
            if (column is TextBaseColumn) {
                length += column.charData.length
            }
        }
        return length
    }

    /**
     * @return 页面所在章节
     */
    fun getTextChapter(): TextChapter {
        return textChapter
    }

    /**
     * 判断章节字符位置是否在这一页中
     *
     * @param chapterPos 章节字符位置
     * @return
     */
    fun containPos(chapterPos: Int): Boolean {
        /* P4-9：空页没有任何行 ⇒ 不可能包含任何位置。真机崩溃栈就是这里：
         * `lines.first()` 在 0 行页上抛 `NoSuchElementException`
         * （道诡异仙翻到「第壹卷」之前那页）。 */
        val line = lines.firstOrNull() ?: return false
        val startPos = line.chapterPosition
        val endPos = startPos + charSize
        return chapterPos in startPos..<endPos
    }

    fun draw(view: ContentTextView, canvas: Canvas, relativeOffset: Float) {
        /* P4-11：图集页直画（理由见 [render]）。🔴 这里是**另一条**分支：
         * 上面 `render()` 返回 false 之后若还走录制器，画出来的是上一帧的旧内容，
         * 表现为「拖动时图不动、松手才跳」。 */
        if (AppConfig.optimizeRender && gallery == null) {
            render(view)
            /* P4-32 / P4-34：图片顶上那 [renderTop] 是出血区（正文坐标的负 y），
             * 贴回去时要往页面上方之外挪同样距离；与录制侧的量必须成对，
             * 见 [PageRenderShift] 的两行推导。 */
            canvas.withTranslation(0f, PageRenderShift.drawDy(renderTop, relativeOffset)) {
                canvasRecorder.draw(this)
            }
        } else {
            canvas.withTranslation(0f, relativeOffset) {
                drawPage(view, this)
            }
        }
    }

    private fun drawDebugInfo(canvas: Canvas) {
        ChapterProvider.run {
            val paint = PaintPool.obtain()
            paint.style = Paint.Style.STROKE
            canvas.drawRect(
                paddingLeft.toFloat(),
                0f,
                (paddingLeft + visibleWidth).toFloat(),
                height - 1.dpToPx(),
                paint
            )
            PaintPool.recycle(paint)
        }
    }

    private fun drawPage(view: ContentTextView, canvas: Canvas) {
        prepareBoxGroups()
        for (i in lines.indices) {
            val line = lines[i]
            canvas.withTranslation(0f, line.lineTop) {
                line.draw(view, this)
            }
        }
        /* P4-11：图集画在所有行之后。它是整页元素（图 + 图题 + 圆点），
         * 不参与行/列的等距模型 —— 硬塞进列里会让「一行字符数」和绘制内容脱钩，
         * 选择与进度全乱。 */
        gallery?.draw(view, canvas)
    }

    /**
     * P4-26：绘制前给每一行定好「盒子怎么画」（[BoxGroup.plan]）+ 顺带定阴影 owner。
     *
     * 这两件事都必须在这里做 —— 只有这里看得见 `lines` 全貌，而一行只知道自己的高度。
     *
     * ## 顺带解决的 `box-shadow` 判据不一致（P4-15 的遗留）
     *
     * 阴影 owner 此前用 **实例同一性**（`===`）挑，而背景/边框用 `firstLine/lastLine`
     * 判端点 —— 两套判据，于是「影子归 A 行、背景归 B 行」这种错位是可能的：
     * 容器盒子横跨多段时每段各有一个 `EpubBox` 实例，`===` 会把一个盒子拆成几段，
     * 影子就只画在第一段上。现在两者统一用 [BoxGroup] 的分组结果。
     *
     * 🔴 仍然**不用** [adjacentGap] 那套「背景签名」判据：签名相同只说明**观感**一样，
     * 两个相邻且底色相同的独立段落各自都该有自己的影子，合并会让中间那道本该有的
     * 影子消失。[BoxGroup] 用 `firstLine` 开组 / `lastLine` 闭组，正好能分开它们。
     */
    private fun prepareBoxGroups() {
        /* ① 相邻缝宽（P4-14）。必须在分组之前算：`adjacentGap` 只看相邻行，
         * 不依赖分组结果；而分组算 `top`/`bottom` 时要用到它。 */
        for (i in lines.indices) {
            val line = lines[i]
            line.boxGapBefore = adjacentGap(lines.getOrNull(i - 1), line)
            line.boxGapAfter = adjacentGap(lines.getOrNull(i + 1), line)
        }
        /* ② 分组（P4-26）：一个盒子只画一次。 */
        val geoms = lines.map { line ->
            val f = line.boxFrame ?: return@map null
            BoxGroup.LineGeom(
                left = f.left,
                right = f.right,
                top = line.lineTop,
                bottom = line.lineBottom,
                extendTop = f.extendTop,
                extendBottom = f.extendBottom,
                gapBefore = line.boxGapBefore,
                gapAfter = line.boxGapAfter,
                seam = boxSeam(f.box),
                firstLine = f.firstLine,
                lastLine = f.lastLine,
                /* P4-49：盒子身份。容器组里可能混进「自带小盒子」的行
                 * （`p.fg` 的 border-top），它们不该把容器矩形判成「不矩形」。 */
                boxKey = f.box
            )
        }
        val plans = BoxGroup.plan(geoms)
        for (i in lines.indices) {
            val line = lines[i]
            val plan = plans[i]
            line.boxRole = plan.role
            val span = plan.span
            val box = line.boxFrame?.box
            if (span == null) {
                line.boxSpan = null
                line.boxShadowOwner = false
                continue
            }
            /* 转成相对本行 lineTop 的局部坐标 —— 绘制发生在
             * `canvas.withTranslation(0f, lineTop)` 之下。 */
            line.boxSpan = span.copy(
                top = span.top - line.lineTop,
                bottom = span.bottom - line.lineTop
            )
            /* 阴影 owner 与盒子 owner 必须**同一行**：影子是按整盒形状投影的，
             * 若阴影归别的行，它的矩形与背景矩形就会不一致。
             * P4-26 之前这里用 `===` 判据，与背景分组可能是两套 ⇒ 一并统一。 */
            line.boxShadowOwner = span.ownerIndex == i && box?.shadow != null
        }
        probeSplitCard(plans)
        probePageBoxes(plans)
    }

    /** 上一次输出的分组签名（同一页重复绘制时不再刷日志） */
    private var lastBoxProbe: String? = null

    /**
     * P4-50 诊断：把本页「盒子怎么分组」原样写进日志。
     *
     * 只在这一页有 ≥3 行带盒子时输出 —— 卡片页才需要，普通正文页零日志。
     * 一条日志里带齐判读所需的全部事实：每行的角色、盒子身份、左右边界、
     * 首末行标记、段距延伸量。真机上一眼就能看出是「被切成多块」还是「逐行退回」。
     */
    private fun probePageBoxes(plans: List<BoxGroup.Plan>) {
        val boxed = plans.count { it.role != BoxGroup.Role.NONE }
        if (boxed < 3) return
        val sb = StringBuilder()
        sb.append("盒页 行=").append(lines.size).append(" 盒行=").append(boxed)
        val counts = plans.groupingBy { it.role }.eachCount()
        sb.append(" 角色=").append(counts)
        for (i in plans.indices) {
            val f = lines[i].boxFrame ?: continue
            val p = plans[i]
            val s = p.span
            sb.append("\n  [").append(i).append(']')
                .append(lines[i].text.take(6))
                .append(" role=").append(p.role)
                .append(" 盒=").append(System.identityHashCode(f.box))
                .append(" 首=").append(f.firstLine)
                .append(" 末=").append(f.lastLine)
                .append(" 左右=").append(f.left.toInt()).append('/').append(f.right.toInt())
                .append(" 顶底=").append(lines[i].lineTop.toInt()).append('/')
                .append(lines[i].lineBottom.toInt())
                .append(" ext=").append(f.extendTop.toInt()).append('/')
                .append(f.extendBottom.toInt())
            if (s != null) {
                sb.append(" span=").append(s.left.toInt()).append('/').append(s.right.toInt())
                    .append(' ').append(s.top.toInt()).append('/').append(s.bottom.toInt())
                    .append(" 首").append(if (s.firstLine) 1 else 0)
                    .append("末").append(if (s.lastLine) 1 else 0)
            }
            sb.append(" 底=").append(
                f.box.backgroundColor?.let { Integer.toHexString(it) } ?: "null"
            )
        }
        val key = sb.toString()
        if (key == lastBoxProbe) return
        lastBoxProbe = key
        FqProbe.log(key)
    }

    /**
     * P4-50 诊断：同一张卡片被切成多块时留一条日志。
     *
     * 判据是**几何签名**而不是「组数」：两个相邻的整块盒子如果上下相接（gap < 3px）
     * 且左右边界相同，那它们在视觉上就是一张卡片的上下两截 —— 正常书里两个独立
     * 卡片之间永远隔着段距，不会紧贴。命中即说明 `firstLine` 标记落错了行
     * （[BoxGroup.normalizeEdges] 会尝试降级重复首行，这里记录改写后的真实结果）。
     */
    private fun probeSplitCard(plans: List<BoxGroup.Plan>) {
        var prev: BoxGroup.Span? = null
        var split = 0
        var samples = StringBuilder()
        for (index in plans.indices) {
            val plan = plans[index]
            if (plan.role != BoxGroup.Role.WHOLE) continue
            val span = plan.span ?: continue
            val p = prev
            if (p != null &&
                kotlin.math.abs(span.top - p.bottom) < 3f &&
                kotlin.math.abs(span.left - p.left) < 1f &&
                kotlin.math.abs(span.right - p.right) < 1f
            ) {
                split++
                if (split <= 3) {
                    samples.append(" 行").append(index)
                        .append('[').append(lines[index].text.take(6)).append(']')
                        .append(" 首=").append(span.firstLine)
                        .append(" 顶=").append(span.top.toInt())
                        .append(" 底=").append(span.bottom.toInt())
                        .append(" 左=").append(span.left.toInt())
                        .append(" 右=").append(span.right.toInt())
                }
            }
            prev = span
        }
        if (split > 0) {
            FqProbe.log("盒组拆卡 页行=${lines.size} 切分=$split$samples")
        }
    }

    /** 本行盒子的叠缝量（P4-26 从 `TextLine.drawParagraphBox` 提到这里：分组也要用）。 */
    private fun boxSeam(box: EpubBox): Float = BoxSeam.overlapPx(
        backgroundColorAlpha = box.backgroundColor?.let { BoxAlpha.of(it, 1f) },
        opacity = box.opacity,
        hasBorder = box.border.hasAnySide
    )

    /**
     * 相邻两行之间可以外扩的行距（P4-14）。返回 0 表示不外扩。
     *
     * ## 只有「同一种背景」才扩
     *
     * 相邻行可能来自不同段落（不同盒子、不同颜色），背景不一样时外扩会把
     * 别人的地盘涂成本段的颜色。判定用**背景签名**（底色 + 不透明度 + 背景图）
     * 而不是对象同一性：同一个容器盒子可能被拆成多个 [EpubBox] 实例，
     * 靠 `===` 会漏扩 ⇒ 又露缝。
     *
     * ## 为什么系数是 0.5
     *
     * 各行分到的量是相邻行距的一半，两块边界正好落在同一点，
     * 这就是 `includeLineSpacingMiddle` 的语义：接缝落在行距正中的空白里。
     *
     * ## 防越界
     * 段间距也可能很大，无限制外扩会让卡片盖住页边距。上限取本行自身高度。
     */
    private fun adjacentGap(neighbor: TextLine?, line: TextLine): Float {
        /* 🔴 P4-22b：所有「没有同背景邻居」的分支一律返回 [BoxSeam.NO_NEIGHBOR]，
         * **不能返回 0** —— 0 是真实行距（行紧挨着），而 `BoxSeam.extendPx`
         * 只在负数时才不吃叠缝。用 0 兼表两种语义，会让「行紧挨着」这一最该
         * 叠缝的场景反而拿不到 seam ⇒ 每行交界一条抗锯齿亮线。 */
        neighbor ?: return BoxSeam.NO_NEIGHBOR
        val a = line.boxFrame?.box ?: return BoxSeam.NO_NEIGHBOR
        val b = neighbor.boxFrame?.box ?: return BoxSeam.NO_NEIGHBOR
        if (!a.isVisible || !b.isVisible) return BoxSeam.NO_NEIGHBOR
        if (a.backgroundColor != b.backgroundColor) return BoxSeam.NO_NEIGHBOR
        if (a.opacity != b.opacity) return BoxSeam.NO_NEIGHBOR
        if (a.background.imageHref != b.background.imageHref) return BoxSeam.NO_NEIGHBOR
        if (a.backgroundColor == null && a.background.imageHref.isNullOrEmpty()) {
            return BoxSeam.NO_NEIGHBOR
        }
        val delta = if (neighbor.lineTop > line.lineTop) {
            /* 邻居在下面：从本行落脚到下一行抬头的距离 */
            neighbor.lineTop - line.lineBottom
        } else {
            /* 邻居在上面：它的落脚到本行抬头的距离 */
            line.lineTop - neighbor.lineBottom
        }
        /* 🔴 这里是「有邻居、且紧挨着」—— 返回 0 而不是 NO_NEIGHBOR：
         * 两块矩形精确相接正是抗锯齿缝最扎眼的场景，必须让它吃到 seam。 */
        if (delta <= 0f) return 0f
        return delta.coerceAtMost(line.height)
    }

    fun render(view: ContentTextView): Boolean {
        if (!isCompleted) return false
        /* P4-11：图集页**不录制**。
         * 录制缓存的前提是「这一页的画法不变」，而图集的帧号/拖动位移每帧都变；
         * 走缓存就得每次拖动先 `invalidate()` 再重录一整页（含两张图），
         * 比直接画两遍还慢。图集页只有一帧图 + 几行字，直画的代价可以接受。 */
        if (gallery != null) return false
        val top = renderTop
        return canvasRecorder.recordIfNeeded(
            view.width,
            PageRenderShift.pictureHeight(top, renderHeight, 10.dpToPx())
        ) {
            //高度留余，避免图片过高时被截断 下划线最远10dp
            /* P4-32 / P4-34：录制区必须把**负 y** 也算进去。
             *
             * 出血图（`duokan-bleed:…top…`）与全屏图的 `lineTop` 是
             * `-contentTopInset`（画进页眉/状态栏），而 `Picture.beginRecording` 的裁剪
             * 矩形是 `[0,w] × [0,h]`，**负 y 的内容会被 Skia 直接剔除** ——
             * 这就是真机上「出血图顶部被削掉一截、缺口正好是页眉高度」的成因。
             *
             * 🔴 平移方向是 **+top**（往下推），不是 `-top`。
             * 推导见 [PageRenderShift]：要让正文坐标 `-top` 落进图片 `0`，
             * 只有 `contentY + S = 0` 在 `contentY = -top` 时成立 ⇒ `S = +top`。
             * P4-32 第一版写成 `-top`，两处平移叠加后把顶部剔掉**两倍**页眉高度，
             * 还让整页上移 `2 × top` —— 比不修更糟。 */
            withTranslation(0f, PageRenderShift.recordDy(top)) {
                drawPage(view, this)
            }
        }
    }

    fun invalidate() {
        canvasRecorder.invalidate()
    }

    fun invalidateAll() {
        for (i in lines.indices) {
            lines[i].invalidateSelf()
        }
        invalidate()
    }

    fun recycleRecorders() {
        canvasRecorder.recycle()
        for (i in lines.indices) {
            lines[i].recycleRecorder()
        }
    }

    fun hasImageOrEmpty(): Boolean {
        return textLines.any { it.isImage } || textLines.isEmpty()
    }

    fun upRenderHeight() {
        /* P4-8：0 行页必须守卫。结构化路径下「整章只有一张页面背景」的章节
         * （简介/卷首，正文是 display:none 的隐藏标题）段落数为 0，
         * `setTypeStructured` 不产生任何行，收尾的 [onPageCompleted] 会拿着
         * 空页面走到这里 —— 真机崩溃 `NoSuchElementException: List is empty`
         * 就是从 `lines.last()` 来的。空页高度取页面逻辑高度（背景要铺满它）。 */
        if (textLines.isEmpty()) {
            renderHeight = height.toInt().coerceAtLeast(0)
            renderTop = 0
            return
        }
        renderHeight = ceil(lines.last().lineBottom).toInt()
        if (leftLineSize > 0 && leftLineSize != lines.size) {
            val leftHeight = ceil(lines[leftLineSize - 1].lineBottom).toInt()
            renderHeight = max(renderHeight, leftHeight)
        }
        /* P4-32：本页有没有画到正文原点上方的行（出血图/全屏图）。
         * 取最负的 `lineTop` 的相反数 —— 录制区要把这一段也包进来。 */
        val minTop = lines.minOf { it.lineTop }
        renderTop = if (minTop < 0f) ceil(-minTop).toInt() else 0
    }
}
