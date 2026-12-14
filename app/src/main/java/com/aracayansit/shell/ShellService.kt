package com.aracayansit.shell

import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import android.view.Surface
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.lang.reflect.InvocationTargetException
import kotlin.system.exitProcess

/**
 * Shizuku tarafından "shell" (adb) yetkisiyle ayrı bir süreçte çalıştırılan servis.
 * Uygulamanın kendi başına yapamadığı işleri yapar:
 *  - Telefonun ekran panelini söndürür / yakar (sistem uyanık kalır).
 *  - Harita için araca özel ikinci bir sanal ekran oluşturur ve uygulamayı orada açar.
 *  - Bu sanal ekrana dokunma olayları gönderir.
 *  - APK'yı "Google Play'den kurulmuş" olarak kurar (Android Auto bunu şart koşuyor).
 *
 * AIDL yerine elle yazılmış Binder kullanılır; işlem kodları ShellProtocol'de.
 */
class ShellService() : Binder() {

    private var baseContext: Context? = null

    /** Shizuku 13+ bu kurucuyu Context ile çağırır. */
    constructor(context: Context) : this() {
        baseContext = context
    }

    init {
        if (Build.VERSION.SDK_INT >= 28) {
            try { HiddenApiBypass.addHiddenApiExemptions("L") } catch (_: Throwable) {}
        }
    }

    private var appDisplay: VirtualDisplay? = null

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == ShellProtocol.TX_DESTROY || code == ShellProtocol.TX_DESTROY_ALT) {
            releaseAppDisplay()
            exitProcess(0)
        }
        if (code < ShellProtocol.TX_FIRST || code > ShellProtocol.TX_LAST) {
            return super.onTransact(code, data, reply, flags)
        }
        data.enforceInterface(ShellProtocol.DESCRIPTOR)
        try {
            when (code) {
                ShellProtocol.TX_SCREEN_POWER -> {
                    val on = data.readInt() != 0
                    setScreenPower(on)
                    reply?.writeNoException()
                }
                ShellProtocol.TX_CREATE_DISPLAY -> {
                    val surface = Surface.CREATOR.createFromParcel(data)
                    val w = data.readInt(); val h = data.readInt(); val dpi = data.readInt()
                    val id = createAppDisplay(surface, w, h, dpi)
                    reply?.writeNoException()
                    reply?.writeInt(id)
                }
                ShellProtocol.TX_SET_SURFACE -> {
                    val surface = Surface.CREATOR.createFromParcel(data)
                    appDisplay?.surface = surface
                    reply?.writeNoException()
                }
                ShellProtocol.TX_RESIZE_DISPLAY -> {
                    val w = data.readInt(); val h = data.readInt(); val dpi = data.readInt()
                    appDisplay?.resize(w, h, dpi)
                    reply?.writeNoException()
                }
                ShellProtocol.TX_RELEASE_DISPLAY -> {
                    releaseAppDisplay()
                    reply?.writeNoException()
                }
                ShellProtocol.TX_START_ACTIVITY -> {
                    val component = data.readString() ?: ""
                    val out = startOnAppDisplay(component)
                    reply?.writeNoException()
                    reply?.writeString(out)
                }
                ShellProtocol.TX_TOUCH -> {
                    val displayId = resolveDisplay(data.readInt())
                    val action = data.readInt()
                    val downTime = data.readLong()
                    val xs = data.createFloatArray() ?: FloatArray(0)
                    val ys = data.createFloatArray() ?: FloatArray(0)
                    injectTouch(displayId, action, downTime, xs, ys)
                    reply?.writeNoException()
                }
                ShellProtocol.TX_KEY -> {
                    val displayId = resolveDisplay(data.readInt())
                    val keyCode = data.readInt()
                    val args = mutableListOf("input")
                    if (displayId >= 0) { args += "-d"; args += displayId.toString() }
                    args += "keyevent"; args += keyCode.toString()
                    exec(*args.toTypedArray())
                    reply?.writeNoException()
                }
                ShellProtocol.TX_STAGE_DISPLAY_ID -> {
                    reply?.writeNoException()
                    reply?.writeInt(appDisplay?.display?.displayId ?: -1)
                }
                ShellProtocol.TX_INSTALL_APK -> {
                    val pfd = data.readFileDescriptor()
                    val size = data.readLong()
                    val out = installApk(pfd, size)
                    reply?.writeNoException()
                    reply?.writeString(out)
                }
            }
        } catch (t: Throwable) {
            val cause = if (t is InvocationTargetException) t.targetException ?: t else t
            reply?.writeException(IllegalStateException(cause.toString()))
        }
        return true
    }

    // ------------------------------------------------------------------
    // Telefon ekran paneli
    // ------------------------------------------------------------------

    private fun setScreenPower(on: Boolean) {
        val mode = if (on) 2 /* POWER_MODE_NORMAL */ else 0 /* POWER_MODE_OFF */
        val surfaceControl = Class.forName("android.view.SurfaceControl")
        val setPowerMode = surfaceControl.getMethod(
            "setDisplayPowerMode", IBinder::class.java, Int::class.javaPrimitiveType
        )
        val tokens = physicalDisplayTokens()
        if (tokens.isEmpty()) throw IllegalStateException("Fiziksel ekran bulunamadı")
        for (token in tokens) setPowerMode.invoke(null, token, mode)
    }

    private fun physicalDisplayTokens(): List<IBinder> {
        return if (Build.VERSION.SDK_INT >= 34) {
            val dc = displayControlClass()
            val ids = dc.getMethod("getPhysicalDisplayIds").invoke(null) as LongArray
            val getToken = dc.getMethod("getPhysicalDisplayToken", Long::class.javaPrimitiveType)
            ids.toList().mapNotNull { getToken.invoke(null, it) as IBinder? }
        } else {
            val sc = Class.forName("android.view.SurfaceControl")
            val ids = sc.getMethod("getPhysicalDisplayIds").invoke(null) as LongArray
            val getToken = sc.getMethod("getPhysicalDisplayToken", Long::class.javaPrimitiveType)
            ids.toList().mapNotNull { getToken.invoke(null, it) as IBinder? }
        }
    }

    private var cachedDisplayControl: Class<*>? = null

    /** Android 14+: DisplayControl sınıfı services.jar içinde (scrcpy ile aynı yöntem). */
    private fun displayControlClass(): Class<*> {
        cachedDisplayControl?.let { return it }
        val factory = Class.forName("com.android.internal.os.ClassLoaderFactory")
        val create = factory.getDeclaredMethod(
            "createClassLoader",
            String::class.java, String::class.java, String::class.java,
            ClassLoader::class.java, Int::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType, String::class.java
        )
        val loader = create.invoke(
            null, "/system/framework/services.jar", null, null,
            ClassLoader.getSystemClassLoader(), 0, true, null
        ) as ClassLoader
        val dc = loader.loadClass("com.android.server.display.DisplayControl")
        val loadLibrary = Runtime::class.java.getDeclaredMethod(
            "loadLibrary0", Class::class.java, String::class.java
        )
        loadLibrary.isAccessible = true
        loadLibrary.invoke(Runtime.getRuntime(), dc, "android_servers")
        cachedDisplayControl = dc
        return dc
    }

    // ------------------------------------------------------------------
    // Harita için ikinci sanal ekran
    // ------------------------------------------------------------------

    private fun createAppDisplay(surface: Surface, w: Int, h: Int, dpi: Int): Int {
        releaseAppDisplay()
        val dm = displayManager()
        var flags = FLAG_PUBLIC or FLAG_PRESENTATION or FLAG_OWN_CONTENT_ONLY or
            FLAG_SUPPORTS_TOUCH or FLAG_DESTROY_CONTENT_ON_REMOVAL
        if (Build.VERSION.SDK_INT >= 33) {
            flags = flags or FLAG_TRUSTED or FLAG_OWN_DISPLAY_GROUP or
                FLAG_ALWAYS_UNLOCKED or FLAG_TOUCH_FEEDBACK_DISABLED
        }
        if (Build.VERSION.SDK_INT >= 34) {
            flags = flags or FLAG_OWN_FOCUS or FLAG_DEVICE_DISPLAY_GROUP
        }
        val vd = try {
            dm.createVirtualDisplay("Ayna-Sahne", w, h, dpi, surface, flags)
        } catch (e: Exception) {
            // Bazı cihazlar gelişmiş bayrakları kabul etmez; temel bayraklarla dene.
            dm.createVirtualDisplay(
                "Ayna-Sahne", w, h, dpi, surface,
                FLAG_PUBLIC or FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH or FLAG_DESTROY_CONTENT_ON_REMOVAL
            )
        } ?: throw IllegalStateException("Sanal ekran oluşturulamadı")
        appDisplay = vd
        val id = vd.display.displayId
        lockOrientation(id)
        return id
    }

    /**
     * Araç ekranı hep yatay ve düz kalsın: uygulamalar dikey isterse ekran dönmez,
     * dikey uygulama yatay ekranın ortasında (kenarlı) gösterilir. Dokunuşlar da kaymaz.
     */
    private fun lockOrientation(displayId: Int) {
        val d = displayId.toString()
        try { exec("cmd", "window", "set-ignore-orientation-request", "-d", d, "true") } catch (_: Exception) {}
        try { exec("cmd", "window", "user-rotation", "-d", d, "lock", "0") } catch (_: Exception) {}
        try { exec("cmd", "window", "fixed-to-user-rotation", "-d", d, "enabled") } catch (_: Exception) {}
    }

    private fun releaseAppDisplay() {
        try { appDisplay?.release() } catch (_: Exception) {}
        appDisplay = null
    }

    private fun startOnAppDisplay(component: String): String {
        val id = appDisplay?.display?.displayId ?: throw IllegalStateException("Sanal ekran yok")
        return exec(
            "am", "start", "--display", id.toString(), "--windowingMode", "1",
            "-f", "0x10000000", "-n", component
        )
    }

    private fun displayManager(): DisplayManager {
        val ctor = DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
        ctor.isAccessible = true
        return ctor.newInstance(ShellContext(systemContext())) as DisplayManager
    }

    private fun systemContext(): Context {
        val base = baseContext
        if (base != null) return base
        val at = Class.forName("android.app.ActivityThread")
        val current = at.getMethod("currentActivityThread").invoke(null)
            ?: at.getMethod("systemMain").invoke(null)
        return at.getMethod("getSystemContext").invoke(current) as Context
    }

    /** Sistem servisleri çağıranın shell (uid 2000) olduğunu doğrular; paket adı da ona uymalı. */
    private class ShellContext(base: Context) : ContextWrapper(base) {
        override fun getPackageName(): String = SHELL_PACKAGE
        override fun getOpPackageName(): String = SHELL_PACKAGE
        override fun getApplicationContext(): Context = this
        override fun getAttributionSource(): AttributionSource =
            AttributionSource.Builder(android.os.Process.SHELL_UID)
                .setPackageName(SHELL_PACKAGE)
                .build()
    }

    // ------------------------------------------------------------------
    // Dokunma enjeksiyonu (sanal ekrana)
    // ------------------------------------------------------------------

    private val inputManager: Any by lazy {
        if (Build.VERSION.SDK_INT >= 34) {
            Class.forName("android.hardware.input.InputManagerGlobal")
                .getMethod("getInstance").invoke(null)!!
        } else {
            Class.forName("android.hardware.input.InputManager")
                .getMethod("getInstance").invoke(null)!!
        }
    }

    private val injectMethod by lazy {
        inputManager.javaClass.getMethod(
            "injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType
        )
    }

    private val setDisplayIdMethod by lazy {
        MotionEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
    }

    /** DISPLAY_STAGE -> sahne ekranının gerçek numarası; diğerleri olduğu gibi (0 = telefon). */
    private fun resolveDisplay(id: Int): Int =
        if (id == ShellProtocol.DISPLAY_STAGE) appDisplay?.display?.displayId ?: -1 else id

    private fun injectTouch(displayId: Int, action: Int, downTime: Long, xs: FloatArray, ys: FloatArray) {
        if (displayId < 0) return
        val count = minOf(xs.size, ys.size)
        if (count == 0) return
        val props = Array(count) { i ->
            MotionEvent.PointerProperties().apply {
                id = i
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        }
        val coords = Array(count) { i ->
            MotionEvent.PointerCoords().apply {
                x = xs[i]
                y = ys[i]
                pressure = 1f
                size = 1f
            }
        }
        val event = MotionEvent.obtain(
            downTime, SystemClock.uptimeMillis(), action, count, props, coords,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0
        )
        try {
            setDisplayIdMethod.invoke(event, displayId)
            injectMethod.invoke(inputManager, event, 0 /* INJECT_INPUT_EVENT_MODE_ASYNC */)
        } finally {
            event.recycle()
        }
    }

    // ------------------------------------------------------------------
    // Güncelleme kurulumu
    // ------------------------------------------------------------------

    private fun installApk(pfd: ParcelFileDescriptor, size: Long): String {
        val process = ProcessBuilder(
            "cmd", "package", "install", "-r", "-i", "com.android.vending", "-S", size.toString()
        ).redirectErrorStream(true).start()
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            process.outputStream.use { output -> input.copyTo(output) }
        }
        val out = process.inputStream.bufferedReader().use { it.readText() }
        process.waitFor()
        return out.trim()
    }

    private fun exec(vararg cmd: String): String {
        val process = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = process.inputStream.bufferedReader().use { it.readText() }
        process.waitFor()
        return out.trim()
    }

    companion object {
        private const val SHELL_PACKAGE = "com.android.shell"

        // DisplayManager.VIRTUAL_DISPLAY_FLAG_* (bir kısmı gizli API)
        private const val FLAG_PUBLIC = 1
        private const val FLAG_PRESENTATION = 1 shl 1
        private const val FLAG_OWN_CONTENT_ONLY = 1 shl 3
        private const val FLAG_SUPPORTS_TOUCH = 1 shl 6
        private const val FLAG_ROTATES_WITH_CONTENT = 1 shl 7
        private const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        private const val FLAG_TRUSTED = 1 shl 10
        private const val FLAG_OWN_DISPLAY_GROUP = 1 shl 11
        private const val FLAG_ALWAYS_UNLOCKED = 1 shl 12
        private const val FLAG_TOUCH_FEEDBACK_DISABLED = 1 shl 13
        private const val FLAG_OWN_FOCUS = 1 shl 14
        private const val FLAG_DEVICE_DISPLAY_GROUP = 1 shl 15
    }
}
