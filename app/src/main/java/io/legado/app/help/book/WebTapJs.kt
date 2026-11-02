package io.legado.app.help.book

import io.legado.app.data.entities.BaseSource
import io.legado.app.help.JsExtensions

/**
 * Web 服务端的 `java` 绑定壳。
 *
 * 书源的点击表达式（正文 `<img>` 的 `click` 选项）典型形如
 * `fqTap(java, cache, source, book, chapter, "para", "1", "2", "3")`，
 * 其中 `java.startBrowser(url, title, html)` 在 App 上是「弹内置浏览器 / 校验页」，
 * Web 端没有 Activity 也没有 WebView 栈，只能把三个参数**截下来**回给前端。
 *
 * 除 `startBrowser` / `toast` 外一律沿用 [JsExtensions] 的默认实现
 * （`ajax` / `post` 之类仍可用，`getSource()` 指回真实书源）。
 */
class WebTapJs(private val source: BaseSource) : JsExtensions {

    /** 书源想打开的页面地址 */
    var url: String? = null
        private set

    /** 页面标题（书源常用「N 条评论」） */
    var title: String? = null
        private set

    /** 书源要展示的整页 HTML（段评是完整文档，自带 `<style>`） */
    var html: String? = null
        private set

    /** 书源喊过的最后一句提示（`j.toast`） */
    var toastMsg: String? = null
        private set

    override fun getSource(): BaseSource = source

    override fun getTag(): String? = source.getTag()

    override fun startBrowser(url: String, title: String) {
        startBrowser(url, title, null)
    }

    override fun startBrowser(url: String, title: String, html: String?) {
        this.url = url
        this.title = title
        this.html = html
    }

    override fun toast(msg: Any?) {
        toastMsg = msg?.toString()
    }
}
