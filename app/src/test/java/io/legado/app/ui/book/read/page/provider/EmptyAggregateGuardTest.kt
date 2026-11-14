package io.legado.app.ui.book.read.page.provider

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * P4-45 源码守卫：排版层禁止对「可能为空的集合」用 `maxOf` / `minOf`。
 *
 * 🔴 这条守卫对应的真机 bug（《道诡异仙》制作说明页「下面显示不全」）：
 *
 * ```kotlin
 * val paraScale = runs.maxOf { it.sizeScale }.coerceAtLeast(1f)
 * ```
 *
 * `runs` 是**行内样式**列表，绝大多数段落是空的（书里只有写了
 * `color`/`font-size`/`<b>`/`<i>` 之类才产生 run）。Kotlin 的
 * `Iterable.maxOf` 对空集合**直接抛 NoSuchElementException**，而这一段又在
 * `setTypeStyledText` 的「块原子性」分支里（盒子可见 + 本段不止一行 + 本页已排内容），
 * 异常被上一层的逐段兜底吃掉 ⇒ **整段静默消失**：卡片没有下边框、没有下圆角，
 * 后面的「版权声明 / 注」全都不见了，一页排完下面一片空白。
 *
 * 症状看起来像绘制/裁剪问题（少一块），实际是排版期少了几段 —— 极易带偏。
 * 用 `maxOfOrNull { … } ?: default` 才是幂等的写法。
 *
 * 为什么是源码守卫而不是行为测试：这条分支要跑真实 `StaticLayout`/`Paint`
 * （AOSP 实现），纯 JVM 单测到不了；而这类「对空集合聚合」的重犯成本极高、
 * 触发条件又隐蔽（三条同时成立才炸），用一条文本断言守住最划算。
 */
class EmptyAggregateGuardTest {

    private fun layoutSource(): File {
        var dir = File(System.getProperty("user.dir")!!)
        repeat(4) {
            val f = File(dir, "app/src/main/java/io/legado/app/ui/book/read/page/provider/TextChapterLayout.kt")
            if (f.exists()) return f
            val g = File(dir, "src/main/java/io/legado/app/ui/book/read/page/provider/TextChapterLayout.kt")
            if (g.exists()) return g
            dir = dir.parentFile ?: return@repeat
        }
        error("找不到 TextChapterLayout.kt，cwd=${System.getProperty("user.dir")}")
    }

    @Test
    fun noAggregateOnMaybeEmptyCollection() {
        val hits = ArrayList<String>()
        layoutSource().readLines().forEachIndexed { i, raw ->
            val line = raw.substringBefore("//")
            /* 只抓「集合 + lambda」形态：`.maxOf {` / `.minOf {`。
             * 双参 `maxOf(a, b)` 是 Kotlin 的 Comparable 版本，不受影响。 */
            if (line.contains(".maxOf {") || line.contains(".minOf {")) {
                hits.add("${i + 1}: ${raw.trim()}")
            }
        }
        assertTrue(
            "排版层出现对集合的 maxOf/minOf（空集合会抛 NoSuchElementException，" +
                "异常被逐段兜底吃掉 ⇒ 整段静默消失，卡片开口）：\n" +
                hits.joinToString("\n") +
                "\n请改用 maxOfOrNull { … } ?: 默认值。",
            hits.isEmpty()
        )
    }
}
