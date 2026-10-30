package io.legado.app.help.book

import io.legado.app.data.entities.ReplaceRule
import io.legado.app.model.localBook.epubcss.EpubParagraph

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
     */
    val structured: List<EpubParagraph>? = null
) {

    override fun toString(): String {
        return textList.joinToString("\n")
    }

}
