package io.legado.app.ui.book.read.page.entities

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.model.ImageProvider
import io.legado.app.model.ReadBook
import io.legado.app.model.localBook.epubcss.EpubGalleryFrame
import io.legado.app.ui.book.read.page.ContentTextView
import io.legado.app.ui.book.read.page.provider.ChapterProvider
import io.legado.app.utils.dpToPx
import kotlin.math.max
import kotlin.math.min

/**
 * 一页图集的运行态（P4-11）：帧列表 + 版面几何 + 当前帧 + 拖动位移。
 *
 * 挂在 [TextPage.gallery] 上，**一页一个**。
 *
 * ## 为什么状态放在页面对象里
 *
 * 翻页模式下一次只有一张「当前页」被触摸；把帧号存在页对象上有三个好处：
 * 1. 前后翻页回来，帧号还在原处（就像书签落在这一页）；
 * 2. 绘制层不需要额外的单例状态（多窗口/双页下不会串页）；
 * 3. `TextPage` 是排版协程的产物，帧号与几何同生命周期，不会出现
 *    「几何是上一章算的、帧号是这一章的」这种错配。
 *
 * ## 与 `canvasRecorder` 的关系
 *
 * 图集页**不参与录制缓存**（见 `TextPage.render`）：拖动时每帧都要重画，
 * 走录制等于每拖一像素重录一整页。
 */
class GalleryPage(
    val frames: List<EpubGalleryFrame>,
    /** 图片可用区（内容坐标，已含页边距） */
    val imageRect: RectF,
    /** 图题基线起点（内容坐标） */
    val captionTop: Float,
    /** 圆点/计数的竖直中心（内容坐标） */
    val dotsCenterY: Float
) {

    var frame: Int = 0
        private set

    /** 拖动位移（px，负值 = 往左拖 = 看下一帧） */
    var dragOffset: Float = 0f
        private set

    val count: Int get() = frames.size

    val current: EpubGalleryFrame? get() = frames.getOrNull(frame)

    /** 拖动中的预览帧号（跨过 1/4 帧宽就换）—— 圆点要跟着动，否则拖到一半指示还停在旧帧 */
    val previewFrame: Int
        get() {
            val w = imageRect.width()
            if (w <= 0f) return frame
            return when {
                dragOffset <= -w / 4f -> (frame + 1).coerceAtMost(count - 1)
                dragOffset >= w / 4f -> (frame - 1).coerceAtLeast(0)
                else -> frame
            }
        }

    /**
     * 拖到一半松手：距离过阈值就换帧，否则回弹。
     *
     * @return 帧号是否变了（调用方据此决定要不要 `invalidate`）
     */
    fun settle(): Boolean {
        val w = imageRect.width()
        val moved = when {
            w <= 0f -> false
            dragOffset <= -w / 4f -> step(1)
            dragOffset >= w / 4f -> step(-1)
            else -> false
        }
        dragOffset = 0f
        return moved
    }

    /** 方向 [delta] 上是否还有帧（P4-14：触摸层据此决定「滑动」归属图集还是翻页） */
    fun canStep(delta: Int): Boolean {
        val next = (frame + delta).coerceIn(0, (count - 1).coerceAtLeast(0))
        return next != frame
    }

    fun step(delta: Int): Boolean {
        val next = (frame + delta).coerceIn(0, (count - 1).coerceAtLeast(0))
        if (next == frame) return false
        frame = next
        return true
    }

    fun jumpTo(index: Int): Boolean {
        val next = index.coerceIn(0, (count - 1).coerceAtLeast(0))
        if (next == frame) return false
        frame = next
        return true
    }

    fun dragBy(dx: Float) {
        val w = imageRect.width()
        if (w <= 0f) return
        /* 首帧往右拖、末帧往左拖时**不给位移**：橡皮筋效果要么做全（回弹动画），
         * 要么不做。只给个硬邦邦的偏移会让用户以为下一页有内容。 */
        dragOffset = when {
            frame == 0 && dx > 0f -> 0f
            frame >= count - 1 && dx < 0f -> 0f
            else -> dx.coerceIn(-w, w)
        }
    }

    /** 命中测试：点在图片区还是圆点区（内容坐标） */
    fun isOnImage(x: Float, y: Float): Boolean = imageRect.contains(x, y)

    fun isOnDots(x: Float, y: Float): Boolean {
        if (count <= 1) return false
        val band = 14.dpToPx().toFloat()
        return y >= dotsCenterY - band && y <= dotsCenterY + band
    }
    /** 点圆点跳帧：返回被点中的帧号，点空白返回 -1 */
    fun dotIndexAt(x: Float): Int {
        if (count <= 1) return -1
        if (count > MAX_DOTS) {
            /* 帧太多时圆点退化成「3 / 23」计数（跟多看一致：23 个点根本点不中），
             * 这一带只做「左半边上一帧、右半边下一帧」的粗粒度翻页。 */
            return if (x < imageRect.centerX()) frame - 1 else frame + 1
        }
        val r = DOT_RADIUS_DP.dpToPx().toFloat()
        val gap = DOT_GAP_DP.dpToPx().toFloat()
        val step = 2 * r + gap
        val total = count * 2 * r + (count - 1) * gap
        val left = imageRect.centerX() - total / 2f
        for (i in 0 until count) {
            val cx = left + r + i * step
            if (x >= cx - step / 2f && x <= cx + step / 2f) return i
        }
        return -1
    }

    fun draw(view: ContentTextView, canvas: Canvas) {
        val book = ReadBook.book ?: return
        val rect = imageRect
        if (rect.width() <= 0f || rect.height() <= 0f || frames.isEmpty()) return
        canvas.save()
        canvas.clipRect(rect)
        /* 只画当前帧与左右邻帧：拖动时正好够用，且不会因为 23 帧全画把内存打爆。 */
        val from = max(0, frame - 1)
        val to = min(count - 1, frame + 1)
        for (i in from..to) {
            val f = frames[i]
            val bitmap = ImageProvider.getImage(
                book, f.src, rect.width().toInt(), rect.height().toInt()
            )
            val bw = bitmap.width.toFloat()
            val bh = bitmap.height.toFloat()
            if (bw <= 0f || bh <= 0f) continue
            val scale = min(rect.width() / bw, rect.height() / bh)
            val w = bw * scale
            val h = bh * scale
            val dx = (i - frame) * rect.width() + dragOffset
            val left = rect.left + (rect.width() - w) / 2f + dx
            val top = rect.top + (rect.height() - h) / 2f
            val dest = RectF(left, top, left + w, top + h)
            kotlin.runCatching { canvas.drawBitmap(bitmap, null, dest, view.imagePaint) }
        }
        canvas.restore()
        drawCaptions(canvas)
        drawDots(canvas)
    }

    private fun drawCaptions(canvas: Canvas) {
        val f = current ?: return
        val base = ChapterProvider.contentPaint.textSize
        val paint = TextPaint(ChapterProvider.contentPaint)
        paint.textAlign = Paint.Align.CENTER
        var y = captionTop
        f.title?.let { title ->
            paint.textSize = base
            paint.isFakeBoldText = true
            paint.color = ReadBookConfig.textColor
            canvas.drawText(title, imageRect.centerX(), y - paint.fontMetrics.ascent, paint)
            y += (paint.fontMetrics.descent - paint.fontMetrics.ascent) * 1.1f
        }
        f.subtitle?.let { subtitle ->
            paint.textSize = base * 0.85f
            paint.isFakeBoldText = false
            paint.color = ReadBookConfig.textColor
            paint.alpha = 170
            val maxWidth = imageRect.width() - 12.dpToPx().toFloat()
            val lineHeight = (paint.fontMetrics.descent - paint.fontMetrics.ascent) * 1.1f
            wrap(subtitle, paint, maxWidth, MAX_SUBTITLE_LINES).forEach { line ->
                canvas.drawText(line, imageRect.centerX(), y - paint.fontMetrics.ascent, paint)
                y += lineHeight
            }
        }
    }

    private fun drawDots(canvas: Canvas) {
        if (count <= 1) return
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val active = previewFrame
        if (count > MAX_DOTS) {
            paint.color = ReadBookConfig.textColor
            paint.alpha = 150
            paint.textSize = ChapterProvider.contentPaint.textSize * 0.75f
            paint.textAlign = Paint.Align.CENTER
            val text = "${active + 1} / $count"
            canvas.drawText(
                text, imageRect.centerX(), dotsCenterY - (paint.fontMetrics.ascent +
                        paint.fontMetrics.descent) / 2f, paint
            )
            return
        }
        val r = DOT_RADIUS_DP.dpToPx().toFloat()
        val gap = DOT_GAP_DP.dpToPx().toFloat()
        val step = 2 * r + gap
        val total = count * 2 * r + (count - 1) * gap
        val left = imageRect.centerX() - total / 2f
        for (i in 0 until count) {
            paint.color = ReadBookConfig.textColor
            paint.alpha = if (i == active) 220 else 70
            canvas.drawCircle(left + r + i * step, dotsCenterY, r, paint)
        }
    }

    /**
     * 按字符宽度硬折行（最多 [maxLines] 行，超出用省略号）。
     *
     * 不用 `StaticLayout`：图注只有一两行，为它建一个 Layout 对象比画字本身还贵，
     * 而且这里拿不到「可用宽度对应的 Layout 宽度」的其它上下文。
     */
    private fun wrap(text: String, paint: Paint, maxWidth: Float, maxLines: Int): List<String> {
        if (text.isEmpty() || maxWidth <= 0f) return emptyList()
        val out = ArrayList<String>(maxLines)
        var start = 0
        while (start < text.length && out.size < maxLines) {
            var end = paint.breakText(text, start, text.length, true, maxWidth, null)
            if (end <= 0) break
            end += start
            if (end >= text.length) {
                out += text.substring(start)
                start = text.length
            } else {
                if (out.size == maxLines - 1) {
                    out += text.substring(start, maxOf(start, end - 1)) + "…"
                    start = text.length
                } else {
                    out += text.substring(start, end)
                    start = end
                }
            }
        }
        return out
    }

    companion object {
        /** 超过这个帧数就把圆点换成「3 / 23」计数（23 个点每点 7px 也太小点不中） */
        const val MAX_DOTS = 12
        private const val DOT_RADIUS_DP = 3
        private const val DOT_GAP_DP = 8
        private const val MAX_SUBTITLE_LINES = 2
    }
}
