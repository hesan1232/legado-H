package io.legado.app.utils

import io.legado.app.constant.AppPattern
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 正文压平前必须把 `<style>`/`<script>` **整块**删掉（含内容）。
 *
 * 症状：有的书源用 `@html:` 取整段 HTML、或者站点把样式写在正文容器里，
 * 压平后 CSS 会变成正文的一行 —— 读者看到的是
 * `p{text-indent:2em;margin:0}` 这样的乱码段，而不是样式生效。
 *
 * 根因在 `HtmlFormatter.format`：它只剥标签、不剥文本
 * （`notImgHtmlRegex` 只匹配 `<...>`），所以标签里的内容会留下。
 */
class HtmlFlatStripTest {

    private fun strip(html: String) = AppPattern.styleScriptRegex.replace(html, "")

    @Test
    fun styleBlock_withCss_isRemovedWhole() {
        val html = "<p>第一段</p><style>p{text-indent:2em;margin:0}</style><p>第二段</p>"
        val out = strip(html)
        assertFalse("CSS 文本不能留在正文里", out.contains("text-indent"))
        assertTrue(out.contains("第一段"))
        assertTrue(out.contains("第二段"))
    }

    @Test
    fun styleBlock_withNewlinesAndAttributes_isRemoved() {
        // 真实站点常见形态：带 type/media、CSS 多行、夹杂注释
        val html = """
            <div>正文</div>
            <style type="text/css" media="screen">
              /* 站点样式 */
              .content p { text-indent: 2em }
              .content img { width: 100% }
            </style>
            <div>后续</div>
        """.trimIndent()
        val out = strip(html)
        assertFalse(out.contains("text-indent"))
        assertFalse(out.contains("站点样式"))
        assertTrue(out.contains("正文"))
        assertTrue(out.contains("后续"))
    }

    @Test
    fun scriptBlock_isRemovedWhole() {
        val html = "<p>甲</p><script>var a = 1 < 2;</script><p>乙</p>"
        val out = strip(html)
        assertFalse(out.contains("var a"))
        assertTrue(out.contains("甲"))
        assertTrue(out.contains("乙"))
    }

    @Test
    fun uppercaseTags_areMatched() {
        val html = "<P>甲</P><STYLE>p{margin:0}</STYLE><P>乙</P>"
        val out = strip(html)
        assertFalse(out.contains("margin:0"))
        assertTrue(out.contains("甲"))
    }

    @Test
    fun mismatchedPair_doesNotEatBody() {
        // `<style>…</script>` 是畸形串：反向引用保证不会从 <style> 一路删到 </script> 之后，
        // 但同样不该把后面的正文吞掉。这里只要求「不丢正文」。
        val html = "<p>甲</p><style>p{margin:0}</script><p>乙</p>"
        val out = strip(html)
        assertTrue(out.contains("甲"))
        assertTrue(out.contains("乙"))
    }

    @Test
    fun plainParagraphs_areUntouched() {
        val html = "<p>没有任何样式表</p><p>第二段</p>"
        assertEquals(html, strip(html))
    }
}
