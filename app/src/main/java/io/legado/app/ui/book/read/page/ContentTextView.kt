package io.legado.app.ui.book.read.page

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.view.animation.DecelerateInterpolator
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.animation.doOnEnd
import io.legado.app.R
import io.legado.app.data.entities.Bookmark
import io.legado.app.help.book.FqProbe
import io.legado.app.help.book.isOnLineTxt
import io.legado.app.help.config.AppConfig
import io.legado.app.model.ImageProvider
import io.legado.app.model.ReadBook
import io.legado.app.model.localBook.epubcss.EpubBackgroundRepeat
import io.legado.app.model.localBook.epubcss.EpubBackgroundSize
import io.legado.app.model.localBook.epubcss.EpubFootnote
import io.legado.app.model.localBook.epubcss.EpubSizeValue
import io.legado.app.model.localBook.epubcss.scaleOf
import io.legado.app.ui.association.OpenUrlConfirmActivity
import io.legado.app.ui.book.read.page.delegate.PageDelegate
import io.legado.app.ui.book.read.page.entities.GalleryPage
import io.legado.app.ui.book.read.page.entities.TextLine
import io.legado.app.ui.book.read.page.entities.TextPage
import io.legado.app.ui.book.read.page.entities.TextPos
import io.legado.app.ui.book.read.page.entities.column.BaseColumn
import io.legado.app.ui.book.read.page.entities.column.ButtonColumn
import io.legado.app.ui.book.read.page.entities.column.TextHtmlColumn
import io.legado.app.ui.book.read.page.entities.column.ImageColumn
import io.legado.app.ui.book.read.page.entities.column.MediaColumn
import io.legado.app.ui.book.read.page.entities.column.ReviewColumn
import io.legado.app.ui.book.read.page.entities.column.TextBaseColumn
import io.legado.app.ui.book.read.page.entities.column.TextColumn
import io.legado.app.ui.book.read.page.provider.ChapterProvider
import io.legado.app.ui.book.read.page.provider.EpubNightTint
import io.legado.app.ui.book.read.page.provider.ImageTapSlop
import io.legado.app.ui.book.read.page.provider.TextPageFactory
import io.legado.app.ui.widget.dialog.FootnoteDialog
import io.legado.app.ui.widget.dialog.MediaDialog
import io.legado.app.ui.widget.dialog.PhotoDialog
import io.legado.app.utils.activity
import io.legado.app.utils.dpToPx
import io.legado.app.utils.getCompatColor
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.startActivity
import io.legado.app.utils.toastOnUi
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/**
 * 阅读内容视图
 */
class ContentTextView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    var selectAble = AppConfig.textSelectAble
    val selectedPaint by lazy {
        Paint().apply {
            color = context.getCompatColor(R.color.btn_bg_press_2)
            style = Paint.Style.FILL
        }
    }
    private var callBack: CallBack
    private val visibleRect = ChapterProvider.visibleRect
    val selectStart = TextPos(0, -1, -1)
    private val selectEnd = TextPos(0, -1, -1)
    var textPage: TextPage = TextPage()
        private set
    var isMainView = false
    var longScreenshot = false
    var reverseStartCursor = false
    var reverseEndCursor = false

    //滚动参数
    private val pageFactory get() = callBack.pageFactory
    private val pageDelegate get() = callBack.pageDelegate
    private var pageOffset = 0
    private var autoPager: AutoPager? = null
    private var isScroll = false
    private val renderRunnable by lazy { Runnable { preRenderPage() } }
    private var lastClickTime = 0L
    private var doubleClick = false
    /** P4-24：图集吸附动画。换页/有点抬都要 cancel，否则动画回调会给已经换掉的旧页写位移。 */
    private var galleryAnimator: ValueAnimator? = null

    //绘制图片的paint
    val imagePaint by lazy {
        Paint().apply {
            isAntiAlias = AppConfig.useAntiAlias
        }
    }

    init {
        callBack = activity as CallBack
    }

    /**
     * 设置内容
     */
    fun setContent(textPage: TextPage) {
        /* P4-24：动画是绑定在**上一个** GalleryPage 上的，这里 textPage 已经换人，
         * 不停掉就会继续向旧页写位移（看不见但白跑；更糟的是它可能延后 warmUp）。 */
        galleryAnimator?.cancel()
        galleryAnimator = null
        this.textPage = textPage
        /* P4-24：新页第一帧往往一张图都没解码（邻居们尤其如此）—— 趁用户还没开始
         * 滑，先把当前帧 ±1 解到 LRU 里，真正的 decode 就不在主线程了。 */
        textPage.gallery?.warmUp()
        // 非滑动翻页动画需要同步重绘，不然翻页可能会出现闪烁
        if (isScroll) {
            postInvalidate()
        } else {
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!isMainView) return
        /* 🔴 不能在这里直接读页眉页脚高度：`content_text_view` 在 XML 里排最前
         * （z 序需要），所以它自己的 `onSizeChanged` 早于 `ll_header` / `ll_footer`
         * 的 layout —— 那一刻它们的 `height` 还是 0。
         * 推到下一帧读，并由 `PageView.onLayout` 兜一次（见 [applyLayoutInsets]）。 */
        post { applyLayoutInsets() }
        textPage.format()
    }

    /**
     * 按「页眉页脚当前实际高度」更新排版尺寸（P4-4）。
     *
     * 幂等：**尺寸与 offset 都没变**才什么都不做（`PageView.onLayout` 会频繁调到这里，
     * 而 `ChapterProvider.upViewSize` 内部还有自己的 300ms 防抖，不在这里挡一道会
     * 一直重置那个防抖计时器）。
     *
     * 🔴 P4-44：去重判据里**必须包含视图尺寸**。此前只比 `top/bottom`
     * （页眉页脚 offset），于是「视图变高变矮、但页眉页脚高度没变」这一整类变化
     * （刘海填充开关改 `vwRoot` padding、窗口从分屏/浮窗还原、进入沉浸模式……）
     * 都被挡在这里 —— 排版尺寸停在上一次，整章按旧高度分页：
     * 真机表现就是「一页只排到屏幕小半截，下面空一大片 / 卡片被拦腰切断」。
     */
    fun applyLayoutInsets(force: Boolean = false) {
        if (!isMainView) return
        if (width <= 0 || height <= 0) return
        val top = callBack.contentTopOffset
        val bottom = callBack.contentBottomOffset
        val unchanged = width == lastWidth && height == lastHeight &&
            top == lastTopInset && bottom == lastBottomInset
        /* P4-43：刘海左右 inset 只进 `ChapterProvider`，不碰视图尺寸也不碰 offset，
         * 上面的判据挡不住 —— 开关要「立即生效」必须能强制穿透。 */
        if (!force && unchanged) return
        lastWidth = width
        lastHeight = height
        lastTopInset = top
        lastBottomInset = bottom
        ChapterProvider.upViewSize(width, height, top, bottom)
    }

    private var lastWidth = -1
    private var lastHeight = -1
    private var lastTopInset = -1
    private var lastBottomInset = -1

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        autoPager?.onDraw(canvas)
        if (longScreenshot) {
            canvas.translate(0f, scrollY.toFloat())
        }
        check(!visibleRect.isEmpty) { "visibleRect 为空" }
        /* 🔴 P4-4：裁剪放到整个渲染视图（= 整页），然后把画布平移到「正文区域」原点。
         *
         * 改造前这里是 `clipRect(visibleRect)` —— 它向内收 10px，加上渲染视图本身被
         * 约束在页眉页脚之间，出血图只能画到版心附近，**到不了状态栏**（用户看到的就是
         * 「出血图/全屏背景上面空一条」）。放开裁剪 + 平移之后：
         * - 正文坐标不变（原点仍是正文区域左上角），画出来还是原位；
         * - 出血图用负 y 画进页眉/状态栏，用超出逻辑高度的 y 画进页脚/导航栏。
         * 正文不会因为放开裁剪而画歪：它的坐标本来就落在版心内。 */
        canvas.clipRect(0f, 0f, width.toFloat(), height.toFloat())
        /* P4-7：页面背景（`body` 的背景色/背景图）画在**最底层**，且在画布平移之前
         * —— 它要铺满整个渲染视图（含页眉页脚那一带），坐标系是视图坐标而不是正文坐标。 */
        drawPageBackground(canvas)
        val topInset = ChapterProvider.contentTopInset
        if (topInset != 0) {
            canvas.translate(0f, topInset.toFloat())
        }
        drawPage(canvas)
    }

    /**
     * 页面背景（P4-7）。
     *
     * 多看系制书的「制作说明 / 简介 / 卷首 / 整卷底色」全部表达在
     * `body.someClass{background:…}` 上，而盒子层只服务段落 —— 不在这里补一笔，
     * 那些页面就只剩几行光秃秃的黑字（真机表现）。
     *
     * 绘制顺序：先底色后底图（CSS 里 `background` 简写的 color 在图片之下）。
     *
     * 🔴 图片走 [ImageProvider.getImage]：它只查本地缓存、不做网络请求，首次未命中
     * 会返回内置占位图。排版阶段 [TextChapterLayout.warmBackgroundImages] 已经预热过
     * 页面背景（见那里的注释），所以正常路径下这里能拿到真图。
     */
    private fun drawPageBackground(canvas: Canvas) {
        /* P4-30：按当前页首段的段号取 —— 一章跨多个 xhtml 时各文件背景不同，
         * 只认第一个会把后面的页涂成前一页的底色
         * （《诡秘之主》「制作说明」章里 `introduction.xhtml` 的 `bgcolor` 土黄
         * 就被 `illustration.xhtml` 的 `.box-bg` 白底盖掉，整页纯白）。 */
        val bg = textPage.textChapter.backgroundFor(textPage) ?: return
        if (!bg.isVisible) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        /* P4-33：夜间必须反色。
         *
         * 结构化数据里存的**一律是书里写的白天原色**（见 `TextChapterLayout` 落盘注释），
         * 夜间反色统一在绘制层做 —— 盒子底色 / 边框 / 文字 / 阴影全都过了
         * [EpubNightTint]，只有这里漏了。后果真机可见：《诡秘之主》简介页那块
         * `bgcolor="#CC9966"` 土黄底夜间仍是土黄，而压在它上面的正文已经被反成浅色，
         * 对比度直接塌掉（土黄底 + 白字）。
         *
         * [EpubNightTint.apply] 是纯位运算、alpha 原样保留，白天走的是原样返回分支，
         * 所以这一行对白天零影响。 */
        bg.color?.let { canvas.drawColor(EpubNightTint.apply(it, AppConfig.isNightTheme)) }
        val href = bg.background.imageHref
        if (href.isNullOrBlank()) return
        /* 书可能已经切走（ReadBook.book 变成另一本），此时不画 —— 画错书的底图
         * 比不画更糟。 */
        val book = ReadBook.book ?: return
        val bitmap: Bitmap = runCatching {
            ImageProvider.getImage(book, href, w.toInt(), h.toInt())
        }.getOrNull() ?: return
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return

        val tile = when (bg.background.repeat) {
            EpubBackgroundRepeat.NoRepeat -> Shader.TileMode.CLAMP
            else -> Shader.TileMode.REPEAT
        }
        val shader = BitmapShader(bitmap, tile, tile)
        val bw = bitmap.width.toFloat()
        val bh = bitmap.height.toFloat()
        /* P4-14：`sizeOf` 同时处理 cover/contain 与 px/%/auto（`100% 100%` 必须按容器
         * 折算），且 **x/y 倍率各自独立** —— 拉伸铺满时两者本就不等比。 */
        val (sx, sy) = bg.background.size.scaleOf(bw, bh, w, h)
        val matrix = Matrix()
        matrix.setScale(sx, sy)
        val pos = bg.background.position
        matrix.postTranslate(
            (w - bw * sx) * pos.xPercent,
            (h - bh * sy) * pos.yPercent
        )
        shader.setLocalMatrix(matrix)
        paint.shader = shader
        canvas.drawRect(RectF(0f, 0f, w, h), paint)
        paint.shader = null
    }

    /**
     * 绘制页面
     */
    private fun drawPage(canvas: Canvas) {
        var relativeOffset = relativeOffset(0)
        textPage.draw(this, canvas, relativeOffset)
        if (!callBack.isScroll) return
        //滚动翻页
        if (!pageFactory.hasNext()) return
        val textPage1 = relativePage(1)
        relativeOffset += textPage.height
        textPage1.draw(this, canvas, relativeOffset)
        if (!pageFactory.hasNextPlus()) return
        relativeOffset += textPage1.height
        if (relativeOffset < ChapterProvider.visibleHeight) {
            val textPage2 = relativePage(2)
            textPage2.draw(this, canvas, relativeOffset)
        }
    }

    override fun computeScroll() {
        pageDelegate?.computeScroll()
        autoPager?.computeOffset()
    }

    /**
     * 滚动事件
     * pageOffset 向上滚动 减小 向下滚动 增大
     * pageOffset 范围 0 ~ -textPage.height 大于0为上一页，小于-textPage.height为下一页
     * 以内容显示区域顶端为界，pageOffset的绝对值为textPage上方的高度
     * pageOffset + textPage.height 为 textPage 下方的高度
     */
    fun scroll(mOffset: Int) {
        pageOffset += mOffset
        if (longScreenshot) {
            scrollY += -mOffset
        }
        if (!pageFactory.hasPrev() && pageOffset > 0) {
            pageOffset = 0
            pageDelegate?.abortAnim()
        } else if (!pageFactory.hasNext()
            && pageOffset < 0
            && pageOffset + textPage.height < ChapterProvider.visibleHeight
        ) {
            val offset = (ChapterProvider.visibleHeight - textPage.height).toInt()
            pageOffset = min(0, offset)
            pageDelegate?.abortAnim()
        } else if (pageOffset > 0) {
            if (pageFactory.moveToPrev(true)) {
                pageOffset -= textPage.height.toInt()
            } else {
                pageOffset = 0
                pageDelegate?.abortAnim()
            }
        } else if (pageOffset < -textPage.height) {
            val height = textPage.height
            if (pageFactory.moveToNext(upContent = true)) {
                pageOffset += height.toInt()
            } else {
                pageOffset = -height.toInt()
                pageDelegate?.abortAnim()
            }
        }
        postInvalidate()
    }

    fun submitRenderTask() {
        renderThread.submit(renderRunnable)
    }

    private fun preRenderPage() {
        val view = this
        var invalidate = false
        pageFactory.run {
            if (hasPrev() && prevPage.render(view)) {
                invalidate = true
            }
            if (curPage.render(view)) {
                invalidate = true
            }
            if (hasNext() && nextPage.render(view) && callBack.isScroll) {
                invalidate = true
            }
            if (hasNextPlus() && nextPlusPage.render(view) && callBack.isScroll
                && relativeOffset(2) < ChapterProvider.visibleHeight
            ) {
                invalidate = true
            }
            if (invalidate) {
                postInvalidate()
                pageDelegate?.postInvalidate()
            }
        }
    }

    /**
     * 重置滚动位置
     */
    fun resetPageOffset() {
        pageOffset = 0
    }

    /**
     * 长按
     */
    fun longPress(
        x: Float,
        y: Float,
        select: (textPos: TextPos) -> Unit,
    ) {
        touch(x, y) { _, textPos, _, _, column ->
            when (column) {
                is ImageColumn -> callBack.onImageLongPress(x, y, column.src)
                is TextColumn -> {
                    if (!selectAble) return@touch
                    column.selected = true
                    select(textPos)
                }
                is TextHtmlColumn -> {
                    if (!selectAble) return@touch
                    column.selected = true
                    select(textPos)
                }
            }
        }
    }

    /**
     * 单击
     * @return true:已处理, false:未处理
     */
    @Suppress("UNUSED_ANONYMOUS_PARAMETER")
    fun click(x: Float, y: Float): Boolean {
        /* P4-11：图集页的点击先于一切。
         *
         * 图集页是一整页的图 + 圆点，没有可以「点中文字/图片列」的东西：
         * 落在圆点带上就跳帧，落在图上就进全屏，落在缝隙里**也当已处理**
         * （否则会掉进九宫格点击动作，用户想点下一帧却翻页了）。 */
        galleryTap(x, y)?.let { return it }
        val currentTime = System.currentTimeMillis()
        val debounceClick = currentTime - lastClickTime < 300L //300毫秒防抖和双击
        lastClickTime = currentTime
        doubleClick = if (debounceClick) {
            !doubleClick
        } else {
            false
        }
        var handled = false
        /* 排查探针（P4-38）：先证明「触摸到达了 click()」，且 visibleRect 放行。
         * 没有这一行 = 手势被别处吃掉/被 visibleRect 挡掉，跟图片 click 数据无关。
         * 有这一行但没有后续「落点 …」= 手指没落在任何行内（行间隙、页边距）。 */
        FqProbe.log("click x=${x.toInt()} y=${y.toInt()} visible=$visibleRect")
        touch(x, y) { _, textPos, textPage, textLine, column ->
            FqProbe.log("落点 ${column.javaClass.simpleName} x=${x.toInt()} y=${y.toInt()}")
            when (column) {
                is ButtonColumn -> {
                    context.toastOnUi("Button Pressed!")
                    handled = true
                }

                is ReviewColumn -> {
                    context.toastOnUi("Button Pressed!")
                    handled = true
                }

                /* P4-11：音视频块 —— 点开播放器。 */
                is MediaColumn -> {
                    activity?.showDialogFragment(
                        MediaDialog(
                            src = column.media.src,
                            isVideo = column.media.isVideo,
                            label = column.media.label,
                            poster = column.media.poster
                        )
                    )
                    handled = true
                }

                is ImageColumn -> {
                    handled = handleImageColumnClick(column, debounceClick, "落点")
                }
                is TextHtmlColumn -> {
                    column.linkUrl?.let {
                        activity?.startActivity<OpenUrlConfirmActivity> {
                            putExtra("uri", it)
                        }
                        handled = true
                    }
                }

                /* P4-12（#51）：正文里的超链接。
                 *
                 * 结构化路径的链接不像压平路径那样有 `TextHtmlColumn`（那是 `Spanned`
                 * 的 `URLSpan` 产物），它只是「这个字带 href」⇒ 挂在列的 [RunStyle] 上。
                 *
                 * `#片段` 是章节内锚点：本期没有锚点索引，**保持点了不动**
                 * （旧行为就是这样，退了也不比现在差）；外链/相对路径交给确认页，
                 * 与 `TextHtmlColumn` 同一个出口。 */
                is TextColumn -> {
                    /* 排查探针（P4-37）：占位符被当成普通文字排了（没变成图片列）时，
                     * 点击自然没人接 —— 这一行专抓「图看得见、其实只是个字符」。 */
                    if (column.charData == io.legado.app.ui.book.read.page.provider.ChapterProvider.srcReplaceStr) {
                        FqProbe.log("命中占位符文本列（未装配成图片列）")
                    }
                    val link = column.runStyle?.link
                    /* D-08：文字脚注锚点（`<sup><a href="#fn1">[1]</a></sup>`）。
                     * builder 把注释文字编进了 link（`footnote:` 前缀），与图片脚注
                     * 共用同一个弹窗 —— 用户在两种制书风格里点到的都是同一种东西。 */
                    val footnote = EpubFootnote.textOfClick(link)
                    if (footnote != null) {
                        activity?.showDialogFragment(FootnoteDialog(footnote))
                        handled = true
                    } else if (!link.isNullOrEmpty() && !link.startsWith("#")) {
                        activity?.startActivity<OpenUrlConfirmActivity> {
                            putExtra("uri", link)
                        }
                        handled = true
                    }
                }
            }
        }
        /* P4-41：**点不到气泡**的兜底（修复 P4-40 的提前返回漏洞）。
         *
         * 真机取证（10082/10084）：段评气泡只有 24dp 见方，拇指落点系统性偏低
         * 50~80px，恰好落在气泡**下一行的正文**上 ⇒ 命中 `TextColumn`（`handled=false`）。
         * P4-40 写的是 `if (touchedColumn) return handled` —— 只要碰到**任意**一列
         * （含纯文字列）就提前返回，兜底永远轮不到 ⇒ 穿透九宫格（用户看到的「进度同步弹窗」）。
         *
         * 现在只在「确实点中了动作」（图片/链接/脚注，`handled=true`）时才提前返回；
         * 纯文字命中与「没碰到任何列」一样，继续走 [findNearbyClickableImage] 找最近的
         * 可点图列，命中优先级仍低于一切正常路径。 */
        if (handled) return true
        val nearby = findNearbyClickableImage(x, y)
        if (nearby != null) {
            FqProbe.log(
                "兜底命中图列 x=${x.toInt()} y=${y.toInt()}" +
                    " 行y=[${nearby.textLine.lineTop.toInt()},${nearby.textLine.lineBottom.toInt()}]" +
                    " x=[${nearby.start.toInt()},${nearby.end.toInt()}]"
            )
            return handleImageColumnClick(nearby, debounceClick, "兜底")
        }
        return handled
    }

    /**
     * 图片列的点击派发（P4-40 从 `click()` 里提出来，精确命中与兜底共用）。
     *
     * @param from 探针标签：`落点` = 行列精确命中，`兜底` = [findNearbyClickableImage]
     */
    private fun handleImageColumnClick(
        column: ImageColumn,
        debounceClick: Boolean,
        from: String
    ): Boolean {
        /* 排查探针（P4-37）：手指到底有没有落在图片列上、这一列带不带动作。
         * 「命中但 click=null」= 解析/装配丢动作；
         * 「命中且 click 有值」= 派发之后的 JS 有问题。 */
        FqProbe.log(
            "$from 图片列 click=${column.click?.take(70) ?: "null"}" +
                " way=${AppConfig.clickImgWay} debounce=$debounceClick" +
                " src=${column.src.take(24)}"
        )
        /* P4-6：脚注优先于「点击图片」设置。
         *
         * 脚注图标在语义上是**链接**而不是插图，走 `clickImgWay` 的
         * 「预览图片」会让用户点一个 16px 的小喇叭却弹出一张放大到满屏的
         * 喇叭位图。所以这一层必须在 `clickImgWay` 之前拦住。
         *
         * 拦住的条件只有 `footnote:` 前缀 —— 书源脚本（`@js:` 等）不在此列。 */
        val footnote = EpubFootnote.textOfClick(column.click)
        if (footnote != null) {
            activity?.showDialogFragment(FootnoteDialog(footnote))
            return true
        }
        return when (AppConfig.clickImgWay) {
            "1" -> { //预览图片
                activity?.showDialogFragment(PhotoDialog(column.src, isBook = true))
                true
            }

            "2" -> { //兼容处理
                if (!debounceClick && ReadBook.book?.isOnLineTxt == true) {
                    val click = column.click
                    if (!click.isNullOrBlank()) {
                        callBack.clickImg(click, column.src)
                        true
                    } else {
                        callBack.oldClickImg(column.src)
                    }
                } else false
            }

            "3" -> false //关闭

            "4" -> { //双击
                if (doubleClick) {
                    val click = column.click
                    if (!click.isNullOrBlank()) {
                        callBack.clickImg(click, column.src)
                        true
                    } else false
                } else true
            }

            else -> { //默认点击
                if (!debounceClick) {
                    val click = column.click
                    if (!click.isNullOrBlank()) {
                        callBack.clickImg(click, column.src)
                        true
                    } else false
                } else false
            }
        }
    }

    /**
     * P4-40：找「离手指最近、且带动作」的图片列，作为精确命中失败后的兜底。
     *
     * 只认**当前页**：跨页兜底会把下一页的图标当成这一页的，翻页时就会莫名其妙弹东西。
     *
     * 竖直容差不对称 —— 向下给满一行（[DOWN_FACTOR]），向上只给 0.4 行：
     * - 向下：真机上手指落点系统性偏低（拇指接触面重心），这是拇指用户的物理事实；
     * - 向上：上一行的正文/图标就在那里，放太松会把「点上一行文字」抢成「点这里的气泡」。
     *
     * 水平容差沿用 [ImageColumn.isTouch] 的口径（右边界多给 20dp），左边只多给 8dp。
     */
    private fun findNearbyClickableImage(x: Float, y: Float): ImageColumn? {
        val page = relativePage(0)
        if (page.lines.isEmpty()) return null
        val leftSlack = 8.dpToPx().toFloat()
        val rightSlack = 20.dpToPx().toFloat()
        val minTarget = 48.dpToPx().toFloat()
        var best: ImageColumn? = null
        var bestDy = Float.MAX_VALUE
        for (line in page.lines) {
            val lineHeight = line.lineBottom - line.lineTop
            if (lineHeight <= 0f) continue
            if (!line.columns.any { it is ImageColumn }) continue
            val inBand = ImageTapSlop.accept(
                line.lineTop, line.lineBottom, y,
                UP_FACTOR, DOWN_FACTOR, minTarget
            )
            if (!inBand) continue
            for (column in line.columns) {
                if (column !is ImageColumn) continue
                if (column.click.isNullOrBlank()) continue
                if (x < column.start - leftSlack || x > column.end + rightSlack) continue
                val dy = ImageTapSlop.verticalDistance(line.lineTop, line.lineBottom, y)
                if (dy < bestDy) {
                    bestDy = dy
                    best = column
                }
            }
        }
        return best
    }

    /* ------------------------- P4-11：图集页交互 ------------------------- */

    /**
     * 当前页是不是图集页。
     *
     * 触摸层（[io.legado.app.ui.book.read.page.ReadView]）靠它决定「这次手势归谁」：
     * 图集页上横打算翻帧，不算翻页。
     */
    val isGalleryPage: Boolean get() = textPage.gallery != null

    /**
     * 手势命中测试（P4-14）：手指是否落在**图集图**上。
     *
     * 只认图片矩形，**不认圆点带**——圆点是「点一下跳帧」，从这里起手滑动应当照常翻页。
     * 单帧图集没有可拖的东西，也返回 false（点击放大仍走 [galleryTap]）。
     */
    fun galleryHitTest(x: Float, y: Float): Boolean {
        val gallery = textPage.gallery ?: return false
        if (gallery.count <= 1) return false
        return gallery.isOnImage(x, y)
    }

    /**
     * 图集页单击。
     *
     * @return null = 本页不是图集（交给常规点击逻辑）；
     *   true/false = 已/未处理（**永远是 true**，见 [click] 里的注释）
     */
    private fun galleryTap(x: Float, y: Float): Boolean? {
        val gallery = textPage.gallery ?: return null
        if (gallery.isOnDots(x, y)) {
            val index = gallery.dotIndexAt(x)
            if (index >= 0 && gallery.jumpTo(index)) {
                invalidate()
            }
            return true
        }
        if (gallery.isOnImage(x, y)) {
            gallery.current?.let { frame ->
                activity?.showDialogFragment(PhotoDialog(frame.src, isBook = true))
            }
        }
        return true
    }

    /** 图集拖动中：只改位移并重绘（不碰录制器，图集页本来就直画） */
    fun galleryDrag(dx: Float) {
        val gallery = textPage.gallery ?: return
        /* 手势起手时预热一次即可：邻帧解码越早开始，drag 过程中露出的那一侧越不会空白。
         * 不能每个 move 都预热 —— decode 是按 60fps 排队的，重复入队等于给自己加负载。 */
        if (gallery.dragOffset == 0f && dx != 0f) {
            gallery.warmUp()
        }
        gallery.dragBy(dx)
        invalidate()
    }

    /**
     * 图集松手：过阈值换帧，否则回弹 —— **并且要把这段回弹补间出来**（P4-24）。
     *
     * 旧实现把 `dragOffset` 直接归零、帧号跳一格：拖到一半松手会看到画面「啪」
     * 地跳一下，这就是用户说的「不流畅」。现在交给 [GalleryPage.beginSettle]
     * 算出「新帧 + 残留位移」，再用一条 180ms 的减速动画把残留位移推到 0。
     *
     * 🔴 必须 `invalidate()` 而不是 `postInvalidate()`：触摸事件在 UI 线程，
     * `post` 会让「动画第一帧」之前的那幅旧位移画面多留一帧（粘手感）。
     */
    fun gallerySettle() {
        val gallery = textPage.gallery ?: return
        galleryAnimator?.cancel()
        galleryAnimator = null
        if (!gallery.beginSettle()) {
            invalidate()
            gallery.warmUp()
            return
        }
        invalidate()
        galleryAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = GalleryPage.SETTLE_DURATION_MS
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                gallery.applySettle(it.animatedValue as Float)
                invalidate()
            }
            doOnEnd {
                galleryAnimator = null
                gallery.warmUp()
            }
            start()
        }
    }

    /**
     * 拖动方向 [dx] 上还有没有下一帧（P4-14）。
     *
     * 在**边界**上（首帧继续往右、末帧继续往左）返回 false —— 触摸层据此把手势
     * 让给翻页，否则「翻到最后一帧就卡死在这一页，永远翻不到下一章」。
     */
    fun galleryCanStep(dx: Float): Boolean {
        val gallery = textPage.gallery ?: return false
        return gallery.canStep(if (dx < 0f) 1 else -1)
    }

    /**
     * 选择文字
     */
    fun selectText(
        x: Float,
        y: Float,
        select: (textPos: TextPos) -> Unit,
    ) {
        touchRough(x, y) { _, textPos, _, _, column ->
            if (column is TextBaseColumn) {
                column.selected = true
                select(textPos)
            }
        }
    }

    /**
     * 开始选择符移动
     */
    fun selectStartMove(x: Float, y: Float) {
        touchRough(x, y) { _, textPos, _, _, _ ->
            if (selectStart.compare(textPos) == 0) {
                return@touchRough
            }
            if (textPos.compare(selectEnd) <= 0) {
                selectStartMoveIndex(textPos)
            } else {
                touchRough(x - 2 * cursorWidth, y) { _, textPos, _, _, _ ->
                    if (textPos.compare(selectEnd) > 0) {
                        reverseStartCursor = true
                        reverseEndCursor = false
                        selectEnd.columnIndex++
                        selectStartMoveIndex(selectEnd)
                        selectEndMoveIndex(textPos)
                    }
                }
            }
        }
    }

    /**
     * 结束选择符移动
     */
    fun selectEndMove(x: Float, y: Float) {
        touchRough(x, y) { _, textPos, _, _, _ ->
            if (textPos.compare(selectEnd) == 0) {
                return@touchRough
            }
            if (textPos.compare(selectStart) >= 0) {
                selectEndMoveIndex(textPos)
            } else {
                touchRough(x + 2 * cursorWidth, y) { _, textPos, _, _, _ ->
                    if (textPos.compare(selectStart) < 0) {
                        reverseEndCursor = true
                        reverseStartCursor = false
                        selectStart.columnIndex--
                        selectEndMoveIndex(selectStart)
                        selectStartMoveIndex(textPos)
                    }
                }
            }
        }
    }

    /**
     * 触碰位置信息
     * @param touched 回调
     * @return true = 真的碰到了一列（回调已执行）；false = 落在行间隙/页边距/x 在所有列之外
     */
    private fun touch(
        x: Float,
        y: Float,
        touched: (
            relativeOffset: Float,
            textPos: TextPos,
            textPage: TextPage,
            textLine: TextLine,
            column: BaseColumn
        ) -> Unit
    ): Boolean {
        if (!visibleRect.contains(x, y)) {
            FqProbe.log("落点 超出可见区 x=${x.toInt()} y=${y.toInt()} vis=$visibleRect")
            return false
        }
        var relativeOffset: Float
        for (relativePos in 0..2) {
            relativeOffset = relativeOffset(relativePos)
            if (relativePos > 0) {
                //滚动翻页
                if (!callBack.isScroll) break
                if (relativeOffset >= ChapterProvider.visibleHeight) break
            }
            val textPage = relativePage(relativePos)
            for ((lineIndex, textLine) in textPage.lines.withIndex()) {
                if (textLine.isTouch(x, y, relativeOffset)) {
                    for ((charIndex, textColumn) in textLine.columns.withIndex()) {
                        if (textColumn.isTouch(x)) {
                            touched.invoke(
                                relativeOffset,
                                TextPos(relativePos, lineIndex, charIndex),
                                textPage, textLine, textColumn
                            )
                            return true
                        }
                    }
                    /* P4-39 诊断：行命中了，但 x 掉在所有列之外。
                     * 这一支原本静默 `return`（= click 返回 false ⇒ 穿透到九宫格），
                     * 真机表现就是「气泡看得见、点了一点反应都没有」。 */
                    FqProbe.log(
                        "落点 行命中但无列 pos=$relativePos line=$lineIndex" +
                            " y=[${textLine.lineTop.toInt()},${textLine.lineBottom.toInt()}]" +
                            " 行x=[${textLine.lineStart.toInt()},${textLine.lineEnd.toInt()}]" +
                            " ${probeLineColumns(textLine, x)}"
                    )
                    return false
                }
            }
        }
        /* P4-39 诊断：一个行都没命中 ⇒ 手指不在任何行带里（空行区/页边距/排版与绘制错位） */
        FqProbe.log(
            "落点 无行命中 x=${x.toInt()} y=${y.toInt()} pageOffset=${pageOffset.toInt()}" +
                " ${probePageGeometry(y)}"
        )
        return false
    }

    /** 诊断用：这一行里 x 附近有哪些列、图列都在哪 */
    private fun probeLineColumns(line: TextLine, x: Float): String {
        val columns = line.columns
        if (columns.isEmpty()) return "列数=0"
        val covering = columns.count { it.isTouch(x) }
        val nearest = columns.minByOrNull {
            when {
                x < it.start -> it.start - x
                x > it.end -> x - it.end
                else -> 0f
            }
        }
        val sb = StringBuilder()
        sb.append("列数=${columns.size} 覆盖x=$covering")
        nearest?.let {
            sb.append(" 最近列=${it.javaClass.simpleName}[${it.start.toInt()},${it.end.toInt()}]")
        }
        val images = columns.filterIsInstance<ImageColumn>()
        if (images.isNotEmpty()) {
            sb.append(" 图列=")
            sb.append(
                images.joinToString(",") {
                    "[${it.start.toInt()},${it.end.toInt()}]${if (it.click.isNullOrBlank()) "无动作" else "*"}"
                }
            )
        }
        return sb.toString()
    }

    /** 诊断用：本页行带范围 + 所有图片列所在行（y 区间与 x 区间） */
    private fun probePageGeometry(y: Float): String {
        val page = relativePage(0)
        val lines = page.lines
        if (lines.isEmpty()) return "第0页无行 pageOffset=$pageOffset"
        val sb = StringBuilder()
        sb.append("行数=${lines.size} 页高=${page.height.toInt()}")
        val first = lines.first()
        val last = lines.last()
        sb.append(" 行带=[${first.lineTop.toInt()}..${last.lineBottom.toInt()}]")
        val nearest = lines.minByOrNull { kotlin.math.abs((it.lineTop + it.lineBottom) / 2 - y) }
        nearest?.let {
            sb.append(" 最近行y=[${it.lineTop.toInt()},${it.lineBottom.toInt()}]")
            sb.append(" x=[${it.lineStart.toInt()},${it.lineEnd.toInt()}]")
        }
        val imageLines = lines.withIndex().filter { (_, l) -> l.columns.any { c -> c is ImageColumn } }
        sb.append(" 图列行数=${imageLines.size}")
        imageLines.take(10).forEach { (index, line) ->
            val cols = line.columns.filterIsInstance<ImageColumn>()
                .joinToString(",") { "[${it.start.toInt()},${it.end.toInt()}]${if (it.click.isNullOrBlank()) "" else "*"}" }
            sb.append(" |L$index y=[${line.lineTop.toInt()},${line.lineBottom.toInt()}] $cols")
        }
        return sb.toString()
    }

    /**
     * 触碰位置信息
     * 文本选择专用
     * @param touched 回调
     */
    private fun touchRough(
        x: Float,
        y: Float,
        touched: (
            relativeOffset: Float,
            textPos: TextPos,
            textPage: TextPage,
            textLine: TextLine,
            column: BaseColumn
        ) -> Unit
    ) {
        var relativeOffset: Float
        for (relativePos in 0..2) {
            relativeOffset = relativeOffset(relativePos)
            if (relativePos > 0) {
                //滚动翻页
                if (!callBack.isScroll) return
                if (relativeOffset >= ChapterProvider.visibleHeight) return
            }
            val textPage = relativePage(relativePos)
            for (lineIndex in textPage.lines.indices) {
                val textLine = textPage.getLine(lineIndex)
                if (textLine.isTouchY(y, relativeOffset)) {
                    if (textPage.doublePage) {
                        val halfWidth = width / 2
                        if (textLine.isLeftLine && x > halfWidth) {
                            continue
                        }
                        if (!textLine.isLeftLine && x < halfWidth) {
                            continue
                        }
                    }
                    val columns = textLine.columns
                    for (charIndex in columns.indices) {
                        val textColumn = columns[charIndex]
                        if (textColumn.isTouch(x)) {
                            touched.invoke(
                                relativeOffset,
                                TextPos(relativePos, lineIndex, charIndex),
                                textPage, textLine, textColumn
                            )
                            return
                        }
                    }
                    val isLast = columns.first().start < x
                    val charIndex = if (isLast) columns.lastIndex + 1 else -1
                    val textColumn = if (isLast) columns.last() else columns.first()
                    touched.invoke(
                        relativeOffset,
                        TextPos(relativePos, lineIndex, charIndex),
                        textPage, textLine, textColumn
                    )
                    return
                }
            }
        }
    }

    fun getCurVisiblePage(): TextPage {
        val visiblePage = TextPage()
        var relativeOffset: Float
        for (relativePos in 0..2) {
            relativeOffset = relativeOffset(relativePos)
            if (relativePos > 0) {
                //滚动翻页
                if (!callBack.isScroll) break
                if (relativeOffset >= ChapterProvider.visibleHeight) break
            }
            val textPage = relativePage(relativePos)
            val lines = textPage.lines
            for (i in lines.indices) {
                val textLine = lines[i]
                if (textLine.isVisible(relativeOffset)) {
                    val visibleLine = textLine.copy().apply {
                        lineTop += relativeOffset
                        lineBottom += relativeOffset
                    }
                    visiblePage.addLine(visibleLine)
                }
            }
        }
        return visiblePage
    }

    fun getReadAloudPos(): Pair<Int, TextLine>? {
        var relativeOffset: Float
        for (relativePos in 0..2) {
            relativeOffset = relativeOffset(relativePos)
            if (relativePos > 0) {
                //滚动翻页
                if (!callBack.isScroll) break
                if (relativeOffset >= ChapterProvider.visibleHeight) break
            }
            val textPage = relativePage(relativePos)
            val lines = textPage.lines
            for (i in lines.indices) {
                val textLine = lines[i]
                if (textLine.isVisible(relativeOffset)) {
                    val visibleLine = textLine.copy().apply {
                        lineTop += relativeOffset
                        lineBottom += relativeOffset
                    }
                    return textPage.chapterIndex to visibleLine
                }
            }
        }
        return null
    }

    /**
     * 选择开始文字
     */
    fun selectStartMoveIndex(
        relativePagePos: Int,
        lineIndex: Int,
        charIndex: Int,
    ) {
        selectStart.relativePagePos = relativePagePos
        selectStart.lineIndex = lineIndex
        selectStart.columnIndex = max(0, charIndex)
        val textLine = relativePage(relativePagePos).getLine(lineIndex)
        val textColumn = textLine.getColumn(charIndex)
        upSelectedStart(
            if (charIndex < textLine.columns.size) textColumn.start else textColumn.end,
            textLine.lineBottom + relativeOffset(relativePagePos),
            textLine.lineTop + relativeOffset(relativePagePos)
        )
        upSelectChars()
    }

    fun selectStartMoveIndex(textPos: TextPos) = textPos.run {
        selectStartMoveIndex(relativePagePos, lineIndex, columnIndex)
    }

    /**
     * 选择结束文字
     */
    fun selectEndMoveIndex(
        relativePage: Int,
        lineIndex: Int,
        charIndex: Int,
    ) {
        selectEnd.relativePagePos = relativePage
        selectEnd.lineIndex = lineIndex
        val textLine = relativePage(relativePage).getLine(lineIndex)
        selectEnd.columnIndex = min(charIndex, textLine.columns.lastIndex)
        val textColumn = textLine.getColumn(charIndex)
        upSelectedEnd(
            if (charIndex > -1) textColumn.end else textColumn.start,
            textLine.lineBottom + relativeOffset(relativePage)
        )
        upSelectChars()
    }

    fun selectEndMoveIndex(textPos: TextPos) = textPos.run {
        selectEndMoveIndex(relativePagePos, lineIndex, columnIndex)
    }

    private fun upSelectChars() {
        if (!selectStart.isSelected() && !selectEnd.isSelected()) {
            return
        }
        val last = if (callBack.isScroll) 2 else 0
        val textPos = TextPos(0, 0, 0)
        for (relativePos in 0..last) {
            textPos.relativePagePos = relativePos
            val textPage = relativePage(relativePos)
            for ((lineIndex, textLine) in textPage.lines.withIndex()) {
                textPos.lineIndex = lineIndex
                for ((charIndex, column) in textLine.columns.withIndex()) {
                    textPos.columnIndex = charIndex
                    if (column is TextBaseColumn) {
                        val compareStart = textPos.compare(selectStart)
                        val compareEnd = textPos.compare(selectEnd)
                        column.selected = compareStart >= 0 && compareEnd <= 0
                        column.isSearchResult =
                            column.selected && callBack.isSelectingSearchResult
                        if (column.isSearchResult) {
                            textPage.searchResult.add(column)
                        }
                    }
                }
            }
        }
        postInvalidate()
    }

    private fun upSelectedStart(x: Float, y: Float, top: Float) {
        callBack.run {
            upSelectedStart(x + imgBgPaddingStart, y + contentTopOffset, top + contentTopOffset)
        }
    }

    private fun upSelectedEnd(x: Float, y: Float) {
        callBack.run {
            upSelectedEnd(x + imgBgPaddingStart, y + contentTopOffset)
        }
    }

    fun resetReverseCursor() {
        reverseStartCursor = false
        reverseEndCursor = false
    }

    fun cancelSelect(clearSearchResult: Boolean = false) {
        val last = if (callBack.isScroll) 2 else 0
        for (relativePos in 0..last) {
            val textPage = relativePage(relativePos)
            textPage.lines.forEach { textLine ->
                textLine.columns.forEach {
                    if (it is TextBaseColumn) {
                        it.selected = false
                        if (clearSearchResult) {
                            it.isSearchResult = false
                            textPage.searchResult.remove(it)
                        }
                    }
                }
            }
        }
        selectStart.reset()
        selectEnd.reset()
        postInvalidate()
        callBack.onCancelSelect()
    }

    fun getSelectedText(): String {
        val textPos = TextPos(0, 0, 0)
        val builder = StringBuilder()
        for (relativePos in selectStart.relativePagePos..selectEnd.relativePagePos) {
            val textPage = relativePage(relativePos)
            textPos.relativePagePos = relativePos
            textPage.lines.forEachIndexed { lineIndex, textLine ->
                textPos.lineIndex = lineIndex
                textLine.columns.forEachIndexed { charIndex, column ->
                    textPos.columnIndex = charIndex
                    val compareStart = textPos.compare(selectStart)
                    val compareEnd = textPos.compare(selectEnd)
                    if (column is TextBaseColumn) {
                        when {
                            compareStart == -1 -> if (
                                selectStart.columnIndex == textLine.columns.size
                                && charIndex == textLine.columns.lastIndex
                            ) {
                                builder.append("\n")
                            }

                            compareEnd == 1 -> if (selectEnd.columnIndex == -1 && charIndex == 0) {
                                builder.append("\n")
                            }

                            compareStart >= 0 && compareEnd <= 0 -> {
                                builder.append(column.charData)
                                if (
                                    textLine.isParagraphEnd
                                    && charIndex == textLine.columns.lastIndex
                                    && compareEnd != 0
                                ) {
                                    builder.append("\n")
                                }
                            }
                        }
                    }
                }
            }
        }
        return builder.toString()
    }

    fun createBookmark(): Bookmark? {
        val page = relativePage(selectStart.relativePagePos)
        page.getTextChapter().let { chapter ->
            ReadBook.book?.let { book ->
                return book.createBookMark().apply {
                    chapterIndex = page.chapterIndex
                    chapterPos = chapter.getReadLength(page.index) +
                            page.getPosByLineColumn(selectStart.lineIndex, selectStart.columnIndex)
                    chapterName = chapter.title
                    bookText = getSelectedText()
                }
            }
        }
        return null
    }

    private fun relativeOffset(relativePos: Int): Float {
        return when (relativePos) {
            0 -> pageOffset.toFloat()
            1 -> pageOffset + textPage.height
            else -> pageOffset + textPage.height + pageFactory.nextPage.height
        }
    }

    fun relativePage(relativePos: Int): TextPage {
        return when (relativePos) {
            0 -> textPage
            1 -> pageFactory.nextPage
            else -> pageFactory.nextPlusPage
        }
    }

    fun setAutoPager(autoPager: AutoPager?) {
        this.autoPager = autoPager
    }

    fun setIsScroll(value: Boolean) {
        isScroll = value
    }

    override fun canScrollVertically(direction: Int): Boolean {
        return callBack.isScroll && pageFactory.hasNext()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                longScreenshot = true
                scrollY = 0
            }

            MotionEvent.ACTION_UP -> {
                longScreenshot = false
                scrollY = 0
            }
        }
        return callBack.onLongScreenshotTouchEvent(event)
    }

    companion object {
        /**
         * P4-40：兜底命中时，图片列**向下**多给的行高倍数。
         *
         * 1.0 = 一整行。取值来自真机取证：6 次点空气泡，落点比行带下沿低 48~77px，
         * 而行高 86px ⇒ 一行刚好能把「拇指偏低」这一档全包住。
         */
        private const val DOWN_FACTOR = 1.0f

        /** P4-40：向上只给 0.4 行 —— 上一行的正文就在那里，再放宽就会抢点击。 */
        private const val UP_FACTOR = 0.4f

        private val renderThread by lazy {
            Executors.newSingleThreadExecutor {
                Thread(it, "TextPageRender")
            }
        }
        private val cursorWidth = 24.dpToPx()
    }

    interface CallBack {
        /**
         * 内容视图顶部相对页面顶部的偏移（px，P4-4）。
         *
         * 改造前这个值是 `headerHeight`（含 `vwRoot.paddingTop`），渲染视图被约束在
         * 页眉下方；现在渲染视图铺满整页，偏移只剩「状态栏 + 页眉」。
         */
        val contentTopOffset: Int

        /** 内容视图底部被页脚 + 导航栏盖住的高度（px，P4-4） */
        val contentBottomOffset: Int

        /** 含 `vwRoot.paddingTop` 的旧口径（留声/长截屏等外部调用仍在用） */
        val headerHeight: Int
        val imgBgPaddingStart: Int
        val pageFactory: TextPageFactory
        val pageDelegate: PageDelegate?
        val isScroll: Boolean
        var isSelectingSearchResult: Boolean
        fun upSelectedStart(x: Float, y: Float, top: Float)
        fun upSelectedEnd(x: Float, y: Float)
        fun onImageLongPress(x: Float, y: Float, src: String)
        fun onCancelSelect()
        fun onLongScreenshotTouchEvent(event: MotionEvent): Boolean
        fun oldClickImg(src: String): Boolean
        fun clickImg(click: String, src: String)
    }
}
