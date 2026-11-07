package io.legado.app.model.localBook.epubcss

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * P2-1 验收：EPUB 内部路径解析。这批用例直接抄自真实书的结构
 * （`OEBPS/Text/ch1.xhtml` 引用 `../Images/a.jpg`、`../Styles/style.css`）。
 */
class EpubPathTest {

    @Test
    fun normalize_collapsesDotSegments() {
        assertEquals("OEBPS/Images/a.jpg", EpubPath.normalize("OEBPS/Text/../Images/a.jpg"))
    }

    @Test
    fun normalize_dropsLeadingDotSlash() {
        assertEquals("OEBPS/Text/ch1.xhtml", EpubPath.normalize("./OEBPS/./Text/ch1.xhtml"))
    }

    @Test
    fun normalize_backslashToSlash() {
        assertEquals("OEBPS/a.xhtml", EpubPath.normalize("OEBPS\\a.xhtml"))
    }

    @Test
    fun normalize_stripsFragment() {
        assertEquals("OEBPS/Text/ch1.xhtml", EpubPath.normalize("OEBPS/Text/ch1.xhtml#note1"))
    }

    @Test
    fun normalize_doesNotEscapeRoot() {
        // 坏书里偶有 ../../a，不能抛异常也不能留下前导 ../
        assertEquals("a.xhtml", EpubPath.normalize("../../a.xhtml"))
    }

    @Test
    fun resolve_relativeParent() {
        assertEquals(
            "OEBPS/Images/a.jpg",
            EpubPath.resolve("OEBPS/Text/ch1.xhtml", "../Images/a.jpg")
        )
    }

    @Test
    fun resolve_siblingSameDir() {
        assertEquals(
            "OEBPS/Text/ch2.xhtml",
            EpubPath.resolve("OEBPS/Text/ch1.xhtml", "ch2.xhtml")
        )
    }

    @Test
    fun resolve_fragmentOnlyPointsToBaseItself() {
        // <a href="#note1">：路径不变，只带锚点
        assertEquals(
            "OEBPS/Text/ch1.xhtml#note1",
            EpubPath.resolve("OEBPS/Text/ch1.xhtml", "#note1")
        )
    }

    @Test
    fun resolve_keepsFragmentOfTarget() {
        assertEquals(
            "OEBPS/Text/ch2.xhtml#p3",
            EpubPath.resolve("OEBPS/Text/ch1.xhtml", "ch2.xhtml#p3")
        )
    }

    @Test
    fun resolve_rootLevelBase() {
        // base 在 zip 根（无目录）时不能拼出 "/ch2.xhtml"
        assertEquals("ch2.xhtml", EpubPath.resolve("ch1.xhtml", "ch2.xhtml"))
    }

    @Test
    fun resolve_decodesPercentEscapes() {
        assertEquals(
            "OEBPS/Images/a b.jpg",
            EpubPath.resolve("OEBPS/Text/ch1.xhtml", "../Images/a%20b.jpg")
        )
    }

    @Test
    fun fragment_extract() {
        assertEquals("note1", EpubPath.fragment("a.xhtml#note1"))
        assertNull(EpubPath.fragment("a.xhtml"))
        assertNull(EpubPath.fragment("#"))
        assertNull(EpubPath.fragment(null))
    }

    @Test
    fun stripFragment_removesAnchor() {
        assertEquals("a.xhtml", EpubPath.stripFragment("a.xhtml#n"))
        assertEquals("a.xhtml", EpubPath.stripFragment("a.xhtml"))
    }

    // ---- P4-31c：幂等解析（getBody 已绝对化的 <img src> 不能被二次拼前缀） ----

    @Test
    fun resolveIfRelative_parsesGenuineRelativeHref() {
        /* SVG 封面的 xlink:href：getBody 只改 img[src]，这个属性仍是相对形态。 */
        assertEquals(
            "OEBPS/Images/cover.jpg",
            EpubPath.resolveIfRelative("OEBPS/Text/cover.xhtml", "../Images/cover.jpg")
        )
    }

    @Test
    fun resolveIfRelative_keepsAlreadyAbsoluteHrefVerbatim() {
        /* 🔴 真机回归判据：正文插图经 getBody 的 URI.resolve 后已是绝对路径，
         * 无条件再 resolve 会拼出 `OEBPS/Text/OEBPS/Images/...` 双前缀 → 感叹号。 */
        val base = "OEBPS/Text/chapter1_0.xhtml"
        val absolute = "OEBPS/Images/volume-pic.jpg"
        assertEquals(absolute, EpubPath.resolveIfRelative(base, absolute))
        assertEquals("OEBPS/Images/note.png", EpubPath.resolveIfRelative(base, "OEBPS/Images/note.png"))
    }

    @Test
    fun resolveIfRelative_isIdempotentAcrossTheWholeChain() {
        /* 模拟真实链路：getBody 先绝对化一次，builder 再过一次 resolveIfRelative。 */
        val base = "OEBPS/Text/ch1.xhtml"
        val fromGetBody = EpubPath.resolve(base, "../Images/volume-pic.jpg")
        assertEquals("OEBPS/Images/volume-pic.jpg", fromGetBody)
        assertEquals(fromGetBody, EpubPath.resolveIfRelative(base, fromGetBody))
        assertEquals(
            fromGetBody,
            EpubPath.resolveIfRelative(base, EpubPath.resolveIfRelative(base, "../Images/volume-pic.jpg"))
        )
    }

    @Test
    fun resolveIfRelative_preservesCoverJpegFallbackAndExternalUris() {
        /* `cover.jpeg` 是 getImage() 的特判标记，绝对化会让它失效 ⇒ 必须原样。 */
        assertEquals("cover.jpeg", EpubPath.resolveIfRelative("OEBPS/Text/cover.xhtml", "cover.jpeg"))
        assertEquals(
            "https://x.com/a.png",
            EpubPath.resolveIfRelative("OEBPS/Text/ch1.xhtml", "https://x.com/a.png")
        )
        assertEquals(
            "data:image/png;base64,AAA",
            EpubPath.resolveIfRelative("OEBPS/Text/ch1.xhtml", "data:image/png;base64,AAA")
        )
    }
}
