package io.legado.app.model.localBook.epubcss

import io.legado.app.model.localBook.EpubFontObfuscation
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * D-02 验收：EPUB 内嵌字体解混淆（纯 JVM，两种算法各一组往返）。
 *
 * ## 为什么必须用「造一份加密数据再解」的方式测
 *
 * 手头的四本样书**没有一本是混淆字体**（`encryption.xml` 都没有），真书无从取证。
 * 而算法的每一步（密钥来源、混淆长度、AES 的 IV/padding）都是**错一点就全错**，
 * 光看代码看不出来。所以这里反过来：按规范**加密**一份已知字节，再让被测代码解回来，
 * 逐字节比对。加密侧在测试里独立实现（不复用被测代码的私有函数），
 * 否则「加密解反了」也能自洽通过。
 */
class EpubFontObfuscationTest {

    /* ---------------- 构造样本 ---------------- */

    /** 一个「像字体」的字节串：头是 TrueType 的 0x00010000，后面是可校验的伪随机序列 */
    private fun fakeFont(size: Int = 2048): ByteArray {
        val bytes = ByteArray(size) { ((it * 37 + 11) % 256).toByte() }
        bytes[0] = 0
        bytes[1] = 1
        bytes[2] = 0
        bytes[3] = 0
        return bytes
    }

    private fun sha1(text: String): ByteArray =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8))

    /** IDPF：异或前 1040 字节（对称，加密与解密同一个操作） */
    private fun idpfEncrypt(clear: ByteArray, uid: String): ByteArray {
        val key = sha1(uid)
        val out = clear.copyOf()
        for (i in 0 until minOf(1040, out.size)) {
            out[i] = (out[i].toInt() xor key[i % key.size].toInt()).toByte()
        }
        return out
    }

    /** Adobe：AES-128-CBC / IV 全 0 / 无 padding，只处理前 1024 字节 */
    private fun adobeEncrypt(clear: ByteArray, uid: String): ByteArray {
        val hex = uid.removePrefix("urn:uuid:").replace("-", "")
        val key = ByteArray(16) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key, "AES"),
            IvParameterSpec(ByteArray(16))
        )
        val encrypted = cipher.doFinal(clear.copyOfRange(0, 1024))
        val out = clear.copyOf()
        encrypted.copyInto(out, 0, 0, 1024)
        return out
    }

    /* ---------------- 1. IDPF ---------------- */

    @Test
    fun idpf_roundTrip() {
        val clear = fakeFont()
        val uid = "urn:uuid:0e80dd0c-8c56-47bb-f370-55672707432e"
        val obfuscated = idpfEncrypt(clear, uid.removePrefix("urn:uuid:"))
        // 前提：混淆后的文件头不再是字体签名（否则下面的「解出来了」不成立）
        assertFalse(EpubFontObfuscation.looksLikeFont(obfuscated))

        val restored = EpubFontObfuscation.deobfuscate(
            obfuscated,
            EpubFontObfuscation.ALGORITHM_IDPF,
            EpubFontObfuscation.uidCandidates(uid)
        )
        assertArrayEquals(clear, restored)
    }

    @Test
    fun idpf_acceptsUidWithoutPrefix() {
        // 有制书工具不带 urn:uuid: 前缀算哈希 —— 候选表里必须有它
        val clear = fakeFont()
        val plainUid = "0e80dd0c-8c56-47bb-f370-55672707432e"
        val obfuscated = idpfEncrypt(clear, plainUid)
        val restored = EpubFontObfuscation.deobfuscate(
            obfuscated,
            EpubFontObfuscation.ALGORITHM_IDPF,
            EpubFontObfuscation.uidCandidates("urn:uuid:$plainUid")
        )
        assertArrayEquals(clear, restored)
    }

    @Test
    fun idpf_wrongUid_returnsNull() {
        val obfuscated = idpfEncrypt(fakeFont(), "the-real-uid")
        val restored = EpubFontObfuscation.deobfuscate(
            obfuscated,
            EpubFontObfuscation.ALGORITHM_IDPF,
            listOf("another-uid")
        )
        assertNull("错密钥解出来的头是噪声，必须判失败而不是把垃圾当字体", restored)
    }

    /* ---------------- 2. Adobe ---------------- */

    @Test
    fun adobe_roundTrip() {
        val clear = fakeFont()
        val uid = "urn:uuid:11223344-5566-7788-99aa-bbccddeeff00"
        val obfuscated = adobeEncrypt(clear, uid)
        assertFalse(EpubFontObfuscation.looksLikeFont(obfuscated))

        val restored = EpubFontObfuscation.deobfuscate(
            obfuscated,
            EpubFontObfuscation.ALGORITHM_ADOBE,
            EpubFontObfuscation.uidCandidates(uid)
        )
        assertArrayEquals(clear, restored)
    }

    @Test
    fun adobe_wrongUid_returnsNull() {
        val obfuscated = adobeEncrypt(fakeFont(), "urn:uuid:11223344-5566-7788-99aa-bbccddeeff00")
        val restored = EpubFontObfuscation.deobfuscate(
            obfuscated,
            EpubFontObfuscation.ALGORITHM_ADOBE,
            listOf("urn:uuid:ffffffff-ffff-ffff-ffff-ffffffffffff")
        )
        assertNull(restored)
    }

    @Test
    fun adobe_shortFile_returnsNull() {
        // 不足 1024 字节的文件不可能是 Adobe 混淆（规范按整块加密）
        val short = fakeFont(512)
        val restored = EpubFontObfuscation.deobfuscate(
            short,
            EpubFontObfuscation.ALGORITHM_ADOBE,
            EpubFontObfuscation.uidCandidates("urn:uuid:11223344-5566-7788-99aa-bbccddeeff00")
        )
        assertNull(restored)
    }

    /* ---------------- 3. encryption.xml 解析 ---------------- */

    @Test
    fun parseEncryptionXml_bothAlgorithms() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container"
                        xmlns:enc="http://www.w3.org/2001/04/xmlenc#">
              <enc:EncryptedData>
                <enc:EncryptionMethod Algorithm="http://www.idpf.org/2008/embedding"/>
                <enc:CipherData>
                  <enc:CipherReference URI="OEBPS/Fonts/zdy1.ttf"/>
                </enc:CipherData>
              </enc:EncryptedData>
              <enc:EncryptedData>
                <enc:EncryptionMethod Algorithm="http://ns.adobe.com/pdf/enc#RC"/>
                <enc:CipherData>
                  <enc:CipherReference URI="./OEBPS/Fonts/adobe.otf"/>
                </enc:CipherData>
              </enc:EncryptedData>
              <!-- 真正的 DRM：正文加密，不是字体混淆，必须忽略 -->
              <enc:EncryptedData>
                <enc:EncryptionMethod Algorithm="http://www.w3.org/2001/04/xmlenc#aes128-cbc"/>
                <enc:CipherData>
                  <enc:CipherReference URI="OEBPS/Text/ch1.xhtml"/>
                </enc:CipherData>
              </enc:EncryptedData>
            </encryption>
        """.trimIndent()

        val map = EpubFontObfuscation.parseEncryptionXml(xml)
        assertEquals(2, map.size)
        assertEquals(
            EpubFontObfuscation.ALGORITHM_IDPF,
            map["OEBPS/Fonts/zdy1.ttf"]
        )
        // `./` 前缀必须归一掉，否则和 @font-face 解析出来的路径对不上
        assertEquals(
            EpubFontObfuscation.ALGORITHM_ADOBE,
            map["OEBPS/Fonts/adobe.otf"]
        )
        assertNull(map["OEBPS/Text/ch1.xhtml"])
    }

    @Test
    fun parseEncryptionXml_urlEncodedPath() {
        val xml = """
            <encryption><EncryptedData>
              <EncryptionMethod Algorithm="http://www.idpf.org/2008/embedding"/>
              <CipherData><CipherReference URI="OEBPS/Fonts/%E5%AE%8B%E4%BD%93.ttf"/></CipherData>
            </EncryptedData></encryption>
        """.trimIndent()
        val map = EpubFontObfuscation.parseEncryptionXml(xml)
        assertEquals(1, map.size)
        assertTrue("路径要 URL 解码（readResourceBytes 是解码后再查的）", map.containsKey("OEBPS/Fonts/宋体.ttf"))
    }

    /* ---------------- 4. 基础判据 ---------------- */

    @Test
    fun looksLikeFont_knownSignatures() {
        assertTrue(EpubFontObfuscation.looksLikeFont(fakeFont()))
        assertTrue(EpubFontObfuscation.looksLikeFont("OTTO".toByteArray() + ByteArray(16)))
        assertTrue(EpubFontObfuscation.looksLikeFont("wOFF".toByteArray() + ByteArray(16)))
        assertTrue(EpubFontObfuscation.looksLikeFont("wOF2".toByteArray() + ByteArray(16)))
        assertTrue(EpubFontObfuscation.looksLikeFont("ttcf".toByteArray() + ByteArray(16)))
        assertFalse(EpubFontObfuscation.looksLikeFont(ByteArray(3)))
        assertFalse(EpubFontObfuscation.looksLikeFont("<html>".toByteArray() + ByteArray(16)))
    }

    @Test
    fun uidCandidates_coversCommonForms() {
        val list = EpubFontObfuscation.uidCandidates("urn:uuid:ABC-123")
        assertTrue(list.contains("urn:uuid:ABC-123"))
        assertTrue("去掉 urn:uuid: 前缀是 EPUB 3 规范要求", list.contains("ABC-123"))
        assertTrue(list.contains("abc-123"))
        assertTrue(EpubFontObfuscation.uidCandidates("  ").isEmpty())
    }

    @Test
    fun isObfuscated_onlyKnownAlgorithms() {
        assertTrue(EpubFontObfuscation.isObfuscated(EpubFontObfuscation.ALGORITHM_IDPF))
        assertTrue(EpubFontObfuscation.isObfuscated(EpubFontObfuscation.ALGORITHM_ADOBE))
        assertFalse(EpubFontObfuscation.isObfuscated("http://www.w3.org/2001/04/xmlenc#aes128-cbc"))
        assertFalse(EpubFontObfuscation.isObfuscated(null))
    }
}
