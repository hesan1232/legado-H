package io.legado.app.data.entities.rule

import android.os.Parcelable
import com.google.gson.JsonDeserializer
import io.legado.app.utils.INITIAL_GSON
import kotlinx.parcelize.Parcelize

/**
 * 正文处理规则
 */
@Parcelize
data class ContentRule(
    var content: String? = null,
    var subContent: String? = null, //副文规则，拼接在正文后面或者获取歌词等
    var title: String? = null, //有些网站只能在正文中获取标题
    var nextContentUrl: String? = null,
    var webJs: String? = null,
    var sourceRegex: String? = null,
    var replaceRegex: String? = null, //替换规则
    var imageStyle: String? = null,   //默认大小居中,FULL最大宽度
    var imageDecode: String? = null, //图片bytes二次解密js, 返回解密后的bytes
    var payAction: String? = null,    //购买操作,js或者包含{{js}}的url
    /**  监听到事件后执行的回调js代码  **/
    var callBackJs: String? = null,
    /**
     * 书源级样式表（P3-0b）。
     *
     * 站点自己的 CSS 大多在外链 `<link rel=stylesheet>` 里，抓远程样式表会让排版随
     * 网络/防盗链随机变化，所以**刻意不做**。这里给书源作者一个自己写规则的位置：
     * 内容会被拼成一段 `<style>` 追加在原始 HTML **末尾**，因此同特异度时它压过
     * 站点内联样式（层叠顺序：多看合成 → 站点 `<style>` → 书源 css）。
     *
     * 只在「按书籍样式排版」打开、且这一章采到了原始 HTML 时才生效。
     */
    var css: String? = null
) : Parcelable {


    companion object {

        val jsonDeserializer = JsonDeserializer<ContentRule?> { json, _, _ ->
            when {
                json.isJsonObject -> INITIAL_GSON.fromJson(json, ContentRule::class.java)
                json.isJsonPrimitive -> INITIAL_GSON.fromJson(
                    json.asString,
                    ContentRule::class.java
                )
                else -> null
            }
        }

    }


}