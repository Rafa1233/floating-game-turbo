package id.floatingturbo

import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import kotlin.math.roundToInt

internal object TurboColors {
    val bg = Color.rgb(9, 13, 22)
    val surface = Color.rgb(16, 23, 36)
    val card = Color.rgb(22, 32, 49)
    val cardAlt = Color.rgb(30, 44, 66)
    val accent = Color.rgb(0, 224, 184)
    val accentDark = Color.rgb(11, 108, 95)
    val stroke = Color.argb(55, 255, 255, 255)
    val accentStroke = Color.argb(120, 0, 224, 184)
    val textPrimary = Color.WHITE
    val textMuted = Color.rgb(154, 173, 196)
    val gold = Color.rgb(255, 196, 46)
    val danger = Color.rgb(185, 50, 66)
}

internal fun Context.dp(n: Int): Int = (n * resources.displayMetrics.density).roundToInt()

internal fun Context.toast(s: String) {
    Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}

internal fun Context.prefs() = getSharedPreferences("turbo", Context.MODE_PRIVATE)

internal fun Context.rounded(
    color: Int,
    radiusDp: Int = 16,
    strokeColor: Int = Color.TRANSPARENT,
    strokeDp: Int = 0
): GradientDrawable = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radiusDp).toFloat()
    if (strokeDp > 0 && strokeColor != Color.TRANSPARENT) {
        setStroke(dp(strokeDp), strokeColor)
    }
}

internal fun Context.column(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
}

internal fun Context.row(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
}

internal fun Context.label(
    s: String,
    size: Float = 14f,
    color: Int = TurboColors.textPrimary,
    bold: Boolean = false
): TextView = TextView(this).apply {
    text = s
    textSize = size
    setTextColor(color)
    if (bold) setTypeface(typeface, Typeface.BOLD)
}

internal fun Context.turboButton(
    s: String,
    fillColor: Int = TurboColors.cardAlt,
    textColor: Int = TurboColors.textPrimary,
    action: () -> Unit
): Button = Button(this).apply {
    text = s
    isAllCaps = false
    textSize = 12.5f
    setTextColor(textColor)
    background = rounded(fillColor, 12, TurboColors.stroke, 1)
    setPadding(dp(12), dp(8), dp(12), dp(8))
    minHeight = dp(38)
    minimumHeight = dp(38)
    setOnClickListener { action() }
}

internal data class AppEntry(
    val title: String,
    val component: ComponentName,
    val icon: Drawable?
)

internal fun Context.loadInstalledApps(): List<AppEntry> {
    val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return packageManager.queryIntentActivities(query, 0).mapNotNull { info ->
        val activity = info.activityInfo ?: return@mapNotNull null
        if (activity.packageName == packageName) return@mapNotNull null
        val component = ComponentName(activity.packageName, activity.name)
        val title = try {
            info.loadLabel(packageManager).toString()
        } catch (_: RuntimeException) {
            activity.packageName
        }
        val icon = try {
            info.loadIcon(packageManager)
        } catch (_: RuntimeException) {
            null
        }
        AppEntry(title, component, icon)
    }.distinctBy { it.component }.sortedBy { it.title.lowercase(Locale.getDefault()) }
}

internal fun Context.hasFreeform(): Boolean =
    packageManager.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT)

internal fun Context.launchApp(entry: AppEntry, tryFreeform: Boolean) {
    val intent = Intent(Intent.ACTION_MAIN)
        .addCategory(Intent.CATEGORY_LAUNCHER)
        .setComponent(entry.component)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        if (tryFreeform) {
            val b = getSystemService(WindowManager::class.java)?.currentWindowMetrics?.bounds
            if (b != null) {
                val w = b.width()
                val h = b.height()
                val options = ActivityOptions.makeBasic()
                    .setLaunchBounds(Rect(w / 7, h / 6, w * 6 / 7, h * 4 / 6))
                startActivity(intent, options.toBundle())
                return
            }
        }
        startActivity(intent)
    } catch (_: RuntimeException) {
        toast("Tidak dapat membuka ${entry.title}.")
    }
}

internal fun Context.ramMetric(): String {
    val info = ActivityManager.MemoryInfo()
    getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
    val availGb = info.availMem / 1073741824f
    return String.format(Locale.US, "%.1f GB", availGb)
}

internal fun Context.memoryInfo(): String {
    val info = ActivityManager.MemoryInfo()
    getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
    val avail = info.availMem / 1048576L
    val total = info.totalMem / 1048576L
    return "RAM $avail/$total MB"
}

internal fun Context.batteryMetric(): String {
    val intent = try {
        registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    } catch (_: RuntimeException) {
        null
    }
    val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
    val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
    val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
    val tempC = tempTenths / 10f
    return if (pct >= 0) {
        String.format(Locale.US, "%d%% • %.0f°C", pct, tempC)
    } else {
        "--%"
    }
}

internal fun Context.preferredDisplayMode(): Display.Mode? {
    if (!prefs().getBoolean("highHz", false)) return null
    val display = getSystemService(DisplayManager::class.java)
        ?.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
    val current = display.mode
    return display.supportedModes
        .filter {
            it.physicalWidth == current.physicalWidth &&
                it.physicalHeight == current.physicalHeight &&
                it.refreshRate <= 120.1f
        }
        .maxByOrNull { it.refreshRate }
}

internal fun Context.activeHzText(): String {
    val display = getSystemService(DisplayManager::class.java)
        ?.getDisplay(Display.DEFAULT_DISPLAY) ?: return "-- Hz"
    val current = display.mode
    return String.format(Locale.US, "%.0f Hz", current.refreshRate)
}

internal fun Context.maxHzText(): String {
    val display = getSystemService(DisplayManager::class.java)
        ?.getDisplay(Display.DEFAULT_DISPLAY) ?: return "-- Hz"
    val current = display.mode
    val maxHz = display.supportedModes
        .filter {
            it.physicalWidth == current.physicalWidth &&
                it.physicalHeight == current.physicalHeight
        }
        .maxOfOrNull { it.refreshRate } ?: current.refreshRate
    return String.format(Locale.US, "%.0f Hz", maxHz)
}

internal fun WindowManager.LayoutParams.applyPreferredRefresh(context: Context) {
    val mode = context.preferredDisplayMode()
    if (mode != null) {
        preferredDisplayModeId = mode.modeId
        preferredRefreshRate = mode.refreshRate
    } else {
        preferredDisplayModeId = 0
        preferredRefreshRate = 0f
    }
}

internal fun formatTimeMs(ms: Int): String {
    val totalSec = (ms.coerceAtLeast(0)) / 1000
    val hours = totalSec / 3600
    val minutes = (totalSec % 3600) / 60
    val seconds = totalSec % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}
