package io.legado.app.help.book

import android.util.Log
import io.legado.app.constant.AppLog

/**
 * 段评点击（书源精排）排查探针的**唯一出口**。
 *
 * 为什么不用 `Log.e`：`app/proguard-rules.pro` 里有
 * ```
 * -assumenosideeffects class android.util.Log { ... public static int e(...); }
 * ```
 * release 变体 `minifyEnabled true`，R8 会把 `Log.e/d/i/w/v` 调用整条删掉，
 * 打普通 logcat 什么也看不到（这正是前几个取证包「装上了但日志里没有探针」的原因）。
 * `Log.println(int, String, String)` **不在**上述列表里，所以能活到正式包。
 *
 * 同时仍然写一份 [AppLog]：App 内「日志」页面可以直接看到最近 100 条，
 * 用户不必导文件也能判读。
 */
object FqProbe {

    private const val TAG = "FQCLICK"

    fun log(message: String) {
        AppLog.put("[$TAG] $message")
        // 不走 Log.e：会被 R8 删掉。println 保留，且 tag 便于 logcat 过滤。
        runCatching { Log.println(Log.ERROR, TAG, message) }
    }

}
