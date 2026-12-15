package com.aracayansit.shell

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.Surface
import com.aracayansit.BuildConfig
import rikka.shizuku.Shizuku
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Shizuku bağlantısı ve ShellService'e yapılan çağrılar.
 * Çağrılar engelleyicidir: ana iş parçacığından değil, arka plandan yapılmalı.
 */
object ShellClient {
    private const val TAG = "AracaYansit"
    private const val REQUEST_CODE = 4242

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    @Volatile
    private var binder: IBinder? = null
    private var binding = false

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun notifyListeners() = main.post { listeners.forEach { it() } }

    /** Shizuku uygulaması çalışıyor mu? */
    val isShizukuRunning: Boolean
        get() = try { Shizuku.pingBinder() } catch (_: Throwable) { false }

    val hasPermission: Boolean
        get() = isShizukuRunning && try {
            !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) { false }

    /** Yetkili servis hazır mı? */
    val isConnected: Boolean
        get() = binder?.pingBinder() == true

    private val serviceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(BuildConfig.APPLICATION_ID, ShellService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shell")
            .debuggable(false)
            .version(BuildConfig.VERSION_CODE)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            binding = false
            binder = service
            Log.i(TAG, "Shizuku servisi bağlandı")
            notifyListeners()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            binding = false
            binder = null
            notifyListeners()
        }
    }

    fun init() {
        Shizuku.addBinderReceivedListenerSticky { connect(); notifyListeners() }
        Shizuku.addBinderDeadListener { binder = null; binding = false; notifyListeners() }
        Shizuku.addRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == REQUEST_CODE && grantResult == PackageManager.PERMISSION_GRANTED) connect()
            notifyListeners()
        }
    }

    fun requestPermission() {
        if (!isShizukuRunning) return
        try { Shizuku.requestPermission(REQUEST_CODE) } catch (e: Throwable) { Log.w(TAG, "İzin istenemedi", e) }
    }

    fun connect() {
        if (!hasPermission || isConnected || binding) return
        binding = true
        try {
            Shizuku.bindUserService(serviceArgs, connection)
        } catch (e: Throwable) {
            binding = false
            Log.w(TAG, "Shizuku servisi başlatılamadı", e)
        }
    }

    // ------------------------------------------------------------------
    // Çağrılar (arka plan iş parçacığından)
    // ------------------------------------------------------------------

    fun setScreenPower(on: Boolean) = call(ShellProtocol.TX_SCREEN_POWER, { it.writeInt(if (on) 1 else 0) }) {}

    /** kind: ShellProtocol.KIND_STAGE (uygulamalar) ya da KIND_MAP (harita penceresi). */
    fun createDisplay(kind: Int, surface: Surface, width: Int, height: Int, dpi: Int): Int =
        call(ShellProtocol.TX_CREATE_DISPLAY, {
            it.writeInt(kind)
            surface.writeToParcel(it, 0)
            it.writeInt(width); it.writeInt(height); it.writeInt(dpi)
        }) { it.readInt() }

    fun setDisplaySurface(kind: Int, surface: Surface) =
        call(ShellProtocol.TX_SET_SURFACE, { it.writeInt(kind); surface.writeToParcel(it, 0) }) {}

    fun resizeDisplay(kind: Int, width: Int, height: Int, dpi: Int) =
        call(ShellProtocol.TX_RESIZE_DISPLAY, {
            it.writeInt(kind); it.writeInt(width); it.writeInt(height); it.writeInt(dpi)
        }) {}

    fun releaseDisplay(kind: Int) = call(ShellProtocol.TX_RELEASE_DISPLAY, { it.writeInt(kind) }) {}

    fun startActivity(kind: Int, component: String): String =
        call(ShellProtocol.TX_START_ACTIVITY, { it.writeInt(kind); it.writeString(component) }) { it.readString() ?: "" }

    /** Bir web adresini verilen tarayıcıyla sanal ekranda açar. */
    fun startUrl(kind: Int, url: String, browserPackage: String): String =
        call(ShellProtocol.TX_START_URL, {
            it.writeInt(kind); it.writeString(url); it.writeString(browserPackage)
        }) { it.readString() ?: "" }

    /** Sanal ekranın numarası ve durumu (Display.STATE_ON = 2). Yoksa numara -1. */
    fun displayState(kind: Int): Pair<Int, Int> =
        call(ShellProtocol.TX_DISPLAY_STATE, { it.writeInt(kind) }) { it.readInt() to it.readInt() }

    /** Yalnızca bu sanal ekranı uyandırır (telefon uykuda kalır). */
    fun wakeDisplay(kind: Int) = call(ShellProtocol.TX_WAKE_DISPLAY, { it.writeInt(kind) }) {}

    /** displayId: 0 = telefon ekranı, DISPLAY_STAGE = araç sahnesi, DISPLAY_MAP = harita penceresi. */
    fun touch(displayId: Int, action: Int, downTime: Long, xs: FloatArray, ys: FloatArray) =
        call(ShellProtocol.TX_TOUCH, {
            it.writeInt(displayId); it.writeInt(action); it.writeLong(downTime)
            it.writeFloatArray(xs); it.writeFloatArray(ys)
        }) {}

    /** displayId < 0 ve DISPLAY_STAGE dışındaysa tuş varsayılan ekrana gider. */
    fun key(displayId: Int, keyCode: Int) =
        call(ShellProtocol.TX_KEY, { it.writeInt(displayId); it.writeInt(keyCode) }) {}

    fun installApk(pfd: ParcelFileDescriptor, size: Long): String =
        call(ShellProtocol.TX_INSTALL_APK, {
            it.writeFileDescriptor(pfd.fileDescriptor)
            it.writeLong(size)
        }) { it.readString() ?: "" }

    private fun <T> call(code: Int, write: (Parcel) -> Unit, read: (Parcel) -> T): T {
        val b = binder ?: throw IllegalStateException("Shizuku bağlı değil")
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(ShellProtocol.DESCRIPTOR)
            write(data)
            b.transact(code, data, reply, 0)
            reply.readException()
            return read(reply)
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}
