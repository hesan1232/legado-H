package io.legado.app.model.localBook

import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.net.URLDecoder
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * EPUB 内嵌字体的**解混淆**（D-02，EPUB 3 的 "font obfuscation"）。
 *
 * ## 为什么需要它
 *
 * 正版 EPUB（多看/掌阅/Adobe 产线）常把内嵌字体「打散」——前 1040 字节与一个
 * 由书的 Unique Identifier 派生的密钥做异或（IDPF）或 AES（Adobe），目的是让字体文件
 * 离开这本书就装不上。**它不是 DRM**：算法公开、密钥就在书里，解出来是完好的字体。
 *
 * 不解的后果很具体：`Typeface.createFromFile` 拿到一个头部被异或过的 ttf，
 * 直接返回默认字体（**不抛异常**）⇒ 书里声明了「方正清刻本悦宋」，屏幕上还是宋体，
 * 而且日志里一个字都没有。这就是任务表「核实 1」里那句「字体没报错 ≠ 字体加载成功」。
 *
 * ## 两种算法
 *
 * | 算法 URI | 名称 | 密钥 | 加密范围 | 方式 |
 * |---|---|---|---|---|
 * | `http://www.idpf.org/2008/embedding` | IDPF | `SHA-1(UID 的 UTF-8)` | 前 **1040** 字节 | 异或（循环用 20 字节密钥） |
 * | `http://ns.adobe.com/pdf/enc#RC` | Adobe | UID 的 **16 字节** UUID | 前 **1024** 字节 | AES-128-CBC，IV 全 0，无 padding |
 *
 * 两种算法都只动文件头：字体的表目录在后面，所以「解出来的头像不像一个字体」
 * 是判断密钥对不对的唯一可靠信号（[looksLikeFont]）。
 *
 * 🔴 **纯 JVM**：不 import 任何 `android.*`，也不碰 zip/文件系统 —— 算法本身是
 * 单测的重点对象（见 `EpubFontObfuscationTest`），依赖注入（[uidCandidates]）就是
 * 为了能在单测里喂各种 UID 形态。
 */
object EpubFontObfuscation {

    /** IDPF 算法（EPUB 3 标准，多看/掌阅产线大量使用） */
    const val ALGORITHM_IDPF = "http://www.idpf.org/2008/embedding"

    /** Adobe 算法（Adobe Digital Editions 产线） */
    const val ALGORITHM_ADOBE = "http://ns.adobe.com/pdf/enc#RC"

    /** IDPF 只混淆文件头 1040 字节 */
    private const val IDPF_HEADER_LENGTH = 1040

    /** Adobe 只混淆文件头 1024 字节（16 的整数倍，正好 64 个 AES 块） */
    private const val ADOBE_HEADER_LENGTH = 1024

    /** 认得的算法（其它算法 URI 一律当「不解」处理，不报错） */
    fun isObfuscated(algorithm: String?): Boolean =
        algorithm == ALGORITHM_IDPF || algorithm == ALGORITHM_ADOBE

    /**
     * 解析 `META-INF/encryption.xml`，返回 **zip 内路径 → 算法 URI**。
     *
     * 只收「字体混淆」这一类：同一个文件里还可能有真正的 DRM（`EncryptedData` 指向
     * 正文 xhtml，算法是 `http://www.w3.org/2001/04/xmlenc#aes128-cbc`），那种解不了
     * 也不该尝试 —— 带 DRM 的书本来就要另外处理。
     *
     * @return key 已 URL 解码、去掉 `./` 前缀（与 `EpubFile.readResourceBytes` 同一口径）
     */
    fun parseEncryptionXml(xml: String): Map<String, String> {
        if (xml.isBlank()) return emptyMap()
        val result = HashMap<String, String>()
        runCatching {
            val doc = Jsoup.parse(xml, "", Parser.xmlParser())
            /* 🔴 不能用 `doc.select("EncryptedData")`：真书的 encryption.xml 带命名空间前缀
             * （`<enc:EncryptedData>`，且前缀不一定是 `enc`），XML 解析器会把前缀留在
             * `tagName()` 里，选择器按完整标签名匹配 ⇒ 一条都选不中，表现为
             * 「明明加密了却完全没解」。按**本地名**过滤才是对的。 */
            for (data in doc.allElements.filter { localName(it) == "EncryptedData" }) {
                val algorithm = data.allElements
                    .firstOrNull { localName(it) == "EncryptionMethod" }
                    ?.attr("Algorithm")
                if (!isObfuscated(algorithm)) continue
                val uri = data.allElements
                    .firstOrNull { localName(it) == "CipherReference" }
                    ?.attr("URI") ?: continue
                val path = normalize(uri)
                if (path.isNotEmpty()) result[path] = algorithm!!
            }
        }
        return result
    }

    /** 去掉命名空间前缀的标签名（`enc:CipherReference` → `CipherReference`） */
    private fun localName(element: org.jsoup.nodes.Element): String =
        element.tagName().substringAfterLast(':')

    /** zip 内路径归一：URL 解码 + 去掉 `./`（`CipherReference URI` 有时写成 `./OEBPS/a.ttf`） */
    fun normalize(href: String): String {
        val decoded = runCatching { URLDecoder.decode(href, "UTF-8") }.getOrDefault(href)
        return decoded.substringBefore('#').trim().removePrefix("./")
    }

    /**
     * 解混淆。
     *
     * @param bytes zip 里的原始字节
     * @param algorithm `encryption.xml` 里声明的算法 URI
     * @param uidCandidates 可能的 Unique Identifier。**给一串而不是一个**：书里的
     *   `dc:identifier` 可能带 `urn:uuid:` 前缀、可能大写、也可能 OPF 声明的
     *   `unique-identifier` 指向的不是第一个 identifier —— 与其猜规则，不如全试一遍，
     *   用「解出来的头像不像字体」当唯一判据（错密钥的异或结果必然是垃圾）。
     * @return 解好的字节；算法不认识 / 长度不够 / 所有 UID 都试失败 ⇒ null（调用方用原字节）
     */
    fun deobfuscate(
        bytes: ByteArray,
        algorithm: String?,
        uidCandidates: List<String>
    ): ByteArray? {
        return when (algorithm) {
            ALGORITHM_IDPF -> deobfuscateIdpf(bytes, uidCandidates)
            ALGORITHM_ADOBE -> deobfuscateAdobe(bytes, uidCandidates)
            else -> null
        }
    }

    /**
     * IDPF：`out[i] = in[i] XOR key[i % 20]`，i < 1040，key = SHA-1(UID)。
     *
     * 密钥的 UID 要**去掉 `urn:uuid:` 前缀**（EPUB 3 §Obfuscation 明文规定）。
     * 文件比 1040 字节短时不补零，只异或实际长度（规范里 1040 是上限语义，
     * 但真书字体都远大于它）。
     */
    private fun deobfuscateIdpf(bytes: ByteArray, uidCandidates: List<String>): ByteArray? {
        if (bytes.size < 12) return null
        val length = minOf(IDPF_HEADER_LENGTH, bytes.size)
        for (uid in uidCandidates) {
            if (uid.isBlank()) continue
            val key = sha1(uid.toByteArray(Charsets.UTF_8))
            val out = bytes.copyOf()
            for (i in 0 until length) {
                out[i] = (out[i].toInt() xor key[i % key.size].toInt()).toByte()
            }
            if (looksLikeFont(out)) return out
        }
        return null
    }

    /**
     * Adobe：AES-128-CBC / IV 全 0 / 无 padding，只解前 1024 字节。
     *
     * 密钥是 UID 的 16 字节 UUID（连字符去掉后的前 32 个十六进制字符），
     * 不是 SHA-1 —— 这是它与 IDPF 最容易被搞混的地方。
     *
     * 🔴 不能用 `AES/CBC/PKCS5Padding`：整段密文的 padding 在文件末尾，文件往往
     * 几 MB，只解前 1024 字节时 padding 根本不在这一块里，带 padding 会因为
     * 「最后一块解密结果不像 padding」直接抛 `BadPaddingException`。
     */
    private fun deobfuscateAdobe(bytes: ByteArray, uidCandidates: List<String>): ByteArray? {
        if (bytes.size < ADOBE_HEADER_LENGTH) return null
        for (uid in uidCandidates) {
            val key = uuidBytes(uid) ?: continue
            val header = bytes.copyOfRange(0, ADOBE_HEADER_LENGTH)
            val plain = runCatching {
                val cipher = Cipher.getInstance("AES/CBC/NoPadding")
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    SecretKeySpec(key, "AES"),
                    IvParameterSpec(ByteArray(16))
                )
                cipher.doFinal(header)
            }.getOrNull() ?: continue
            val out = bytes.copyOf()
            plain.copyInto(out, 0, 0, minOf(plain.size, out.size))
            if (looksLikeFont(out)) return out
        }
        return null
    }

    /** UID → 16 字节 AES 密钥。不是 UUID 形态就返回 null（这本书不可能用 Adobe 算法） */
    private fun uuidBytes(uid: String): ByteArray? {
        val hex = uid.trim()
            .removePrefix("urn:uuid:")
            .removePrefix("URN:UUID:")
            .replace("-", "")
        if (hex.length < 32) return null
        val out = ByteArray(16)
        for (i in 0 until 16) {
            val byte = hex.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null
            out[i] = byte.toByte()
        }
        return out
    }

    /**
     * 头部像不像一个字体文件。这是**判断密钥对不对**的唯一可靠手段 ——
     * 错密钥解出来的头是随机噪声，而正确密钥必然还原出下面几种签名之一。
     *
     * - `0x00010000`：TrueType
     * - `true` / `typ1`：旧 Mac TrueType
     * - `OTTO`：CFF/OpenType
     * - `ttcf`：字体集合
     * - `wOFF` / `wOF2`：Web 字体（部分书直接把 woff 塞进 EPUB）
     */
    fun looksLikeFont(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        if (bytes[0] == 0.toByte() && bytes[1] == 1.toByte() &&
            bytes[2] == 0.toByte() && bytes[3] == 0.toByte()
        ) {
            return true
        }
        val tag = String(bytes, 0, 4, Charsets.ISO_8859_1)
        return tag == "true" || tag == "typ1" || tag == "OTTO" ||
            tag == "ttcf" || tag == "wOFF" || tag == "wOF2"
    }

    /**
     * UID 的几种常见写法，按「最可能对」的顺序排。
     *
     * 少了哪一种都会让某些书解不开：`urn:uuid:` 前缀在规范里说要去掉，
     * 但实际有制书工具是**带前缀算的**；有的工具按大写 UUID 算。
     */
    fun uidCandidates(raw: String): List<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        val stripped = trimmed.removePrefix("urn:uuid:").removePrefix("URN:UUID:")
        return listOf(trimmed, stripped, stripped.lowercase(), stripped.uppercase()).distinct()
    }

    private fun sha1(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-1").digest(bytes)
}
