package io.legado.app.ui.book.read.page.provider

import android.text.TextPaint
import io.legado.app.BuildConfig
import io.legado.app.constant.AppLog

/**
 * A3 断行交叉校验探针（**仅 DEBUG 包**，零行为变更）。
 *
 * 作用：新断行器 [LineBreaker] 在 A5 之前不接管绘制，但它必须先在**真书真字**上证明
 * "与上游 `ZhLayout` 的断行决策等价"。做法是在同一份 `words/widths/版心宽度` 上各跑一遍，
 * 逐行比对字符偏移，章节结束时报一条汇总（不是每行一条，避免刷屏淹掉别的探针）。
 *
 * 判据：
 * - `差异 = 0` ⇒ A5 可以放心切（决策等价，只剩对齐/绘制层要改）
 * - `差异 > 0` ⇒ 已知来源逐条排查：
 *   1. **`BREAK_MORE_CHAR` 未移植**（刻意）：上游连退多字找安全断点，本类退化成"NORMAL + CPS 硬塞"，
 *      两者在"连续 3 个以上标点"的段落会不同 —— 这是 A4 要统一的部分，**不算回归**
 *   2. 上游那段的回退下限用字符偏移当簇下标（§8.1.1），多行段落里**一次都不执行**，
 *      本类是纯簇下标 —— 差异方向应为"本类不退化"
 *
 * 🔴 每条日志都带首个差异样本，别只报计数：没有样本的"差异 12 段"排查起来要从头复现。
 */
internal object LineBreakProbe {

    private var paragraphs = 0
    private var diffParagraphs = 0
    private var firstSample: String? = null

    /* A5：超过版心的行（压缩三档没吸收掉 ⇒ 算法问题，不是绘制问题） */
    private var overflowLines = 0
    private var firstOverflow: String? = null

    /* 心跳（A4 修复后新增）：**无条件**统计一行，让"日志里什么都没有"不再有歧义。
       原先 report() 只在出错时打印 ⇒ 全绿和"压根没跑精排"在日志上完全一样（踩过）。 */
    private var beatParagraphs = 0
    private var beatLines = 0
    private var beatCompressed = 0
    private var beatCompressPx = 0f

    fun reset() {
        if (!BuildConfig.DEBUG) return
        paragraphs = 0
        diffParagraphs = 0
        firstSample = null
        overflowLines = 0
        firstOverflow = null
        beatParagraphs = 0
        beatLines = 0
        beatCompressed = 0
        beatCompressPx = 0f
    }

    /** 每排版一段调用一次（三态通用）：让日志能证明"当前跑的是哪个引擎、排了多少行、违规几行" */
    fun beatSpecs(lineCount: Int, badStart: Int) {
        if (!BuildConfig.DEBUG) return
        beatParagraphs++
        beatLines += lineCount
        pBadStart += badStart
    }

    /** 精排段落产出后调用：累计压缩统计 */
    fun beatCompress(boxes: List<LineBox>) {
        if (!BuildConfig.DEBUG) return
        beatCompressed += boxes.count { it.hasInnerCompress }
        boxes.forEach { beatCompressPx += it.compressSum }
    }

    /**
     * A5：装配后**墨迹**越过版心（`exceed()` 删除后，溢出只能靠这里显形）。
     *
     * 判据：**这一行不该超**。合法超宽只有两种，都不走这条路径：
     * 1. 单簇本身宽过版心（图片占位符 / 超大 emoji）—— 断行期它独占一行，压缩层不处理；
     * 2. 行尾禁首标点被硬塞（CPS）—— 压缩三档会吸掉，残余 ≤ 0.5em 属已知极限。
     * 真触发 → 印一行样本（带墨水越界像素量），配合 `A5 断行不变式` 一起看。
     *
     * 🔴 调用方已把"声明宽度超版心"换算成"墨迹右缘超版心"（见 `checkLineWidth`）：
     * 半角标点 `，` `？` 的墨迹只占列左半边，声明宽度超 ≠ 看得见越界。
     */
    fun overflow(text: String, overflowPx: Float) {
        if (!BuildConfig.DEBUG) return
        overflowLines++
        if (firstOverflow == null) {
            firstOverflow = "墨迹越界 ${overflowPx.toInt()}px text=${text.take(40)}"
        }
    }

    fun compare(
        zh: ZhLayout,
        words: List<String>,
        widths: List<Float>,
        paint: TextPaint,
        text: String,
    ) {
        if (!BuildConfig.DEBUG) return
        paragraphs++
        val boxes = try {
            LineBreaker(PaintLineMetrics(paint, words, widths), zh.width.toFloat())
                .breakParagraph(0, words.size)
        } catch (e: Exception) {
            /* 断行器自身异常在 DEBUG 里必须显形（A5 之前它是唯一会跑到的验证路径） */
            AppLog.putDebug("A3 断行异常: ${e.message} text=${text.take(60)}")
            diffParagraphs++
            return
        }
        var mismatch: String? = null
        if (boxes.size != zh.lineCount) {
            mismatch = "行数 a3=${boxes.size} zh=${zh.lineCount}"
        } else {
            for (i in boxes.indices) {
                if (zh.getLineStart(i) != boxes[i].charStart) {
                    mismatch = "行$i 起 a3=${boxes[i].charStart} zh=${zh.getLineStart(i)}"
                    break
                }
            }
        }
        if (mismatch != null) {
            diffParagraphs++
            if (firstSample == null) {
                firstSample = "$mismatch clusters=${words.size} text=${text.take(40)}"
            }
        }
    }

    /** 章节排版结束调用一次；无差异时不打错误日志，但**心跳永远打一条** */
    fun report(mode: String) {
        if (!BuildConfig.DEBUG) return
        val compPx = if (beatCompressed > 0) (beatCompressPx / beatCompressed).toInt() else 0
        AppLog.putDebug(
            "排版[$mode] ${beatParagraphs}段 ${beatLines}行 " +
                "压缩${beatCompressed}行(${compPx}px/行) " +
                "行首违规$pBadStart 超宽$overflowLines 对账差异$diffParagraphs"
        )
        if (diffParagraphs > 0) {
            AppLog.putDebug(
                "A3 断行差异 $diffParagraphs/$paragraphs 段 | 首例: $firstSample"
            )
        }
        if (overflowLines > 0) {
            AppLog.putDebug("A5 行超宽 $overflowLines 行 | 首例: $firstOverflow")
        }
    }

    /** 行首是禁首标点的行数（精排核心验收项，应为 0） */
    private var pBadStart = 0
}
