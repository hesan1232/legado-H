package io.legado.app.utils

import android.os.Build
import android.text.TextPaint
import io.legado.app.ui.book.read.page.provider.ChapterProvider.reviewChar

val TextPaint.textHeight: Float
    get() = fontMetrics.run { descent - ascent + leading }

/**
 * letterSpacing 的像素值。
 *
 * P0-1 统一换算入口：测量（getTextWidthsCompat / ZhLayout.getDesiredWidth）与
 * 绘制（canvas.drawText 隐式插入）共用这一份换算，不允许再各写一遍
 * `letterSpacing * textSize`（此前 ZhLayout 里有一份重复实现）。
 */
val TextPaint.letterSpacingPx: Float
    get() = letterSpacing * textSize

/**
 * 获取文本中每个字符的宽度
 *
 * 调用 getTextWidths 获取每个字符宽度
 * Android 15 适配：考虑 letterSpacing 属性对首尾字符宽度的影响，
 * 对第一个和最后一个非零宽度字符增加半个字符间距的补偿
 *
 * P0-1（2026-10-28）：drawText 在所有 API 上都会在字符间插入 letterSpacing，
 * 但此前只有 SDK>=35 做首尾补偿，API<35 测量不含间距 → 行宽被系统性低估
 * n × spacing（两端对齐 residualWidth 高估 → extraLetterSpacing 加过头 →
 * 行真溢出 → exceed() 全行等缩）。现补齐 API<35 的相同首尾补偿，
 * 使测量与绘制一致。35+ 路径保持原有行为不变。
 *
 * @param text 要测量的文本
 * @param widths 存储每个字符宽度的数组，长度与文本长度一致
 */
fun TextPaint.getTextWidthsCompat(text: String, widths: FloatArray, reviewCharWidth: Float) {
    getTextWidths(text, widths)
    val lastReview = text.lastOrNull() == reviewChar
    val letterSpacingHalf = letterSpacingPx * 0.5f
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
        for (i in widths.indices) {
            if (widths[i] > 0) {
                widths[i] += letterSpacingHalf
                break
            }
        }
        if (lastReview) {
            widths[text.lastIndex] += letterSpacingPx
            return
        }
        for (i in text.lastIndex downTo 0) {
            if (widths[i] > 0) {
                widths[i] += letterSpacingHalf
                break
            }
        }
    } else {
        // P0-1: 与 35+ 相同的首尾补偿（此前此分支不补）
        for (i in widths.indices) {
            if (widths[i] > 0) {
                widths[i] += letterSpacingHalf
                break
            }
        }
        if (lastReview) {
            widths[text.lastIndex] = reviewCharWidth
            return
        }
        for (i in text.lastIndex downTo 0) {
            if (widths[i] > 0) {
                widths[i] += letterSpacingHalf
                break
            }
        }
    }
}
