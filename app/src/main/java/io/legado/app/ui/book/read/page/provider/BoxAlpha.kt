package io.legado.app.ui.book.read.page.provider

/**
 * 盒子底色/边框的**最终不透明度**（P4-17）。
 *
 * ## 为什么需要它
 *
 * `Paint.setAlpha()` 是**赋值**语义 —— 它把颜色自带的 alpha 整个换掉，而不是相乘。
 * P4-17 之前的写法是
 *
 * ```kotlin
 * paint.color = box.backgroundColor!!       // 自带 alpha = 145
 * paint.alpha = (box.opacity * 255).toInt() // ⇒ 145 被抹成 255
 * ```
 *
 * 于是**所有半透明底色都被画成不透明**。最典型的是《诡秘之主》制作说明页：
 *
 * ```css
 * .box { background-color: rgba(92,92,73,0.57); border: 2px solid #20F2f0; border-radius: 10px }
 * ```
 *
 * 叠在 `body.box-bg` 的白底上，正确观感是**浅暖灰**（163,163,154）；实际画成
 * 不透明的深橄榄（92,92,73）—— 用户的反馈就是「制作说明的背景色没有生效」。
 * 同理还有《道诡异仙》`div.zzsm` 的 `rgba(247,250,249,0.8)`（本该几乎看不出色差）。
 *
 * ## 口径
 *
 * 最终 alpha = `颜色 alpha × opacity`。CSS 的 `opacity` 作用于**整个元素**
 * （含背景与子元素），这里只近似成「背景/边框的 alpha 再乘一次」——
 * 与 [io.legado.app.model.localBook.epubcss.EpubBox] 里「`opacity` 不做真图层混合、
 * 只折进颜色 alpha」的既有取舍一致。
 */
object BoxAlpha {

    /**
     * 颜色 [color] 在整体不透明度 [opacity] 下的最终 alpha（0..255）。
     *
     * 纯位运算，不碰 `android.graphics.Color`：那个类在 JVM 单测里是空壳。
     */
    fun of(color: Int, opacity: Float): Int {
        val base = (color ushr 24) and 0xFF
        return combine(base, opacity)
    }

    /**
     * 没有自身 alpha 的绘制对象（`BitmapShader`）该用的 alpha —— 只按 [opacity] 算。
     */
    fun ofOpaque(opacity: Float): Int = combine(0xFF, opacity)

    private fun combine(alpha: Int, opacity: Float): Int {
        val factor = opacity.coerceIn(0f, 1f)
        return (alpha * factor + 0.5f).toInt().coerceIn(0, 255)
    }
}
