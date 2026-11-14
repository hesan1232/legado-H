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
