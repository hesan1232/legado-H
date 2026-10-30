package io.legado.app.ui.book.read.page.provider

/**
 * 新断行器骨架（A3）—— 输入簇序列，输出 `[LineBox]`，**不继承 `Layout`**。
 *
 * 与上游 `ZhLayout` 的关系：**断行决策等价，表达方式换成簇下标**。三档决策逐条对应：
 *
 * | 场景 | 上游 `BreakMod` | 本类行为 |
 * |---|---|---|
 * | 无异常，当前簇放不下 | `NORMAL` | 当前簇下移（`lineEnd = i`）|
 * | 行尾会出现禁尾标点 | `BREAK_ONE_CHAR` | 前一个簇一起下移（`lineEnd = i - 1`）|
 * | 当前簇是禁首标点 | `CPS_1/2/3` | 硬塞进本行（`lineEnd = i + 1`），由 [LineCompressor] 吸收 |
 *
 * 🔴 **不移植 `BREAK_MORE_CHAR`**（连退多字找安全断点）。上游这条链是"标点异常时向后回扫，
 * 退到 `!isPostPanc(words[i]) && !isPrePanc(words[i-1])` 的位置"，A2 已确认它有 §8.1.1 的
 * 单位混用 bug（回扫下限用字符偏移当簇下标，多行段落里一次都不执行），而且**回扫本身会产生
 * 新的禁首行**（退到哪儿都可能让下一个字变行首）。禁则的真解是 A4 全量折叠 + A6 悬挂 clamp，
 * 不是靠退字。这里退化成"NORMAL + CPS 硬塞"，两档各自都是安全行为。
 *
 * 关于 §8.1.1 的"回扫下限是行首簇下标"：本类全程用簇下标，`lineStart` 天然就是簇下标，
 * 不存在字符偏移 ↔ 簇下标换算，那个 bug 在这条代码路径上不可能复现。
 *
 * 段落缩进：**不特殊处理**。`ContentProcessor` 已把 `paragraphIndent`（默认两个全角空格）
 * 拼进段落正文，它们就是头两个簇，宽度已被 [LineMetrics.advance] 计入 —— 上游 `ZhLayout`
 * 的 `indentSize` 只用作回扫下限、不参与宽度累加，正是因为这一点。
 *
 * 🔴 进度保证：任何一次断行都至少消费一簇（`i > lineStart` 才允许断），所以
 * 即使某个簇比版心还宽（图片占位符、超大 emoji）也只会独占一行，不会死循环。
 */
internal class LineBreaker(
    private val metrics: LineMetrics,
    private val maxWidth: Float,
    /**
     * 逐行可用宽度（P4-3 绕排）。返回 `null`/不传 = 每行都是 [maxWidth]。
     *
     * 🔴 为什么断行器必须知道「第几行多宽」：首字下沉/图文混排时前 N 行只能排到
     * 「版心 − 障碍宽」，第 N+1 行才恢复全宽。这不是「把文字拆两段各自断行」能
     * 等价模拟的 —— 那样绕排区最后一行右侧的剩余空间会被整段丢弃，
     * 表现为「图片右边空一片，下面的字却提前换行」。
     *
     * 索引是**段落内的行号**（0 基），不含跨页；调用方负责保证同一段两次排版
     * （比如改字号前后）给出的函数对同一个行号返回同一个值。
     */
    private val widthAt: ((lineIndex: Int) -> Float)? = null,
    /**
     * 长段落取消检查（G-4）。每 [TICK_EVERY] 簇回调一次 —— 一章几万字、单段几千字的书
     * （《诡秘之主》有 2000+ 字的段落）排版要几十毫秒，中途换章/退出阅读时靠它让
     * `ensureActive()` 抛 `CancellationException`。骨架阶段由调用方注入，本类不依赖协程。
     */
    private val tick: (() -> Unit)? = null,
    /** 全量折叠（A4）：精排传 true，旧 `ZhLayout` 走 [LineCompressor] 的保守模式 */
    private val foldAlways: Boolean = true,
    /** 悬挂余量上限（em）：双页传 0，见 [LineCompressor] */
    private val hangLimitEm: Float = LineCompressor.HANG_EM,
    /**
     * 预收紧断行（实验开关，**默认关闭 = 与上游断行决策等价**）。
     *
     * false（现状）：断行只看自然宽度 ⇒ 每行容量与系统断行相同，压缩只能"事后吸收溢出"。
     * true：判断"这一簇放不下"之前，先试装一次（把它算进本行再跑压缩），压缩后能收进版心
     *   就真的塞进去 ⇒ 一行多 1~2 个字、行数减少、页码随之变化（这是 Reeden 的做法）。
     *
     * 代价：行距被压得更紧（每行吃掉 0.5~2em 弹性），且断行结果不再与上游等价。
     */
    private val preShrink: Boolean = false,
) {
    companion object {
        /** 取消检查间隔（簇）。太小会拖慢排版，太大则单段长文反应迟钝 */
        const val TICK_EVERY = 256

        /** 浮点累加误差容忍：宽度判定用 `> maxWidth + EPS`，避免 0.0001px 的抖动就换行 */
        private const val EPS = 0.01f
    }

    private var sinceTick = 0

    /** 整段（全书段落）断行 */
    fun breakAll(): List<LineBox> = breakParagraph(0, metrics.clusterCount)

    /**
     * 断一个段落。
     * @param start 段首簇下标（含）
     * @param end 段末簇下标（不含）
     */
    fun breakParagraph(start: Int, end: Int): List<LineBox> {
        if (start < 0 || end > metrics.clusterCount || start > end) {
            throw IndexOutOfBoundsException(
                "簇区间越界 [$start,$end) clusterCount=${metrics.clusterCount}"
            )
        }
        if (start == end) return emptyList()
        val boxes = ArrayList<LineBox>((end - start) / 10 + 1)
        var lineStart = start
        var width = 0f
        var i = start
        /* P4-3：当前行号与它的可用宽度。每一行落地后都要重取 —— 绕排只在头几行生效。 */
        var lineIndex = 0
        var curWidth = widthAt?.invoke(0) ?: maxWidth
        while (i < end) {
            if (++sinceTick >= TICK_EVERY) {
                sinceTick = 0
                tick?.invoke()
            }
            val cw = metrics.advance(i)
            if (i > lineStart && width + cw > curWidth + EPS) {
                /* 预收紧（实验，默认关）：先试装 —— 把它算进本行再跑一遍压缩，
                   压缩后能收进版心就真的塞进去。这是"每行多塞一个字"的唯一来源。 */
                if (preShrink) {
                    val trial = LineCompressor.compress(
                        metrics, lineStart, i, width + cw, curWidth, foldAlways, hangLimitEm
                    )
                    if ((width + cw) - (trial?.sum() ?: 0f) <= curWidth) {
                        width += cw
                        i++
                        continue
                    }
                }
                var lineEnd: Int
                var natural: Float
                when {
                    /* 拉丁词/数字串不从中间断（真机 S7：`pneumono…` 被按字母切开，与 StaticLayout 不一致）：
                       退到本行内最后一个词边界，整词下移。整个词在本行开头仍放不下 ⇒ 只能硬拆，落到下面的
                       NORMAL 分支（否则死循环：lineEnd == lineStart 会被兜底改成 i+1）。

                       🔴 下移的**前提是这个词换到一整行能装下**。装不下就没有下移的理由：下移也是拆，
                       还白扔本行剩余空间（真机 S7 第二轮：45 字母的词在窄版心上 > 版心，
                       退字后上一行只剩 `【S7】` 四个字，词照样被拆成两行）。
                       这种情况按 StaticLayout 的做法办：**就地填满本行**，从词中断开。 */
                    metrics.isWordChar(i) && metrics.isWordChar(i - 1) && wordFitsWholeLine(i, lineStart, end, curWidth) -> {
                        var ws = i
                        while (ws > lineStart && metrics.isWordChar(ws - 1)) ws--
                        if (ws > lineStart) {
                            var w = 0f
                            for (m in lineStart until ws) w += metrics.advance(m)
                            boxes.add(buildBox(lineStart, ws, w, curWidth))
                            lineStart = ws
                            width = 0f
                            i = ws
                            lineIndex++
                            curWidth = widthAt?.invoke(lineIndex) ?: maxWidth
                            continue
                        }
                        lineEnd = i
                        natural = width
                    }
                    /* 禁首标点：单发时硬塞进本行（上游 CPS 语义）。压缩层会在行收口处吸收
                       —— 吸收不掉的残余（3 个以上连续标点）正是 A4 要归零的部分。 */
                    metrics.isPostPanc(i) && (i + 1 >= end || !metrics.isPostPanc(i + 1)) -> {
                        lineEnd = i + 1
                        natural = width + cw
                    }
                    /* 🔴 A4 修正：连续禁首标点（`」。`、`……`、`！？`）**不许拆开**。
                       硬塞第一个会把第二个挤成下一行行首 —— 真机统计里 3.3% 的行首闭标点
                       违规全部来自这一形态（样本 `提起的「如果」。` 断成 `…「如果」` + `。…`）。
                       这里改成"回避"：退到行首不再禁首的位置，让整串标点连同前一个字一起下移。 */
                    metrics.isPostPanc(i) -> {
                        var k = i
                        while (k > lineStart && metrics.isPostPanc(k)) k--
                        val retreat = retreatPastPre(k, lineStart)
                        if (retreat > lineStart) {
                            lineEnd = retreat
                            var w = width
                            for (m in lineEnd until i) w -= metrics.advance(m)
                            natural = w
                        } else {
                            lineEnd = i + 1
                            natural = width + cw
                        }
                    }
                    /* 行末是禁尾标点（开引号/开括号）：把**整段连续开标点**连同它前面的字一起下移。
                       🔴 A4 修正：上游 BREAK_ONE_CHAR 只退一个簇，`。「『` 这种"两个开标点相连"
                       会让新行尾又是开标点（禁尾照旧违反）—— 所以这里退到"第一个非开标点"为止。 */
                    metrics.isPrePanc(i - 1) && retreatPastPre(i, lineStart) > lineStart -> {
                        lineEnd = retreatPastPre(i, lineStart)
                        var w = width
                        for (k in lineEnd until i) w -= metrics.advance(k)
                        natural = w
                    }
                    else -> {
                        lineEnd = i
                        natural = width
                    }
                }
                /* 兜底：任何决策都不许产出空行（`i > lineStart` 时 lineEnd 至少是 lineStart + 1） */
                if (lineEnd <= lineStart) {
                    lineEnd = i + 1
                    natural = width + cw
                }
                boxes.add(buildBox(lineStart, lineEnd, natural, curWidth))
                lineStart = lineEnd
                width = 0f
                lineIndex++
                curWidth = widthAt?.invoke(lineIndex) ?: maxWidth
                if (lineEnd != i) {
                    /* 硬塞（lineEnd = i+1）⇒ 当前簇已被消费；退字（lineEnd = i-1）⇒ 被退下的簇要重算 */
                    i = lineEnd
                    continue
                }
                /* lineEnd == i：当前簇整簇落到新行，接着往下累加（不回扫，避免每行多算一次 tick） */
            }
            width += cw
            i++
        }
        if (lineStart < end) boxes.add(buildBox(lineStart, end, width, curWidth))
        return boxes
    }

    /**
     * 从 `i` 往前退，直到行尾不再是开标点：返回新的行末簇下标（exclusive）。
     *
     * `i` 是"放不下的那个簇"，候选行末是 `i`（即 `words[i-1]` 成为行尾）。若 `words[i-1]`
     * 是开标点，就要连它一起下移 ⇒ 行末变 `i-1`；若 `words[i-2]` 也是开标点，继续退。
     * 退到 `lineStart` 说明整行都是开标点（病态输入），返回 `lineStart` 让调用方走 NORMAL。
     */
    private fun retreatPastPre(i: Int, lineStart: Int): Int {
        var end = i
        while (end > lineStart && metrics.isPrePanc(end - 1)) end--
        return end
    }

    /**
     * 从 `i` 所在位置往回找到词首，判断「这个词独占一整行能不能放下」。
     *
     * 只用来决定"要不要为了整词而白扔本行剩余空间"：
     * - 放得进 ⇒ 值得下移（整词不被拆，观感正确）；
     * - 放不进 ⇒ 下移也必然被拆，只会多切一行、还留一片空白 ⇒ 就地断。
     *
     * 词跨度是 `[词首, 词尾)`，词尾从 `i` 向后吃满连续词字符（`i` 是"放不下的那个簇"，
     * 它本身也是词的一部分）。
     */
    private fun wordFitsWholeLine(i: Int, lineStart: Int, end: Int, lineWidth: Float): Boolean {
        var ws = i
        while (ws > lineStart && metrics.isWordChar(ws - 1)) ws--
        var we = i
        while (we < end && metrics.isWordChar(we)) we++
        var w = 0f
        for (m in ws until we) w += metrics.advance(m)
        return w <= lineWidth + EPS
    }

    private fun buildBox(start: Int, end: Int, natural: Float, lineWidth: Float): LineBox {
        val compress = LineCompressor.compress(
            metrics, start, end - 1, natural, lineWidth, foldAlways, hangLimitEm
        )
        return LineBox(
            clusterStart = start,
            clusterEnd = end,
            charStart = metrics.charStart(start),
            charEnd = metrics.charEnd(end - 1),
            naturalWidth = natural,
            compress = compress
        )
    }
}
