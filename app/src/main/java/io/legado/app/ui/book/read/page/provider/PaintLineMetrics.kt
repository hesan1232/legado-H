package io.legado.app.ui.book.read.page.provider

import android.text.TextPaint

/**
 * [LineMetrics] 的生产实现（A3）—— 薄适配，零算法。
 *
 * 全部度量转发给 A2 的 [PunctMetrics]（带 `(typeface, textSize, fakeBold, fontFeatureSettings)` 缓存），
 * 标点分类转发给 [PunctSets]。这样单测里跑的是"同一份压缩/断行逻辑 + 假度量"，
 * 线上跑的是"同一份逻辑 + 真度量"，不存在两套数学。
 *
 * 🔴 `words` 必须是 [measureTextSplit] 的输出（`words.size == widths.size`）。
 * 别拿按码点切的字符串进来 —— 簇语义分叉会让选择/搜索/`chapterPosition` 全部静默错位。
 *
 * 每个段落构造一个实例即可（内部只分配一个 `IntArray(size+1)` 的前缀和）。
 */
internal class PaintLineMetrics(
    private val paint: TextPaint,
    private val words: List<String>,
    private val widths: List<Float>,
) : LineMetrics {

    init {
        require(words.size == widths.size) {
            "簇数与宽度数不一致: words=${words.size} widths=${widths.size}（必须先过 measureTextSplit）"
        }
    }

    override val clusterCount: Int get() = words.size

    override val em: Float get() = paint.textSize

    /** 簇首字符偏移的前缀和，`charStarts[size]` = 段落总长 */
    private val charStarts: IntArray = IntArray(words.size + 1).also { arr ->
        var acc = 0
        for (i in words.indices) {
            arr[i] = acc
            acc += words[i].length
        }
        arr[words.size] = acc
    }

    override fun advance(cluster: Int): Float = widths[cluster]

    override fun tailReclaim(cluster: Int): Float =
        PunctMetrics.tailReclaim(paint, words[cluster], widths[cluster])

    override fun gapBetween(left: Int, right: Int): Float {
        if (right != left + 1) return 0f
        return PunctMetrics.gapBetween(paint, words[left], widths[left], words[right])
    }

    override fun isPostPanc(cluster: Int): Boolean = PunctSets.isPost(words[cluster])

    override fun isPrePanc(cluster: Int): Boolean = PunctSets.isPre(words[cluster])

    override fun charStart(cluster: Int): Int = charStarts[cluster]

    override fun charEnd(cluster: Int): Int = charStarts[cluster + 1]

    /** 段落总字符数（= `charEnd(clusterCount - 1)`） */
    val textLength: Int get() = charStarts[words.size]
}
