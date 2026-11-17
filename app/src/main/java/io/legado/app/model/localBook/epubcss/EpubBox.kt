package io.legado.app.model.localBook.epubcss

import java.util.Locale

/**
 * 段落盒子（P4-1）。
 *
 * ## 为什么需要这一层
 *
 * [EpubComputedStyle] 已经算出 41 个属性，其中 `background` / `background-color` /
 * `border` / `border-radius` / `padding` / `opacity` 属于**盒子**而不是**行**。
 * 但下游的 `TextLine` 是一串字符加行高，没有任何盒子字段 ⇒ 这些属性算出来之后
 * 无人消费，表现为「书里写了背景图/边框，阅读器完全没反应」。
 *
 * 这正是多看系书籍最容易露馅的地方：`duokan-bleed` 卷首图、`video-bg` 整页底图、
 * 引用块边框、首字下沉色块全靠盒子表达。参考实现用自研 BoxScope 补的就是这一层
 * （其字符串池有 `boxScopeId` / `boxScopeDepthLimitExceeded` / `nested writing-mode transition`）。
 *
 * ## 与行绘制的分工
 *
 * 盒子是**段落级**的，一行只是盒子的一段。绘制时每行各自画自己覆盖到的那部分：
 * - 首行画上边框 + 上圆角，末行画下边框 + 下圆角，中间行画左右边框、直角
 * - 背景在每行的 `[boxLeft, boxRight] × [0, height]` 里画，多行拼起来就是完整矩形
 *
 * 这是用「逐行拼贴」模拟块级盒子。它画不出跨行圆角的连续弧线（首末行各自的角是
 * 独立的），也画不了 `box-shadow`。对中文书排版这些都是可接受的取舍 —— 真正需要
 * 连续弧线的场景（圆角卡片）在 EPUB 里极少。
 *
 * ## 不做什么（明确边界）
 *
 * - `float` 绕排：需要改行宽与起始 x，属 P4-3，本层只留字段不消费
 * - `box-shadow`、`outline`、`background-clip`：不进白名单
 * - `opacity` 不做真图层混合（`saveLayer` 代价高），只折进背景色/边框色的 alpha
 */
/**
 * CSS `box-shadow`（P4-15）。
 *
 * 真书样本（决定了必须认哪些写法）：
 * ```
 * .duokan-image-gallery-cell { box-shadow: 5px 5px 5px #888888 }   // 诡秘之主
 * box-shadow: 4px 4px 5px #a49d9d;                                 // 凡人
 * box-shadow: 0 0 1em #E659E7;                                     // 凡人（无单位 + em）
 * box-shadow: 0px 0px 2px rgba(25,25,112,0.1);                     // 道诡异仙
 * box-shadow: 2% 2% 5% rgba(33,33,33,0.6);                         // 凡人（非法的 % 偏移）
 * ```
 *
 * 🔴 **只画外阴影**：`inset` 在书里没见过，且需要 `clip` + 反向绘制，性价比低。
 * 🔴 **`%` 当 px 用**：CSS 里 `box-shadow` 的偏移不接受百分比（只有 `spread` 相关的
 * 少数实现认），作者写 `%` 是笔误；按 px 解释比整条丢弃更接近他的意图。
 */
data class EpubBoxShadow(
    val dxPx: Float,
    val dyPx: Float,
    val blurPx: Float,
    val spreadPx: Float = 0f,
    val color: Int
) {
    fun encode(): String = "$dxPx,$dyPx,$blurPx,$spreadPx,$color"

    companion object {
        fun decode(raw: String?): EpubBoxShadow? {
            if (raw.isNullOrBlank()) return null
            val p = raw.split(',')
            if (p.size < 5) return null
            val c = p[4].toIntOrNull() ?: return null
            return EpubBoxShadow(
                dxPx = p[0].toFloatOrNull() ?: 0f,
                dyPx = p[1].toFloatOrNull() ?: 0f,
                blurPx = p[2].toFloatOrNull() ?: 0f,
                spreadPx = p[3].toFloatOrNull() ?: 0f,
                color = c
            )
        }

        /**
         * 解析一段 `box-shadow` 值。认不出返回 null（当作没写）。
         *
         * 与 `text-shadow` 的差别：这里多了第四个长度（spread），
         * 且颜色可以夹在中间 —— 逐 token 试长度解释，其余当颜色。
         */
        fun parse(
            raw: String?,
            fontSizePx: Float,
            baseTextSizePx: Float
        ): EpubBoxShadow? {
            if (raw.isNullOrBlank()) return null
            /* 多重阴影只取第一条（CSS 里第一条画在最上层）。必须先在**顶层逗号**处切开：
             * `rgba(33,33,33,0.6)` 内部的逗号在括号里，不能被当成分隔符。 */
            val first = EpubCss.splitCommaList(raw).firstOrNull() ?: return null
            /* 用 [EpubCss.splitValueList] 而不是按空白切：`rgba(33, 33, 33, 0.6)`
             * 这种带空格的写法被按空白切开会碎成四个无法解释的 token。 */
            val tokens = EpubCss.splitValueList(first)
            if (tokens.any { it.equals("inset", true) }) return null
            val nums = ArrayList<Float>(4)
            var color: Int? = null
            for (token in tokens) {
                val len = lengthPx(token, fontSizePx, baseTextSizePx)
                if (len != null && nums.size < 4) {
                    nums.add(len)
                } else if (color == null) {
                    color = EpubColor.parse(token)
                }
            }
            val c = color ?: return null
            if (nums.size < 2) return null
            return EpubBoxShadow(
                dxPx = nums[0],
                dyPx = nums[1],
                blurPx = nums.getOrElse(2) { 0f },
                spreadPx = nums.getOrElse(3) { 0f },
                color = c
            )
        }

        /**
         * px / em / rem / pt / 无单位；`%` 按 px 兜底（作者笔误，见类注释）。
         *
         * 🔴 **必须先剥掉单位再 `toFloatOrNull`**：`5px`.toFloatOrNull() 是 null，
         * 直接拿原串去转会让「带单位的长度」全部被误判成「不是长度」（进而当颜色试，
         * 再失败被丢掉）—— 表现是所有 `box-shadow` 静默失效。
         */
        private fun lengthPx(token: String, fontPx: Float, basePx: Float): Float? {
            val v = token.trim().lowercase(Locale.ROOT)
            val unitAt = v.indexOfFirst { it !in '0'..'9' && it != '.' && it != '-' && it != '+' }
            val numText = if (unitAt < 0) v else v.substring(0, unitAt)
            val unit = if (unitAt < 0) "" else v.substring(unitAt)
            val n = numText.toFloatOrNull() ?: return null
            return when (unit) {
                "", "px" -> n
                "rem" -> n * basePx
                "em" -> n * fontPx
                "pt" -> n * 4f / 3f
                "%" -> n
                else -> null
            }
        }
    }
}

data class EpubBox(
    /** `background-color`（ARGB）；null = 未指定 */
    val backgroundColor: Int? = null,
    /** `background-image` 及配套 repeat/size/position */
    val background: EpubBackground = EpubBackground.None,
    val border: EpubBorderValue = EpubBorderValue.None,
    val borderRadius: EpubBorderRadius = EpubBorderRadius.Zero,
    /** `padding`：盒子内边距，背景与边框画在这里面 */
    val padding: EpubEdgeValue = EpubEdgeValue.Zero,
    /** `margin`：盒子外边距，行宽要扣掉两侧 */
    val margin: EpubEdgeValue = EpubEdgeValue.Zero,
    /**
     * `margin` 里按百分比声明的部分（P4-20，0.5 = `50%`）。
     *
     * 解析层不知道版心多宽，比例必须原样带到排版层；排版层用
     * [resolvedFor] 按当前可见宽度折成 px 之后，下游（排版/绘制/落盘）
     * 看到的就都是真实像素，所有原有消费点一行都不用改。
     */
    val marginRatio: EpubEdgeRatio = EpubEdgeRatio.Zero,
    /** `padding` 的百分比部分（P4-20，语义同 [marginRatio]） */
    val paddingRatio: EpubEdgeRatio = EpubEdgeRatio.Zero,
    /** 0..1，[Float.NaN] 表示未指定（跟随 1.0） */
    val opacity: Float = 1f,
    /** P4-15：`box-shadow`（不含 `inset`）。null = 没写 */
    val shadow: EpubBoxShadow? = null,
    /**
     * 作者写的**内容宽度**（绝对 px，P4-10）。0 = 未指定（auto，撑满可用宽度）。
     *
     * 诡秘之主的卷首 `h1.volume-title{width:35px}` 就是靠这条窄宽度让「小丑」
     * 一个字一行竖着排 —— 不消费它，两字满满当当横排铺满版心，多看那种
     * 「窄窄一条带边框的白底竖标题」完全不见。
     *
     * 🔴 CSS 默认 `box-sizing: content-box`：`width` 是**内容**宽，
     * 盒子总宽 = 它 + 左右 padding + 左右边框。排版层必须按这个口径扣。
     */
    val widthPx: Float = 0f,
    /**
     * 作者写的宽度占可用宽度的比例（0..1，P4-10）。0 = 未指定。
     *
     * 百分比宽度没办法在解析层折成 px（那时还不知道版心多宽），只能原样落盘，
     * 由排版层按当前可用宽度换算。祖先链的累乘在 builder 里完成（同图片宽度）。
     */
    val widthPercent: Float = 0f
) {

    /**
     * 有没有**可见效果**。
     *
     * 只有三种情况需要在画布上落笔：有背景色、有背景图、有边框。
     * 单独的 `border-radius` 什么也不画（没有可裁剪的底色），
     * 单独 `padding` 只影响排版不画东西。
     *
     * 🔴 用它做短路：绝大多数段落没有盒子，`TextLine.draw` 里
     * `box != null` 之外再加一道这个判断，免得每行都进绘制分支。
     */
    val isVisible: Boolean
        get() = backgroundColor != null ||
            !background.imageHref.isNullOrEmpty() ||
            border.hasAnySide

    /**
     * 有没有需要排版层配合的几何。
     *
     * 只有**水平**方向的 margin/padding 需要排版层配合（收缩可用行宽）；
     * 垂直方向已经由 [EpubParagraph.spaceBeforeEm] / [spaceAfterEm] 消费掉了
     * （见 `EpubParagraphBuilder` 用 `margin.topPx / paraFontSize` 算段距）。
     * 这里再算一遍垂直就是双重计入，段落间距会翻倍。
     *
     * P4-10：显式宽度也算几何 —— `width:35px` 虽然不画东西，但必须收窄行宽。
     */
    val hasGeometry: Boolean
        get() = padding.horizontalPx > 0f || margin.horizontalPx > 0f ||
            !marginRatio.isZero || !paddingRatio.isZero ||
            border.hasAnySide || widthPx > 0f || widthPercent > 0f

    /**
     * 把百分比 margin/padding 折成像素（P4-20）。
     *
     * @param width 包含块宽度（阅读界面的可见版心宽）
     *
     * 排版层在**每段**调用一次，之后这条链路上所有
     * `box.margin.leftPx` / `box.padding.topPx` 都是真值 —— 这就是「只改一处入口，
     * 六处消费点零改动」的用意。没有比例时直接返回自身，不产生任何拷贝
     * （背景图缓存按 `EpubBox` 实例命中，多一次 copy 就少一次命中）。
     *
     * 🔴 同一条链路上**只能 resolve 一次**。折过的副本里 ratio 已经清 0，
     * 再 resolve 一遍是幂等的 —— 但拿原始 box 和副本混用就会双重计入。
     */
    fun resolvedFor(width: Float): EpubBox {
        if (marginRatio.isZero && paddingRatio.isZero) return this
        val w = width.coerceAtLeast(0f)
        val m = marginRatio.pxAt(w)
        val p = paddingRatio.pxAt(w)
        return copy(
            margin = EpubEdgeValue(
                leftPx = margin.leftPx + m.leftPx,
                topPx = margin.topPx + m.topPx,
                rightPx = margin.rightPx + m.rightPx,
                bottomPx = margin.bottomPx + m.bottomPx
            ),
            padding = EpubEdgeValue(
                leftPx = padding.leftPx + p.leftPx,
                topPx = padding.topPx + p.topPx,
                rightPx = padding.rightPx + p.rightPx,
                bottomPx = padding.bottomPx + p.bottomPx
            ),
            marginRatio = EpubEdgeRatio.Zero,
            paddingRatio = EpubEdgeRatio.Zero
        )
    }

    /**
     * 水平方向总共吃掉多少可用宽度（margin + padding + 左右边框）。
     *
     * 与 [verticalInsetPx] 的不对称是刻意的，见 [hasGeometry]。
     */
    val horizontalInsetPx: Float
        get() = margin.horizontalPx + padding.horizontalPx +
            border.leftWidthPx + border.rightWidthPx

    /**
     * 本盒子位于 [container] 盒子**内部**时，把容器的水平外沿折进自己的 margin（P4-49）。
     *
     * ## 为什么需要
     *
     * `div.zzsm{padding:1em;margin:0 1em;border:1px} > p.fg{margin:1em 0 .5em auto;
     * border-top:1px}` —— 子段自带一条可见边框，按 P4-9 不会被容器认领（它自己的盒子
     * 更具体）。但「不被认领」只该影响**绘制归属**，不该影响**几何**：这段照样在容器
     * 内容区里，分隔线必须缩进到卡片内。
     *
     * 老实现两件事一起丢了：排版的 `absStartX` 是版心左边缘，容器偏移只由
     * `box.margin`（容器自己的 margin）带进来。未认领段的 box 是自己的 ⇒ `boxLeft`
     * 回到版心左，分隔线**伸出卡片外** 1em；同时 `BoxGroup` 的矩形一致性检查被这
     * 一行打断（左右差 1em ≫ 0.5px）⇒ 整张卡片退回逐行绘制，真机表现是
     * 「制作说明卡片变成一条条横带」。
     *
     * 垂直方向不在这里处理：容器的上下 margin/padding 已折进段距
     * （[EpubParagraphBuilder.applyContainerBox] 规则 3）。
     */
    fun nestedIn(container: EpubBox): EpubBox {
        val pxLeft = container.margin.leftPx +
            container.border.leftWidthPx + container.padding.leftPx
        val pxRight = container.margin.rightPx +
            container.border.rightWidthPx + container.padding.rightPx
        val ratioLeft = container.marginRatio.left + container.paddingRatio.left
        val ratioRight = container.marginRatio.right + container.paddingRatio.right
        if (pxLeft == 0f && pxRight == 0f && ratioLeft == 0f && ratioRight == 0f) return this
        return copy(
            margin = EpubEdgeValue(
                leftPx = margin.leftPx + pxLeft,
                topPx = margin.topPx,
                rightPx = margin.rightPx + pxRight,
                bottomPx = margin.bottomPx
            ),
            marginRatio = EpubEdgeRatio(
                left = marginRatio.left + ratioLeft,
                top = marginRatio.top,
                right = marginRatio.right + ratioRight,
                bottom = marginRatio.bottom
            )
        )
    }

    /**
     * 垂直方向吃掉多少高度 —— **只含上下边框**。
     *
     * margin 已折进段距；padding 垂直部分在 builder 里同样折进段距
     * （那里拿得到 `paraFontSize` 才能换算 em）。所以这里剩下的是纯边框宽度，
     * 它不属于「段距」而属于「盒子本身高出来的那一点」。
     */
    val verticalInsetPx: Float
        get() = border.topWidthPx + border.bottomWidthPx

    companion object {
        val Empty = EpubBox()

        /**
         * 从计算样式提取盒子。没有可见效果、也没有几何影响时返回 null。
         *
         * 返回 null 而不是 [Empty] 的理由：`EpubParagraph.box` 为 null 时
         * 落盘不写 `B|` 行、绘制不进分支 —— 这两处都用「null 就是没有」做短路，
         * 造一个空对象反而要处处判断。
         */
        fun of(
            style: EpubComputedStyle,
            scale: Float = 1f,
            borderColorOf: (EpubComputedStyle) -> Int? = { it.color },
            /**
             * 作者写的百分比宽度（0..1，P4-10）。
             *
             * 解析层不知道版心多宽，百分比只能原样带出来给排版层换算；
             * 这里的入参已经是「祖先链累乘」之后的结果（同图片宽度的算法）。
             * 0 = 没写百分比宽度。
             */
            widthPercent: Float = 0f,
            /**
             * P4-15：正文基准字号（px）。`box-shadow` 里的 `em` / `rem` 要按它折算，
             * 单独构造盒子（单测 / 直接 new）时给个常见值兜底。
             */
            baseTextSizePx: Float = 16f
        ): EpubBox? {
            val border = style.border
            val borderVisible = border.hasAnySide
            /* CSS 只写 `border-width` 不写颜色时，浏览器用**文字色**画边框
             * （`border-color` 初始值就是 `currentColor`）。这里补同一条规则，
             * 否则 `border: 1px solid` 这种写法会退化成「看不出有边框」。
             * P4-10：单边也要跟着回退 —— `border-left:2px` 没有单独色时用文字色。 */
            val borderValue = if (!borderVisible) {
                border
            } else {
                val fallback = border.color ?: borderColorOf(style) ?: 0xFF000000.toInt()
                EpubBorderValue(
                    color = fallback,
                    widthPx = border.widthPx,
                    left = border.left?.copy(color = border.left.color ?: fallback),
                    top = border.top?.copy(color = border.top.color ?: fallback),
                    right = border.right?.copy(color = border.right.color ?: fallback),
                    bottom = border.bottom?.copy(color = border.bottom.color ?: fallback)
                )
            }
            // P4-10：显式宽度。百分比已经按祖先链累乘过；px 按 sizeScale 缩放。
            val boxWidthPx = (style.width as? EpubSizeValue.Px)?.value?.times(scale) ?: 0f
            /* 调用方没给百分比（直接 new 盒子 / 单测）时退回自身声明的那一份 ——
             * 否则 `EpubBox.of` 单独用起来会把 `width:60%` 静默吃掉。 */
            val boxWidthPercent = widthPercent.takeIf { it > 0f }
                ?: (style.width as? EpubSizeValue.Percent)?.value
                ?: 0f
            val background = style.background
            val hasImage = !background.imageHref.isNullOrEmpty()
            val box = EpubBox(
                backgroundColor = style.backgroundColor,
                background = if (hasImage) background else EpubBackground.None,
                border = borderValue,
                borderRadius = style.borderRadius,
                /* `em` 已经在 compute 阶段折算成 px（相对本段字号），这里只做
                 * `sizeScale` 的兜底缩放 —— 有些书 `.quote{font-size:0.9em;padding:1em}`
                 * 的 padding 是按缩放后的字号算的，builder 传进来的 scale 就是它。 */
                padding = style.padding.scaled(scale),
                margin = style.margin.scaled(scale),
                /* P4-20：百分比部分不随 `sizeScale` 缩放 —— 它相对的是版心宽，
                 * 与字号无关。 */
                marginRatio = style.marginRatio,
                paddingRatio = style.paddingRatio,
                opacity = style.opacity.coerceIn(0f, 1f),
                /* P4-15：盒子阴影。从 `rawDeclarations` 取而不是新加计算字段 ——
                 * 它和 `duokan-bleed` 一样是「只留原值、下游消费」的那一类。 */
                shadow = EpubBoxShadow.parse(
                    raw = style.rawDeclarations["box-shadow"]?.value,
                    fontSizePx = style.fontSizePx ?: baseTextSizePx,
                    baseTextSizePx = baseTextSizePx
                ),
                widthPx = boxWidthPx.coerceAtLeast(0f),
                widthPercent = boxWidthPercent.coerceIn(0f, 1f)
            )
            return if (box.isVisible || box.hasGeometry || box.shadow != null) box else null
        }
    }
}

/** 四边值按比例缩放（`sizeScale` 用于 `em` 单位在字号缩放后的重折算） */
internal fun EpubEdgeValue.scaled(scale: Float): EpubEdgeValue {
    if (scale == 1f || this == EpubEdgeValue.Zero) return this
    return EpubEdgeValue(
        leftPx = leftPx * scale,
        topPx = topPx * scale,
        rightPx = rightPx * scale,
        bottomPx = bottomPx * scale
    )
}

/**
 * 盒子在某一行上的绘制形态。
 *
 * 由排版层（`TextChapterLayout`）根据「这一行是盒子的第几行」生成，
 * 交给 `TextLine` 持有。**跨页/跨行共享同一个 [EpubBox] 实例**，
 * 只 [firstLine] / [lastLine] 不同 —— 这样背景图解码缓存可以按 box 实例命中。
 */
data class EpubBoxFrame(
    val box: EpubBox,
    /** 盒子相对版心左边缘的 x（已含 margin） */
    val left: Float,
    /** 盒子右边缘 x（已含 margin） */
    val right: Float,
    /** 本行是否为盒子首行（决定画上边框与上圆角） */
    val firstLine: Boolean,
    /** 本行是否为盒子末行（决定画下边框与下圆角） */
    val lastLine: Boolean,
    /**
     * 本行向上延伸的背景高度 px（P4-8）。
     *
     * 容器盒子（`div.intro-box` 这类横跨多段的块）的背景/左右边框此前**按行拼贴**，
     * 段与段之间的段距（spaceBefore/After）不在任何一行的覆盖范围内 ——
     * 真机表现就是「序列途径列表每一行背后一条白条，行间露出深色底」。
     * 排版层把「本行上方/下方到相邻段落之间的空隙」记在这里，
     * 绘制层把背景与左右边框延伸进这块空隙，拼出来的才是连续面板。
     *
     * 只有背景、左右边框延伸；上下边框/圆角仍严格按 [firstLine] / [lastLine]。
     */
    val extendTop: Float = 0f,
    /** 本行向下延伸的背景高度 px（P4-8，语义同 [extendTop]） */
    val extendBottom: Float = 0f
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
}
