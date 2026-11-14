package io.legado.app.ui.book.read.page

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.LayerDrawable
import android.view.LayoutInflater
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isGone
import androidx.core.view.isInvisible
import io.legado.app.R
import io.legado.app.constant.AppConst.timeFormat
import io.legado.app.data.entities.Bookmark
import io.legado.app.databinding.ViewBookPageBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.config.ReadTipConfig
import io.legado.app.model.ReadBook
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.book.read.page.entities.TextLine
import io.legado.app.ui.book.read.page.entities.TextPage
import io.legado.app.ui.book.read.page.entities.TextPos
import io.legado.app.ui.book.read.page.provider.ChapterProvider
import io.legado.app.ui.widget.BatteryView
import io.legado.app.utils.activity
import io.legado.app.utils.applyNavigationBarPadding
import io.legado.app.utils.applyStatusBarPadding
import io.legado.app.utils.dpToPx
import io.legado.app.utils.gone
import io.legado.app.utils.setOnApplyWindowInsetsListenerCompat
import io.legado.app.utils.setTextIfNotEqual
import splitties.views.backgroundColor
import java.util.Date

/**
 * 页面视图
 */
class PageView(context: Context) : FrameLayout(context) {

    private val binding = ViewBookPageBinding.inflate(LayoutInflater.from(context), this, true)
    private val readBookActivity get() = activity as? ReadBookActivity
    private var battery = 100
    private var tvTitle: BatteryView? = null
    private var tvTime: BatteryView? = null
    private var tvBattery: BatteryView? = null
    private var tvBatteryP: BatteryView? = null
    private var tvPage: BatteryView? = null
    private var tvTotalProgress: BatteryView? = null
    private var tvTotalProgress1: BatteryView? = null
    private var tvPageAndTotal: BatteryView? = null
    private var tvBookName: BatteryView? = null
    private var tvTimeBattery: BatteryView? = null
    private var tvTimeBatteryP: BatteryView? = null
    private var isMainView = false
    var isScroll = false

    val headerHeight: Int
        get() {
            return contentTopOffset + binding.vwRoot.paddingTop
        }

    /**
     * 内容视图顶部相对本页面顶部的偏移（px，P4-4）。
     *
     * 渲染视图铺满整页后，它自己的 `y = 0` 就在「状态栏 + 页眉」下方 ——
     * 触摸坐标从页面坐标转内容坐标时只需要减这一个值。
     *
     * 🔴 不能再用 [headerHeight]：它含 `vwRoot.paddingTop`（刘海/挖孔留白），
     * 而渲染视图本来就从 padding 内开始，多减一次会让点击整体上移一个刘海的高度，
     * 表现为「点的字和选中的字差一行」。
     */
    val contentTopOffset: Int
        get() {
            val h1 = if (binding.vwStatusBar.isGone) 0 else binding.vwStatusBar.height
            val h2 = if (binding.llHeader.isGone) 0 else binding.llHeader.height
            return h1 + h2
        }

    /** 内容视图底部被页脚 + 导航栏盖住的高度（px，P4-4） */
    val contentBottomOffset: Int
        get() {
            val f = if (binding.llFooter.isGone) 0 else binding.llFooter.height
            val n = if (binding.vwNavigationBar.isGone) 0 else binding.vwNavigationBar.height
            return f + n
        }
    val imgBgPaddingStart: Int
        get() {
            return binding.vwRoot.paddingStart
        }

    init {
        if (!isInEditMode) {
            upStyle()
            binding.vwStatusBar.applyStatusBarPadding()
            binding.vwNavigationBar.applyNavigationBarPadding()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        upBg()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        /* P4-4：页眉页脚的高度只有到这里才确定。
         * `content_text_view` 在 XML 里排最前（z 序需要），它自己的 `onSizeChanged`
         * 早于 `ll_header` / `ll_footer` 的 layout —— 那时读到的 offset 是 0，
         * 正文会被排进页眉下面。这里兜一次，且 `applyLayoutInsets` 内部幂等。 */
        binding.contentTextView.applyLayoutInsets()
    }

    fun upStyle() = binding.run {
        upTipStyle()
        ReadBookConfig.let {
            val textColor = it.textColor
            val tipColor = with(ReadTipConfig) {
                if (tipColor == 0) textColor else tipColor
            }
            val tipDividerColor = with(ReadTipConfig) {
                when (tipDividerColor) {
                    -1 -> ContextCompat.getColor(context, R.color.divider)
                    0 -> textColor
                    else -> tipDividerColor
                }
            }
            tvHeaderLeft.setColor(tipColor)
            tvHeaderMiddle.setColor(tipColor)
            tvHeaderRight.setColor(tipColor)
            tvFooterLeft.setColor(tipColor)
            tvFooterMiddle.setColor(tipColor)
            tvFooterRight.setColor(tipColor)
            vwTopDivider.backgroundColor = tipDividerColor
            vwBottomDivider.backgroundColor = tipDividerColor
            upStatusBar()
            upNavigationBar()
            /* P4-44：页眉/页脚 padding 改由 [applyCutoutPadding] 统一落笔 ——
             * 它写的就是「配置值 + 挖孔内缩」。这里再单独 setPadding 一次会在开关
             * 打开时把挖孔那一份抹掉（调用顺序上它就在前面）。 */
            upPaddingDisplayCutouts()
            vwTopDivider.gone(llHeader.isGone || !it.showHeaderLine)
            vwBottomDivider.gone(llFooter.isGone || !it.showFooterLine)
        }
        upTime()
        upBattery(battery)
    }

    /**
     * 显示状态栏时隐藏header
     */
    fun upStatusBar() = with(binding.vwStatusBar) {
//        setPadding(paddingLeft, context.statusBarHeight, paddingRight, paddingBottom)
        isGone = ReadBookConfig.hideStatusBar || readBookActivity?.isInMultiWindow == true
    }

    fun upNavigationBar() {
        binding.vwNavigationBar.isGone = ReadBookConfig.hideNavigationBar
    }

    /**
     * 「填充刘海区域」（P4-44 重写：四条边都走**正文内缩**，一格都不碰 `vwRoot` padding）。
     *
     * 🔴 旧实现（含 P4-43）给 `vwRoot` 设 padding，渲染视图跟着缩小并整体位移：
     * - 左右 padding ⇒ 页面底色、出血图、全屏背景一起变窄（P4-43 已改）；
     * - **上下 padding ⇒ 渲染视图整体下移**，顶上留出一条主题底色，背景与出血图
     *   看起来「被挤下来了」（真机截图）。
     *
     * 语义上刘海只约束**正文**：不该被挖孔压住的是字，不是背景。所以四条边都不动
     * 视图几何：
     * - 左右折进版心（[ChapterProvider.setCutoutInsets] → `paddingLeft/Right`），
     *   出血图的额外宽度本来就按 `paddingLeft/Right` 算，折进来之后自动画进挖孔那条；
     * - 上下折进**页眉/页脚自己的 padding**。这样 `contentTopOffset`
     *   （= 状态栏 + 页眉高度）自动含上挖孔 ⇒ 正文从挖孔下方开始、
     *   触摸坐标的换算口径完全不用改（P4-4 那条红线就是不碰 `headerHeight` 的算法，
     *   碰的是它的**输入**），而渲染视图仍是整屏 —— 背景、出血图、全屏图都铺到
     *   物理边缘。
     *
     * 🔴 绝不能再往 `vwRoot` 上写 padding：它一改，渲染视图的高度就变了，
     * 而 [`io.legado.app.ui.book.read.page.ContentTextView.applyLayoutInsets`]
     * 过去只比「页眉页脚 offset」去重 —— 高度变了 offset 没变 ⇒ 排版尺寸不更新，
     * 整章按旧高度分页，看起来就是「下面少一大截」。
     *
     * 另外补 `requestApplyInsets`：装完监听不主动要一次，开关要等下一次系统分发
     * （旋转/切后台）才生效，看起来像「开了没反应」。
     */
    fun upPaddingDisplayCutouts() {
        if (ReadBookConfig.isNineBgImg) {
            ViewCompat.setOnApplyWindowInsetsListener(binding.vwRoot, null)
            applyCutoutPadding(0, 0, force = true)
            if (ChapterProvider.setCutoutInsets(0, 0)) {
                binding.contentTextView.applyLayoutInsets(force = true)
            }
            return
        }
        if (AppConfig.paddingDisplayCutouts) {
            binding.vwRoot.setOnApplyWindowInsetsListenerCompat { _, windowInsets ->
                val insets = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())
                /* 状态栏可见时顶部已经有一条状态栏把字让开了，再让就是双份。 */
                applyCutoutPadding(
                    top = if (binding.vwStatusBar.isGone) insets.top else 0,
                    bottom = insets.bottom
                )
                if (ChapterProvider.setCutoutInsets(insets.left, insets.right)) {
                    binding.contentTextView.applyLayoutInsets(force = true)
                }
                windowInsets
            }
            ViewCompat.requestApplyInsets(binding.vwRoot)
            /* 分发是异步的：先把「配置值 + 已记住的挖孔量」写一遍，
             * 否则这一帧页眉 padding 是空的（用户配置的页眉边距会短暂消失）。 */
            applyCutoutPadding(
                cutoutTopPx.coerceAtLeast(0), cutoutBottomPx.coerceAtLeast(0), force = true
            )
        } else {
            ViewCompat.setOnApplyWindowInsetsListener(binding.vwRoot, null)
            applyCutoutPadding(0, 0, force = true)
            if (ChapterProvider.setCutoutInsets(0, 0)) {
                binding.contentTextView.applyLayoutInsets(force = true)
            }
        }
    }

    /** 上一次真正落到页眉/页脚上的挖孔内缩（px，P4-44），用于幂等判断 */
    private var cutoutTopPx = -1
    private var cutoutBottomPx = -1

    /**
     * 把挖孔上下内缩折进页眉/页脚 padding（P4-44）。
     *
     * 基准值必须取 [ReadBookConfig] 而不是「当前 padding」：这个函数会被 insets 分发
     * 反复调用，累加式写法每分发一次就胀一倍。`upStyle()` 里配置变了也会重设
     * padding 并调这里（`force = true`）把挖孔那份补回去。
     */
    private fun applyCutoutPadding(top: Int, bottom: Int, force: Boolean = false) {
        val t = top.coerceAtLeast(0)
        val b = bottom.coerceAtLeast(0)
        if (!force && t == cutoutTopPx && b == cutoutBottomPx) return
        cutoutTopPx = t
        cutoutBottomPx = b
        binding.vwRoot.setPadding(0, 0, 0, 0)
        binding.llHeader.setPadding(
            ReadBookConfig.headerPaddingLeft.dpToPx(),
            ReadBookConfig.headerPaddingTop.dpToPx() + t,
            ReadBookConfig.headerPaddingRight.dpToPx(),
            ReadBookConfig.headerPaddingBottom.dpToPx()
        )
        binding.llFooter.setPadding(
            ReadBookConfig.footerPaddingLeft.dpToPx(),
            ReadBookConfig.footerPaddingTop.dpToPx(),
            ReadBookConfig.footerPaddingRight.dpToPx(),
            ReadBookConfig.footerPaddingBottom.dpToPx() + b
        )
    }

    /**
     * 更新阅读信息
     */
    private fun upTipStyle() = binding.run {
        tvHeaderLeft.tag = null
        tvHeaderMiddle.tag = null
        tvHeaderRight.tag = null
        tvFooterLeft.tag = null
        tvFooterMiddle.tag = null
        tvFooterRight.tag = null
        llHeader.isGone = when (ReadTipConfig.headerMode) {
            1 -> false
            2 -> true
            else -> !ReadBookConfig.hideStatusBar
        }
        llFooter.isGone = when (ReadTipConfig.footerMode) {
            1 -> true
            else -> false
        }
        ReadTipConfig.apply {
            tvHeaderLeft.isGone = tipHeaderLeft == none
            tvHeaderRight.isGone = tipHeaderRight == none
            tvHeaderMiddle.isGone = tipHeaderMiddle == none
            tvFooterLeft.isInvisible = tipFooterLeft == none
            tvFooterRight.isGone = tipFooterRight == none
            tvFooterMiddle.isGone = tipFooterMiddle == none
        }
        tvTitle = getTipView(ReadTipConfig.chapterTitle)?.apply {
            tag = ReadTipConfig.chapterTitle
            isBattery = false
            typeface = ChapterProvider.typeface
            textSize = 12f
        }
        tvTime = getTipView(ReadTipConfig.time)?.apply {
            tag = ReadTipConfig.time
            isBattery = false
            typeface = ChapterProvider.typeface
            textSize = 12f
        }
        tvBattery = getTipView(ReadTipConfig.battery)?.apply {
            tag = ReadTipConfig.battery
            isBattery = true
            textSize = 11f
        }
        tvPage = getTipView(ReadTipConfig.page)?.apply {
            tag = ReadTipConfig.page
            isBattery = false
            typeface = ChapterProvider.typeface
            textSize = 12f
        }
        tvTotalProgress = getTipView(ReadTipConfig.totalProgress)?.apply {
            tag = ReadTipConfig.totalProgress
            isBattery = false
            typeface = ChapterProvider.typeface
            textSize = 12f
        }
        tvTotalProgress1 = getTipView(ReadTipConfig.totalProgress1)?.apply {
            tag = ReadTipConfig.totalProgress1
            isBattery = false
            typeface = ChapterProvider.typeface
            textSize = 12f
        }
        tvPageAndTotal = getTipView(ReadTipConfig.pageAndTotal)?.apply {
            tag = ReadTipConfig.pageAndTotal
            isBattery = false
            typeface = ChapterProvider.typeface
            textSize = 12f
        }
        tvBookName = getTipView(ReadTipConfig.bookName)?.apply {
            tag = ReadTipConfig.bookName
            isBattery = false
            typeface = ChapterProvider.typeface
            textSize = 12f
        }
        tvTimeBattery = getTipView(ReadTipConfig.timeBattery)?.apply {
            tag = ReadTipConfig.timeBattery
            isBattery = true
            typeface = ChapterProvider.typeface
            textSize = 11f
        }
        tvBatteryP = getTipView(ReadTipConfig.batteryPercentage)?.apply {
            tag = ReadTipConfig.batteryPercentage
            isBattery = false
            typeface = ChapterProvider.typeface
            textSize = 12f
        }
        tvTimeBatteryP = getTipView(ReadTipConfig.timeBatteryPercentage)?.apply {
            tag = ReadTipConfig.timeBatteryPercentage
            isBattery = false
            typeface = ChapterProvider.typeface
            textSize = 12f
        }
    }

    /**
     * 获取信息视图
     * @param tip 信息类型
     */
    private fun getTipView(tip: Int): BatteryView? = binding.run {
        return when (tip) {
            ReadTipConfig.tipHeaderLeft -> tvHeaderLeft
            ReadTipConfig.tipHeaderMiddle -> tvHeaderMiddle
            ReadTipConfig.tipHeaderRight -> tvHeaderRight
            ReadTipConfig.tipFooterLeft -> tvFooterLeft
            ReadTipConfig.tipFooterMiddle -> tvFooterMiddle
            ReadTipConfig.tipFooterRight -> tvFooterRight
            else -> null
        }
    }

    /**
     * 更新背景
     */
    fun upBg() {
        binding.vwRoot.background = LayerDrawable(
            arrayOf(
                ReadBookConfig.bgMeanColor.toDrawable(),
                ReadBookConfig.bg
            )
        )
        upBgAlpha()
    }

    /**
     * 更新背景透明度
     */
    fun upBgAlpha() {
        ReadBookConfig.bg?.alpha = (ReadBookConfig.bgAlpha / 100f * 255).toInt()
        binding.vwRoot.invalidate()
    }

    /**
     * 更新时间信息
     */
    fun upTime() {
        tvTime?.text = timeFormat.format(Date(System.currentTimeMillis()))
        upTimeBattery()
    }

    /**
     * 更新电池信息
     */
    @SuppressLint("SetTextI18n")
    fun upBattery(battery: Int) {
        this.battery = battery
        tvBattery?.setBattery(battery)
        tvBatteryP?.text = "$battery%"
        upTimeBattery()
    }

    /**
     * 更新电池信息
     */
    @SuppressLint("SetTextI18n")
    private fun upTimeBattery() {
        val time = timeFormat.format(Date(System.currentTimeMillis()))
        tvTimeBattery?.setBattery(battery, time)
        tvTimeBatteryP?.text = "$time $battery%"
    }

    /**
     * 设置内容
     */
    fun setContent(textPage: TextPage, resetPageOffset: Boolean = true) {
        if (isMainView && !isScroll) {
            setProgress(textPage)
        } else {
            post {
                setProgress(textPage)
            }
        }
        if (resetPageOffset) {
            resetPageOffset()
        }
        applyBleedOverlay(textPage)
        binding.contentTextView.setContent(textPage)
    }

    /**
     * 出血页/全屏页上把页眉页脚「淡出」（P4-32）。
     *
     * 🔴 用 `alpha` 而不是 `isGone`：`llHeader` 的高度是排版输入
     * （`contentTopOffset` → `ChapterProvider.contentTopInset` → 逻辑高度），
     * 改可见性会触发重新分页 —— 翻到出血页就整章重排，页码会跳。
     * `alpha` 只影响绘制，几何一个像素都不动。
     *
     * 真机现象（用户报告）：`duokan-bleed:lefttopright` 的卷首图按设计顶到屏幕物理
     * 顶端（`lineTop = -contentTopInset`），而页眉是叠在渲染层之上的 View ——
     * 于是「书的页眉文字直接压在图上」，看上去就像图被页眉切掉一块。
     * 出血本来就是「越过页边距铺到边缘」的语义，这一带不该再叠阅读器信息。
     */
    private fun applyBleedOverlay(textPage: TextPage) {
        val bleedTop = textPage.renderTop > 0
        /* `renderHeight` 是 `ceil(lineBottom)`，末页/末行天生会多出 1px；
         * 判据留 2px 余量，免得每章最后一页都把页脚淡出。真正的下出血是几百像素。 */
        val bleedBottom = textPage.renderBottomOverflow > 2
        binding.llHeader.alpha = if (bleedTop) 0f else 1f
        binding.vwTopDivider.alpha = if (bleedTop) 0f else 1f
        binding.llFooter.alpha = if (bleedBottom) 0f else 1f
        binding.vwBottomDivider.alpha = if (bleedBottom) 0f else 1f
    }

    fun invalidateContentView() {
        binding.contentTextView.invalidate()
    }

    /**
     * 设置无障碍文本
     */
    fun setContentDescription(content: String) {
        binding.contentTextView.contentDescription = content
    }

    /**
     * 重置滚动位置
     */
    fun resetPageOffset() {
        binding.contentTextView.resetPageOffset()
    }

    /**
     * 设置进度
     */
    @SuppressLint("SetTextI18n")
    fun setProgress(textPage: TextPage) = textPage.apply {
        tvBookName?.setTextIfNotEqual(ReadBook.book?.name)
        tvTitle?.setTextIfNotEqual(textPage.title)
        val readProgress = readProgress
        tvTotalProgress?.setTextIfNotEqual(readProgress)
        tvTotalProgress1?.setTextIfNotEqual("${chapterIndex.plus(1)}/${chapterSize}")
        if (textChapter.isCompleted) {
            tvPageAndTotal?.setTextIfNotEqual("${index.plus(1)}/$pageSize  $readProgress")
            tvPage?.setTextIfNotEqual("${index.plus(1)}/$pageSize")
        } else {
            val pageSizeInt = pageSize
            val pageSize = if (pageSizeInt <= 0) "-" else "~$pageSizeInt"
            tvPageAndTotal?.setTextIfNotEqual("${index.plus(1)}/$pageSize  $readProgress")
            tvPage?.setTextIfNotEqual("${index.plus(1)}/$pageSize")
        }
    }

    fun setAutoPager(autoPager: AutoPager?) {
        binding.contentTextView.setAutoPager(autoPager)
    }

    fun submitRenderTask() {
        binding.contentTextView.submitRenderTask()
    }

    fun setIsScroll(value: Boolean) {
        isScroll = value
        binding.contentTextView.setIsScroll(value)
    }

    /**
     * 滚动事件
     */
    fun scroll(offset: Int) {
        binding.contentTextView.scroll(offset)
    }

    /**
     * 更新是否开启选择功能
     */
    fun upSelectAble(selectAble: Boolean) {
        binding.contentTextView.selectAble = selectAble
    }

    /**
     * 优先处理页面内单击
     * @return true:已处理, false:未处理
     */
    fun onClick(x: Float, y: Float): Boolean {
        return binding.contentTextView.click(x - imgBgPaddingStart, y - contentTopOffset)
    }

    /* ------------------------- P4-11：图集页（整页元素） ------------------------- */

    /** 本页是不是图集页（一帧一屏、页内横向翻帧） */
    val isGalleryPage: Boolean get() = binding.contentTextView.isGalleryPage

    /** 图集拖动中：位移交给页面对象，只重绘 */
    fun galleryDrag(dx: Float) = binding.contentTextView.galleryDrag(dx)

    /** 图集松手：吸附/回弹 */
    fun gallerySettle() = binding.contentTextView.gallerySettle()

    /** 拖动方向 [dx] 上还有帧吗（没有 ⇒ 手势应让给翻页，见 `ReadView`） */
    fun galleryCanStep(dx: Float): Boolean = binding.contentTextView.galleryCanStep(dx)

    /**
     * 手指是否落在「图集图」上（P4-14）。
     *
     * 只有命中才把手势交给图集拖动；圆点与页面其余部分一律走普通路径，
     * 否则图集会吞掉整页的点击与翻页（用户原话：「不能接管整页的点击事件」）。
     *
     * 坐标换算必须与 [onClick] 完全一致（减 `imgBgPaddingStart` / `contentTopOffset`），
     * 否则热点整体偏移，表现为「点在图上没反应、点在图外反而能拖」。
     */
    fun galleryHitTest(x: Float, y: Float): Boolean =
        binding.contentTextView.galleryHitTest(x - imgBgPaddingStart, y - contentTopOffset)

    /**
     * 长按事件
     */
    fun longPress(
        x: Float, y: Float,
        select: (textPos: TextPos) -> Unit,
    ) {
        return binding.contentTextView.longPress(x - imgBgPaddingStart, y - contentTopOffset, select)
    }

    /**
     * 选择文本
     */
    fun selectText(
        x: Float, y: Float,
        select: (textPos: TextPos) -> Unit,
    ) {
        return binding.contentTextView.selectText(x - imgBgPaddingStart, y - contentTopOffset, select)
    }

    fun getCurVisiblePage(): TextPage {
        return binding.contentTextView.getCurVisiblePage()
    }

    fun getReadAloudPos(): Pair<Int, TextLine>? {
        return binding.contentTextView.getReadAloudPos()
    }

    fun markAsMainView() {
        isMainView = true
        binding.contentTextView.isMainView = true
    }

    fun selectStartMove(x: Float, y: Float) {
        binding.contentTextView.selectStartMove(x - imgBgPaddingStart, y - contentTopOffset)
    }

    fun selectStartMoveIndex(
        relativePagePos: Int,
        lineIndex: Int,
        charIndex: Int
    ) {
        binding.contentTextView.selectStartMoveIndex(relativePagePos, lineIndex, charIndex)
    }

    fun selectStartMoveIndex(textPos: TextPos) {
        binding.contentTextView.selectStartMoveIndex(textPos)
    }

    fun selectEndMove(x: Float, y: Float) {
        binding.contentTextView.selectEndMove(x - imgBgPaddingStart, y - contentTopOffset)
    }

    fun selectEndMoveIndex(
        relativePagePos: Int,
        lineIndex: Int,
        charIndex: Int
    ) {
        binding.contentTextView.selectEndMoveIndex(relativePagePos, lineIndex, charIndex)
    }

    fun selectEndMoveIndex(textPos: TextPos) {
        binding.contentTextView.selectEndMoveIndex(textPos)
    }

    fun getReverseStartCursor(): Boolean {
        return binding.contentTextView.reverseStartCursor
    }

    fun getReverseEndCursor(): Boolean {
        return binding.contentTextView.reverseEndCursor
    }

    fun isLongScreenShot(): Boolean {
        return binding.contentTextView.longScreenshot
    }

    fun resetReverseCursor() {
        binding.contentTextView.resetReverseCursor()
    }

    fun cancelSelect(clearSearchResult: Boolean = false) {
        binding.contentTextView.cancelSelect(clearSearchResult)
    }

    fun createBookmark(): Bookmark? {
        return binding.contentTextView.createBookmark()
    }

    fun relativePage(relativePagePos: Int): TextPage {
        return binding.contentTextView.relativePage(relativePagePos)
    }

    val textPage get() = binding.contentTextView.textPage

    val selectedText: String get() = binding.contentTextView.getSelectedText()

    val selectStartPos get() = binding.contentTextView.selectStart
}