package io.legado.app.model.localBook.epubcss

/**
 * 页面级背景（P4-7）。
 *
 * ## 为什么必须有这一层
 *
 * 多看系制书把「这一页长什么样」几乎全部表达在 `<body class="…">` 的背景上：
 *
 * | 写法 | 用途 |
 * |---|---|
 * | `body.zzsm{background-image:url(back2.jpg)}` | 制作说明页的底纹 |
 * | `body.desc{background:url(dao.png) no-repeat bottom right}` | 简介页 |
 * | `body.qmp00{background-image:url(back4.jpg);background-size:cover}` | 卷首插页 |
 * | `body.volume-bg{background-color:#030706}` | 整卷的深色底（配合卷首出血图） |
 *
 * 而 [EpubBox] 只挂在**段落**上 —— `body` 不是段落，它的背景从来没有落笔的地方。
 * 真机上的表现就是「制作说明/简介/卷首一片白，只有几行黑字」。
 *
 * 这一层把 `body` 的计算样式单独取出来，交给绘制层铺满整个内容视图。
 *
 * ## 与盒子层的分工
 *
 * - 页面背景：铺满 `[0,0,w,h]`，**在最底层**，正文与所有盒子都画在它上面；
 * - 盒子背景（[EpubBox]）：段落/容器自己的底色、边框、圆角。
 *
 * 两者可以同时存在（`.zzsm` 就是 body 底图 + div 半透明圆角卡片）。
 *
 * ## 不做什么
 *
 * `background-attachment:fixed` 与 `background-clip` 忽略：阅读器是分页绘制，
 * 每一页本来就等价于 `fixed`（背景相对页面固定，不随内容滚动）。
 */
data class EpubPageBackground(
    /** `background-color`（ARGB）；null = 未指定 */
    val color: Int? = null,
    /** `background-image` 及 repeat/size/position */
    val background: EpubBackground = EpubBackground.None
) {

    val hasImage: Boolean get() = !background.imageHref.isNullOrEmpty()

    /** 有没有可见效果（没有就整层不画，省掉每页一次 drawRect） */
    val isVisible: Boolean get() = color != null || hasImage

    companion object {
        /**
         * 从 `body` 的计算样式提取。
         *
         * 🔴 只认 [EpubComputedStyle] 上已经算好的字段，**不重新解析 CSS** ——
         * `background` 简写在 compute 阶段已经拆成 color/image/repeat/size/position
         * （见 `EpubStyleComputer`），这里再解析一遍必然与盒子层口径不一致。
         */
        fun of(style: EpubComputedStyle): EpubPageBackground? {
            val background = style.background
            val hasImage = !background.imageHref.isNullOrEmpty()
            val result = EpubPageBackground(
                color = style.backgroundColor,
                background = if (hasImage) background else EpubBackground.None
            )
            return if (result.isVisible) result else null
        }
    }
}
