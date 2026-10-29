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

    /**
     * 行尾「墨迹贴齐」收进量（精排专用）：末簇右侧空白**整份**压掉，
     * 使标点墨迹正好落在版心右缘（行末标点半角化）。
     *
     * 与 [tailReclaim] 的差别只有一条：不留 [PunctMetrics] 那个 0.0785em 保险余量、
     * 上限也从 0.25em 提到 0.5em。为什么行尾可以更狠 —— 行尾右侧没有下一个字，
     * 贴着的是版心边界（即"标点该在的位置"），不是邻字。
     *
     * 🔴 少压这一份空白 = 行尾标点墨迹比版心右缘短 0.45em：「右缘参差、句号后有空隙」
     * （真机 S1）。压满之后 收进量 = 空白量 ⇒ 墨迹右缘 == 版心右缘，**不出血**（无裁剪风险）。
     *
     * 默认回落到 [tailReclaim]：单测桩不实现时语义与旧行为一致（不会突然变成"零压缩"），
     * 生产实现见 [PaintLineMetrics]（整份空白）。
     */
    fun tailFlush(cluster: Int): Float = tailReclaim(cluster)

    /** 相邻两簇之间的空白（折叠用）；非相邻返回 0 */
    fun gapBetween(left: Int, right: Int): Float

    fun isPostPanc(cluster: Int): Boolean

    fun isPrePanc(cluster: Int): Boolean

    /**
     * 簇是否属于「不可从中间拆开的词」（拉丁字母 / 半角数字）。
     *
     * 用途只有一条：断行时**词中不许断**（与 `StaticLayout` 的词边界一致）。
     * 缺了它，`pneumonoultramicroscopicsilicovolcanoconiosis` 会被按字母切开
     * （真机 S7：`pne` 留在上一行末，系统断行则整词下移）。
     *
     * 默认 false = 不做词边界保护（单测桩不必实现；生产实现见 [PaintLineMetrics]）。
     */
    fun isWordChar(cluster: Int): Boolean = false

    /** 该簇首字符在段落文本中的偏移 */
    fun charStart(cluster: Int): Int

    /** 该簇末字符后一位的偏移（exclusive） */
    fun charEnd(cluster: Int): Int
}
