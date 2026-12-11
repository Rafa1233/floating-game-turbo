package id.floatingturbo

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.VideoView
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

class FloatingService : Service() {

    companion object {
        const val START = "id.floatingturbo.START"
        const val STOP = "id.floatingturbo.STOP"
        const val REFRESH = "id.floatingturbo.REFRESH"
        const val VIDEO = "id.floatingturbo.VIDEO"
        const val NOTES = "id.floatingturbo.NOTES"

        @Volatile
        var running: Boolean = false
            private set
    }

    private lateinit var wm: WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val appExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private var bubble: TextView? = null
    private var bp: WindowManager.LayoutParams? = null
    private var leftEdge = false
    private var tucked = false

    private var panel: View? = null
    private var pp: WindowManager.LayoutParams? = null
    private var cachedApps: List<AppEntry> = emptyList()
    private var searchQuery: String = ""

    private var notesBox: View? = null
    private var np: WindowManager.LayoutParams? = null
    private var notesEditable = true

    private var videoBox: FrameLayout? = null
    private var vp: WindowManager.LayoutParams? = null
    private var player: VideoView? = null
    private var mediaPlayerRef: MediaPlayer? = null
    private var videoWidth = 16
    private var videoHeight = 9
    private var isMuted = false
    private var isVideoMinimized = false
    private var controlsVisible = true
    private var userSeeking = false
    private var resumeAfterTransientLoss = false
    private var audioFocus: AudioFocusHelper? = null

    private var controlsOverlay: FrameLayout? = null
    private var videoBottomBar: LinearLayout? = null
    private var videoMinBtn: TextView? = null
    private var videoFullBtn: TextView? = null
    private var videoPlayBtn: TextView? = null
    private var videoMuteBtn: TextView? = null
    private var videoTimeLabel: TextView? = null
    private var videoSeekBar: SeekBar? = null

    private val tuckRunnable = Runnable { tuckBubble() }
    private val autoHideControlsRunnable = Runnable { setVideoControlsVisible(false) }

    private val permissionCheck = object : Runnable {
        override fun run() {
            if (!Settings.canDrawOverlays(this@FloatingService)) {
                stopSelf()
            } else {
                handler.postDelayed(this, 2000)
            }
        }
    }

    private val videoProgressTick = object : Runnable {
        override fun run() {
            val v = player ?: return
            try {
                val dur = v.duration.coerceAtLeast(0)
                val pos = v.currentPosition.coerceAtLeast(0)
                if (!userSeeking && dur > 0) {
                    videoSeekBar?.max = dur
                    videoSeekBar?.progress = pos.coerceAtMost(dur)
                }
                videoTimeLabel?.text = "${formatTimeMs(pos)} / ${formatTimeMs(dur)}"
                videoPlayBtn?.text = if (v.isPlaying) "⏸" else "▶"
            } catch (_: RuntimeException) {
            }
            if (player != null) {
                handler.postDelayed(this, 500)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = requireNotNull(getSystemService(WindowManager::class.java))
        ShizukuBridge.init(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP || !Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val playingMedia = intent?.action == VIDEO || player != null
            ensureForeground(playingMedia)
            if (bubble == null) createBubble()
            running = true
            handler.removeCallbacks(permissionCheck)
            handler.postDelayed(permissionCheck, 2000)

            when (intent?.action) {
                VIDEO -> intent.data?.let { showVideo(it) }
                NOTES -> toggleNotes()
                REFRESH -> refreshHz()
            }
        } catch (_: RuntimeException) {
            toast("Overlay tidak dapat dimulai atau izin berubah.")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun ensureForeground(playingMedia: Boolean) {
        val manager = requireNotNull(getSystemService(NotificationManager::class.java))
        manager.createNotificationChannel(
            NotificationChannel("floating", "Floating controls", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this,
            2,
            Intent(this, FloatingService::class.java).setAction(STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(this, "floating")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Game Turbo aktif")
            .setContentText("Ketuk untuk pengaturan atau hentikan layanan.")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    "Hentikan",
                    stop
                ).build()
            )
            .build()

        val mediaType = if (playingMedia) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                10,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or mediaType
            )
        } else if (playingMedia) {
            startForeground(10, notification, mediaType)
        } else {
            startForeground(10, notification, 0)
        }
    }

    private fun screen(): Rect {
        val m = wm.currentWindowMetrics
        val i = m.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        )
        return Rect(
            0,
            0,
            max(dp(48), m.bounds.width() - i.left - i.right),
            max(dp(48), m.bounds.height() - i.top - i.bottom)
        )
    }

    @SuppressLint("RtlHardcoded")
    private fun baseParams(w: Int, h: Int, focusable: Boolean = false): WindowManager.LayoutParams {
        val baseFlags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            if (focusable) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        return WindowManager.LayoutParams(
            w,
            h,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            baseFlags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            applyPreferredRefresh(this@FloatingService)
            if (focusable) {
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            }
        }
    }

    private fun update(view: View?, p: WindowManager.LayoutParams?) {
        if (view == null || p == null) return
        try {
            wm.updateViewLayout(view, p)
        } catch (_: RuntimeException) {
            if (!Settings.canDrawOverlays(this)) stopSelf()
        }
    }

    private fun remove(view: View?) {
        if (view != null) {
            try {
                wm.removeViewImmediate(view)
            } catch (_: RuntimeException) {
            }
        }
    }

    private fun clamp(p: WindowManager.LayoutParams) {
        val s = screen()
        p.width = p.width.coerceIn(1, s.width())
        p.height = p.height.coerceIn(1, s.height())
        p.x = p.x.coerceIn(0, max(0, s.width() - p.width))
        p.y = p.y.coerceIn(0, max(0, s.height() - p.height))
    }

    private fun setWindowFocusable(view: View?, p: WindowManager.LayoutParams?, focusable: Boolean) {
        if (view == null || p == null) return
        p.flags = if (focusable) {
            p.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            p.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        p.softInputMode = if (focusable) {
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        } else {
            WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED
        }
        update(view, p)
    }

    private fun hideKeyboard(view: View?) {
        if (view == null) return
        try {
            getSystemService(InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(view.windowToken, 0)
        } catch (_: RuntimeException) {
        }
    }

    private fun showKeyboard(editText: EditText) {
        editText.requestFocus()
        handler.post {
            try {
                getSystemService(InputMethodManager::class.java)
                    ?.showSoftInput(editText, InputMethodManager.SHOW_IMPLICIT)
            } catch (_: RuntimeException) {
            }
        }
    }

    private fun scheduleTuck() {
        handler.removeCallbacks(tuckRunnable)
        if (panel == null) handler.postDelayed(tuckRunnable, 2000)
    }

    private fun snapBubble() {
        val p = bp ?: return
        val s = screen()
        leftEdge = p.x + p.width / 2 < s.width() / 2
        p.x = if (leftEdge) 0 else s.width() - p.width
        clamp(p)
        update(bubble, p)
    }

    private fun tuckBubble() {
        val p = bp ?: return
        if (panel != null) return
        tucked = true
        p.width = dp(8)
        p.height = dp(64)
        p.x = if (leftEdge) 0 else screen().width() - p.width
        bubble?.apply {
            text = ""
            alpha = 0.65f
            background = rounded(0xEEFFFFFF.toInt(), 4, 0x440F172A, 1)
        }
        clamp(p)
        update(bubble, p)
    }

    private fun expandBubble() {
        val p = bp ?: return
        tucked = false
        p.width = dp(48)
        p.height = dp(48)
        p.x = if (leftEdge) 0 else screen().width() - p.width
        bubble?.apply {
            text = "⚡"
            textSize = 18f
            setTextColor(TurboColors.textPrimary)
            alpha = 0.96f
            background = rounded(0xF8FFFFFF.toInt(), 24, TurboColors.stroke, 1)
        }
        clamp(p)
        update(bubble, p)
    }

    private fun createBubble() {
        val s = screen()
        val p = baseParams(dp(48), dp(48)).apply {
            x = s.width() - dp(48)
            y = s.height() / 3
        }
        val v = TextView(this).apply {
            text = "⚡"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(TurboColors.textPrimary)
            background = rounded(0xF8FFFFFF.toInt(), 24, TurboColors.stroke, 1)
            contentDescription = "Buka Game Turbo"
            isClickable = true
            setOnClickListener {
                if (panel == null) showPanel() else closePanel()
            }
        }
        bp = p
        bubble = v
        attachDrag(
            handle = v,
            targetView = v,
            p = p,
            onDown = {
                handler.removeCallbacks(tuckRunnable)
                if (tucked) expandBubble()
            },
            onEnd = {
                snapBubble()
                scheduleTuck()
            }
        )
        clamp(p)
        wm.addView(v, p)
        scheduleTuck()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDrag(
        handle: View,
        targetView: View,
        p: WindowManager.LayoutParams,
        onDown: () -> Unit = {},
        onEnd: () -> Unit = {}
    ) {
        var startX = 0f
        var startY = 0f
        var oldX = 0
        var oldY = 0
        var moved = false
        handle.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    onDown()
                    startX = event.rawX
                    startY = event.rawY
                    oldX = p.x
                    oldY = p.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startX
                    val dy = event.rawY - startY
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    if (moved) {
                        p.x = oldX + dx.toInt()
                        p.y = oldY + dy.toInt()
                        clamp(p)
                        update(targetView, p)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) v.performClick()
                    onEnd()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    onEnd()
                    true
                }
                else -> true
            }
        }
    }

    private fun launchSelectedApp(entry: AppEntry) {
        val useShizuku = prefs().getBoolean("shizukuFreeform", true)
        val tryFreeform = prefs().getBoolean("freeform", true)
        if (useShizuku && ShizukuBridge.isReady()) {
            ShizukuBridge.launchFreeform(this, entry) {
                launchApp(entry, tryFreeform)
            }
        } else {
            launchApp(entry, tryFreeform)
        }
    }

    private fun closePanel() {
        hideKeyboard(panel)
        remove(panel)
        panel = null
        pp = null
        searchQuery = ""
        scheduleTuck()
    }

    private fun showPanel() {
        if (!Settings.canDrawOverlays(this)) return
        handler.removeCallbacks(tuckRunnable)
        expandBubble()
        closePanel()
        handler.removeCallbacks(tuckRunnable)

        val root = column().apply {
            background = rounded(0xFAFFFFFF.toInt(), 20, TurboColors.stroke, 1)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }

        val header = row()
        header.addView(
            label("⚡ GAME TURBO", 15f, TurboColors.textPrimary, bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        val closeBtn = TextView(this).apply {
            text = "×"
            textSize = 18f
            setTextColor(TurboColors.textPrimary)
            gravity = Gravity.CENTER
            background = rounded(TurboColors.cardAlt, 14)
            setPadding(dp(10), dp(2), dp(10), dp(2))
            setOnClickListener { closePanel() }
        }
        header.addView(closeBtn)
        root.addView(header)

        val shizukuTag = if (ShizukuBridge.isReady()) "Shizuku ON" else "Shizuku OFF"
        val telemetry = label(
            "${ramMetric()}  •  ${batteryMetric()}  •  ${activeHzText()}  •  $shizukuTag",
            10.5f,
            TurboColors.accentDark,
            bold = true
        ).apply {
            setPadding(0, dp(4), 0, dp(8))
        }
        root.addView(telemetry)

        val quickRow = row().apply {
            setPadding(0, 0, 0, dp(8))
        }
        fun quickTile(iconText: String, titleText: String, active: Boolean = false, action: () -> Unit) {
            val tile = column().apply {
                gravity = Gravity.CENTER
                background = rounded(
                    if (active) TurboColors.accentSoft else TurboColors.card,
                    12,
                    if (active) TurboColors.accentStroke else TurboColors.stroke,
                    1
                )
                setPadding(dp(6), dp(8), dp(6), dp(8))
                isClickable = true
                setOnClickListener { action() }
            }
            tile.addView(label(iconText, 15f, TurboColors.textPrimary).apply { gravity = Gravity.CENTER })
            tile.addView(
                label(
                    titleText,
                    10.5f,
                    if (active) TurboColors.accentDark else TurboColors.textMuted,
                    bold = active
                ).apply { gravity = Gravity.CENTER }
            )
            quickRow.addView(
                tile,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(5)
                }
            )
        }

        quickTile("📝", "Catatan") {
            closePanel()
            toggleNotes()
        }
        quickTile("🎬", "Video") {
            closePanel()
            try {
                startActivity(
                    Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: RuntimeException) {
            }
        }
        val hzActive = prefs().getBoolean("highHz", false)
        quickTile("⚡", if (hzActive) "120Hz ON" else "120Hz", hzActive) {
            val next = !prefs().getBoolean("highHz", false)
            prefs().edit().putBoolean("highHz", next).apply()
            refreshHz()
            toast(if (next) "Prioritas hingga 120 Hz aktif" else "Refresh rate standar")
            showPanel()
        }
        quickTile("⚙", "Atur") {
            closePanel()
            try {
                startActivity(
                    Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: RuntimeException) {
            }
        }
        root.addView(quickRow)

        val searchRow = row().apply {
            background = rounded(TurboColors.card, 12, TurboColors.stroke, 1)
            setPadding(dp(10), dp(2), dp(6), dp(2))
        }
        lateinit var searchBox: EditText
        val clearBtn = TextView(this).apply {
            text = "✕"
            textSize = 13f
            setTextColor(TurboColors.textMuted)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            visibility = View.GONE
            setOnClickListener {
                searchBox.setText("")
                hideKeyboard(searchBox)
                setWindowFocusable(panel, pp, false)
            }
        }
        searchBox = EditText(this).apply {
            hint = "Cari game atau aplikasi..."
            setHintTextColor(TurboColors.textMuted)
            setTextColor(TurboColors.textPrimary)
            textSize = 12.5f
            background = null
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
            setPadding(0, dp(7), 0, dp(7))
            setOnClickListener {
                setWindowFocusable(panel, pp, true)
                showKeyboard(this)
            }
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    setWindowFocusable(panel, pp, true)
                    showKeyboard(this)
                }
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_SEARCH) {
                    hideKeyboard(this)
                    clearFocus()
                    setWindowFocusable(panel, pp, false)
                    true
                } else {
                    false
                }
            }
        }
        searchRow.addView(searchBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        searchRow.addView(clearBtn)
        root.addView(
            searchRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        )

        val gridContainer = column()
        gridContainer.addView(label("Memuat aplikasi...", 12f, TurboColors.textMuted))
        val scroll = ScrollView(this).apply { addView(gridContainer) }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(
            label("Ketuk ikon untuk buka • Tahan untuk favorit ★", 10f, TurboColors.textMuted).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, 0)
            }
        )

        fun renderApps() {
            gridContainer.removeAllViews()
            val fav = prefs().getStringSet("favorites", emptySet())?.toSet() ?: emptySet()
            val q = searchQuery.trim().lowercase(Locale.getDefault())
            val filtered = cachedApps.filter {
                q.isEmpty() || it.title.lowercase(Locale.getDefault()).contains(q)
            }.sortedByDescending { it.component.flattenToString() in fav }

            if (filtered.isEmpty()) {
                gridContainer.addView(label("Tidak ada aplikasi yang cocok.", 12f, TurboColors.textMuted))
                return
            }

            filtered.chunked(3).forEach { chunk ->
                val rowLine = row().apply {
                    gravity = Gravity.TOP
                    setPadding(0, 0, 0, dp(6))
                }
                for (i in 0 until 3) {
                    if (i >= chunk.size) {
                        rowLine.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
                        continue
                    }
                    val entry = chunk[i]
                    val key = entry.component.flattenToString()
                    val isFav = key in fav

                    val tile = column().apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        background = rounded(
                            if (isFav) TurboColors.accentSoft else TurboColors.card,
                            14,
                            if (isFav) TurboColors.accentStroke else TurboColors.stroke,
                            1
                        )
                        setPadding(dp(6), dp(8), dp(6), dp(8))
                        isClickable = true
                        setOnClickListener {
                            closePanel()
                            launchSelectedApp(entry)
                        }
                        setOnLongClickListener {
                            val next = (prefs().getStringSet("favorites", emptySet()) ?: emptySet())
                                .toMutableSet()
                            if (!next.add(key)) next.remove(key)
                            prefs().edit().putStringSet("favorites", next).apply()
                            renderApps()
                            true
                        }
                    }

                    val iconBox = FrameLayout(this)
                    val iconView = ImageView(this).apply {
                        if (entry.icon != null) {
                            setImageDrawable(entry.icon)
                        } else {
                            setImageResource(android.R.drawable.sym_def_app_icon)
                        }
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    }
                    iconBox.addView(
                        iconView,
                        FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER)
                    )
                    if (isFav) {
                        val star = TextView(this).apply {
                            text = "★"
                            textSize = 11f
                            setTextColor(TurboColors.gold)
                        }
                        iconBox.addView(
                            star,
                            FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                Gravity.TOP or Gravity.END
                            )
                        )
                    }
                    tile.addView(iconBox, LinearLayout.LayoutParams(dp(44), dp(44)))
                    val titleView = TextView(this).apply {
                        text = entry.title
                        textSize = 11f
                        setTextColor(TurboColors.textPrimary)
                        gravity = Gravity.CENTER
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(0, dp(4), 0, 0)
                    }
                    tile.addView(titleView)

                    rowLine.addView(
                        tile,
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (i < 2) marginEnd = dp(6)
                        }
                    )
                }
                gridContainer.addView(rowLine)
            }
        }

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString() ?: ""
                clearBtn.visibility = if (searchQuery.isEmpty()) View.GONE else View.VISIBLE
                if (cachedApps.isNotEmpty()) renderApps()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        val s = screen()
        val p = baseParams(minOf(dp(300), s.width()), minOf(dp(440), s.height())).apply {
            x = if (leftEdge) dp(8) else max(0, s.width() - width - dp(8))
            y = (bp?.y ?: dp(40)).coerceAtMost(max(0, s.height() - height))
        }
        try {
            wm.addView(root, p)
            panel = root
            pp = p
        } catch (_: RuntimeException) {
            toast("Panel tidak dapat dibuka.")
            scheduleTuck()
            return
        }

        if (cachedApps.isNotEmpty()) {
            renderApps()
        } else {
            appExecutor.execute {
                val loaded = try {
                    loadInstalledApps()
                } catch (_: RuntimeException) {
                    emptyList()
                }
                handler.post {
                    cachedApps = loaded
                    if (panel === root) renderApps()
                }
            }
        }
    }

    private fun toggleNotes() {
        if (notesBox != null) closeNotes() else showNotes()
    }

    private fun closeNotes() {
        hideKeyboard(notesBox)
        remove(notesBox)
        notesBox = null
        np = null
    }

    private fun showNotes() {
        if (!Settings.canDrawOverlays(this)) return
        closeNotes()
        notesEditable = true

        val root = column().apply {
            background = rounded(0xFAFFFFFF.toInt(), 16, TurboColors.stroke, 1)
            setPadding(dp(10), dp(8), dp(10), dp(10))
        }

        val header = row()
        val dragHandle = label("↔ Catatan", 13f, TurboColors.accentDark, bold = true).apply {
            isClickable = true
        }
        header.addView(dragHandle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        lateinit var noteInput: EditText
        val modeBtn = TextView(this).apply {
            text = "✎ Ketik"
            textSize = 11.5f
            setTextColor(Color.WHITE)
            background = rounded(TurboColors.accent, 10)
            setPadding(dp(9), dp(5), dp(9), dp(5))
        }
        modeBtn.setOnClickListener {
            notesEditable = !notesEditable
            if (notesEditable) {
                modeBtn.text = "✎ Ketik"
                modeBtn.setTextColor(Color.WHITE)
                modeBtn.background = rounded(TurboColors.accent, 10)
                setWindowFocusable(notesBox, np, true)
                showKeyboard(noteInput)
            } else {
                modeBtn.text = "🔒 Kunci"
                modeBtn.setTextColor(TurboColors.textPrimary)
                modeBtn.background = rounded(TurboColors.cardAlt, 10)
                hideKeyboard(noteInput)
                noteInput.clearFocus()
                setWindowFocusable(notesBox, np, false)
            }
        }
        header.addView(modeBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(6) })

        val clearBtn = TextView(this).apply {
            text = "🗑"
            textSize = 14f
            setTextColor(TurboColors.textMuted)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener {
                noteInput.setText("")
                prefs().edit().putString("floating_note", "").apply()
            }
        }
        header.addView(clearBtn)

        val closeBtn = TextView(this).apply {
            text = "×"
            textSize = 18f
            setTextColor(TurboColors.textPrimary)
            setPadding(dp(10), dp(2), dp(6), dp(2))
            setOnClickListener { closeNotes() }
        }
        header.addView(closeBtn)
        root.addView(header)

        noteInput = EditText(this).apply {
            hint = "Tulis catatan atau strategi di sini..."
            setHintTextColor(TurboColors.textMuted)
            setTextColor(TurboColors.textPrimary)
            textSize = 13f
            gravity = Gravity.TOP or Gravity.START
            background = rounded(TurboColors.card, 12, TurboColors.stroke, 1)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setText(prefs().getString("floating_note", "") ?: "")
            setOnClickListener {
                if (!notesEditable) {
                    notesEditable = true
                    modeBtn.text = "✎ Ketik"
                    modeBtn.setTextColor(Color.WHITE)
                    modeBtn.background = rounded(TurboColors.accent, 10)
                }
                setWindowFocusable(notesBox, np, true)
                showKeyboard(this)
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    prefs().edit().putString("floating_note", s?.toString() ?: "").apply()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        root.addView(
            noteInput,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply { topMargin = dp(6) }
        )

        val s = screen()
        val p = baseParams(minOf(dp(280), s.width()), minOf(dp(210), s.height()), focusable = true).apply {
            x = dp(12)
            y = dp(84)
        }
        notesBox = root
        np = p
        attachDrag(dragHandle, root, p)
        try {
            clamp(p)
            wm.addView(root, p)
        } catch (_: RuntimeException) {
            closeNotes()
            toast("Catatan melayang tidak dapat dibuka.")
        }
    }

    private fun closeVideo() {
        handler.removeCallbacks(videoProgressTick)
        handler.removeCallbacks(autoHideControlsRunnable)
        audioFocus?.abandon()
        audioFocus = null
        mediaPlayerRef = null
        try {
            player?.stopPlayback()
        } catch (_: RuntimeException) {
        }
        remove(videoBox)
        player = null
        videoBox = null
        vp = null
        controlsOverlay = null
        videoBottomBar = null
        videoMinBtn = null
        videoFullBtn = null
        videoPlayBtn = null
        videoMuteBtn = null
        videoTimeLabel = null
        videoSeekBar = null
        if (running) {
            try {
                ensureForeground(false)
            } catch (_: RuntimeException) {
            }
        }
    }

    private fun computeAspectSize(targetWidth: Int): Pair<Int, Int> {
        val s = screen()
        val safeW = max(1, videoWidth)
        val safeH = max(1, videoHeight)
        val aspect = safeW.toFloat() / safeH.toFloat()
        val minW = dp(120).coerceAtMost(s.width())

        var w = targetWidth.coerceIn(minW, s.width())
        var h = (w / aspect).roundToInt().coerceAtLeast(dp(72))
        if (h > s.height()) {
            h = s.height()
            w = (h * aspect).roundToInt().coerceIn(minW, s.width())
        }
        return w to h
    }

    private fun applyVideoFullFit() {
        val p = vp ?: return
        val s = screen()
        isVideoMinimized = false
        val (w, h) = computeAspectSize(s.width())
        p.width = w
        p.height = h
        p.x = (s.width() - w) / 2
        p.y = (s.height() - h) / 2
        clamp(p)
        update(videoBox, p)
        updateVideoControlMode()
    }

    private fun toggleVideoMinimize() {
        val p = vp ?: return
        val s = screen()
        isVideoMinimized = !isVideoMinimized
        val targetW = if (isVideoMinimized) dp(132) else (s.width() * 0.85f).roundToInt()
        val (w, h) = computeAspectSize(targetW)
        p.width = w
        p.height = h
        if (isVideoMinimized) {
            p.x = max(0, s.width() - w - dp(10))
            p.y = dp(48)
        } else {
            p.x = (s.width() - w) / 2
            p.y = (s.height() - h) / 2
        }
        clamp(p)
        update(videoBox, p)
        updateVideoControlMode()
        setVideoControlsVisible(true)
    }

    private fun updateVideoControlMode() {
        videoMinBtn?.text = if (isVideoMinimized) "▢" else "—"
        videoFullBtn?.visibility = if (isVideoMinimized) View.GONE else View.VISIBLE
        videoBottomBar?.visibility = if (isVideoMinimized) View.GONE else View.VISIBLE
    }

    private fun setVideoControlsVisible(visible: Boolean) {
        controlsVisible = visible
        controlsOverlay?.visibility = if (visible) View.VISIBLE else View.GONE
        handler.removeCallbacks(autoHideControlsRunnable)
        if (visible && !isVideoMinimized) {
            handler.postDelayed(autoHideControlsRunnable, 3000)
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

    @SuppressLint("ClickableViewAccessibility")
    private fun showVideo(uri: Uri) {
        closePanel()
        closeVideo()
        videoWidth = 16
        videoHeight = 9
        isMuted = false
        isVideoMinimized = false
        controlsVisible = true
        resumeAfterTransientLoss = false

        try {
            ensureForeground(true)
        } catch (_: RuntimeException) {
        }

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
        }

        val video = VideoView(this)
        root.addView(
            video,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        )

        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
        }

        fun pillIcon(symbol: String, bgColor: Int = 0x77000000, action: () -> Unit): TextView =
            TextView(this).apply {
                text = symbol
                textSize = 14f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                background = rounded(bgColor, 14)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                isClickable = true
                setOnClickListener {
                    action()
                    if (controlsVisible && !isVideoMinimized) {
                        handler.removeCallbacks(autoHideControlsRunnable)
                        handler.postDelayed(autoHideControlsRunnable, 3000)
                    }
                }
            }

        val topPillRow = row().apply {
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        val minBtn = pillIcon("—") { toggleVideoMinimize() }
        val fullBtn = pillIcon("⛶") { applyVideoFullFit() }
        val closeBtn = pillIcon("×", 0x99DC2626.toInt()) { closeVideo() }
        videoMinBtn = minBtn
        videoFullBtn = fullBtn
        topPillRow.addView(minBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(6) })
        topPillRow.addView(fullBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(6) })
        topPillRow.addView(closeBtn)

        overlay.addView(
            topPillRow,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            )
        )

        val bottomBar = column().apply {
            background = rounded(0x66000000, 14)
            setPadding(dp(10), dp(4), dp(10), dp(6))
        }
        val seek = SeekBar(this).apply {
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val dur = try { video.duration.coerceAtLeast(0) } catch (_: RuntimeException) { 0 }
                        videoTimeLabel?.text = "${formatTimeMs(progress)} / ${formatTimeMs(dur)}"
                    }
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    userSeeking = true
                    handler.removeCallbacks(autoHideControlsRunnable)
                }

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    userSeeking = false
                    try {
                        video.seekTo(seekBar?.progress ?: 0)
                    } catch (_: RuntimeException) {
                    }
                    if (!isVideoMinimized) {
                        handler.postDelayed(autoHideControlsRunnable, 3000)
                    }
                }
            })
        }
        bottomBar.addView(seek)

        val ctrlRow = row()
        ctrlRow.addView(pillIcon("⏪10", Color.TRANSPARENT) {
            try {
                video.seekTo((video.currentPosition - 10_000).coerceAtLeast(0))
            } catch (_: RuntimeException) {
            }
        })
        val playBtn = pillIcon("▶", Color.TRANSPARENT) {
            try {
                if (video.isPlaying) {
                    video.pause()
                    audioFocus?.abandon()
                    videoPlayBtn?.text = "▶"
                } else {
                    audioFocus?.request()
                    video.start()
                    videoPlayBtn?.text = "⏸"
                }
            } catch (_: RuntimeException) {
            }
        }
        videoPlayBtn = playBtn
        ctrlRow.addView(playBtn)
        ctrlRow.addView(pillIcon("10⏩", Color.TRANSPARENT) {
            try {
                val dur = video.duration.coerceAtLeast(0)
                video.seekTo((video.currentPosition + 10_000).coerceAtMost(dur))
            } catch (_: RuntimeException) {
            }
        })
        val muteBtn = pillIcon("🔊", Color.TRANSPARENT) {
            isMuted = !isMuted
            videoMuteBtn?.text = if (isMuted) "🔇" else "🔊"
            applyVolume()
        }
        videoMuteBtn = muteBtn
        ctrlRow.addView(muteBtn)

        val timeLbl = label("00:00 / 00:00", 11f, Color.WHITE).apply {
            gravity = Gravity.END
        }
        videoTimeLabel = timeLbl
        ctrlRow.addView(timeLbl, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bottomBar.addView(ctrlRow)

        overlay.addView(
            bottomBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ).apply {
                leftMargin = dp(8)
                rightMargin = dp(8)
                bottomMargin = dp(8)
            }
        )

        root.addView(
            overlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        controlsOverlay = overlay
        videoBottomBar = bottomBar
        videoSeekBar = seek

        val s = screen()
        val p = baseParams(s.width(), s.height())
        videoBox = root
        player = video
        vp = p

        val scaleDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val curP = vp ?: return false
                    val oldW = curP.width
                    val oldH = curP.height
                    val centerX = curP.x + oldW / 2
                    val centerY = curP.y + oldH / 2
                    val desiredW = (oldW * detector.scaleFactor).roundToInt()
                    val (newW, newH) = computeAspectSize(desiredW)
                    curP.width = newW
                    curP.height = newH
                    curP.x = centerX - newW / 2
                    curP.y = centerY - newH / 2
                    isVideoMinimized = newW <= dp(145)
                    updateVideoControlMode()
                    clamp(curP)
                    update(videoBox, curP)
                    return true
                }
            }
        )

        var dragStartX = 0f
        var dragStartY = 0f
        var winStartX = 0
        var winStartY = 0
        var moved = false
        var wasScaling = false

        root.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            if (scaleDetector.isInProgress || event.pointerCount > 1) {
                wasScaling = true
                return@setOnTouchListener true
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartX = event.rawX
                    dragStartY = event.rawY
                    winStartX = p.x
                    winStartY = p.y
                    moved = false
                    wasScaling = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (wasScaling) {
                        dragStartX = event.rawX
                        dragStartY = event.rawY
                        winStartX = p.x
                        winStartY = p.y
                        wasScaling = false
                        return@setOnTouchListener true
                    }
                    val dx = event.rawX - dragStartX
                    val dy = event.rawY - dragStartY
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    if (moved) {
                        p.x = winStartX + dx.toInt()
                        p.y = winStartY + dy.toInt()
                        clamp(p)
                        update(root, p)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved && !wasScaling) {
                        setVideoControlsVisible(!controlsVisible)
                    }
                    wasScaling = false
                    true
                }
                else -> true
            }
        }

        audioFocus = AudioFocusHelper(
            context = this,
            onGain = {
                if (resumeAfterTransientLoss) {
                    resumeAfterTransientLoss = false
                    try {
                        player?.start()
                    } catch (_: RuntimeException) {
                    }
                }
                applyVolume()
            },
            onPause = { permanent ->
                try {
                    val wasPlaying = player?.isPlaying == true
                    resumeAfterTransientLoss = !permanent && wasPlaying
                    if (wasPlaying) player?.pause()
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

        video.setOnErrorListener { _, _, _ ->
            toast("Format video tidak didukung atau akses file berakhir.")
            closeVideo()
            true
        }
        video.setOnPreparedListener { mp ->
            if (player !== video) return@setOnPreparedListener
            mediaPlayerRef = mp
            if (mp.videoWidth > 0 && mp.videoHeight > 0) {
                videoWidth = mp.videoWidth
                videoHeight = mp.videoHeight
            }
            applyVideoFullFit()
            applyVolume()
            audioFocus?.request()
            video.start()
            setVideoControlsVisible(true)
            handler.removeCallbacks(videoProgressTick)
            handler.post(videoProgressTick)
        }
        video.setOnCompletionListener {
            videoPlayBtn?.text = "▶"
            audioFocus?.abandon()
            setVideoControlsVisible(true)
        }

        try {
            clamp(p)
            wm.addView(root, p)
            applyVideoFullFit()
            video.setVideoURI(uri)
        } catch (_: RuntimeException) {
            closeVideo()
            toast("Video tidak dapat dibuka.")
        }
    }

    private fun refreshHz() {
        listOf(bubble to bp, panel to pp, notesBox to np, videoBox to vp).forEach { (view, p) ->
            if (p != null) {
                p.applyPreferredRefresh(this)
                update(view, p)
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        closePanel()
        bp?.let {
            val s = screen()
            it.y = it.y.coerceIn(0, max(0, s.height() - it.height))
        }
        snapBubble()
        np?.let {
            clamp(it)
            update(notesBox, it)
        }
        if (videoBox != null && !isVideoMinimized) {
            applyVideoFullFit()
        } else {
            vp?.let {
                clamp(it)
                update(videoBox, it)
            }
        }
        scheduleTuck()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND && panel == null) {
            cachedApps = emptyList()
        }
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        closePanel()
        closeNotes()
        closeVideo()
        remove(bubble)
        bubble = null
        bp = null
        cachedApps = emptyList()
        appExecutor.shutdownNow()
        ShizukuBridge.unbind(applicationContext)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
