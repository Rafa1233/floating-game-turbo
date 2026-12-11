package id.floatingturbo

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

internal object ShizukuBridge {

    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var service: IShizukuShellService? = null

    @Volatile
    private var binding = false

    @Volatile
    private var initialized = false

    private var onStateChange: (() -> Unit)? = null

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        if (hasPermission()) bindInternal()
        notifyChange()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        service = null
        binding = false
        notifyChange()
    }

    private val permissionListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == 100 && grantResult == PackageManager.PERMISSION_GRANTED) {
                bindInternal()
            }
            notifyChange()
        }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = IShizukuShellService.Stub.asInterface(binder)
            binding = false
            notifyChange()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            binding = false
            notifyChange()
        }
    }

    fun init(context: Context, listener: (() -> Unit)? = null) {
        appContext = context.applicationContext
        if (listener != null) onStateChange = listener
        if (!initialized) {
            initialized = true
            try {
                Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
                Shizuku.addBinderDeadListener(binderDeadListener)
                Shizuku.addRequestPermissionResultListener(permissionListener)
            } catch (_: Throwable) {
            }
        }
        if (hasPermission() && service == null) {
            bindInternal()
        }
    }

    fun setStateListener(listener: (() -> Unit)?) {
        onStateChange = listener
    }

    private fun notifyChange() {
        handler.post { onStateChange?.invoke() }
    }

    fun isBinderAlive(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    fun hasPermission(): Boolean = try {
        isBinderAlive() &&
            !Shizuku.isPreV11() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    fun isReady(): Boolean = hasPermission() && service != null

    fun statusText(): String = when {
        !isBinderAlive() -> "Shizuku belum aktif"
        !hasPermission() -> "Shizuku aktif (butuh izin)"
        service == null -> "Menghubungkan Shizuku..."
        else -> "Shizuku siap (Mode Freeform)"
    }

    fun requestPermission(context: Context): Boolean {
        init(context)
        if (!isBinderAlive()) return false
        return try {
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                bindInternal()
                true
            } else {
                Shizuku.requestPermission(100)
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun serviceArgs(ctx: Context): Shizuku.UserServiceArgs =
        Shizuku.UserServiceArgs(
            ComponentName(ctx.packageName, ShizukuShellService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shizuku_shell")
            .debuggable(false)
            .version(1)

    private fun bindInternal() {
        val ctx = appContext ?: return
        if (service != null || binding || !hasPermission()) return
        binding = true
        try {
            Shizuku.bindUserService(serviceArgs(ctx), connection)
        } catch (_: Throwable) {
            binding = false
        }
    }

    fun enableFreeform(context: Context, onResult: (String) -> Unit) {
        init(context)
        val s = service
        if (s == null) {
            bindInternal()
            onResult("Shizuku belum terhubung. Pastikan Shizuku berjalan & diizinkan.")
            return
        }
        executor.execute {
            val res = try {
                s.enableFreeform()
            } catch (t: Throwable) {
                "ERR: ${t.message}"
            }
            handler.post { onResult(res) }
        }
    }

    fun launchFreeform(
        context: Context,
        entry: AppEntry,
        onFallback: () -> Unit
    ) {
        init(context)
        val s = service
        if (s == null) {
            bindInternal()
            onFallback()
            return
        }
        executor.execute {
            val res = try {
                s.launchFreeform(
                    entry.component.packageName,
                    entry.component.className
                )
            } catch (_: Throwable) {
                "ERR"
            }
            if (!res.startsWith("OK:")) {
                handler.post { onFallback() }
            }
        }
    }

    fun unbind(context: Context) {
        val ctx = context.applicationContext
        try {
            if (service != null || binding) {
                Shizuku.unbindUserService(serviceArgs(ctx), connection, true)
            }
        } catch (_: Throwable) {
        }
        service = null
        binding = false
    }
}
