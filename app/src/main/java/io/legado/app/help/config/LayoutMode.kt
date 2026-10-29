package io.legado.app.help.config

/**
 * 排版引擎三态（A6，方案 A：精排默认开）。
 *
 * 为什么是三态而不是布尔开关（P1-1）：
 * - 上游 `useZhLayout` 默认 false ⇒ 绝大多数用户跑的是 `StaticLayout`（西文断行 + 标点乱断）。
 *   精排如果挂在那个开关后面，永远只有少数人用得到；
 * - 但精排是**页码会变**的改动（G-5），必须给用户留"退回旧引擎"的路：
 *   [ZH] 是上游的中文断行（CPS 硬塞 + 均缩），[STATIC] 是系统断行（西文规则）。
 *
 * 🔴 三个模式共用同一套列/行模型（`TextLine` / `TextColumn`），差别只在断行器：
 * [PRECISE] → [io.legado.app.ui.book.read.page.provider.LineBreaker]，
 * [ZH] → `ZhLayout`，[STATIC] → `android.text.StaticLayout`。
 */
enum class LayoutMode(val value: String) {

    /** 精排（默认）：禁则全表 + 标点压缩 + 中西间距 + 间隙对齐 */
    PRECISE("precise"),

    /** 旧中文断行（`ZhLayout`）：CPS 硬塞 + 溢出均缩 */
    ZH("zh"),

    /** 系统断行（`StaticLayout`） */
    STATIC("static");

    companion object {
        fun of(value: String?): LayoutMode =
            entries.firstOrNull { it.value == value } ?: PRECISE
    }
}
