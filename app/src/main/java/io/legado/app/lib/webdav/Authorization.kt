package io.legado.app.lib.webdav

import io.legado.app.data.appDb
import io.legado.app.data.entities.Server.WebDavConfig
import okhttp3.Credentials
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

data class Authorization(
    val username: String,
    val password: String,
    val charset: Charset = StandardCharsets.ISO_8859_1
) {

    var name = "Authorization"
        private set

    var data: String = Credentials.basic(username, password, charset)
        private set

    /**
     * 换一种字符集重新算 Basic 头。
     *
     * HTTP Basic 的规范默认 Latin-1（RFC 7617），但当代服务端（坚果云 / Nextcloud /
     * Apache mod_dav / 各类自建网关）几乎都按 **UTF-8** 解 base64。密码全是 ASCII 时
     * 两者字节完全一致，所以这个差异只在**密码或账号含非 ASCII 字符**（中文、Unicode
     * 标点）时才暴露：Latin-1 编码会把它们变成 `?`，服务端必然回 401 —— 表现就是
     * 「密码明明填对了，一直提示验证失败」。
     */
    fun withCharset(charset: Charset): Authorization {
        return if (charset == this.charset) this else Authorization(username, password, charset)
    }

    /** 密码含非 ASCII 时，UTF-8 才有可能是对的 */
    val hasNonAscii: Boolean
        get() = (username + password).any { it.code > 0xFF }

    /**
     * 含全角 ASCII（`Ａ`=U+FF21、`１`=U+FF11）或全角空格（U+3000）。
     *
     * 中文输入法在全角状态下打出来的字母/数字，**看起来和半角一模一样**，字节却差
     * `0xFEE0`。服务端拿它去比对密码必然不等 —— 用户盯着屏幕看一百遍也发现不了。
     */
    val hasFullWidthAscii: Boolean
        get() = (username + password).any { it.isFullWidthAscii() }

    /** 全角 ASCII 折成半角再算一次 Basic 头（密码本来就是全角时由调用方保底回落原样） */
    fun toHalfWidth(): Authorization {
        if (!hasFullWidthAscii) return this
        return Authorization(
            username.foldToHalfWidth(),
            password.foldToHalfWidth(),
            charset
        )
    }

    private fun Char.isFullWidthAscii(): Boolean {
        return this == '\u3000' || this in '\uFF01'..'\uFF5E'
    }

    /** 全角 `！`-`～` 与全角空格 → 半角 */
    private fun String.foldToHalfWidth(): String {
        return buildString(length) {
            for (c in this@foldToHalfWidth) {
                append(
                    when {
                        c == '\u3000' -> ' '
                        c in '\uFF01'..'\uFF5E' -> c - 0xFEE0
                        else -> c
                    }
                )
            }
        }
    }

    /**
     * 校验时的尝试顺序：原样 → 折半角 → UTF-8。
     *
     * 三种都是「字面上看是对的、字节上不对」的凭证形态。全角优先于 UTF-8：折半角得到
     * 的是纯 ASCII，服务端不可能解错；UTF-8 只对「密码真的含中文」才有意义。
     */
    fun candidates(): List<Authorization> {
        val list = ArrayList<Authorization>(3)
        list.add(this)
        if (hasFullWidthAscii) {
            list.add(toHalfWidth())
        }
        if (hasNonAscii) {
            list.add(withCharset(StandardCharsets.UTF_8))
            if (hasFullWidthAscii) {
                list.add(toHalfWidth().withCharset(StandardCharsets.UTF_8))
            }
        }
        return list
    }

    override fun toString(): String {
        return "$username:***"
    }

    companion object {

        /**
         * 肉眼看不见、却会被服务端算进密码的字符。
         *
         * `\u00A0` 不换行空格（复制网页/邮件里的密码时最常见）、`\u200B-\u200F`
         * 零宽字符、`\uFEFF` BOM、`\u2028\u2029` 行分隔符 —— Android 的 `trim()`
         * 只认 `<= ' '` 的字符，这几种一个都去不掉。带上它们去认证，服务端必然 401，
         * 客户端却只会说「验证失败」，用户完全无从下手。
         */
        private val INVISIBLE = Regex("[\\u00A0\\u200B-\\u200F\\u2028\\u2029\\uFEFF]")

        /**
         * 清洗账号/密码：去掉零宽字符、BOM、不换行空格，再 trim（全角空格
         * `\u3000` 由 `trim()` 的 isWhitespace 分支处理）。
         */
        fun sanitize(value: String?): String {
            if (value.isNullOrEmpty()) return ""
            return value.replace(INVISIBLE, "").trim()
        }
    }

    constructor(serverID: Long) : this(
        appDb.serverDao.get(serverID)?.getWebDavConfig()
            ?: throw WebDavException("Unexpected WebDav Authorization")
    )

    constructor(webDavConfig: WebDavConfig) : this(
        sanitize(webDavConfig.username),
        sanitize(webDavConfig.password)
    )

}
