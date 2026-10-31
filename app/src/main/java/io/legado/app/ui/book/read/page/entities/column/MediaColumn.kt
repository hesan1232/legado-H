package io.legado.app.ui.book.read.page.entities.column

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.annotation.Keep
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.model.ImageProvider
import io.legado.app.model.ReadBook
import io.legado.app.model.localBook.epubcss.EpubMedia
import io.legado.app.ui.book.read.page.ContentTextView
import io.legado.app.ui.book.read.page.entities.TextLine
import io.legado.app.ui.book.read.page.entities.TextLine.Companion.emptyTextLine
import io.legado.app.ui.book.read.page.provider.ChapterProvider
import io.legado.app.utils.dpToPx

/**
 * 音视频块（P4-11）：一行圆角「播放条」，点一下由 `MediaDialog` 播放。
 *
 * ## 为什么是自绘而不是塞一张图片
 *
 * 书里没有「播放按钮」这张图（多看是对 `<a class="duokan-audio">` 加样式 + 原生控件）。
 * 自绘的三角/进度条跟着主题色变，深色背景下不会出现一块突兀的白按钮。
 *
 * ## 有 poster 就画 poster
 *
 * `<video poster="…">` 是作者给的封面帧，画出来用户才知道这段是什么内容
 * （比一个光秃秃的「▶ 视频」有用得多）。poster 走 centerCrop + 半透明黑蒙版，
 * 保证白色文字在任何封面上都读得清。
 */
@Keep
data class MediaColumn(
    override var start: Float,
    override var end: Float,
    val media: EpubMedia
) : BaseColumn {

    override var textLine: TextLine = emptyTextLine

    override fun draw(view: ContentTextView, canvas: Canvas) {
        val height = textLine.height
        if (end - start <= 0f || height <= 0f) return
        val textColor = ReadBookConfig.textColor
        val rect = RectF(start, 2.dpToPx().toFloat(), end, height - 2.dpToPx().toFloat())
        val radius = 8.dpToPx().toFloat()
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = textColor; alpha = 14 }
        canvas.drawRoundRect(rect, radius, radius, fill)
        val poster = drawPoster(canvas, rect, radius, view)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textColor
            this.alpha = if (poster) 40 else 70
            style = Paint.Style.STROKE
            strokeWidth = 1.dpToPx().toFloat()
        }
        canvas.drawRoundRect(rect, radius, radius, stroke)
        val iconColor = if (poster) 0xFFFFFFFF.toInt() else textColor
        drawPlayIcon(canvas, rect, iconColor)
        drawLabel(canvas, rect, if (poster) 0xFFFFFFFF.toInt() else textColor)
    }

    /** @return 是否画上了封面（决定文字/图标要不要反白） */
    private fun drawPoster(canvas: Canvas, rect: RectF, radius: Float, view: ContentTextView): Boolean {
        val poster = media.poster ?: return false
        val book = ReadBook.book ?: return false
        val bitmap = runCatching {
            ImageProvider.getImage(book, poster, rect.width().toInt(), rect.height().toInt())
        }.getOrNull() ?: return false
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return false
        val bw = bitmap.width.toFloat()
        val bh = bitmap.height.toFloat()
        val scale = maxOf(rect.width() / bw, rect.height() / bh)
        val w = bw * scale
        val h = bh * scale
        val left = rect.left + (rect.width() - w) / 2f
        val top = rect.top + (rect.height() - h) / 2f
        canvas.save()
        val clip = Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }
        canvas.clipPath(clip)
        kotlin.runCatching {
            canvas.drawBitmap(bitmap, null, RectF(left, top, left + w, top + h), view.imagePaint)
        }
        canvas.restore()
        val scrim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000 }
        canvas.drawRoundRect(rect, radius, radius, scrim)
        return true
    }

    private fun drawPlayIcon(canvas: Canvas, rect: RectF, color: Int) {
        val size = 14.dpToPx().toFloat()
        val cx = rect.left + 20.dpToPx().toFloat()
        val cy = rect.centerY()
        val circle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            alpha = 45
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, size, circle)
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = 1.dpToPx().toFloat()
        }
        canvas.drawCircle(cx, cy, size, ring)
        val triangle = Path().apply {
            moveTo(cx - size * 0.28f, cy - size * 0.42f)
            lineTo(cx + size * 0.5f, cy)
            lineTo(cx - size * 0.28f, cy + size * 0.42f)
            close()
        }
        canvas.drawPath(triangle, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
    }

    private fun drawLabel(canvas: Canvas, rect: RectF, color: Int) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = ChapterProvider.contentPaint.textSize * 0.92f
            isFakeBoldText = false
        }
        val kind = if (media.isVideo) "视频" else "音频"
        val label = media.label?.takeIf { it.isNotBlank() } ?: kind
        val prefix = if (media.isVideo) "▶ " else "♪ "
        val textStart = rect.left + 40.dpToPx().toFloat()
        val maxWidth = (rect.right - 12.dpToPx().toFloat()) - textStart
        if (maxWidth <= 0f) return
        val text = ellipsize(prefix + label, paint, maxWidth)
        val baseline = rect.centerY() - (paint.fontMetrics.ascent + paint.fontMetrics.descent) / 2f
        canvas.drawText(text, textStart, baseline, paint)
    }

    private fun ellipsize(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        var end = paint.breakText(text, 0, text.length, true, maxWidth - paint.measureText("…"), null)
        if (end <= 0) end = 1
        return text.substring(0, end) + "…"
    }
}
