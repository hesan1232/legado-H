package io.legado.app.ui.book.read.page.provider

import android.graphics.Rect
import android.graphics.Typeface
import android.text.TextPaint
import java.util.concurrent.ConcurrentHashMap

/**
 * 标点墨迹度量（glyph bearing）—— 「压缩/悬挂能压多少」的唯一真值来源（A2）。
 *
 * 背景：`ZhLayout` 原来那两个 `getPostPancOffset` / `getPrePancOffset`（上游死代码）
 * 语义没写清、前缀那个还会返回负值（宽度里的负数无意义），且每次调用都走
 * `getTextBounds` 这个 JNI —— 一章排版会对同一批标点调用上百次。
 *
 * 两条判据：
 * 1. 🔴 `getTextBounds` 量的是**字形墨迹框**，与 `paint.letterSpacing` 无关
 *    （P0-1 修的"测量不含、绘制含"不会污染压缩量）——所以压缩量计算层与度量修复解耦。
 * 2. 全角标点的墨迹并不居中（`。` 在左下、`「` 在右上），压缩量必须按墨迹算，
 *    不能按"advance × 0.5"拍——拍出来的量会让标点贴到邻字上。
 *
 * 压缩量语义（Reeden §4.2，与多看同构）：
 * - 行尾 `PUNCT_CLOSE`（，。、；：？！》」等）：右侧半边空白可压，上限 0.25em
 * - 行首 `PUNCT_OPEN`（（《「“等）：左侧半边空白可压，上限 0.25em
 * - 悬挂出血上限 0.5em（A6/P1-5 双页 clamp 用，本层只提供量）
 *
 * 🔴 缓存键 =（typeface, textSize, fakeBold）：换字体/字号/加粗必须换键，
 * 否则量到的是上一套字形的墨迹（参考上游 TextMeasure 的 setPaint/invalidate 意识）。
 */
internal object PunctMetrics {

    /** 行尾/行首收进上限：Reeden §4.2「行末 PUNCT_CLOSE 右侧半边空白压掉 0.25em」 */
    private const val SIDE_MAX_EM = 0.25f

    /** 悬挂出血上限（A6/P1-5 消费） */
    const val HANG_MAX_EM = 0.5f

    /**
     * 保险余量：宁可少压 0.0785em，也不要把墨迹压到贴死邻字。
     * 沿用上游 `ZhLayout.gap = cnCharWidth / 12.75` 的经验值（A0 截图可再校准）。
     */
    private const val GAP_EM = 0.0785f

    /** 字形墨迹相对原点的左右边界（advance 无关，故可跨 textSize 复用同一字符的记录） */
    private class Ink(val left: Float, val right: Float)

    private data class Key(
        val typeface: Typeface?,
        val textSize: Float,
        val fakeBold: Boolean,
        val fontFeatureSettings: String?,
    )

    private val cache = ConcurrentHashMap<Key, ConcurrentHashMap<String, Ink>>()

    private fun inkOf(paint: TextPaint, cluster: String): Ink {
        val key = Key(
            paint.typeface,
            paint.textSize,
            paint.isFakeBoldText,
            paint.fontFeatureSettings
        )
        val byCluster = cache.getOrPut(key) { ConcurrentHashMap() }
        return byCluster.getOrPut(cluster) {
            val rect = Rect()
            paint.getTextBounds(cluster, 0, cluster.length, rect)
            Ink(rect.left.toFloat(), rect.right.toFloat())
        }
    }

    /**
     * 行尾收进量（0 表示不可压）。
     * @param advance 该簇在行内的实际 advance（半角标点不能按全角 em 算空白）
     */
    fun tailReclaim(paint: TextPaint, cluster: String, advance: Float): Float {
        val em = paint.textSize
        if (em <= 0f || advance <= 0f) return 0f
        val whitespace = advance - inkOf(paint, cluster).right
        return (whitespace - GAP_EM * em).coerceIn(0f, SIDE_MAX_EM * em)
    }

    /**
     * 簇的墨迹右界（相对该列起点，**不含** [tailReclaim] 那个 GAP 保险余量）。
     *
     * 用途单一：行宽 tripwire 判「视觉上是否真的越出版心」。声明宽度（各簇 advance 之和）
     * 与墨迹是两回事 —— `，` `？` 这类标点 advance 是整字宽，墨迹只占左侧约 0.55em，
     * 行尾硬塞时声明宽度会超出版心，墨迹却仍在版心内 ⇒ 按声明宽度判会持续误报。
     *
     * 与 [tailReclaim] 的区别：那个要「能压多少」（必须保守，留 GAP），这个要「墨迹到哪」
     * （必须精确，不留 GAP）—— 两者方向相反，不能复用同一个返回值。
     */
    fun inkRight(paint: TextPaint, cluster: String): Float = inkOf(paint, cluster).right

    /** 行首收进量（A4 禁则全表接线时消费；A2 只落度量） */
    fun headReclaim(paint: TextPaint, cluster: String, advance: Float): Float {
        val em = paint.textSize
        if (em <= 0f || advance <= 0f) return 0f
        val whitespace = inkOf(paint, cluster).left
        return (whitespace - GAP_EM * em).coerceIn(0f, SIDE_MAX_EM * em)
    }

    /** 可悬挂量（最多 0.5em 出血；A6 双页 clamp 用） */
    fun tailHang(paint: TextPaint, cluster: String, advance: Float): Float {
        val em = paint.textSize
        if (em <= 0f) return 0f
        val whitespace = advance - inkOf(paint, cluster).right
        return whitespace.coerceIn(0f, HANG_MAX_EM * em)
    }

    /**
     * 两个相邻标点之间的空白量 = 左字的右侧空白 + 右字的左侧空白。
     * 全角标点之间通常是整整 1em（各占半边），折叠规则折掉它的一半。
     */
    fun gapBetween(
        paint: TextPaint,
        leftCluster: String,
        leftAdvance: Float,
        rightCluster: String
    ): Float {
        val tail = leftAdvance - inkOf(paint, leftCluster).right
        val head = inkOf(paint, rightCluster).left
        return (tail + head).coerceAtLeast(0f)
    }
}
