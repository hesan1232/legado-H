package io.legado.app.ui.widget.dialog

import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.MediaController
import android.widget.SeekBar
import android.widget.VideoView
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.databinding.DialogMediaViewBinding
import io.legado.app.model.ReadBook
import io.legado.app.model.localBook.EpubMediaFile
import io.legado.app.utils.setLayout
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 书内音视频播放（P4-11）。
 *
 * ## 为什么用平台 `MediaPlayer` / `VideoView` 而不是现成的 ExoPlayer
 *
 * - 依赖里 `media3-ui` 是被注释掉的（只有 exoplayer 核心），要做得自己搭 `PlayerView`；
 * - 书内媒体是本地 mp3/mp4，平台组件完全够用，且不额外加包体积；
 * - 播放器的生命周期很短（打开 → 听完 → 关掉），不需要缓存/重试/自适应码率那一套。
 *
 * ## 生命周期
 *
 * `MediaPlayer` 必须在 `onDestroy` 里 `release()`，否则退出对话框后音频继续播
 * （用户以为「关了」但声音还在）。`VideoView` 同理 `stopPlayback()`。
 */
class MediaDialog() : BaseDialogFragment(R.layout.dialog_media_view) {

    constructor(
        src: String,
        isVideo: Boolean,
        label: String? = null,
        poster: String? = null
    ) : this() {
        arguments = Bundle().apply {
            putString("src", src)
            putBoolean("isVideo", isVideo)
            putString("label", label)
            putString("poster", poster)
        }
    }

    private val binding by viewBinding(DialogMediaViewBinding::bind)
    private var mediaPlayer: MediaPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var prepared = false

    private val progressTask = object : Runnable {
        override fun run() {
            val player = mediaPlayer ?: return
            runCatching {
                if (prepared && player.isPlaying) {
                    binding.sbProgress.progress = player.currentPosition
                    binding.tvTime.text = timeText(player.currentPosition, player.duration)
                }
            }
            handler.postDelayed(this, 400)
        }
    }

    override fun onStart() {
        super.onStart()
        setLayout(0.92f, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        val args = arguments ?: return
        val src = args.getString("src") ?: return
        val isVideo = args.getBoolean("isVideo")
        val label = args.getString("label")
        binding.tvLabel.text = label?.takeIf { it.isNotBlank() }
            ?: if (isVideo) "视频" else "音频"
        binding.btnPlay.visibility = View.INVISIBLE
        /* 🔴 解压必须在 IO 线程：书里的视频动辄几十 MB，在 UI 线程
         * `writeBytes` 会直接卡住主线程（ANR）。解完再回到主线程起播放器。 */
        binding.tvLabel.post {
            viewLifecycleOwner.lifecycleScope.launch {
                val book = ReadBook.book
                val file = withContext(Dispatchers.IO) { book?.let { EpubMediaFile.of(it, src) } }
                if (!isAdded) return@launch
                val uri = when {
                    file != null -> android.net.Uri.fromFile(file)
                    src.startsWith("http://", true) || src.startsWith("https://", true) ->
                        android.net.Uri.parse(src)

                    else -> {
                        requireContext().toastOnUi("媒体文件读取失败")
                        dismissAllowingStateLoss()
                        return@launch
                    }
                }
                if (isVideo) {
                    startVideo(uri)
                } else {
                    binding.btnPlay.visibility = View.VISIBLE
                    startAudio(uri)
                }
            }
        }
    }

    private fun startVideo(uri: android.net.Uri) {
        binding.videoView.visibility = View.VISIBLE
        binding.sbProgress.visibility = View.GONE
        binding.btnPlay.visibility = View.GONE
        binding.tvTime.visibility = View.GONE
        binding.videoView.setVideoURI(uri)
        val controller = MediaController(requireContext())
        controller.setAnchorView(binding.videoView)
        binding.videoView.setMediaController(controller)
        binding.videoView.setOnPreparedListener { it.isLooping = false }
        binding.videoView.setOnCompletionListener { dismissAllowingStateLoss() }
        binding.videoView.setOnErrorListener { _, _, _ ->
            requireContext().toastOnUi("视频无法播放")
            dismissAllowingStateLoss()
            true
        }
        binding.videoView.start()
    }

    private fun startAudio(uri: android.net.Uri) {
        binding.videoView.visibility = View.GONE
        val player = MediaPlayer()
        mediaPlayer = player
        runCatching {
            player.setDataSource(requireContext(), uri)
            player.setOnPreparedListener { mp ->
                prepared = true
                binding.sbProgress.max = mp.duration.coerceAtLeast(1)
                binding.tvTime.text = timeText(0, mp.duration)
                mp.start()
                upPlayIcon(true)
                handler.post(progressTask)
            }
            player.setOnCompletionListener {
                upPlayIcon(false)
                binding.sbProgress.progress = 0
                binding.tvTime.text = timeText(0, it.duration)
            }
            player.setOnErrorListener { _, _, _ ->
                requireContext().toastOnUi("音频无法播放")
                dismissAllowingStateLoss()
                true
            }
            player.prepareAsync()
        }.onFailure {
            requireContext().toastOnUi("音频无法播放")
            dismissAllowingStateLoss()
        }
        binding.btnPlay.setOnClickListener {
            val mp = mediaPlayer ?: return@setOnClickListener
            if (!prepared) return@setOnClickListener
            if (mp.isPlaying) {
                mp.pause()
                upPlayIcon(false)
            } else {
                mp.start()
                upPlayIcon(true)
            }
        }
        binding.sbProgress.setOnSeekBarChangeListener(object :
            SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                // 拖动过程中不打断播放，只在松手时 seek（否则会一路「咔咔」跳）
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val mp = mediaPlayer ?: return
                if (!prepared) return
                val position = seekBar?.progress ?: return
                runCatching { mp.seekTo(position) }
            }
        })
    }

    private fun upPlayIcon(playing: Boolean) {
        binding.btnPlay.setImageResource(
            if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        )
    }

    private fun timeText(position: Int, duration: Int): String {
        fun fmt(ms: Int): String {
            val total = (ms / 1000).coerceAtLeast(0)
            return "%02d:%02d".format(total / 60, total % 60)
        }
        return "${fmt(position)} / ${fmt(duration)}"
    }

    override fun onDestroy() {
        handler.removeCallbacks(progressTask)
        runCatching { mediaPlayer?.stop() }
        runCatching { mediaPlayer?.release() }
        mediaPlayer = null
        runCatching { binding.videoView.stopPlayback() }
        super.onDestroy()
    }
}
