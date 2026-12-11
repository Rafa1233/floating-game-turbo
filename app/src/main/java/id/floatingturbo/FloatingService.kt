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
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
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

    private var videoBox: LinearLayout? = null
    private var vp: WindowManager.LayoutParams? = null
    private var player: VideoView? = null
    private var mediaPlayerRef: MediaPlayer? = null
    private var videoSize = 0
    private var videoWidth = 16
    private var videoHeight = 9
    private var isMuted = false
    private var controlsVisible = true
    private var userSeeking = false
    private var resumeAfterTransientLoss = false
    private var audioFocus: AudioFocusHelper? = null

    private var videoTopBar: LinearLayout? = null
    private var videoBottomBar: LinearLayout? = null
    private var videoPlayBtn: TextView? = null
    private var videoMuteBtn: TextView? = null
    private var videoTimeLabel: TextView? = null
    private var videoSeekBar: SeekBar? = null

    private val tuckRunnable = Runnable { tuckBubble() }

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
            .setContentTitle("Floating Game Turbo aktif")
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
        if (panel == null) handler.postDelayed(tuckRunnable, 2500)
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
        p.width = dp(27)
        bubble?.text = if (leftEdge) "›" else "‹"
        p.x = if (leftEdge) 0 else screen().width() - p.width
        clamp(p)
        update(bubble, p)
    }

    private fun expandBubble() {
        val p = bp ?: return
        tucked = false
        p.width = dp(54)
        bubble?.text = "GT"
        p.x = if (leftEdge) 0 else screen().width() - p.width
        clamp(p)
        update(bubble, p)
    }

    private fun createBubble() {
        val s = screen()
        val p = baseParams(dp(54), dp(54)).apply {
            x = s.width() - dp(54)
            y = s.height() / 3
        }
        val v = TextView(this).apply {
            text = "GT"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = rounded(TurboColors.accentDark, 27, TurboColors.accent, 2)
            contentDescription = "Buka Floating Game Turbo"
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
            background = rounded(TurboColors.bg, 18, TurboColors.accent, 1)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }

        val header = row()
        header.addView(
            label("⚡ GAME TURBO", 17f, TurboColors.accent, bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        header.addView(turboButton("×", TurboColors.cardAlt) { closePanel() })
        root.addView(header)

        val telemetry = label("${memoryInfo()}  •  ${batteryInfo()}", 11f, TurboColors.textMuted)
        root.addView(telemetry)

        val quickRow = row().apply { setPadding(0, dp(4), 0, dp(6)) }
        quickRow.addView(
            turboButton("📝 Catatan", TurboColors.card) {
                closePanel()
                toggleNotes()
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
        )
        quickRow.addView(
            turboButton("⚙ Pengaturan", TurboColors.card) {
                closePanel()
                try {
                    startActivity(
                        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } catch (_: RuntimeException) {
                    toast("Buka aplikasi dari launcher.")
                }
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        root.addView(quickRow)

        val searchRow = row().apply {
            background = rounded(TurboColors.card, 12, TurboColors.stroke, 1)
            setPadding(dp(8), dp(2), dp(6), dp(2))
        }
        lateinit var searchBox: EditText
        val clearBtn = TextView(this).apply {
            text = "✕"
            textSize = 14f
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
            hint = "Ketuk untuk cari aplikasi..."
            setHintTextColor(TurboColors.textMuted)
            setTextColor(Color.WHITE)
            textSize = 13f
            background = null
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
            setPadding(dp(4), dp(8), dp(4), dp(8))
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
        searchRow.addView(
            searchBox,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        searchRow.addView(clearBtn)
        root.addView(
            searchRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        )

        val appList = column()
        val loadingLabel = label("Memuat daftar aplikasi...", 12f, TurboColors.textMuted)
        appList.addView(loadingLabel)
        val scroll = ScrollView(this).apply { addView(appList) }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(
            label("Ketuk untuk buka • Tahan nama untuk favorit ★", 11f, TurboColors.textMuted)
        )

        fun renderApps() {
            appList.removeAllViews()
            val fav = prefs().getStringSet("favorites", emptySet())?.toSet() ?: emptySet()
            val q = searchQuery.trim().lowercase(Locale.getDefault())
            val filtered = cachedApps.filter {
                q.isEmpty() || it.title.lowercase(Locale.getDefault()).contains(q)
            }.sortedByDescending { it.component.flattenToString() in fav }

            if (filtered.isEmpty()) {
                appList.addView(label("Tidak ada aplikasi yang cocok.", 13f, TurboColors.textMuted))
                return
            }

            filtered.forEach { entry ->
                val key = entry.component.flattenToString()
                val isFav = key in fav
                val itemRow = row().apply {
                    background = rounded(
                        if (isFav) TurboColors.cardAlt else TurboColors.card,
                        12,
                        if (isFav) TurboColors.accentDark else TurboColors.stroke,
                        1
                    )
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                    isClickable = true
                    setOnClickListener {
                        closePanel()
                        launchApp(entry, prefs().getBoolean("freeform", true))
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
                val iconView = ImageView(this).apply {
                    if (entry.icon != null) {
                        setImageDrawable(entry.icon)
                    } else {
                        setImageResource(android.R.drawable.sym_def_app_icon)
                    }
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
                itemRow.addView(
                    iconView,
                    LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(10) }
                )
                val titleView = TextView(this).apply {
                    text = entry.title
                    textSize = 14f
                    setTextColor(Color.WHITE)
                    maxLines = 1
                }
                itemRow.addView(
                    titleView,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                )
                if (isFav) {
                    itemRow.addView(
                        TextView(this).apply {
                            text = "★"
                            textSize = 15f
                            setTextColor(TurboColors.gold)
                            setPadding(dp(6), 0, 0, 0)
                        }
                    )
                }
                appList.addView(
                    itemRow,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(6) }
                )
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
        val p = baseParams(minOf(dp(330), s.width()), minOf(dp(470), s.height())).apply {
            x = if (leftEdge) 0 else s.width() - width
            y = (bp?.y ?: 0).coerceAtMost(max(0, s.height() - height))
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
            background = rounded(TurboColors.bg, 16, TurboColors.accent, 1)
            setPadding(dp(10), dp(8), dp(10), dp(10))
        }

        val header = row()
        val dragHandle = label("↔ Catatan Melayang", 13f, TurboColors.accent, bold = true).apply {
            isClickable = true
        }
        header.addView(dragHandle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        lateinit var noteInput: EditText
        val modeBtn = TextView(this).apply {
            text = "✎ Ketik"
            textSize = 12f
            setTextColor(Color.WHITE)
            background = rounded(TurboColors.accentDark, 10)
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        modeBtn.setOnClickListener {
            notesEditable = !notesEditable
            if (notesEditable) {
                modeBtn.text = "✎ Ketik"
                modeBtn.background = rounded(TurboColors.accentDark, 10)
                setWindowFocusable(notesBox, np, true)
                showKeyboard(noteInput)
            } else {
                modeBtn.text = "🔒 Kunci"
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
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setOnClickListener {
                noteInput.setText("")
                prefs().edit().putString("floating_note", "").apply()
            }
        }
        header.addView(clearBtn)

        val closeBtn = TextView(this).apply {
            text = "×"
            textSize = 18f
            setTextColor(Color.WHITE)
            setPadding(dp(10), dp(4), dp(8), dp(4))
            setOnClickListener { closeNotes() }
        }
        header.addView(closeBtn)
        root.addView(header)

        noteInput = EditText(this).apply {
            hint = "Tulis catatan game, build item, atau pengingat di sini..."
            setHintTextColor(TurboColors.textMuted)
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.TOP or Gravity.START
            background = rounded(TurboColors.card, 12, TurboColors.stroke, 1)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setText(prefs().getString("floating_note", "") ?: "")
            setOnClickListener {
                if (!notesEditable) {
                    notesEditable = true
                    modeBtn.text = "✎ Ketik"
                    modeBtn.background = rounded(TurboColors.accentDark, 10)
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
        root.addView(
            label("Klik '🔒 Kunci' agar sentuhan game tetap lancar tanpa keyboard.", 10f, TurboColors.textMuted)
        )

        val s = screen()
        val p = baseParams(minOf(dp(290), s.width()), minOf(dp(220), s.height()), focusable = true).apply {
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
        videoTopBar = null
        videoBottomBar = null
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

    private fun sizeVideo() {
        val p = vp ?: return
        val s = screen()
        val safeW = max(1, videoWidth)
        val safeH = max(1, videoHeight)
        val aspect = safeW.toFloat() / safeH.toFloat()
        val barsHeight = if (controlsVisible) dp(84) else 0

        val targetW = when (videoSize) {
            0 -> minOf(dp(280), s.width())
            1 -> (s.width() * 0.80f).roundToInt().coerceAtLeast(dp(220))
            else -> s.width()
        }
        val idealVideoH = (targetW / aspect).roundToInt()
        val totalH = (idealVideoH + barsHeight).coerceIn(dp(140), s.height())
        val finalW = if (idealVideoH + barsHeight > s.height()) {
            val availVideoH = max(dp(90), s.height() - barsHeight)
            (availVideoH * aspect).roundToInt().coerceIn(dp(160), s.width())
        } else {
            targetW
        }

        p.width = finalW
        p.height = totalH
        if (videoSize == 2) {
            p.x = (s.width() - p.width) / 2
            p.y = (s.height() - p.height) / 2
        }
        clamp(p)
        update(videoBox, p)
    }

    private fun applyVolume() {
        val mp = mediaPlayerRef ?: return
        val vol = if (isMuted) 0f else 1f
        try {
            mp.setVolume(vol, vol)
        } catch (_: IllegalStateException) {
        }
    }

    private fun toggleControlsVisibility() {
        controlsVisible = !controlsVisible
        val vis = if (controlsVisible) View.VISIBLE else View.GONE
        videoTopBar?.visibility = vis
        videoBottomBar?.visibility = vis
        sizeVideo()
    }

    private fun showVideo(uri: Uri) {
        closePanel()
        closeVideo()
        videoSize = 0
        videoWidth = 16
        videoHeight = 9
        isMuted = false
        controlsVisible = true
        resumeAfterTransientLoss = false

        try {
            ensureForeground(true)
        } catch (_: RuntimeException) {
        }

        val root = column().apply {
            background = rounded(Color.BLACK, 12, TurboColors.stroke, 1)
        }

        val topBar = row().apply {
            setBackgroundColor(0xCC0A101C.toInt())
            setPadding(dp(8), dp(4), dp(6), dp(4))
        }
        val handle = label("↔ Geser", 13f, TurboColors.accent, bold = true).apply {
            contentDescription = "Geser video"
            isClickable = true
        }
        topBar.addView(handle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        fun miniBtn(textLabel: String, action: () -> Unit): TextView = TextView(this).apply {
            text = textLabel
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            isClickable = true
            setOnClickListener { action() }
        }

        topBar.addView(miniBtn("⛶") {
            videoSize = (videoSize + 1) % 3
            sizeVideo()
        })
        topBar.addView(miniBtn("👁") { toggleControlsVisibility() })
        topBar.addView(miniBtn("×") { closeVideo() })
        root.addView(topBar)
        videoTopBar = topBar

        val video = VideoView(this)
        val frame = FrameLayout(this).apply {
            addView(
                video,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER
                )
            )
            setOnClickListener {
                if (!controlsVisible) toggleControlsVisibility()
            }
        }
        root.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val bottomBar = column().apply {
            setBackgroundColor(0xCC0A101C.toInt())
            setPadding(dp(8), dp(2), dp(8), dp(6))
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
                }

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    userSeeking = false
                    try {
                        video.seekTo(seekBar?.progress ?: 0)
                    } catch (_: RuntimeException) {
                    }
                }
            })
        }
        bottomBar.addView(seek)

        val ctrlRow = row()
        ctrlRow.addView(miniBtn("⏪10") {
            try {
                video.seekTo((video.currentPosition - 10_000).coerceAtLeast(0))
            } catch (_: RuntimeException) {
            }
        })
        val playBtn = miniBtn("▶") {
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
        ctrlRow.addView(miniBtn("10⏩") {
            try {
                val dur = video.duration.coerceAtLeast(0)
                video.seekTo((video.currentPosition + 10_000).coerceAtMost(dur))
            } catch (_: RuntimeException) {
            }
        })
        val muteBtn = miniBtn("🔊") {
            isMuted = !isMuted
            videoMuteBtn?.text = if (isMuted) "🔇" else "🔊"
            applyVolume()
        }
        videoMuteBtn = muteBtn
        ctrlRow.addView(muteBtn)

        val timeLbl = label("00:00 / 00:00", 11f, TurboColors.textMuted).apply {
            gravity = Gravity.END
        }
        videoTimeLabel = timeLbl
        ctrlRow.addView(timeLbl, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bottomBar.addView(ctrlRow)

        root.addView(bottomBar)
        videoBottomBar = bottomBar
        videoSeekBar = seek

        val p = baseParams(dp(280), dp(240)).apply {
            x = dp(10)
            y = dp(72)
        }
        videoBox = root
        player = video
        vp = p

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
                sizeVideo()
            }
            applyVolume()
            audioFocus?.request()
            video.start()
            handler.removeCallbacks(videoProgressTick)
            handler.post(videoProgressTick)
        }
        video.setOnCompletionListener {
            videoPlayBtn?.text = "▶"
            audioFocus?.abandon()
        }

        attachDrag(handle, root, p)
        try {
            clamp(p)
            wm.addView(root, p)
            sizeVideo()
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
        sizeVideo()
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
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
