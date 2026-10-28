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
    indentSize: Int
) : Layout(text, textPaint, width, Alignment.ALIGN_NORMAL, 0f, 0f) {
    companion object {
        private val postPanc = hashSetOf(
            "，", "。", "：", "？", "！", "、", "”", "’", "）", "》", "}",
            "】", ")", ">", "]", "}", ",", ".", "?", "!", ":", "」", "；", ";"
        )
        private val prePanc = hashSetOf("“", "（", "《", "【", "‘", "‘", "(", "<", "[", "{", "「")
        private val cnCharWidthCache = WeakHashMap<Paint, Float>()

        /** 相邻标点折叠：单对上限 0.5em，全行上限 1.5em（防过度压缩，Reeden §4.2） */
        private const val FOLD_MAX_EM = 0.5f
        private const val FOLD_LINE_MAX_EM = 1.5f

        /**
         * 行尾"余量"：折叠+收进还差一点点时的声明性出血上限。
         * 🔴 不能大：ContentTextView 按 visibleRect 裁剪，visibleRect 只比版心宽 10px。
         */
        private const val HANG_EM = 0.25f

        /** 行尾/行首标点判定：断行决策与绘制层收尾的唯一真值来源（A4 换全表时只改这里） */
        internal fun isPostPanc(string: String): Boolean = string in postPanc

        internal fun isPrePanc(string: String): Boolean = string in prePanc

        /** 行尾收进/折叠的上限之和：A6 悬挂 clamp 与验收探针都用这个量 */
        internal fun foldLineMaxPx(em: Float): Float = FOLD_LINE_MAX_EM * em
    }

    private val defaultCapacity = 10
    var lineStart = IntArray(defaultCapacity)
    var lineWidth = FloatArray(defaultCapacity)

    /** 每行压缩量，下标 = 行内簇偏移；null = 该行没压缩（绝大多数行） */
    private var lineCompress = arrayOfNulls<FloatArray>(defaultCapacity)

    private var lineCount = 0
    private val curPaint = textPaint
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
                finishLine(line, firstCluster, lastIdx, lineW - offset, words, widths)
                firstCluster = if (breakCharCnt > 0) index - breakCharCnt + 1 else index + 1
                lineW = offset
                addLineArray(++line)
            }
            /*已到最后一个字符*/
            if ((words.lastIndex) == index) {
                if (!breakLine) {
                    offset = 0f
                    lineStart[line + 1] = length + s.length
                    finishLine(line, firstCluster, index, lineW - offset, words, widths)
                    lineW = offset
                    addLineArray(++line)
                }
                /*写满断行、段落末尾、且需要下移字符，这种特殊情况下要额外多一行*/
                else if (breakCharCnt > 0) {
                    lineStart[line + 1] = lineStart[line] + breakCharCnt
                    finishLine(line, firstCluster, index, lineW, words, widths)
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
        naturalWidth: Float,
        words: List<String>,
        widths: List<Float>
    ) {
        val compress = computeCompress(firstIdx, lastIdx, naturalWidth - width, words, widths)
        lineCompress[line] = compress
        lineWidth[line] = naturalWidth - (compress?.sum() ?: 0f)
    }

    /**
     * 压缩量计算（A2）。
     *
     * 只处理**行尾是禁首标点**的情况；行中压缩（每个逗号都收紧）是 A4 的规则，需要截图校准后再上。
     * 折叠只在真的溢出时启用（CPS 硬塞的那几行）—— 当成"补救"而不是全局观感改动。
     */
    private fun computeCompress(
        firstIdx: Int,
        lastIdx: Int,
        overflow: Float,
        words: List<String>,
        widths: List<Float>
    ): FloatArray? {
        if (lastIdx !in words.indices || lastIdx < firstIdx) return null
        val lastWord = words[lastIdx]
        if (!isPostPanc(lastWord)) return null
        val em = curPaint.textSize
        val result = FloatArray(lastIdx - firstIdx + 1)
        var applied = false

        /* 1) 相邻标点折叠：溢出时才折，从行尾往左数连续禁首标点，折掉两两之间一半间隙 */
        var budget = overflow
        if (budget > 0f) {
            var runStart = lastIdx
            while (runStart - 1 >= firstIdx && isPostPanc(words[runStart - 1])) runStart--
            var folded = 0f
            for (j in runStart until lastIdx) {
                if (budget <= 0f || folded >= FOLD_LINE_MAX_EM * em) break
                val gap = PunctMetrics.gapBetween(curPaint, words[j], widths[j], words[j + 1])
                val fold = minOf(
                    gap * 0.5f,
                    FOLD_MAX_EM * em,
                    FOLD_LINE_MAX_EM * em - folded,
                    budget
                )
                if (fold <= 0f) continue
                result[j - firstIdx] += fold
                folded += fold
                budget -= fold
                applied = true
            }
        }

        /* 2) 行尾收进：最后一簇的右侧空白（≤0.25em），墨迹贴齐版心右缘 */
        val tail = PunctMetrics.tailReclaim(curPaint, lastWord, widths[lastIdx])
        if (tail > 0f) {
            result[lastIdx - firstIdx] += tail
            budget -= tail
            applied = true
        }

        /* 3) 余量：折叠+收进还差一点时，再让 0.25em —— 只改声明的列宽，不动墨迹。
           上限必须小：ContentTextView.onDraw 按 ChapterProvider.visibleRect 裁剪，而 visibleRect
           只比版心宽 10px（"留余，让溢出时也显示"）。出血超过它就会被切成半个字，比均缩更难看。 */
        if (budget > 0f) {
            val hang = minOf(budget, HANG_EM * em)
            if (hang > 0f) {
                result[lastIdx - firstIdx] += hang
                applied = true
            }
        }

        /* 护栏：单簇压缩量不得超过它自己 advance 的 3/4 —— 半角标点（, . ? !）的 advance
           只有十几 px，不设限会算出负的列宽（选择高亮/点击命中全跟着错）。 */
        for (i in result.indices) {
            val cap = widths[firstIdx + i] * 0.75f
            if (result[i] > cap) result[i] = cap
        }
        return if (applied) result else null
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
