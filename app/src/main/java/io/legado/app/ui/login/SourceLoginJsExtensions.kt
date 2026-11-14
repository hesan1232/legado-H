package io.legado.app.ui.login

import android.os.Looper
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.constant.EventBus
import io.legado.app.data.entities.BaseSource
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.book.FqProbe
import io.legado.app.model.ReadAloud
import io.legado.app.ui.rss.read.RssJsExtensions
import io.legado.app.ui.widget.dialog.BottomWebViewDialog
import io.legado.app.utils.FileUtils
import io.legado.app.utils.postEvent
import io.legado.app.utils.sendToClip
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import java.io.File
import java.lang.ref.WeakReference

@Suppress("unused")
class SourceLoginJsExtensions(
    activity: AppCompatActivity?,
    source: BaseSource?,
    bookType: Int = 0,
    callback: Callback? = null
) : RssJsExtensions(activity, source, bookType) {
    private val callbackRef: WeakReference<Callback> = WeakReference(callback)
    interface Callback {
        fun upUiData(data: Map<String, Any?>?)
        fun reUiView(deltaUp: Boolean = false)
    }

    fun upLoginData(data: Map<String, Any?>?) {
        callbackRef.get()?.upUiData(data)
    }

    @JvmOverloads
    fun reLoginView(deltaUp: Boolean = false) {
        callbackRef.get()?.reUiView(deltaUp)
    }

    fun refreshExplore() {
        callbackRef.get()?.reUiView()
    }

    fun refreshBookInfo() {
        postEvent(EventBus.REFRESH_BOOK_INFO, true)
    }

    fun refreshBookToc() {
        postEvent(EventBus.REFRESH_BOOK_TOC, true)
    }

    fun refreshContent() {
        postEvent(EventBus.REFRESH_BOOK_CONTENT, true)
    }

    fun copyText(text: String) {
        activityRef.get()?.sendToClip(text)
    }

    fun clearTtsCache() {
        if (getSource() !is HttpTTS) return
        val activity = activityRef.get() ?: return
        activity.lifecycleScope.launch(IO) {
            ReadAloud.upReadAloudClass()
            val ttsFolderPath = "${activity.cacheDir.absolutePath}${File.separator}httpTTS${File.separator}"
            FileUtils.listDirsAndFiles(ttsFolderPath)?.forEach {
                FileUtils.delete(it.absolutePath)
            }
            activity.toastOnUi(R.string.clear_cache_success)
        }
    }

    @JvmOverloads
    fun showBrowser(url: String, html: String? = null, preloadJs: String? = null, config: String? = null) {
        val activity = activityRef.get() ?: run {
            FqProbe.log("showBrowser 中止：activity 已回收")
            return
        }
        val source = getSource() ?: run {
            FqProbe.log("showBrowser 中止：source 为空")
            return
        }
        /* P4-40：书源的「番茄工具」面板（章末三个点的 `fqTapMenu`）走的就是这里。
         *
         * 🔴 必须在**主线程** show：`DialogFragment.show()` 最终是
         * `FragmentTransaction.commit()`，在后台线程会抛
         * `IllegalStateException("Must be called from main thread of fragment host")`；
         * 而书源那边写的是 `try { j.showBrowser(...) } catch (eSB) {}` —— 异常被吞掉，
         * 真机表现就是「点了三个点，什么都没有」。`clickImg` 的 evalJS 恰好跑在 IO 线程上。
         */
        FqProbe.log(
            "showBrowser 请求 线程=${Thread.currentThread().name}" +
                " html=${html?.length ?: 0} pre=${preloadJs?.length ?: 0}"
        )
        val show = Runnable {
            try {
                activity.showDialogFragment(
                    BottomWebViewDialog(
                        source.getKey(),
                        bookType,
                        url,
                        html,
                        preloadJs,
                        config
                    )
                )
                FqProbe.log("showBrowser 已提交显示")
            } catch (e: Throwable) {
                FqProbe.log("showBrowser 显示失败 ${e.javaClass.simpleName}: ${e.message}")
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            show.run()
        } else {
            activity.runOnUiThread(show)
        }
    }

}