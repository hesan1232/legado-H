package io.legado.app.ui.book.read.page.provider

import kotlin.math.max

/**
 * 两端对齐的"间隙规划"（A5）—— 纯算术，零绘制依赖 ⇒ 可跑 JVM 单测。
 *
 * 三条规则直接来自 Reeden §4.3/§4.4 与 P0-4：
 *
 * 1. **只改列坐标，不插字符**：规划结果只是一串"每个间隙加多少 px"，
 *    由调用方把 `x` 累加上去。字符偏移（`chapterPosition` / 选择 / 搜索 / TTS）一个字都不变。
 * 2. **压缩过的间隙不再拉开**：行内折叠（`compress[i] > 0`）的意义就是"这里要更紧"，
 *    对齐时再均摊回去等于白折（上一版就是这样，折了 0.5em 又被 `d` 加回来）。
 * 3. **拉不动就别硬拉**：单间隙超过 [MAX_STRETCH_EM] 就整行改左对齐（§4.4）。
 *    行尾退字（避尾）会让行短 1~2em，均摊到 15 个间隙上是 0.13em，不会触发；
 *    真触发说明这一行本来就不该两端对齐（例如整行只有一个词）。
 *
 * 🔴 中西文间距（[CjkSpacing]）落在字符 advance 上，不是独立间隙，所以它天然可拉伸：
 * 对齐只会在它两侧的间隙上加量，不会破坏 0.25em 的基准。
 */
internal object Justify {

    /** 单间隙最大拉伸量（em）：Reeden §4.4「每个间隙最多加 0.5em」 */
    const val MAX_STRETCH_EM = 0.5f

    /** 浮点比较容差（px） */
    private const val EPS = 0.01f

    class Plan(
        /** 每个间隙的额外间距（px），长度 = gapCount；左对齐时全 0 */
        val extra: FloatArray,
        /** 是否退化成左对齐（拉不动 / 无可拉伸间隙） */
        val leftAligned: Boolean,
    ) {
        val total: Float get() = extra.sum()
    }

    /**
     * @param gapCount 间隙个数（= 簇数 - 1）
     * @param stretchable 第 i 个间隙是否可拉伸（压缩处传 false）
     * @param residual 需要分配的总余量（px，`行宽 - 自然宽 + 压缩量`）
     * @param em 全角字宽
     */
    fun plan(
        gapCount: Int,
        stretchable: (Int) -> Boolean,
        residual: Float,
        em: Float,
    ): Plan {
        if (gapCount <= 0) return Plan(FloatArray(0), leftAligned = true)
        var count = 0
        for (i in 0 until gapCount) if (stretchable(i)) count++
        if (count == 0 || residual <= EPS) return Plan(FloatArray(gapCount), leftAligned = true)
        val per = residual / count
        val cap = max(MAX_STRETCH_EM * em, EPS)
        if (per > cap) {
            /* 间隙太少（例如整行 2~3 个簇）⇒ 硬拉会把字扯散，按 §4.4 退回左对齐 */
            return Plan(FloatArray(gapCount), leftAligned = true)
        }
        val extra = FloatArray(gapCount)
        for (i in 0 until gapCount) if (stretchable(i)) extra[i] = per
        return Plan(extra, leftAligned = false)
    }
}
