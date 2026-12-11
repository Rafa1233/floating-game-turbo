package id.floatingturbo

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var serviceBadge: TextView
    private lateinit var ramMetricView: TextView
    private lateinit var batMetricView: TextView
    private lateinit var hzMetricView: TextView
    private lateinit var overlayChip: TextView
    private lateinit var notifChip: TextView
    private lateinit var shizukuStatusView: TextView
    private lateinit var shizukuDiagView: TextView
    private lateinit var hzCardSub: TextView
    private lateinit var toggleTurboBtn: TextView
    private var videoModePip = false

    private val handler = Handler(Looper.getMainLooper())
    private val shizukuPoll = object : Runnable {
        override fun run() {
            if (!ShizukuBridge.isReady()) {
                ShizukuBridge.init(applicationContext)
                refreshStatus()
            }
            handler.postDelayed(this, 1200)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        videoModePip = savedInstanceState?.getBoolean("pip") ?: false
        ShizukuBridge.init(applicationContext) { refreshStatus() }

        val root = column().apply {
            setBackgroundColor(TurboColors.bg)
            setPadding(dp(16), dp(14), dp(16), dp(20))
        }
        val scroll = ScrollView(this).apply {
            addView(root)
            isFillViewport = true
            setBackgroundColor(TurboColors.bg)
        }
        setContentView(scroll)

        scroll.setOnApplyWindowInsetsListener { v, insets ->
            val i = insets.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            v.setPadding(i.left, i.top, i.right, i.bottom)
            insets
        }

        val topBar = row().apply {
            setPadding(0, 0, 0, dp(12))
        }
        val titleCol = column()
        titleCol.addView(label("⚡ GAME TURBO", 21f, TurboColors.textPrimary, bold = true))
        titleCol.addView(label("Floating Hub • Shizuku • Video Overlay", 11.5f, TurboColors.textMuted))
        topBar.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        serviceBadge = TextView(this).apply {
            textSize = 11.5f
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        topBar.addView(serviceBadge)
        root.addView(topBar)

        val heroCard = column().apply {
            background = rounded(TurboColors.surface, 20, TurboColors.stroke, 1)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }

        val statsRow = row().apply {
            setPadding(0, 0, 0, dp(14))
        }
        fun metricBox(title: String): Pair<LinearLayout, TextView> {
            val box = column().apply {
                gravity = Gravity.CENTER
                background = rounded(TurboColors.card, 12, TurboColors.stroke, 1)
                setPadding(dp(6), dp(10), dp(6), dp(10))
            }
            val valView = label("--", 14f, TurboColors.accentDark, bold = true).apply {
                gravity = Gravity.CENTER
            }
            val lblView = label(title, 10.5f, TurboColors.textMuted).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(3), 0, 0)
            }
            box.addView(valView)
            box.addView(lblView)
            return box to valView
        }

        val (ramBox, ramVal) = metricBox("RAM Bebas")
        val (batBox, batVal) = metricBox("Baterai")
        val (hzBox, hzVal) = metricBox("Layar Aktif")
        ramMetricView = ramVal
        batMetricView = batVal
        hzMetricView = hzVal

        statsRow.addView(ramBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        statsRow.addView(batBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        statsRow.addView(hzBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        heroCard.addView(statsRow)

        toggleTurboBtn = TextView(this).apply {
            textSize = 14.5f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
            setOnClickListener {
                if (FloatingService.running) {
                    stopService(Intent(this@MainActivity, FloatingService::class.java))
                    refreshStatus()
                } else {
                    startFloating(FloatingService.START)
                }
            }
        }
        heroCard.addView(toggleTurboBtn)

        root.addView(
            heroCard,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        )

        val permRow = row().apply {
            setPadding(0, 0, 0, dp(12))
        }
        overlayChip = TextView(this).apply {
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(10), dp(10), dp(10))
            isClickable = true
            setOnClickListener {
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (_: RuntimeException) {
                    toast("Buka izin tampil di atas aplikasi lain secara manual.")
                }
            }
        }
        notifChip = TextView(this).apply {
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(10), dp(10), dp(10))
            isClickable = true
            setOnClickListener {
                if (Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
                } else {
                    toast("Izin notifikasi sudah aktif.")
                }
            }
        }
        permRow.addView(overlayChip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        permRow.addView(notifChip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(permRow)

        val shizukuCard = column().apply {
            background = rounded(TurboColors.surface, 16, TurboColors.stroke, 1)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val shizukuHeader = row().apply { setPadding(0, 0, 0, dp(4)) }
        shizukuHeader.addView(
            label("MODE SHIZUKU (TANPA ROOT)", 11.5f, TurboColors.accentDark, bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        shizukuStatusView = label("...", 11f, TurboColors.textMuted)
        shizukuHeader.addView(shizukuStatusView)
        shizukuCard.addView(shizukuHeader)

        shizukuDiagView = label("", 10f, TurboColors.textMuted).apply {
            setPadding(0, 0, 0, dp(8))
        }
        shizukuCard.addView(shizukuDiagView)

        @Suppress("UseSwitchCompatOrMaterialCode")
        val shizukuSwitch = Switch(this).apply {
            text = "Pakai Shizuku untuk buka aplikasi mode Freeform"
            textSize = 12.5f
            setTextColor(TurboColors.textPrimary)
            isChecked = prefs().getBoolean("shizukuFreeform", true)
            setOnCheckedChangeListener { _, value ->
                prefs().edit().putBoolean("shizukuFreeform", value).apply()
            }
        }
        shizukuCard.addView(shizukuSwitch)

        val shizukuBtnRow = row().apply { setPadding(0, dp(10), 0, 0) }
        shizukuBtnRow.addView(
            turboButton("Izinkan Shizuku", TurboColors.accent, Color.WHITE) {
                if (!ShizukuBridge.requestPermission(this)) {
                    toast("Shizuku belum merespons. Cek status atau buka aplikasi Shizuku.")
                    val launchShizuku = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                    if (launchShizuku != null) {
                        try {
                            startActivity(launchShizuku)
                        } catch (_: RuntimeException) {
                        }
                    }
                }
                refreshStatus()
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }
        )
        shizukuBtnRow.addView(
            turboButton("Aktifkan Freeform OS", TurboColors.cardAlt, TurboColors.textPrimary) {
                ShizukuBridge.enableFreeform(this) { msg ->
                    toast(msg)
                    refreshStatus()
                }
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        shizukuCard.addView(shizukuBtnRow)

        root.addView(
            shizukuCard,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        )

        root.addView(
            label("FITUR CEPAT", 11.5f, TurboColors.textMuted, bold = true).apply {
                setPadding(dp(2), 0, 0, dp(8))
            }
        )

        fun featureCard(
            icon: String,
            title: String,
            subtitle: String,
            action: () -> Unit
        ): Pair<LinearLayout, TextView> {
            val card = column().apply {
                background = rounded(TurboColors.surface, 16, TurboColors.stroke, 1)
                setPadding(dp(12), dp(12), dp(12), dp(12))
                isClickable = true
                setOnClickListener { action() }
            }
            card.addView(label(icon, 20f, TurboColors.textPrimary).apply { setPadding(0, 0, 0, dp(6)) })
            card.addView(label(title, 13.5f, TurboColors.textPrimary, bold = true))
            val subView = label(subtitle, 11f, TurboColors.textMuted).apply {
                setPadding(0, dp(3), 0, 0)
            }
            card.addView(subView)
            return card to subView
        }

        val gridRow1 = row().apply { setPadding(0, 0, 0, dp(8)) }
        val (vidCard, _) = featureCard("🎬", "Video Melayang", "Full layar & cubit zoom") {
            pickVideo(false)
        }
        val (pipCard, _) = featureCard("📺", "Video PiP", "Picture-in-Picture OS") {
            pickVideo(true)
        }
        gridRow1.addView(vidCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        gridRow1.addView(pipCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(gridRow1)

        val gridRow2 = row().apply { setPadding(0, 0, 0, dp(12)) }
        val (noteCard, _) = featureCard("📝", "Catatan Melayang", "Tulis di atas game") {
            startFloating(FloatingService.NOTES)
        }
        val (hzCard, hzSub) = featureCard("⚡", "Mode 120 Hz", "Standar") {
            val next = !prefs().getBoolean("highHz", false)
            prefs().edit().putBoolean("highHz", next).apply()
            applyHz()
            if (FloatingService.running) startFloating(FloatingService.REFRESH)
            refreshStatus()
        }
        hzCardSub = hzSub
        gridRow2.addView(noteCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        gridRow2.addView(hzCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(gridRow2)

        val sysCard = column().apply {
            background = rounded(TurboColors.surface, 16, TurboColors.stroke, 1)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        sysCard.addView(
            label("PENGATURAN PERANGKAT", 11.5f, TurboColors.textMuted, bold = true).apply {
                setPadding(0, 0, 0, dp(8))
            }
        )

        @Suppress("UseSwitchCompatOrMaterialCode")
        val freeformSwitch = Switch(this).apply {
            text = "Coba launchBounds standar OS"
            textSize = 13f
            setTextColor(TurboColors.textPrimary)
            isChecked = prefs().getBoolean("freeform", true)
            setOnCheckedChangeListener { _, value ->
                prefs().edit().putBoolean("freeform", value).apply()
            }
        }
        sysCard.addView(freeformSwitch)

        val quickSysRow = row().apply { setPadding(0, dp(10), 0, 0) }
        quickSysRow.addView(
            turboButton("Layar") { openSetting(Settings.ACTION_DISPLAY_SETTINGS) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }
        )
        quickSysRow.addView(
            turboButton("Notifikasi") {
                try {
                    startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    )
                } catch (_: RuntimeException) {
                    openSetting(Settings.ACTION_SOUND_SETTINGS)
                }
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }
        )
        quickSysRow.addView(
            turboButton("Baterai") {
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (_: RuntimeException) {
                    toast("Buka Info aplikasi secara manual.")
                }
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        sysCard.addView(quickSysRow)

        val devRow = row().apply { setPadding(0, dp(8), 0, 0) }
        devRow.addView(
            turboButton("Opsi Pengembang (Wireless Debugging / Freeform)") {
                openSetting(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        sysCard.addView(devRow)

        root.addView(
            sysCard,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        )

        root.addView(
            label(
                "Pada TECNO HiOS, atur baterai ke Tidak Dibatasi agar layanan tetap berjalan.",
                11f,
                TurboColors.textMuted
            )
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("pip", videoModePip)
    }

    override fun onResume() {
        super.onResume()
        ShizukuBridge.init(applicationContext) { refreshStatus() }
        applyHz()
        refreshStatus()
        handler.removeCallbacks(shizukuPoll)
        handler.postDelayed(shizukuPoll, 1200)
    }

    override fun onPause() {
        handler.removeCallbacks(shizukuPoll)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        ShizukuBridge.setStateListener(null)
        super.onDestroy()
    }

    private fun openSetting(action: String) {
        try {
            startActivity(Intent(action))
        } catch (_: RuntimeException) {
            toast("Buka pengaturan perangkat secara manual.")
        }
    }

    private fun applyHz() {
        window.attributes = window.attributes.apply {
            applyPreferredRefresh(this@MainActivity)
        }
    }

    private fun refreshStatus() {
        if (!::serviceBadge.isInitialized) return
        val isRun = FloatingService.running
        val hasOverlay = Settings.canDrawOverlays(this)
        val hasNotif = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        val highHz = prefs().getBoolean("highHz", false)

        serviceBadge.text = if (isRun) "● AKTIF" else "○ NONAKTIF"
        serviceBadge.background = rounded(
            if (isRun) TurboColors.accentSoft else TurboColors.cardAlt,
            14,
            if (isRun) TurboColors.accentStroke else TurboColors.stroke,
            1
        )
        serviceBadge.setTextColor(if (isRun) TurboColors.accentDark else TurboColors.textMuted)

        toggleTurboBtn.text = if (isRun) "Hentikan Bubble Game Turbo" else "Aktifkan Bubble Game Turbo"
        toggleTurboBtn.background = rounded(
            if (isRun) TurboColors.danger else TurboColors.accent,
            14
        )

        ramMetricView.text = ramMetric()
        batMetricView.text = batteryMetric()
        hzMetricView.text = "${activeHzText()} / ${maxHzText()}"

        overlayChip.text = if (hasOverlay) "✓ Overlay Aktif" else "⚠ Izinkan Overlay"
        overlayChip.setTextColor(if (hasOverlay) TurboColors.accentDark else TurboColors.dangerText)
        overlayChip.background = rounded(
            if (hasOverlay) TurboColors.accentSoft else TurboColors.dangerSoft,
            12,
            if (hasOverlay) TurboColors.accentStroke else TurboColors.danger,
            1
        )

        notifChip.text = if (hasNotif) "✓ Notifikasi Aktif" else "⚠ Izinkan Notifikasi"
        notifChip.setTextColor(if (hasNotif) TurboColors.accentDark else TurboColors.textPrimary)
        notifChip.background = rounded(
            if (hasNotif) TurboColors.accentSoft else TurboColors.cardAlt,
            12,
            if (hasNotif) TurboColors.accentStroke else TurboColors.stroke,
            1
        )

        shizukuStatusView.text = ShizukuBridge.statusText()
        shizukuStatusView.setTextColor(
            if (ShizukuBridge.isReady()) TurboColors.accentDark else TurboColors.textMuted
        )
        shizukuDiagView.text = ShizukuBridge.diagnosticText(this)

        hzCardSub.text = if (highHz) "Aktif (maks ${maxHzText()})" else "Standar (ketuk aktifkan)"
    }

    private fun startFloating(action: String, uri: Uri? = null) {
        if (!Settings.canDrawOverlays(this)) {
            toast("Ketuk 'Izinkan Overlay' terlebih dahulu.")
            return
        }
        try {
            startForegroundService(
                Intent(this, FloatingService::class.java)
                    .setAction(action)
                    .setData(uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
            window.decorView.postDelayed({ refreshStatus() }, 350)
        } catch (_: RuntimeException) {
            toast("Layanan gagal dimulai. Coba lagi dari halaman ini.")
        }
    }

    private fun pickVideo(pip: Boolean) {
        if (!pip && !Settings.canDrawOverlays(this)) {
            toast("Aktifkan izin overlay terlebih dahulu.")
            return
        }
        if (pip && !packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            toast("PiP tidak didukung perangkat.")
            return
        }
        videoModePip = pip
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("video/*")
                    .addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                    ),
                50
            )
        } catch (_: RuntimeException) {
            toast("Pemilih dokumen video tidak tersedia.")
        }
    }

    @Deprecated("Platform result callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 50 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: SecurityException) {
        }
        if (videoModePip) {
            try {
                startActivity(
                    Intent(this, PlayerActivity::class.java)
                        .setData(uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                )
            } catch (_: RuntimeException) {
                toast("Pemutar PiP tidak dapat dibuka.")
            }
        } else {
            startFloating(FloatingService.VIDEO, uri)
        }
    }
}
