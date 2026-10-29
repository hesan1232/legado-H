package io.legado.app.ui.book.read.page.provider

import android.graphics.Paint
import android.os.Build
import android.text.Layout
import android.text.TextPaint
import io.legado.app.utils.letterSpacingPx
import java.util.WeakHashMap

/**
 * 针对中文的断行排版处理-by hoodie13
 * 因为StaticLayout对标点处理不符合国人习惯，继承Layout
 *
 * A2（2026-10-28）只改「压缩量」这一层，断行决策保持上游不变：
 * 1. **行尾标点收进/相邻标点折叠**按行算出压缩量（`lineCompress`），绘制层据此缩短对应列的
 *    advance —— 修掉"断行以为压了、绘制照全宽画"（上游 `exceed()` 只能整行均缩）。
 * 2. 压缩量的数学全部收进 [PunctMetrics]（带缓存 + 按墨迹算 + 修掉上游 `getPrePancOffset`
 *    会返回负值的推导）。
 * 3. 🔴 断行决策**不动**：CPS_1/2/3 仍然是"标点硬塞进本行"。改成回退断点会让下一行以标点开头
 *    （禁首），属净回退；真解决要么靠折叠（A4 全量规则），要么靠悬挂 clamp（A6 P1-5）。
 *
 * 压缩语义（与 Reeden §4.2 同构）：
 * - 行尾 `PUNCT_CLOSE`：右侧半边空白压掉（≤0.25em），墨迹贴齐版心右缘
 * - 行尾连续标点：相邻两个之间折掉一半全角间隙（每对 ≤0.5em，全行 ≤1.5em）
 * - 压缩量记在**前一个簇**的 advance 上 ⇒ 后继簇起点左移，墨迹位置自然跟着压缩
 * */
@Suppress("MemberVisibilityCanBePrivate", "unused")
class ZhLayout(
    text: CharSequence,
    textPaint: TextPaint,
    width: Int,
    words: List<String>,
    widths: List<Float>,
    indentSize: Int,
    /** 悬挂余量上限（em）：双页模式传 0，见 [LineCompressor] 类注释 */
    private val hangLimitEm: Float = LineCompressor.HANG_EM,
) : Layout(text, textPaint, width, Alignment.ALIGN_NORMAL, 0f, 0f) {
    companion object {
        private val cnCharWidthCache = WeakHashMap<Paint, Float>()

        /** 行尾/行首标点判定：A3 起表在 [PunctSets]（断行/压缩/绘制三层共用），这里只做转发 */
        internal fun isPostPanc(string: String): Boolean = PunctSets.isPost(string)

        internal fun isPrePanc(string: String): Boolean = PunctSets.isPre(string)

        /** 行尾收进/折叠的上限之和：A6 悬挂 clamp 与验收探针都用这个量 */
        internal fun foldLineMaxPx(em: Float): Float = LineCompressor.FOLD_LINE_MAX_EM * em
    }

    /** 版心宽度（压缩预算的基准；覆写 `Layout.getWidth()` 之外单独留名，避免与抽象方法混淆） */
    private val maxWidth: Float = width.toFloat()

    private val defaultCapacity = 10
    var lineStart = IntArray(defaultCapacity)
    var lineWidth = FloatArray(defaultCapacity)

    /** 每行压缩量，下标 = 行内簇偏移；null = 该行没压缩（绝大多数行） */
    private var lineCompress = arrayOfNulls<FloatArray>(defaultCapacity)

    private var lineCount = 0
    private val curPaint = textPaint

    /** A3：压缩数学的度量适配（构造一次复用；内含簇首偏移前缀和） */
    private val paintMetrics = PaintLineMetrics(curPaint, words, widths)
    private val cnCharWidth = cnCharWidthCache[textPaint]
        ?: getDesiredWidth("我", textPaint).also {
            cnCharWidthCache[textPaint] = it
        }

    enum class BreakMod { NORMAL, BREAK_ONE_CHAR, BREAK_MORE_CHAR, CPS_1, CPS_2, CPS_3, }
    class Locate {
        var start: Float = 0f
        var end: Float = 0f
    }

    class Interval {
        var total: Float = 0f
        var single: Float = 0f
    }

    init {
        var line = 0
        var lineW = 0f
        var cwPre = 0f
        var length = 0
        var firstCluster = 0
        words.forEachIndexed { index, s ->
            val cw = widths[index]
            var breakMod: BreakMod
            var breakLine = false
            lineW += cw
            var offset = 0f
            var breakCharCnt = 0

            if (lineW > width) {
                /*禁止在行尾的标点处理*/
                breakMod = if (index >= 1 && isPrePanc(words[index - 1])) {
                    if (index >= 2 && isPrePanc(words[index - 2])) BreakMod.CPS_2//如果后面还有一个禁首标点则异常
                    else BreakMod.BREAK_ONE_CHAR //无异常场景
                }
                /*禁止在行首的标点处理*/
                else if (isPostPanc(s)) {
                    if (index >= 1 && isPostPanc(words[index - 1])) BreakMod.CPS_1//如果后面还有一个禁首标点则异常
                    else if (index >= 2 && isPrePanc(words[index - 2])) BreakMod.CPS_3//如果后面还有一个禁首标点则异常
                    else BreakMod.BREAK_ONE_CHAR //无异常场景
                } else {
                    BreakMod.NORMAL //无异常场景
                }

                /*判断上述逻辑解决不了的特殊情况*/
                var reCheck = false
                var breakIndex = 0
                if (breakMod == BreakMod.CPS_1 &&
                    (inCompressible(widths[index]) || inCompressible(widths[index - 1]))
                ) reCheck = true
                if (breakMod == BreakMod.CPS_2 &&
                    (inCompressible(widths[index - 1]) || inCompressible(widths[index - 2]))
                ) reCheck = true
                if (breakMod == BreakMod.CPS_3 &&
                    (inCompressible(widths[index]) || inCompressible(widths[index - 2]))
                ) reCheck = true
                if (breakMod > BreakMod.BREAK_MORE_CHAR
                    && index < words.lastIndex && isPostPanc(words[index + 1])
                ) reCheck = true

                /*特殊标点使用难保证显示效果，所以不考虑间隔，直接查找到能满足条件的分割字*/
                var breakLength = 0
                if (reCheck && index > 2) {
                    // 回扫下限是"本行起始簇下标"（上游用的是 getLineStart(line)=字符偏移，
                    // 与循环变量 i（簇下标）单位混用，多行段落里回扫一次都不执行，§8.1.1）
                    val startPos = if (line == 0) indentSize else firstCluster
                    breakMod = BreakMod.NORMAL
                    for (i in (index) downTo 1 + startPos) {
                        if (i == index) {
                            breakIndex = 0
                            cwPre = 0f
                        } else {
                            breakIndex++
                            breakLength += words[i].length
                            cwPre += widths[i]
                        }
                        if (!isPostPanc(words[i]) && !isPrePanc(words[i - 1])) {
                            breakMod = BreakMod.BREAK_MORE_CHAR
                            break
                        }
                    }
                }

                when (breakMod) {
                    BreakMod.NORMAL -> {//模式0 正常断行
                        offset = cw
                        lineStart[line + 1] = length
                        breakCharCnt = 1
                    }

                    BreakMod.BREAK_ONE_CHAR -> {//模式1 当前行下移一个字
                        offset = cw + cwPre
                        lineStart[line + 1] = length - words[index - 1].length
                        breakCharCnt = 2
                    }

                    BreakMod.BREAK_MORE_CHAR -> {//模式2 当前行下移多个字
                        offset = cw + cwPre
                        lineStart[line + 1] = length - breakLength
                        breakCharCnt = breakIndex + 1
                    }

                    BreakMod.CPS_1 -> {//模式3 两个后置标点压缩（压缩量在行收口处统一算，绘制层消费）
                        offset = 0f
                        lineStart[line + 1] = length + s.length
                        breakCharCnt = 0
                    }

                    BreakMod.CPS_2 -> { //模式4 前置标点压缩+前置标点压缩+字
                        offset = 0f
                        lineStart[line + 1] = length + s.length
                        breakCharCnt = 0
                    }

                    BreakMod.CPS_3 -> {//模式5 前置标点压缩+字+后置标点压缩
                        offset = 0f
                        lineStart[line + 1] = length + s.length
                        breakCharCnt = 0
                    }
                }
                breakLine = true
            }

            /*当前行写满情况下的断行*/
            if (breakLine) {
                val lastIdx = if (breakCharCnt > 0) index - breakCharCnt else index
                finishLine(line, firstCluster, lastIdx, lineW - offset)
                firstCluster = if (breakCharCnt > 0) index - breakCharCnt + 1 else index + 1
                lineW = offset
                addLineArray(++line)
            }
            /*已到最后一个字符*/
            if ((words.lastIndex) == index) {
                if (!breakLine) {
                    offset = 0f
                    lineStart[line + 1] = length + s.length
                    finishLine(line, firstCluster, index, lineW - offset)
                    lineW = offset
                    addLineArray(++line)
                }
                /*写满断行、段落末尾、且需要下移字符，这种特殊情况下要额外多一行*/
                else if (breakCharCnt > 0) {
                    lineStart[line + 1] = lineStart[line] + breakCharCnt
                    finishLine(line, firstCluster, index, lineW)
                    addLineArray(++line)
                }
            }
            length += s.length
            cwPre = cw
        }

        lineCount = line

    }

    private fun addLineArray(line: Int) {
        if (lineStart.size <= line + 1) {
            lineStart = lineStart.copyOf(line + defaultCapacity)
            lineWidth = lineWidth.copyOf(line + defaultCapacity)
            lineCompress = lineCompress.copyOf(line + defaultCapacity)
        }
    }

    /**
     * 行收口：算该行的压缩量（行尾收进 + 相邻标点折叠），并把行宽记为**有效宽度**。
     * @param naturalWidth 该行自然排版宽度（未压缩）
     */
    private fun finishLine(
        line: Int,
        firstIdx: Int,
        lastIdx: Int,
        naturalWidth: Float
    ) {
        val compress = computeCompress(firstIdx, lastIdx, naturalWidth)
        lineCompress[line] = compress
        lineWidth[line] = naturalWidth - (compress?.sum() ?: 0f)
    }

    /**
     * 压缩量计算（A2 实现，A3 起数学搬进 [LineCompressor]，这里只做转发）。
     *
     * 只处理**行尾是禁首标点**的行；行中压缩（每个逗号都收紧）是 A4 的规则。
     * 折叠只在真的溢出时启用（CPS 硬塞的那几行）—— 当成"补救"而不是全局观感改动。
     *
     * 🔴 与 [LineBreaker] 共用同一份 [LineCompressor]，避免"新断行器压 0.4em、旧绘制层压 0.25em"。
     */
    private fun computeCompress(firstIdx: Int, lastIdx: Int, naturalWidth: Float): FloatArray? {
        return LineCompressor.compress(
            paintMetrics, firstIdx, lastIdx, naturalWidth, maxWidth,
            foldAlways = false,
            hangLimitEm = hangLimitEm
        )
    }

    /** 该行压缩量（下标 = 行内簇偏移，长度 = 该行簇数）；null = 未压缩 */
    fun getLineCompress(line: Int): FloatArray? {
        return if (line in 0..<lineCount) lineCompress[line] else null
    }

    fun getLineCompressSum(line: Int): Float {
        return getLineCompress(line)?.sum() ?: 0f
    }

    private fun inCompressible(width: Float): Boolean {
        return width < cnCharWidth
    }

    fun getDesiredWidth(string: String, paint: TextPaint): Float {
        var width = paint.measureText(string)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            // P0-1: 换算收编到 PaintExtensions.letterSpacingPx，不留第二份真值来源
            width += paint.letterSpacingPx
        }
        return width
    }

    override fun getLineCount(): Int {
        return lineCount
    }

    override fun getLineTop(line: Int): Int {
        return 0
    }

    override fun getLineDescent(line: Int): Int {
        return 0
    }

    override fun getLineStart(line: Int): Int {
        return lineStart[line]
    }

    override fun getParagraphDirection(line: Int): Int {
        return 0
    }

    override fun getLineContainsTab(line: Int): Boolean {
        return true
    }

    override fun getLineDirections(line: Int): Directions? {
        return null
    }

    override fun getTopPadding(): Int {
        return 0
    }

    override fun getBottomPadding(): Int {
        return 0
    }

    override fun getLineWidth(line: Int): Float {
        return lineWidth[line]
    }

    override fun getEllipsisStart(line: Int): Int {
        return 0
    }

    override fun getEllipsisCount(line: Int): Int {
        return 0
    }

}
