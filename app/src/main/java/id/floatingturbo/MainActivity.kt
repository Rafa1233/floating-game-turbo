package id.floatingturbo

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch

class MainActivity : Activity() {

    private lateinit var statusView: android.widget.TextView
    private var videoModePip = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        videoModePip = savedInstanceState?.getBoolean("pip") ?: false

        val root = column().apply {
            setBackgroundColor(TurboColors.bg)
            setPadding(dp(16), dp(16), dp(16), dp(16))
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

        root.addView(label("⚡ FLOATING GAME TURBO", 22f, TurboColors.accent, bold = true))
        root.addView(
            label(
                "Kontrol melayang, catatan, pemutar video lokal & multi-window resmi Android",
                12f,
                TurboColors.textMuted
            )
        )

        val statusCard = column().apply {
            background = rounded(TurboColors.card, 16, TurboColors.stroke, 1)
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        statusView = label("", 13f, TurboColors.textPrimary)
        statusCard.addView(statusView)
        root.addView(
            statusCard,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
                bottomMargin = dp(12)
            }
        )

        fun addBtn(title: String, fill: Int = TurboColors.cardAlt, action: () -> Unit) {
            root.addView(
                turboButton(title, fill, action = action),
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            )
        }

        addBtn("1. Izinkan tampil di atas aplikasi lain") {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (_: RuntimeException) {
                toast("Buka pengaturan izin tampil di atas aplikasi lain secara manual.")
            }
        }

        addBtn("2. Izinkan notifikasi layanan") {
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
            } else {
                toast("Izin notifikasi tersedia.")
            }
        }

        addBtn("3. Aktifkan Bubble Game Turbo", TurboColors.accentDark) {
            startFloating(FloatingService.START)
        }

        addBtn("Buka / Tutup Catatan Melayang") {
            startFloating(FloatingService.NOTES)
        }

        addBtn("Hentikan semua overlay & layanan", TurboColors.danger) {
            stopService(Intent(this, FloatingService::class.java))
            refreshStatus()
        }

        val switchCard = column().apply {
            background = rounded(TurboColors.card, 14, TurboColors.stroke, 1)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }

        @Suppress("UseSwitchCompatOrMaterialCode")
        val hzSwitch = Switch(this).apply {
            text = "Prioritaskan refresh rate hingga 120 Hz (jendela sendiri)"
            setTextColor(TurboColors.textPrimary)
            isChecked = prefs().getBoolean("highHz", false)
            setOnCheckedChangeListener { _, checked ->
                prefs().edit().putBoolean("highHz", checked).apply()
                applyHz()
                if (FloatingService.running) startFloating(FloatingService.REFRESH)
                refreshStatus()
            }
        }
        switchCard.addView(hzSwitch)

        @Suppress("UseSwitchCompatOrMaterialCode")
        val freeformSwitch = Switch(this).apply {
            text = "Coba freeform window jika didukung OS"
            setTextColor(TurboColors.textPrimary)
            isChecked = prefs().getBoolean("freeform", true)
            setOnCheckedChangeListener { _, value ->
                prefs().edit().putBoolean("freeform", value).apply()
            }
        }
        switchCard.addView(
            freeformSwitch,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        )

        root.addView(
            switchCard,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(12)
            }
        )

        addBtn("Pilih video lokal — Floating Resizable") { pickVideo(false) }
        addBtn("Pilih video lokal — PiP Android") { pickVideo(true) }
        addBtn("Pengaturan layar / refresh rate") { openSetting(Settings.ACTION_DISPLAY_SETTINGS) }
        addBtn("Pengaturan notifikasi / Jangan Ganggu") {
            try {
                startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                )
            } catch (_: RuntimeException) {
                openSetting(Settings.ACTION_SOUND_SETTINGS)
            }
        }
        addBtn("Pengaturan baterai aplikasi (HiOS: pilih Tidak Dibatasi)") {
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
        }
        addBtn("Perbarui status perangkat") { refreshStatus() }

        root.addView(
            label(
                "Catatan: Aplikasi pihak ketiga tidak bisa memaksa aplikasi lain masuk ke overlay sendiri atau mengubah FPS game lain. Pada TECNO HiOS, atur baterai aplikasi ini ke Tidak Dibatasi agar layanan tidak dihentikan sistem.",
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
        applyHz()
        refreshStatus()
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
        if (!::statusView.isInitialized) return
        val overlayState = if (Settings.canDrawOverlays(this)) "Diizinkan" else "Belum diizinkan"
        val freeformState = if (hasFreeform()) "Terdeteksi" else "Tidak dilaporkan OS"
        val serviceState = if (FloatingService.running) "Aktif" else "Berhenti"
        statusView.text = buildString {
            appendLine("Layanan: $serviceState  •  Overlay: $overlayState")
            appendLine("Freeform OS: $freeformState")
            appendLine(displayHzSummary())
            append("${memoryInfo()}  •  ${batteryInfo()}")
        }
    }

    private fun startFloating(action: String, uri: Uri? = null) {
        if (!Settings.canDrawOverlays(this)) {
            toast("Aktifkan izin tampil di atas aplikasi lain terlebih dahulu.")
            return
        }
        try {
            startForegroundService(
                Intent(this, FloatingService::class.java)
                    .setAction(action)
                    .setData(uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
            handlerRefresh()
        } catch (_: RuntimeException) {
            toast("Layanan gagal dimulai. Coba lagi dari halaman ini.")
        }
    }

    private fun handlerRefresh() {
        window.decorView.postDelayed({ refreshStatus() }, 350)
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
