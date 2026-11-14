package io.legado.app.lib.webdav

import okhttp3.Credentials
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

/**
 * Basic 头的字符集行为。
 *
 * 背景：新设备第一次填密码就「总是验证失败」，最常见的一种客户端原因是**密码含非
 * ASCII 字符**（中文、全角标点）。HTTP Basic 默认按 Latin-1 编码，Latin-1 编不了的
 * 字符会变成 `?`，服务端（几乎都按 UTF-8 解）必然回 401 —— 用户看到的却是「密码错」。
 */
class AuthorizationTest {

    private fun decode(header: String): String {
        val base64 = header.removePrefix("Basic ")
        return String(Base64.getDecoder().decode(base64), StandardCharsets.ISO_8859_1)
    }

    @Test
    fun asciiPassword_sameBytesForBothCharsets() {
        val latin1 = Authorization("me@example.com", "abcd1234")
        val utf8 = latin1.withCharset(Charsets.UTF_8)
        assertFalse(latin1.hasNonAscii)
        // 纯 ASCII 时换字符集不应改变 Basic 头，否则会对已能连上的用户造成回归
        assertEquals(latin1.data, utf8.data)
    }

    @Test
    fun nonAsciiPassword_latin1ManglesUtf8Preserves() {
        val password = "密码123"
        val latin1 = Authorization("user", password)
        val utf8 = latin1.withCharset(Charsets.UTF_8)

        assertTrue(latin1.hasNonAscii)
        assertNotEquals(latin1.data, utf8.data)

        // Latin-1 把中文打成 '?' —— 正是「密码永远不对」的根源
        assertTrue(decode(latin1.data).contains('?'))
        // UTF-8 版才是服务端期望的原始字节
        val raw = Base64.getDecoder().decode(utf8.data.removePrefix("Basic "))
        assertEquals("user:$password", String(raw, StandardCharsets.UTF_8))
    }

    @Test
    fun withSameCharset_returnsSameInstance() {
        val auth = Authorization("user", "pw")
        assertTrue(auth === auth.withCharset(StandardCharsets.ISO_8859_1))
    }

    @Test
    fun toString_neverLeaksPassword() {
        val auth = Authorization("user", "topsecret")
        assertFalse(auth.toString().contains("topsecret"))
        assertEquals("user:***", auth.toString())
    }

    @Test
    fun dataMatchesOkhttpCredentials() {
        val auth = Authorization("user", "pw")
        assertEquals(Credentials.basic("user", "pw"), auth.data)
    }

    // ---- 不可见字符清洗 ----

    @Test
    fun sanitize_stripsInvisibleCharacters() {
        // 从网页/邮件里复制密码最常见的三种污染：不换行空格、零宽空格、BOM
        assertEquals("pass123", Authorization.sanitize("\u00A0pass123\u200B\uFEFF"))
        // 普通首尾空格
        assertEquals("pass123", Authorization.sanitize("  pass123 \n"))
        // 全角空格（中文输入法打出来的）
        assertEquals("pass123", Authorization.sanitize("\u3000pass123\u3000"))
    }

    @Test
    fun sanitize_keepsInnerCharacters() {
        // 只清首尾与不可见字符，密码中间的合法字符一个都不能动
        assertEquals("pa ss123", Authorization.sanitize(" pa ss123 "))
        assertEquals("密码123", Authorization.sanitize("密码123"))
        assertEquals("", Authorization.sanitize(null))
        assertEquals("", Authorization.sanitize(""))
    }

    @Test
    fun sanitize_makesBasicHeaderWork() {
        // 清洗前带零宽空格的密码，Basic 头里会多出一段不可见字节 → 服务端 401
        val dirty = Authorization("user", "pass\u200B")
        val clean = Authorization("user", Authorization.sanitize("pass\u200B"))
        assertNotEquals(dirty.data, clean.data)
        assertEquals(Credentials.basic("user", "pass"), clean.data)
    }

    // ---- 全角 ASCII ----

    @Test
    fun fullWidthAscii_isDetected() {
        // 中文输入法全角状态下的 "pass123"，肉眼与半角几乎无法分辨
        val auth = Authorization("user", "ｐａｓｓ１２３")
        assertTrue(auth.hasFullWidthAscii)
        assertFalse(Authorization("user", "pass123").hasFullWidthAscii)
    }

    @Test
    fun toHalfWidth_foldsFullWidthLetters() {
        val auth = Authorization("ｕｓｅｒ", "ｐａｓｓ１２３\u3000")
        val half = auth.toHalfWidth()
        assertEquals("user", half.username)
        assertEquals("pass123 ", half.password)
        assertEquals(Credentials.basic("user", "pass123 ", half.charset), half.data)
        assertFalse(half.hasFullWidthAscii)
    }

    @Test
    fun toHalfWidth_isIdentityWhenAlreadyHalfWidth() {
        val auth = Authorization("user", "pass123")
        assertTrue(auth === auth.toHalfWidth())
    }

    // ---- 尝试顺序 ----

    @Test
    fun candidates_plainAscii_hasSingleOption() {
        // 纯 ASCII 且没有全角字符时只试一次，不对现有能连上的用户多打请求
        val list = Authorization("user", "pass").candidates()
        assertEquals(1, list.size)
    }

    @Test
    fun candidates_fullWidth_triesHalfWidthBeforeUtf8() {
        val list = Authorization("user", "ｐａｓｓ").candidates()
        // 原样 → 折半角 → UTF-8 → 折半角+UTF-8
        assertEquals(4, list.size)
        assertEquals("ｐａｓｓ", list[0].password)
        assertEquals("pass", list[1].password)
        assertEquals(Charsets.UTF_8, list[2].charset)
        assertEquals("pass", list[3].password)
    }

    @Test
    fun candidates_chinesePassword_triesUtf8() {
        val list = Authorization("user", "密码123").candidates()
        assertEquals(2, list.size)
        assertEquals(StandardCharsets.ISO_8859_1, list[0].charset)
        assertEquals(Charsets.UTF_8, list[1].charset)
        // 第一条会把中文编成 '?' —— 正是要跳过的那条
        assertTrue(decode(list[0].data).contains('?'))
    }
}
