package id.floatingturbo

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.VideoView
import kotlin.math.roundToInt

class PlayerActivity : Activity() {

    private lateinit var video: VideoView
    private lateinit var controls: LinearLayout
    private lateinit var playBtn: android.widget.Button
    private lateinit var muteBtn: android.widget.Button
    private lateinit var seekBar: SeekBar
    private lateinit var timeLabel: TextView

    private val handler = Handler(Looper.getMainLooper())
    private var position = 0
    private var videoW = 16
    private var videoH = 9
    private var isMuted = false
    private var userSeeking = false
    private var resumeAfterTransientLoss = false
    private var mediaPlayerRef: MediaPlayer? = null
    private var audioFocus: AudioFocusHelper? = null

    private val progressTick = object : Runnable {
        override fun run() {
            if (::video.isInitialized) {
                try {
                    val dur = video.duration.coerceAtLeast(0)
                    val pos = video.currentPosition.coerceAtLeast(0)
                    if (!userSeeking && dur > 0) {
                        seekBar.max = dur
                        seekBar.progress = pos.coerceAtMost(dur)
                    }
                    timeLabel.text = "${formatTimeMs(pos)} / ${formatTimeMs(dur)}"
                    playBtn.text = if (video.isPlaying) "Jeda" else "Putar"
                } catch (_: RuntimeException) {
                }
            }
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data ?: run {
            finish()
            return
        }
        position = savedInstanceState?.getInt("position") ?: 0
        isMuted = savedInstanceState?.getBoolean("muted") ?: false

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        video = VideoView(this)
        root.addView(
            video,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        )

        controls = column().apply {
            setBackgroundColor(0xCC0F172A.toInt())
            setPadding(dp(12), dp(8), dp(12), dp(12))
        }

        seekBar = SeekBar(this).apply {
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser && ::video.isInitialized) {
                        val dur = try { video.duration.coerceAtLeast(0) } catch (_: RuntimeException) { 0 }
                        timeLabel.text = "${formatTimeMs(progress)} / ${formatTimeMs(dur)}"
                    }
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {
                    userSeeking = true
                }

                override fun onStopTrackingTouch(sb: SeekBar?) {
                    userSeeking = false
                    try {
                        video.seekTo(sb?.progress ?: 0)
                    } catch (_: RuntimeException) {
                    }
                }
            })
        }
        controls.addView(seekBar)

        timeLabel = label("00:00 / 00:00", 12f, Color.WHITE)
        controls.addView(timeLabel)

        val darkBtnFill = Color.rgb(30, 41, 59)
        val btnRow = row()
        btnRow.addView(
            turboButton("-10d", darkBtnFill, Color.WHITE) {
                try {
                    video.seekTo((video.currentPosition - 10_000).coerceAtLeast(0))
                } catch (_: RuntimeException) {
                }
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) }
        )
        playBtn = turboButton("Jeda", TurboColors.accent, Color.WHITE) {
            try {
                if (video.isPlaying) {
                    video.pause()
                    audioFocus?.abandon()
                    playBtn.text = "Putar"
                } else {
                    audioFocus?.request()
                    video.start()
                    playBtn.text = "Jeda"
                }
            } catch (_: RuntimeException) {
            }
        }
        btnRow.addView(
            playBtn,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) }
        )
        btnRow.addView(
            turboButton("+10d", darkBtnFill, Color.WHITE) {
                try {
                    val dur = video.duration.coerceAtLeast(0)
                    video.seekTo((video.currentPosition + 10_000).coerceAtMost(dur))
                } catch (_: RuntimeException) {
                }
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) }
        )
        muteBtn = turboButton(if (isMuted) "Bisu" else "Suara", darkBtnFill, Color.WHITE) {
            isMuted = !isMuted
            muteBtn.text = if (isMuted) "Bisu" else "Suara"
            applyVolume()
        }
        btnRow.addView(
            muteBtn,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) }
        )
        btnRow.addView(
            turboButton("PiP", darkBtnFill, Color.WHITE) { enterPip() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) }
        )
        btnRow.addView(
            turboButton("Tutup", TurboColors.danger, Color.WHITE) { finish() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        controls.addView(btnRow)

        root.addView(
            controls,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )
        setContentView(root)

        root.setOnClickListener {
            if (!isInPictureInPictureMode) {
                controls.visibility = if (controls.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
        }

        root.setOnApplyWindowInsetsListener { v, insets ->
            val i = insets.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            v.setPadding(i.left, i.top, i.right, i.bottom)
            insets
        }

        window.attributes = window.attributes.apply {
            applyPreferredRefresh(this@PlayerActivity)
        }

        audioFocus = AudioFocusHelper(
            context = this,
            onGain = {
                if (resumeAfterTransientLoss) {
                    resumeAfterTransientLoss = false
                    try {
                        video.start()
                    } catch (_: RuntimeException) {
                    }
                }
                applyVolume()
            },
            onPause = { permanent ->
                try {
                    val playing = video.isPlaying
                    resumeAfterTransientLoss = !permanent && playing
                    if (playing) video.pause()
                } catch (_: RuntimeException) {
                }
            },
            onDuck = { duck ->
                val mp = mediaPlayerRef ?: return@AudioFocusHelper
                val vol = if (isMuted) 0f else if (duck) 0.25f else 1f
                try {
                    mp.setVolume(vol, vol)
                } catch (_: IllegalStateException) {
                }
            }
        )

        video.setOnPreparedListener { mp ->
            mediaPlayerRef = mp
            if (mp.videoWidth > 0 && mp.videoHeight > 0) {
                videoW = mp.videoWidth
                videoH = mp.videoHeight
            }
            applyVolume()
            audioFocus?.request()
            video.seekTo(position)
            video.start()
            handler.removeCallbacks(progressTick)
            handler.post(progressTick)
        }
        video.setOnCompletionListener {
            playBtn.text = "Putar"
            audioFocus?.abandon()
        }
        video.setOnErrorListener { _, _, _ ->
            toast("Video tidak dapat diputar.")
            finish()
            true
        }

        try {
            video.setVideoURI(uri)
        } catch (_: RuntimeException) {
            toast("Video tidak dapat dibuka.")
            finish()
        }
    }

    private fun applyVolume() {
        val mp = mediaPlayerRef ?: return
        val vol = if (isMuted) 0f else 1f
        try {
            mp.setVolume(vol, vol)
        } catch (_: IllegalStateException) {
        }
    }

    private fun safePipRational(): Rational {
        val raw = videoW.toFloat() / videoH.coerceAtLeast(1).toFloat()
        val clamped = raw.coerceIn(0.45f, 2.35f)
        return Rational((clamped * 100f).roundToInt(), 100)
    }

    private fun enterPip() {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            toast("PiP tidak didukung.")
            return
        }
        try {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(safePipRational())
                .build()
            if (!enterPictureInPictureMode(params)) {
                toast("PiP tidak tersedia saat ini.")
            }
        } catch (_: RuntimeException) {
            toast("PiP tidak diizinkan oleh sistem.")
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (::video.isInitialized && video.isPlaying &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        ) {
            enterPip()
        }
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPip, newConfig)
        if (::controls.isInitialized) {
            controls.visibility = if (inPip) View.GONE else View.VISIBLE
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::video.isInitialized) {
            try {
                outState.putInt("position", video.currentPosition)
            } catch (_: RuntimeException) {
            }
        }
        outState.putBoolean("muted", isMuted)
    }

    override fun onStop() {
        super.onStop()
        if (::video.isInitialized && !isInPictureInPictureMode) {
            try {
                video.pause()
            } catch (_: RuntimeException) {
            }
            audioFocus?.abandon()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        audioFocus?.abandon()
        audioFocus = null
        mediaPlayerRef = null
        if (::video.isInitialized) {
            try {
                video.stopPlayback()
            } catch (_: RuntimeException) {
            }
        }
        super.onDestroy()
    }
}
