package io.legado.app.ui.book.read.page.provider

/**
 * 夜间模式的**纯数学反色**（P4-21）。
 *
 * ## 为什么是反色而不是「用主题色」
 *
 * 「制作说明」这类卡片页只写了一套白天配色：
 *
 * ```css
 * .box-bg    { background: #fff }
 * .box       { background: rgba(92,92,73,.57); border: 2px solid #20F2f0 }
 * .box-title { color: #C1B0CC }
 * .box-txt   { color: #92EBA8 }
 * .box-line  { border-color: #A2906A }
 * ```
 *
 * 多看夜间并没有「换一套主题色」，它把**每个颜色按通道取反**（`255 - 原值`），
 * alpha 原样保留。实测结果（用户 2026-11-01 提供）：
 *
 * | 位置 | 白天 | 夜间 |
 * |---|---|---|
 * | `.box-bg` 背景 | `#FFFFFF` | `#000000` |
 * | `.box` 边框 | `#20F2f0` | `#DF0D0F` |
 * | `.box` 背景 | `rgba(92,92,73,.57)` | `rgba(163,163,182,.57)` |
 * | `.box-title` | `#C1B0CC` | `#3E4F33` |
 * | `.box-txt` | `#92EBA8` | `#6D1457` |
 * | `.box-line` | `#A2906A` | `#5D6F95` |
 * | `.box-note` | `#E2DA9A` | `#1D2565` |
 *
 * 所以这一层只做一件事：**书里写死的颜色进夜间就取反**。
 * 书里没写颜色（跟随阅读主题）的场合根本不经过这里 —— 主题本来就分白天/夜间两套
 * （[io.legado.app.help.config.ReadBookConfig.textColor]），不需要反色。
 *
 * ## 边界
 *
 * - **alpha 不变**：`rgba(92,92,73,.57)` 反成 `rgba(163,163,182,.57)`，
 *   半透明卡片在夜间仍是半透明（反成实心会盖掉页面背景）。
 * - **图片不反色**：照片/插图取反之后是负片，肉眼不能看。多看同样只反 CSS 颜色。
 * - **纯位运算**，不碰 `android.graphics.Color`（JVM 单测里是空壳）。
 */
object EpubNightTint {

    /**
     * 夜间把 [color] 反色；白天原样返回。
     *
     * @param night 是否夜间（调用方传 `AppConfig.isNightTheme`）
     */
    fun apply(color: Int, night: Boolean): Int = if (night) invert(color) else color

    /** 每通道 `255 - 原值`，alpha 原样保留。 */
    fun invert(color: Int): Int {
        val a = color and 0xFF000000.toInt()
        val r = 255 - (color ushr 16 and 0xFF)
        val g = 255 - (color ushr 8 and 0xFF)
        val b = 255 - (color and 0xFF)
        return a or (r shl 16) or (g shl 8) or b
    }
}
