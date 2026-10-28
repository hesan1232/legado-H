package io.legado.app.ui.book.read.page.provider

/**
 * 断行器的度量视图 —— **纯 Kotlin，零 android 依赖**（A3）。
 *
 * 为什么要这层接口：断行算法是纯数学（宽度累加 + 标点分类 + 压缩预算），而它唯一需要的
 * 输入是"这个簇有多宽 / 右边还有多少空白 / 是不是标点"。把这四个问题抽成接口之后：
 * 1. 断行器可以跑在 JVM 单测里（`app/src/test`）—— 模糊测试 1000 次随机中文 + 随机行宽
 *    是 A3 的验收条件，真机跑不出来（`Paint` 是 android.jar 的桩，JVM 上 `measureText`
 *    直接抛 RuntimeException）；
 * 2. 生产实现 [PaintLineMetrics] 只是薄适配（转发给 [PunctMetrics] 与 [PunctSets]），
 *    不含任何算法 → 单测覆盖的就是线上跑的那份逻辑。
 *
 * 🔴 簇（cluster）语义的唯一真值仍是 [measureTextSplit]：`clusterCount` 必须等于
 * `words.size`，`charStart/charEnd` 必须是切分结果的前缀和 —— 选择、搜索高亮、
 * `chapterPosition` 累积全靠"一簇 = 一个 TextColumn = 一段连续字符"这个对应关系。
 */
internal interface LineMetrics {

    /** 簇数（== `measureTextSplit` 返回的 words.size） */
    val clusterCount: Int

    /** 全角字宽（em）：所有上限（0.25em 收进 / 0.5em 折叠 / 0.5em 悬挂）的基准单位 */
    val em: Float

    /** 簇的自然 advance（未压缩） */
    fun advance(cluster: Int): Float

    /** 行尾右侧空白可压量（0 = 不可压）；实现须自己判"是不是禁首标点" */
    fun tailReclaim(cluster: Int): Float

    /** 相邻两簇之间的空白（折叠用）；非相邻返回 0 */
    fun gapBetween(left: Int, right: Int): Float

    fun isPostPanc(cluster: Int): Boolean

    fun isPrePanc(cluster: Int): Boolean

    /** 该簇首字符在段落文本中的偏移 */
    fun charStart(cluster: Int): Int

    /** 该簇末字符后一位的偏移（exclusive） */
    fun charEnd(cluster: Int): Int
}
