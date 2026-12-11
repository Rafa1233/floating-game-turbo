package id.floatingturbo

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuProvider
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

    @Volatile
    private var lastError: String? = null

    private var pendingEnableCallback: ((String) -> Unit)? = null
    private var onStateChange: (() -> Unit)? = null

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        lastError = null
        if (hasPermission()) bindInternal()
        notifyChange()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        service = null
        binding = false
        lastError = "Binder terputus"
        notifyChange()
    }

    private val permissionListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == 100 && grantResult == PackageManager.PERMISSION_GRANTED) {
                lastError = null
                bindInternal()
            } else if (requestCode == 100) {
                lastError = "Izin Shizuku ditolak"
            }
            notifyChange()
        }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = IShizukuShellService.Stub.asInterface(binder)
            binding = false
            lastError = null
            val pending = pendingEnableCallback
            pendingEnableCallback = null
            if (pending != null) {
                runEnableFreeform(pending)
            }
            notifyChange()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            binding = false
            notifyChange()
        }
    }

    fun init(context: Context, listener: (() -> Unit)? = null) {
        val ctx = context.applicationContext
        appContext = ctx
        if (listener != null) onStateChange = listener
        if (!initialized) {
            initialized = true
            try {
                Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
                Shizuku.addBinderDeadListener(binderDeadListener)
                Shizuku.addRequestPermissionResultListener(permissionListener)
            } catch (t: Throwable) {
                lastError = t.javaClass.simpleName
            }
        }
        if (!isBinderAlive()) {
            try {
                ShizukuProvider.requestBinderForNonProviderProcess(ctx)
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
    } catch (t: Throwable) {
        lastError = t.javaClass.simpleName
        false
    }

    fun hasPermission(): Boolean = try {
        isBinderAlive() &&
            !Shizuku.isPreV11() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (t: Throwable) {
        lastError = t.javaClass.simpleName
        false
    }

    fun isReady(): Boolean = hasPermission() && service != null

    fun statusText(): String = when {
        !isBinderAlive() -> "Shizuku belum aktif"
        !hasPermission() -> "Shizuku aktif (butuh izin)"
        service == null -> "Menghubungkan Shizuku..."
        else -> "Shizuku siap (Mode Freeform)"
    }

    fun diagnosticText(context: Context): String {
        val provOk = try {
            context.packageManager.resolveContentProvider("${context.packageName}.shizuku", 0) != null
        } catch (_: Throwable) {
            false
        }
        val appOk = try {
            context.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0)
            true
        } catch (_: Throwable) {
            false
        }
        val ping = isBinderAlive()
        val perm = hasPermission()
        val err = lastError?.let { " • Err:$it" } ?: ""
        return "Prov:$provOk • ShizukuApp:$appOk • Ping:$ping • Izin:$perm$err"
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
        } catch (t: Throwable) {
            lastError = t.javaClass.simpleName + ":" + (t.message ?: "")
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
        } catch (t: Throwable) {
            binding = false
            lastError = "Bind:${t.javaClass.simpleName}"
        }
    }

    fun enableFreeform(context: Context, onResult: (String) -> Unit) {
        init(context)
        if (!isBinderAlive()) {
            onResult("Shizuku belum terdeteksi (Ping=false). Buka aplikasi Shizuku lalu coba lagi.")
            return
        }
        if (!hasPermission()) {
            requestPermission(context)
            onResult("Silakan izinkan Shizuku pada popup yang muncul.")
            return
        }
        if (service != null) {
            runEnableFreeform(onResult)
        } else {
            pendingEnableCallback = onResult
            bindInternal()
        }
    }

    private fun runEnableFreeform(onResult: (String) -> Unit) {
        val s = service ?: return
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
