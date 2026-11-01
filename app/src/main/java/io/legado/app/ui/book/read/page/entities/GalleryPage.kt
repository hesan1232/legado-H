package io.legado.app.ui.book.read.page.entities

import android.graphics.Bitmap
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
import io.legado.app.ui.book.read.page.provider.GallerySwipe
import io.legado.app.utils.dpToPx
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
 *
 * ## P4-24：为什么不流畅
 *
 * 真机反馈「画廊翻页不是很流畅」，三个原因叠在一起：
 *
 * 1. **UI 线程同步解码**：`draw` 里对邻帧无差别调 `ImageProvider.getImage`，
 *    那是一条同步的 `BitmapFactory.decodeFile`。滑动到新帧时邻帧必定未缓存
 *    ⇒ 每换一帧就在主线程解一张上千像素的图（30~80ms，够掉 2~5 帧）。
 *    现在改成：当前帧仍走 `getImage`（必须画出来），**邻帧只走 `getCached`**
 *    命中才画；解不出来的一律交给后台 [warmUp]。
 * 2. **每帧重算几何**：`scale/min` 与 `RectF` 每帧各算 3 遍，`Paint`、`TextPaint`
 *    每帧新建，图注还每帧跑一次 `breakText` 折行。这些结果只跟
 *    「帧 + 图片区尺寸」有关，缓存起来即可。
 * 3. **松手瞬移**：`settle` 原先直接把位移归零并跳帧 —— 拖到一半松手会看到
 *    画面「啪」地跳一格。现在改成先换帧、保留反向位移，再由 View 层把它补间到 0。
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

    /** 吸附动画的起点位移（P4-24）：补间进度 1 时必须归零。 */
    private var settleFrom: Float = 0f

    /** P4-24：零位移下的帧矩形缓存（key 见 [baseRect]）。 */
    private val baseCache = HashMap<String, RectF>(8)

    /** 绘制用的临时矩形：每帧复用，不再 `RectF()` 一把。 */
    private val dest = RectF()

    /** 每帧新建 `Paint` 是白给的对象分配 —— 这两个跟着页面走。 */
    private val dotsPaint by lazy { Paint(Paint.ANTI_ALIAS_FLAG) }
    private val captionPaint by lazy { TextPaint(ChapterProvider.contentPaint) }

    /** 图注副标题的折行结果缓存：`帧号 → 行`（P4-24：`breakText` 不该每帧跑）。 */
    private val subtitleCache = HashMap<Int, List<String>>(4)
    private var subtitleCacheWidth = -1f

    val count: Int get() = frames.size

    val current: EpubGalleryFrame? get() = frames.getOrNull(frame)

    /** 拖动中的预览帧号（跨过 1/4 帧宽就换）—— 圆点要跟着动，否则拖到一半指示还停在旧帧 */
    val previewFrame: Int
        get() = GallerySwipe.previewFrame(imageRect.width(), dragOffset, frame, count)

    /**
     * 松手：算出目标帧与补间起点，把位移留在起点上等 View 层补间。
     *
     * @return true = 需要动画（View 层应当驱动 [applySettle] 从 0 到 1）；
     *   false = 已经停在原位，什么都不用做。
     */
    fun beginSettle(): Boolean {
        val plan = GallerySwipe.settle(imageRect.width(), dragOffset, frame, count)
        if (plan == null) {
            dragOffset = 0f
            settleFrom = 0f
            return false
        }
        frame = plan.first
        settleFrom = plan.second
        dragOffset = plan.second
        return true
    }

    /**
     * 吸附补间的一步。
     *
     * [progress] 由 View 层的动画驱动；传到 1 时位移**必然**归零 ——
     * 这条是不粘手的保证（浮点插值到不了刚好 0）。
     */
    fun applySettle(progress: Float) {
        dragOffset = GallerySwipe.offsetAt(settleFrom, progress)
        if (progress >= 1f) {
            dragOffset = 0f
            settleFrom = 0f
        }
    }

    /**
     * 把 [WINDOW] 内的邻帧解到 LRU 里（后台线程调用）。
     *
     * 不这样预热的话，用户每次滑到下一帧，`draw` 里的 `getCached` 都会扑空
     * ⇒ 那一侧一直黑着，直到 [frame] 真的走过去才一次性解出来（又回到主线程解码）。
     *
     * 串行线程池而不是并行：并发解码两三张整页插图会把内存峰值顶上去，
     * 而且反正用户一次只看得到一帧，先解当前帧再解邻帧才是对的。
     */
    fun warmUp() {
        val book = ReadBook.book ?: return
        if (frames.isEmpty()) return
        val w = imageRect.width().toInt()
        val h = imageRect.height().toInt()
        val jobs = GallerySwipe.window(frame, count).mapNotNull { frames.getOrNull(it)?.src }
        if (jobs.isEmpty()) return
        warmExecutor.execute {
            for (src in jobs) {
                ImageProvider.getCached(book, src)?.let { continue }
                kotlin.runCatching {
                    ImageProvider.getImage(book, src, w, h)
                }
            }
        }
    }

    /** 方向 [delta] 上是否还有帧（P4-14：触摸层据此决定「滑动」归属图集还是翻页） */
    fun canStep(delta: Int): Boolean = GallerySwipe.canStep(frame, count, delta)

    fun step(delta: Int): Boolean {
        val next = (frame + delta).coerceIn(0, (count - 1).coerceAtLeast(0))
        if (next == frame) return false
        frame = next
        dragOffset = 0f
        settleFrom = 0f
        return true
    }

    fun jumpTo(index: Int): Boolean {
        val next = index.coerceIn(0, (count - 1).coerceAtLeast(0))
        if (next == frame) return false
        frame = next
        dragOffset = 0f
        settleFrom = 0f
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
        val w = rect.width()
        /* 只画当前帧与左右邻帧：拖动时正好够用，且不会因为 23 帧全画把内存打爆。
         *
         * P4-24：**只有当前帧允许触发解码。** 邻帧走 `getCached`（命中就画，
         * 扑空就跳过）——它们的解码任务已经由 [warmUp] 丢到后台线程池了，
         * 这里同步解码等于在主线程再解一遍。 */
        for (i in GallerySwipe.window(frame, count)) {
            val f = frames[i]
            val bitmap = if (i == frame) {
                ImageProvider.getImage(book, f.src, w.toInt(), rect.height().toInt())
            } else {
                ImageProvider.getCached(book, f.src) ?: continue
            }
            val base = baseRect(i, bitmap)
            val dx = (i - frame) * w + dragOffset
            drawBitmap(canvas, bitmap, base, dx, view)
        }
        canvas.restore()
        drawCaptions(canvas)
        drawDots(canvas)
    }

    /**
     * 第 [index] 帧在**零位移**处的矩形（居中缩放后的位置）。
     *
     * 每帧调用 3 次 `[ImageProvider]`、每次都重新算一次 `min()` 缩放和居中偏移，
     * 而这些只跟「位图尺寸 + 图片区尺寸」有关 —— 拖动时它们是不变的。
     * 缓存在这里，[draw] 只剩一次 `offset`。
     */
    private fun baseRect(index: Int, bitmap: Bitmap): RectF {
        val key = "${rectKey()}#$index#${bitmap.width}x${bitmap.height}"
        baseCache[key]?.let { return it }
        val rect = imageRect
        val bw = bitmap.width.toFloat()
        val bh = bitmap.height.toFloat()
        val scale = min(rect.width() / bw, rect.height() / bh)
        val w = bw * scale
        val h = bh * scale
        val left = rect.left + (rect.width() - w) / 2f
        val top = rect.top + (rect.height() - h) / 2f
        val out = RectF(left, top, left + w, top + h)
        if (baseCache.size > 8) baseCache.clear()
        baseCache[key] = out
        return out
    }

    private fun drawBitmap(canvas: Canvas, bitmap: Bitmap, base: RectF, dx: Float, view: ContentTextView) {
        dest.set(base)
        dest.offset(dx, 0f)
        kotlin.runCatching { canvas.drawBitmap(bitmap, null, dest, view.imagePaint) }
    }

    private fun rectKey(): String {
        val r = imageRect
        return "${r.left.toInt()}x${r.top.toInt()}x${r.width().toInt()}x${r.height().toInt()}"
    }

    private fun drawCaptions(canvas: Canvas) {
        val f = current ?: return
        val base = ChapterProvider.contentPaint.textSize
        /* P4-24：这里原来是 `TextPaint(ChapterProvider.contentPaint)` —— 每帧
         * （等于每个 touch move）分配一个 TextPaint，而它做的事只是复制同一个对象。 */
        val paint = captionPaint.apply { textAlign = Paint.Align.CENTER }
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
            subtitleLines(frame, subtitle, paint, maxWidth).forEach { line ->
                canvas.drawText(line, imageRect.centerX(), y - paint.fontMetrics.ascent, paint)
                y += lineHeight
            }
        }
    }

    /**
     * 副标题折行的结果缓存（P4-24）。
     *
     * [wrap] 里的 `breakText` 是逐字符量宽的，拖动时每帧对同一句副标题量一次 ——
     * 而结果只跟「帧号 + 可用宽度 + 字号」有关，拖动过程中一个都不会变。
     */
    private fun subtitleLines(
        frameIndex: Int,
        subtitle: String,
        paint: Paint,
        maxWidth: Float
    ): List<String> {
        val widthKey = maxWidth * 1000f + paint.textSize
        if (subtitleCacheWidth != widthKey) {
            subtitleCache.clear()
            subtitleCacheWidth = widthKey
        }
        subtitleCache[frameIndex]?.let { return it }
        val lines = wrap(subtitle, paint, maxWidth, MAX_SUBTITLE_LINES)
        subtitleCache[frameIndex] = lines
        return lines
    }

    private fun drawDots(canvas: Canvas) {
        if (count <= 1) return
        val paint = dotsPaint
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
        /** 吸附动画时长（ms）：再长就有「拖不动」的感觉，再短就看不出是为了让人看清。 */
        const val SETTLE_DURATION_MS = 180L

        /**
         * 邻帧预热的串行线程池（P4-24）。
         *
         * 为什么不复用 `globalExecutor`：那条单线程还要跑文件落地，图集解码一旦排进去，
         * 后面的书源/图片缓存写盘就跟着排队；这里是纯 CPU 活（`BitmapFactory`），
         * 独立一条守护线程最省心。队列里积压的旧任务在用户快速连滑时会被新帧覆盖，
         * 但因为 `getCached` 在入队前先查一次，重复解码的概率很低。
         */
        private val warmExecutor: java.util.concurrent.ExecutorService by lazy {
            java.util.concurrent.Executors.newSingleThreadExecutor { r ->
                Thread(r, "gallery-warm").apply { isDaemon = true }
            }
        }

        /** 超过这个帧数就把圆点换成「3 / 23」计数（23 个点每点 7px 也太小点不中） */
        const val MAX_DOTS = 12
        private const val DOT_RADIUS_DP = 3
        private const val DOT_GAP_DP = 8
        private const val MAX_SUBTITLE_LINES = 2
    }
}
