package io.legado.app.help.book

import io.legado.app.data.entities.ReplaceRule
import io.legado.app.model.localBook.epubcss.EpubParagraph
import io.legado.app.model.localBook.epubcss.StructuredChapter

data class BookContent(
    val sameTitleRemoved: Boolean,
    val textList: List<String>,
    //起效的替换规则
    val effectiveReplaceRules: List<ReplaceRule>?,
    /**
     * 结构化段落（P2-3）。
     *
     * null = 本书/本章没有结构化数据，排版走原来的「压平文本 + 全角缩进」路径。
     * 🔴 这条通道**不替代** [textList]：[textList] 仍是搜索/朗读/导出/WebDAV 的唯一来源，
     * 结构化只服务阅读排版。两者并存是刻意的 —— 任何一方出错都能单独降级。
     *
     * P4-7c：类型从 `List<EpubParagraph>` 换成 [StructuredChapter] —— 页面背景是
     * **整章一层**的（`<body>` 的背景图），挂在段落上会在「整页只有一张底图」的
     * 空章上丢失。[StructuredChapter] 实现了 `List`，按列表用的地方不用改。
     */
    val structured: StructuredChapter? = null
) {

    override fun toString(): String {
        return textList.joinToString("\n")
    }

}
