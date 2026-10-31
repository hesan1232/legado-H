package io.legado.app.ui.book.toc

import io.legado.app.data.entities.BookChapter

/**
 * 目录折叠过滤（P4-14）。
 *
 * ## 为什么是「过滤」而不是「树」
 *
 * 目录本体必须是按阅读顺序排的**扁平**列表（正文要顺序翻页），层级只记在
 * `BookChapter.variable[tocLevel]` 上。所以折叠这件事只能表达成
 * 「从显示列表里过滤掉某个父节点之后、层级更深的连续项」。
 *
 * ## 🔴 「不在任何折叠子树里」不能用 -1 当哨兵
 *
 * [BookChapter.tocLevelOf] **缺键也返回 0**（0 = 顶层）。写成
 * `var skipDeeperThan = -1` 时 `0 > -1` 恒真 ⇒ 第一项就被跳过，而跳过分支
 * 又不更新哨兵 ⇒ 后面每一项都逃不掉 ⇒ **整份目录被过滤光**。
 * 真机表现就是「点一下折叠，目录全白了」。用 `null` 表示「没有限制」。
 */
object TocCollapse {

    /**
     * @param collapsed 已折叠节点的 `BookChapter.index` 集合
     * @return 折叠后应当显示的列表（被折叠节点自身仍然保留 —— 它是卷名，是展开的把手）
     */
    fun filter(list: List<BookChapter>, collapsed: Set<Int>): List<BookChapter> {
        if (collapsed.isEmpty() || list.isEmpty()) return list
        val out = ArrayList<BookChapter>(list.size)
        var skipDeeperThan: Int? = null
        for (item in list) {
            val level = BookChapter.tocLevelOf(item)
            val limit = skipDeeperThan
            if (limit != null) {
                if (level > limit) continue
                // 遇到同层或更高层 ⇒ 已经走出上一棵子树
                skipDeeperThan = null
            }
            if (collapsed.contains(item.index)) skipDeeperThan = level
            out.add(item)
        }
        return out
    }

    /**
     * 层级来源统一用 [BookChapter.tocLevelOf]（那里注明了为什么不能走 `getVariable`）。
     */
}
