package io.legado.app.ui.book.read.page.provider

/**
 * 标点分类表（禁首 / 禁尾）—— **断行、压缩、绘制三层共用的唯一真值来源**。
 *
 * A3：从 `ZhLayout` 的 companion 提出来。原来只有断行器在用，新断行器（[LineBreaker]）
 * 与绘制层适配器（[PaintLineMetrics]）都要用，留在 Layout 子类里就成了"新代码反过来
 * 依赖将被淘汰的类"。表内容**逐字照搬上游，一个没改**。
 *
 * 🔴 A4 会按 W3C CLREQ 换全表（~35 闭 + 15 开，`Set<Int>` 码点，补 `…` 等），
 * 届时**只改本文件**即可同时影响断行 / 压缩 / 悬挂三处。
 * 🔴 当前 `…`（U+2026）、`—` 不在表内 —— 上游就没有，属已知缺口（A4 补），
 * 别在别处偷偷加，否则断行与压缩判定会分叉。
 */
internal object PunctSets {

    /** 禁行首（后置标点）：不许出现在行首 ⇒ 只能在行尾收进 / 悬挂 */
    private val post = hashSetOf(
        "，", "。", "：", "？", "！", "、", "”", "’", "）", "》", "}",
        "】", ")", ">", "]", "}", ",", ".", "?", "!", ":", "」", "；", ";"
    )

    /** 禁行尾（前置标点）：不许出现在行尾 ⇒ 断行时连同它一起下移 */
    private val pre = hashSetOf("“", "（", "《", "【", "‘", "(", "<", "[", "{", "「")

    fun isPost(cluster: String): Boolean = cluster in post

    fun isPre(cluster: String): Boolean = cluster in pre

    /** 只读视图，供单测/探针统计覆盖度（A4 换表后用它核对条数） */
    val postClusters: Set<String> get() = post

    val preClusters: Set<String> get() = pre
}
