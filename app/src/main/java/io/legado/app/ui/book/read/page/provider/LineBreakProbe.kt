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

    fun reset() {
        if (!BuildConfig.DEBUG) return
        paragraphs = 0
        diffParagraphs = 0
        firstSample = null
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

    /** 章节排版结束调用一次；无差异时不打日志 */
    fun report() {
        if (!BuildConfig.DEBUG) return
        if (diffParagraphs > 0) {
            AppLog.putDebug(
                "A3 断行差异 $diffParagraphs/$paragraphs 段 | 首例: $firstSample"
            )
        }
    }
}
