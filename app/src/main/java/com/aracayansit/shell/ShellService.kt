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
import android.os.PowerManager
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
 *  - Araca özel sanal ekranlar (uygulamalar ve harita penceresi) oluşturur, uygulamaları orada açar.
 *  - Bu ekranları telefon uyurken de açık tutar ve onlara dokunma/tuş olayları gönderir.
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

    /** Açık sanal ekranlar: ShellProtocol.KIND_STAGE (uygulamalar) ve KIND_MAP (harita penceresi). */
    private val displays = HashMap<Int, VirtualDisplay>()

    /** Her sanal ekrana özel uyanık tutma kilidi: telefon uyusa da araç ekranı açık kalsın. */
    private val wakeLocks = HashMap<Int, PowerManager.WakeLock>()

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == ShellProtocol.TX_DESTROY || code == ShellProtocol.TX_DESTROY_ALT) {
            displays.keys.toList().forEach { releaseDisplay(it) }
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
                    val kind = data.readInt()
                    val surface = Surface.CREATOR.createFromParcel(data)
                    val w = data.readInt(); val h = data.readInt(); val dpi = data.readInt()
                    val id = createDisplay(kind, surface, w, h, dpi)
                    reply?.writeNoException()
                    reply?.writeInt(id)
                }
                ShellProtocol.TX_SET_SURFACE -> {
                    val kind = data.readInt()
                    val surface = Surface.CREATOR.createFromParcel(data)
                    displays[kind]?.surface = surface
                    reply?.writeNoException()
                }
                ShellProtocol.TX_RESIZE_DISPLAY -> {
                    val kind = data.readInt()
                    val w = data.readInt(); val h = data.readInt(); val dpi = data.readInt()
                    displays[kind]?.resize(w, h, dpi)
                    reply?.writeNoException()
                }
                ShellProtocol.TX_RELEASE_DISPLAY -> {
                    releaseDisplay(data.readInt())
                    reply?.writeNoException()
                }
                ShellProtocol.TX_START_ACTIVITY -> {
                    val kind = data.readInt()
                    val component = data.readString() ?: ""
                    val out = startOnDisplay(kind, component)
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
                ShellProtocol.TX_DISPLAY_STATE -> {
                    val display = displays[data.readInt()]?.display
                    reply?.writeNoException()
                    reply?.writeInt(display?.displayId ?: -1)
                    reply?.writeInt(display?.state ?: 0)
                }
                ShellProtocol.TX_START_URL -> {
                    val kind = data.readInt()
                    val url = data.readString() ?: ""
                    val pkg = data.readString() ?: ""
                    val id = displays[kind]?.display?.displayId ?: throw IllegalStateException("Sanal ekran yok")
                    val out = exec(
                        "am", "start", "--display", id.toString(), "--windowingMode", "1",
                        "-f", "0x10000000", "-a", "android.intent.action.VIEW", "-d", url, "-p", pkg
                    )
                    reply?.writeNoException()
                    reply?.writeString(out)
                }
                ShellProtocol.TX_WAKE_DISPLAY -> {
                    wakeDisplay(data.readInt())
                    reply?.writeNoException()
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
    // Araca özel sanal ekranlar (sahne ve harita)
    // ------------------------------------------------------------------

    private fun createDisplay(kind: Int, surface: Surface, w: Int, h: Int, dpi: Int): Int {
        releaseDisplay(kind)
        val dm = displayManager()
        val name = if (kind == ShellProtocol.KIND_MAP) "Ayna-Harita" else "Ayna-Sahne"
        var flags = FLAG_PUBLIC or FLAG_PRESENTATION or FLAG_OWN_CONTENT_ONLY or
            FLAG_SUPPORTS_TOUCH or FLAG_DESTROY_CONTENT_ON_REMOVAL
        if (Build.VERSION.SDK_INT >= 33) {
            // Kendi güç grubu: telefonun ekranı uyusa da bu ekran ayrı yönetilir.
            flags = flags or FLAG_TRUSTED or FLAG_OWN_DISPLAY_GROUP or
                FLAG_ALWAYS_UNLOCKED or FLAG_TOUCH_FEEDBACK_DISABLED
        }
        if (Build.VERSION.SDK_INT >= 34) {
            flags = flags or FLAG_OWN_FOCUS
        }
        val vd = try {
            dm.createVirtualDisplay(name, w, h, dpi, surface, flags)
        } catch (e: Exception) {
            // Bazı cihazlar gelişmiş bayrakları kabul etmez; temel bayraklarla dene.
            dm.createVirtualDisplay(
                name, w, h, dpi, surface,
                FLAG_PUBLIC or FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH or FLAG_DESTROY_CONTENT_ON_REMOVAL
            )
        } ?: throw IllegalStateException("Sanal ekran oluşturulamadı")
        displays[kind] = vd
        val id = vd.display.displayId
        lockOrientation(id)
        if (kind == ShellProtocol.KIND_STAGE) {
            // Klavye telefon yerine araç ekranında açılsın (ör. YouTube araması).
            try { exec("cmd", "window", "set-display-ime-policy", id.toString(), "local") } catch (_: Exception) {}
            try { exec("cmd", "window", "set-display-ime-policy", "-d", id.toString(), "local") } catch (_: Exception) {}
        }
        acquireDisplayWakeLock(kind, id)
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

    private fun releaseDisplay(kind: Int) {
        try { wakeLocks.remove(kind)?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
        try { displays.remove(kind)?.release() } catch (_: Exception) {}
    }

    private fun startOnDisplay(kind: Int, component: String): String {
        val id = displays[kind]?.display?.displayId ?: throw IllegalStateException("Sanal ekran yok")
        return exec(
            "am", "start", "--display", id.toString(), "--windowingMode", "1",
            "-f", "0x10000000", "-n", component
        )
    }

    // ------------------------------------------------------------------
    // Ekrana özel uyanık tutma (Android'in sanal cihazlar için kullandığı yöntem)
    // ------------------------------------------------------------------

    private val powerManager: PowerManager by lazy {
        systemContext().getSystemService(PowerManager::class.java)
    }

    private fun acquireDisplayWakeLock(kind: Int, displayId: Int) {
        try {
            wakeLocks.remove(kind)?.let { if (it.isHeld) it.release() }
            val method = PowerManager::class.java.getMethod(
                "newWakeLock", Int::class.javaPrimitiveType, String::class.java, Int::class.javaPrimitiveType
            )
            @Suppress("DEPRECATION")
            val flags = PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP
            val lock = method.invoke(powerManager, flags, "Ayna:ekran$kind", displayId) as PowerManager.WakeLock
            lock.setReferenceCounted(false)
            lock.acquire()
            wakeLocks[kind] = lock
        } catch (_: Throwable) {
            // Eski Android: ekrana özel kilit yok; uygulama tarafındaki yedek yöntem devreye girer.
        }
    }

    /** Sahnenin güç grubunu (yalnızca onu) uyandırır; telefonun kendisi uykuda kalır. */
    private fun wakeDisplay(kind: Int) {
        val id = displays[kind]?.display?.displayId ?: return
        acquireDisplayWakeLock(kind, id)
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

    /** DISPLAY_STAGE / DISPLAY_MAP -> gerçek ekran numarası; diğerleri olduğu gibi (0 = telefon). */
    private fun resolveDisplay(id: Int): Int = when (id) {
        ShellProtocol.DISPLAY_STAGE -> displays[ShellProtocol.KIND_STAGE]?.display?.displayId ?: -1
        ShellProtocol.DISPLAY_MAP -> displays[ShellProtocol.KIND_MAP]?.display?.displayId ?: -1
        else -> id
    }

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
    }
}
