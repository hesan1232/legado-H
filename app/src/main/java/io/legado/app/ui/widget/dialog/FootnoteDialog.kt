package io.legado.app.ui.widget.dialog

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.databinding.DialogFootnoteBinding
import io.legado.app.utils.setLayout
import io.legado.app.utils.viewbindingdelegate.viewBinding

/**
 * 脚注弹窗（P4-6）。
 *
 * 数据来源是 `ImageColumn.click` 里的 `footnote:注释文字`（见 `EpubFootnote`），
 * 也就是说**注释文字已经在手上**，打开弹窗不需要任何 IO：
 * 不去读章节 XHTML、不去查全书脚注表 —— 这是「锚点只能是同文件片段」这个
 * 硬事实换来的简化。
 *
 * ## 为什么独立成一个 Dialog 而不是复用 [TextDialog]
 *
 * [TextDialog] 带一个 `menu_fullscreen_edit`（跳到代码编辑器改文本）与 `badgeView`
 * （倒计时），对「看一眼注释」这个动作来说两个都是噪音。脚注弹窗要的只有
 * 标题 + 可滚动可选中的正文 + 关闭。
 *
 * ## 高度用 0.6 屏
 *
 * 脚注通常几十字，0.6 屏一眼看得完；超长的（整段参考文献）走 ScrollView 滚动。
 * 用固定比例而非 wrap_content：`DialogFragment` 的测量时机在 `onStart` 之后，
 * wrap_content 会先按内容量出全高再被窗口裁掉，长注释会变成「弹窗超出屏幕但滚不动」。
 */
class FootnoteDialog() : BaseDialogFragment(R.layout.dialog_footnote) {

    constructor(text: String) : this() {
        arguments = Bundle().apply {
            putString("text", text)
        }
    }

    private val binding by viewBinding(DialogFootnoteBinding::bind)

    override fun onStart() {
        super.onStart()
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, 0.6f)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        val text = arguments?.getString("text").orEmpty()
        binding.tvContent.text = text
        binding.tvClose.setOnClickListener { dismissAllowingStateLoss() }
        /* 内容为空（理论上不会发生：builder 只在查到文字时才加 click）时别给个空白框，
         * 直接关掉 —— 用户看到一个空弹窗只会以为是 bug。 */
        if (text.isEmpty()) {
            view.post { dismissAllowingStateLoss() }
        }
    }
}
