package io.legado.app.model.localBook.epubcss

/**
 * 一条已分出胜负比较维度的声明值。
 *
 * 来源：移植自 legado-Archive-main `epubcore/style/EpubStyleValue.kt`（21 行），原样。
 *
 * 四段比较 `sourceRank > specificity > ruleOrder > declarationOrder`：
 *
 * | 字段 | 语义 | 取值 |
 * |---|---|---|
 * | `sourceRank` | 来源层 | 继承 -1 / 标签默认 -1 / 样式表 0 / inline 1；`!important` 再 +2 |
 * | `specificity` | 选择器特异度 | 见 [EpubCss.Rule.specificity]，inline 记为 1000 |
 * | `ruleOrder` | 规则在样式表中的先后 | 后者胜 |
 * | `declarationOrder` | 同一规则内声明的先后 | 后者胜 |
 *
 * `!important` 用 +2 而不是独立维度，是为了让「rule !important」压过「inline 非 important」
 * （1 vs 0+2=2），同时「inline !important」（1+2=3）仍压过 rule !important —— 与 CSS 规范一致。
 */
data class EpubStyleValue(
    val value: String,
    val important: Boolean,
    val sourceRank: Int,
    val specificity: Int,
    val ruleOrder: Int,
    val declarationOrder: Int
) {
    fun hasHigherPriorityThan(other: EpubStyleValue): Boolean {
        return compareValuesBy(
            this,
            other,
            EpubStyleValue::sourceRank,
            EpubStyleValue::specificity,
            EpubStyleValue::ruleOrder,
            EpubStyleValue::declarationOrder
        ) > 0
    }
}
