package com.aracayansit

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import androidx.core.content.ContextCompat
import com.aracayansit.shell.ShellClient
import com.aracayansit.shell.ShellProtocol
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * Ayna'nın kalbi: araç ekranına ne çizileceğine karar verir.
 *
 *  - HOME:   Ayna'nın kendi ana ekranı (uygulama kutucukları, saat).
 *  - STAGE:  "Sahne" — uygulamalar araca özel ikinci bir ekranda açılır (Shizuku gerekir).
 *            Telefonun kendi ekranından bağımsızdır; telefon kilitliyken de sürebilir.
 *  - MIRROR: Telefon ekranının yansıması (MediaProjection, Shizuku gerekmez).
 */
object AynaEngine {
    private const val TAG = "Ayna"

    enum class Mode { HOME, MIRROR, STAGE }

    private val main = Handler(Looper.getMainLooper())
    private val renderThread = HandlerThread("ayna-render").apply { start() }
    private val render = Handler(renderThread.looper)
    /** Shizuku çağrıları sırayla, arka planda. */
    private val shell = Executors.newSingleThreadExecutor()

    /** Araç yüzeyi, görünür alan ve kutucuk konumları (ana + çizim iş parçacığı). */
    private val surfaceLock = Any()

    private lateinit var appContext: Context

    // ------------------------------------------------------------------
    // Durum
    // ------------------------------------------------------------------
    @Volatile var mode = Mode.HOME; private set
    @Volatile var isCarConnected = false; private set
    @Volatile var isProjecting = false; private set
    @Volatile var isStageActive = false; private set
    /** Sahnede en son açılan uygulamanın paket adı. */
    @Volatile var stageApp: String? = null; private set
    /** Telefonun ekran paneli Ayna tarafından söndürüldü mü? */
    @Volatile var isPhoneScreenOff = false; private set

    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val messageListeners = CopyOnWriteArraySet<(String) -> Unit>()

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    fun addMessageListener(l: (String) -> Unit) { messageListeners.add(l) }
    fun removeMessageListener(l: (String) -> Unit) { messageListeners.remove(l) }

    private fun notifyListeners() = onMain { listeners.forEach { it() } }
    fun message(text: String) = onMain { messageListeners.forEach { it(text) } }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    val canUseStage: Boolean get() = ShellClient.isConnected

    fun init(context: Context) {
        appContext = context.applicationContext
        isPhoneInteractive = appContext.getSystemService(PowerManager::class.java).isInteractive
        ContextCompat.registerReceiver(
            appContext, screenReceiver,
            IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON) },
            ContextCompat.RECEIVER_EXPORTED
        )
        AppCatalog.addListener { requestDraw() }
        ShellClient.addListener {
            // Shizuku bağlantısı koptuysa sahne de gitmiştir: durumu sıfırla.
            if (!ShellClient.isConnected && isStageActive) forgetStage()
            requestDraw()
            notifyListeners()
        }
        scheduleClockTick()
    }

    // ------------------------------------------------------------------
    // Araç yüzeyi (Android Auto)
    // ------------------------------------------------------------------
    private var carSurface: Surface? = null
    private var carWidth = 0
    private var carHeight = 0
    private var carDpi = 160
    private val visibleArea = Rect()

    fun setCarSurface(surface: Surface?, width: Int, height: Int, dpi: Int) = onMain {
        if (surface == null || width <= 0 || height <= 0) return@onMain
        synchronized(surfaceLock) {
            carSurface = surface
            if (visibleArea.isEmpty || visibleArea.right > width || visibleArea.bottom > height) {
                visibleArea.set(0, 0, width, height)
            }
        }
        carWidth = width
        carHeight = height
        carDpi = if (dpi > 0) dpi else 160
        if (!isCarConnected) AynaLog.log("Araç ekranı bağlandı (${width}x$height, $carDpi dpi)")
        isCarConnected = true
        ensureMirrorDisplay()
        if (isStageActive) resizeStage()
        requestDraw()
        notifyListeners()
    }

    fun setVisibleArea(area: Rect) = onMain {
        synchronized(surfaceLock) { visibleArea.set(area) }
        requestDraw()
    }

    fun clearCarSurface() = onMain {
        synchronized(surfaceLock) { carSurface = null }
        isCarConnected = false
        notifyListeners()
    }

    /** Android Auto oturumu kapandı (araçtan inildi): sahneyi kapat, telefonu normale döndür. */
    fun onCarSessionEnded() = onMain {
        AynaLog.log("Android Auto oturumu bitti")
        // Önce telefonu uyut (cepteyken ekranı yanmasın), sonra sahneyi kapat.
        if (isPhoneScreenOff) sleepPhone()
        closeMap()
        closeStage()
        mode = Mode.HOME
        notifyListeners()
    }

    // ------------------------------------------------------------------
    // Uygulama açma / gezinme
    // ------------------------------------------------------------------

    /**
     * Bir uygulamayı araçta açar.
     * Shizuku bağlıysa sahnede (araca özel ekranda), değilse telefonda açıp yansıtır.
     */
    fun openApp(packageName: String, fromCar: Boolean) = onMain {
        val entry = AppCatalog.find(packageName)
        if (entry == null) {
            message("Uygulama bulunamadı.")
            return@onMain
        }
        if (!isCarConnected) {
            message("Araç ekranı bağlı değil. Önce telefonu araca bağlayıp Android Auto'da Ayna'yı açın.")
            return@onMain
        }
        if (fromCar && !AppCatalog.safetyNoticeShown) {
            AppCatalog.safetyNoticeShown = true
            message("Güvenliğiniz için videoları yalnızca araç park hâlindeyken izleyin.")
        }
        if (canUseStage) {
            ensureStage()
            stageApp = packageName
            mode = Mode.STAGE
            requestDraw()
            notifyListeners()
            val component = entry.component.flattenToShortString()
            shell.execute {
                try {
                    val url = entry.url
                    val out = if (url != null) ShellClient.startUrl(ShellProtocol.KIND_STAGE, url, entry.component.packageName)
                    else ShellClient.startActivity(ShellProtocol.KIND_STAGE, component)
                    AynaLog.log("Sahnede açıldı: ${entry.label} → $out")
                    if (out.contains("Error", ignoreCase = true)) message("${entry.label} açılamadı: $out")
                } catch (e: Exception) {
                    Log.w(TAG, "Sahnede açılamadı", e)
                    message("${entry.label} açılamadı: ${e.message}")
                }
            }
            if (fromCar && AppCatalog.autoScreenOff && !isPhoneDark) {
                main.postDelayed({ if (!isPhoneDark) togglePhoneScreen() }, 1500)
            }
        } else if (isProjecting) {
            PhoneControls.launchOnPhone(entry)
            mode = Mode.MIRROR
            requestDraw()
            notifyListeners()
        } else {
            message("Telefonda Ayna'yı açıp \"Ekranı paylaş\"a dokunun. (Gelişmiş modda bu gerekmez.)")
        }
    }

    fun showPhoneScreen() = onMain {
        if (!isProjecting) {
            message("Telefonda Ayna'yı açıp \"Ekranı paylaş\"a dokunun.")
            return@onMain
        }
        mode = Mode.MIRROR
        requestDraw()
        notifyListeners()
    }

    fun goHome() = onMain {
        mode = Mode.HOME
        requestDraw()
        notifyListeners()
    }

    fun back() = onMain {
        when {
            mode == Mode.STAGE && canUseStage -> sendKey(ShellProtocol.DISPLAY_STAGE, KeyEvent.KEYCODE_BACK)
            mode == Mode.MIRROR && canUseStage -> sendKey(0, KeyEvent.KEYCODE_BACK)
            else -> goHome()
        }
    }

    /** Araçta açık olan uygulamayı kapatır (hangi ekranda olunursa olsun). */
    fun closeCurrentApp() = onMain {
        AynaLog.log("Uygulama kapatıldı: $stageApp")
        closeStage()
        if (mode == Mode.STAGE) mode = Mode.HOME
        requestDraw()
        notifyListeners()
    }

    /** Sahnedeki uygulamayı kapatır ya da ekran paylaşımını durdurur. */
    fun closeCurrent() = onMain {
        when (mode) {
            Mode.STAGE -> closeStage()
            Mode.MIRROR -> stopMirror()
            Mode.HOME -> {}
        }
        mode = Mode.HOME
        requestDraw()
        notifyListeners()
    }

    // ------------------------------------------------------------------
    // Telefon ekranını yansıtma (MediaProjection)
    // ------------------------------------------------------------------
    private var projection: MediaProjection? = null
    private var mirrorDisplay: VirtualDisplay? = null
    private var mirrorReader: ImageReader? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "Ekran paylaşımı sistem tarafından durduruldu")
            stopMirror()
        }
    }

    /** MirrorService, kullanıcı izni verdikten sonra çağırır. */
    fun startMirror(p: MediaProjection) = onMain {
        if (projection != null) releaseProjection()
        projection = p
        p.registerCallback(projectionCallback, main)
        isProjecting = true
        if (mode == Mode.HOME && !isStageActive) mode = Mode.MIRROR
        ensureMirrorDisplay()
        requestDraw()
        notifyListeners()
    }

    fun stopMirror() = onMain {
        if (projection == null) return@onMain
        releaseProjection()
        if (mode == Mode.MIRROR) mode = Mode.HOME
        if (isPhoneScreenOff && !isStageActive) setPhoneScreenOff(false)
        requestDraw()
        notifyListeners()
    }

    private fun releaseProjection() {
        val p = projection
        projection = null
        isProjecting = false
        mirrorDisplay?.release()
        mirrorDisplay = null
        val r = mirrorReader
        mirrorReader = null
        render.post { r?.close(); mirrorBitmap = null }
        if (p != null) {
            try { p.unregisterCallback(projectionCallback) } catch (_: Exception) {}
            try { p.stop() } catch (_: Exception) {}
        }
    }

    private fun ensureMirrorDisplay() {
        val p = projection ?: return
        if (carWidth <= 0 || carHeight <= 0) return
        val current = mirrorReader
        if (current != null && current.width == carWidth && current.height == carHeight) return

        val reader = ImageReader.newInstance(carWidth, carHeight, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ onMirrorFrame(it) }, render)
        val vd = mirrorDisplay
        if (vd == null) {
            mirrorDisplay = try {
                p.createVirtualDisplay(
                    "Ayna-Yansima", carWidth, carHeight, carDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.surface, null, main
                )
            } catch (e: Exception) {
                Log.e(TAG, "Yansıtma ekranı oluşturulamadı", e)
                reader.close()
                stopMirror()
                return
            }
        } else {
            vd.surface = reader.surface
            vd.resize(carWidth, carHeight, carDpi)
        }
        mirrorReader = reader
        if (current != null) render.post { current.close() }
    }

    // ------------------------------------------------------------------
    // Sahne (araca özel ekran, Shizuku)
    // ------------------------------------------------------------------
    private var stageReader: ImageReader? = null
    private var stageW = 0
    private var stageH = 0

    private fun newStageReader(w: Int, h: Int): ImageReader =
        ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2).apply {
            setOnImageAvailableListener({ onStageFrame(it) }, render)
        }

    private fun ensureStage() {
        if (isStageActive) {
            if (stageW != carWidth || stageH != carHeight) resizeStage()
            return
        }
        val w = carWidth
        val h = carHeight
        val dpi = carDpi
        val reader = newStageReader(w, h)
        stageReader = reader
        stageW = w
        stageH = h
        isStageActive = true
        shell.execute {
            try {
                ShellClient.createDisplay(ShellProtocol.KIND_STAGE, reader.surface, w, h, dpi)
            } catch (e: Exception) {
                AynaLog.log("Sahne oluşturulamadı: ${e.message}")
                message("Araç ekranı hazırlanamadı: ${e.message}")
                main.post { closeStage(); mode = Mode.HOME; requestDraw(); notifyListeners() }
            }
        }
    }

    private fun resizeStage() {
        if (!isStageActive || carWidth <= 0) return
        val old = stageReader
        val w = carWidth
        val h = carHeight
        val dpi = carDpi
        val reader = newStageReader(w, h)
        stageReader = reader
        stageW = w
        stageH = h
        shell.execute {
            try {
                ShellClient.setDisplaySurface(ShellProtocol.KIND_STAGE, reader.surface)
                ShellClient.resizeDisplay(ShellProtocol.KIND_STAGE, w, h, dpi)
            } catch (e: Exception) {
                Log.w(TAG, "Sahne boyutlandırılamadı", e)
            }
            render.post { old?.close() }
        }
    }

    private fun closeStage() {
        if (!isStageActive) return
        isStageActive = false
        stageApp = null
        val reader = stageReader
        stageReader = null
        shell.execute {
            try { ShellClient.releaseDisplay(ShellProtocol.KIND_STAGE) } catch (_: Exception) {}
            render.post { reader?.close(); stageBitmap = null }
        }
        if (isPhoneScreenOff && !isProjecting) setPhoneScreenOff(false)
    }

    // ------------------------------------------------------------------
    // Harita penceresi (Google Haritalar, ayrı bir sanal ekranda)
    // ------------------------------------------------------------------
    const val MAPS_PACKAGE = "com.google.android.apps.maps"

    @Volatile var isMapOpen = false; private set
    @Volatile var isMapVisible = false; private set
    private var mapReader: ImageReader? = null
    private var mapW = 0
    private var mapH = 0
    /** Harita penceresinin araç ekranındaki yeri (surfaceLock ile korunur). */
    private val mapRect = RectF()
    /** 0 sağ-alt, 1 sol-alt, 2 sol-üst, 3 sağ-üst */
    private var mapCorner = 0
    private var mapScale = 1f
    /** Haritalar'ın başlatma bileşeni (pencereye geri getirmek için). */
    private var mapComponent: String? = null
    /** Harita penceresi boş mu (Haritalar telefona taşınmış olabilir)? Çizim iş parçacığı yazar. */
    @Volatile private var mapEmpty = false

    /** Son dokunuş harita penceresine miydi? (Kaydırma o zaman haritayı kaydırır.) */
    @Volatile private var lastTouchOnMap = false

    /** Menüdeki "Harita" düğmesi: ilk basışta açar, sonra gösterir/gizler. */
    fun toggleMap() = onMain {
        if (!canUseStage) {
            message("Harita penceresi için gelişmiş mod (Shizuku) gerekli.")
            return@onMain
        }
        if (!isCarConnected) return@onMain
        if (!isMapOpen) {
            openMap()
            return@onMain
        }
        isMapVisible = !isMapVisible
        if (!isMapVisible) lastTouchOnMap = false else relaunchMap()
        AynaLog.log(if (isMapVisible) "Harita gösterildi" else "Harita gizlendi")
        requestDraw()
        notifyListeners()
    }

    private fun openMap() {
        val component = appContext.packageManager.getLaunchIntentForPackage(MAPS_PACKAGE)?.component
        if (component == null) {
            message("Google Haritalar telefonda yüklü değil.")
            return
        }
        mapScale = 1f
        mapCorner = 0
        mapComponent = component.flattenToShortString()
        layoutMapRect()
        val r = mapRectCopy()
        val w = even(r.width().toInt())
        val h = even(r.height().toInt())
        val reader = newMapReader(w, h)
        mapReader = reader
        mapW = w
        mapH = h
        isMapOpen = true
        isMapVisible = true
        requestDraw()
        notifyListeners()
        val dpi = carDpi
        shell.execute {
            try {
                ShellClient.createDisplay(ShellProtocol.KIND_MAP, reader.surface, w, h, dpi)
                val out = ShellClient.startActivity(ShellProtocol.KIND_MAP, component.flattenToShortString())
                AynaLog.log("Harita açıldı: $out")
            } catch (e: Exception) {
                AynaLog.log("Harita açılamadı: ${e.message}")
                message("Harita açılamadı: ${e.message}")
                main.post { closeMap() }
            }
        }
    }

    fun closeMap() = onMain {
        if (!isMapOpen) return@onMain
        isMapOpen = false
        isMapVisible = false
        lastTouchOnMap = false
        main.removeCallbacks(mapResize)
        val reader = mapReader
        mapReader = null
        shell.execute {
            try { ShellClient.releaseDisplay(ShellProtocol.KIND_MAP) } catch (_: Exception) {}
            render.post { reader?.close(); mapBitmap = null }
        }
        requestDraw()
        notifyListeners()
    }

    /**
     * Haritalar telefondan açılınca Android onu bu pencereden alıp telefona taşır.
     * Bu, haritayı yeniden pencereye getirir.
     */
    private fun relaunchMap() {
        val component = mapComponent ?: return
        if (!isMapOpen) return
        shell.execute {
            try {
                ShellClient.startActivity(ShellProtocol.KIND_MAP, component)
                AynaLog.log("Harita pencereye geri getirildi")
            } catch (e: Exception) {
                AynaLog.log("Harita geri getirilemedi: ${e.message}")
            }
        }
    }

    /** Haritanın içinde yakınlaştır / uzaklaştır (Google Haritalar hareketleriyle). */
    private fun mapZoom(zoomIn: Boolean) {
        if (mapW <= 0 || mapH <= 0) return
        val cx = mapW / 2f
        val cy = mapH / 2f
        val d = minOf(mapW, mapH) * 0.12f
        val pointer1 = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        shell.execute {
            try {
                if (zoomIn) {
                    // Çift dokunma: yakınlaştır
                    repeat(2) {
                        val t = SystemClock.uptimeMillis()
                        ShellClient.touch(ShellProtocol.DISPLAY_MAP, MotionEvent.ACTION_DOWN, t, floatArrayOf(cx), floatArrayOf(cy))
                        ShellClient.touch(ShellProtocol.DISPLAY_MAP, MotionEvent.ACTION_UP, t, floatArrayOf(cx), floatArrayOf(cy))
                        Thread.sleep(80)
                    }
                } else {
                    // İki parmakla tek dokunma: uzaklaştır
                    val t = SystemClock.uptimeMillis()
                    val xs = floatArrayOf(cx - d, cx + d)
                    val ys = floatArrayOf(cy, cy)
                    ShellClient.touch(ShellProtocol.DISPLAY_MAP, MotionEvent.ACTION_DOWN, t, floatArrayOf(xs[0]), floatArrayOf(ys[0]))
                    ShellClient.touch(ShellProtocol.DISPLAY_MAP, MotionEvent.ACTION_POINTER_DOWN or pointer1, t, xs, ys)
                    Thread.sleep(60)
                    ShellClient.touch(ShellProtocol.DISPLAY_MAP, MotionEvent.ACTION_POINTER_UP or pointer1, t, xs, ys)
                    ShellClient.touch(ShellProtocol.DISPLAY_MAP, MotionEvent.ACTION_UP, t, floatArrayOf(xs[0]), floatArrayOf(ys[0]))
                }
            } catch (e: Exception) {
                AynaLog.log("Harita yakınlaştırılamadı: ${e.message}")
            }
        }
    }

    /** Harita penceresinin içindeki + / − düğmelerinin yeri (araç ekranı koordinatları). */
    private fun mapZoomButtons(r: RectF): Pair<RectF, RectF> {
        val size = (minOf(r.width(), r.height()) * 0.15f).coerceIn(34f, 76f)
        val gap = size * 0.25f
        val left = r.left + size * 0.35f
        val zoomIn = RectF(left, r.centerY() - gap / 2f - size, left + size, r.centerY() - gap / 2f)
        val zoomOut = RectF(left, r.centerY() + gap / 2f, left + size, r.centerY() + gap / 2f + size)
        return zoomIn to zoomOut
    }

    fun mapBigger() = onMain { scaleMap(1.2f) }
    fun mapSmaller() = onMain { scaleMap(1f / 1.2f) }

    /** Harita penceresini sırayla köşelere taşır. */
    fun mapMove() = onMain {
        if (!isMapVisible) return@onMain
        mapCorner = (mapCorner + 1) % 4
        layoutMapRect()
        requestDraw()
    }

    private fun scaleMap(factor: Float) {
        if (!isMapVisible) return
        mapScale = (mapScale * factor).coerceIn(0.6f, 2.3f)
        layoutMapRect()
        requestDraw()
        main.removeCallbacks(mapResize)
        main.postDelayed(mapResize, 450)
    }

    private fun layoutMapRect() {
        var area = synchronized(surfaceLock) { Rect(visibleArea) }
        if (area.isEmpty) area = Rect(0, 0, carWidth, carHeight)
        val w = (area.width() * 0.42f * mapScale).coerceAtMost(area.width() * 0.96f)
        val h = (area.height() * 0.62f * mapScale).coerceAtMost(area.height() * 0.86f)
        val m = minOf(area.width(), area.height()) * 0.03f
        val topMargin = area.height() * 0.12f // sağ üstteki "Menü" düğmesine yer bırak
        val left = if (mapCorner == 0 || mapCorner == 3) area.right - m - w else area.left + m
        val top = if (mapCorner == 0 || mapCorner == 1) area.bottom - m - h else area.top + topMargin
        synchronized(surfaceLock) { mapRect.set(left, top, left + w, top + h) }
    }

    private fun mapRectCopy(): RectF = synchronized(surfaceLock) { RectF(mapRect) }

    private fun newMapReader(w: Int, h: Int): ImageReader =
        ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2).apply {
            setOnImageAvailableListener({ onMapFrame(it) }, render)
        }

    /** Pencere boyutu değişince haritanın ekranını da yeni boyuta getir (harita yeniden yerleşsin). */
    private val mapResize = Runnable {
        if (!isMapOpen) return@Runnable
        val r = mapRectCopy()
        val w = even(r.width().toInt())
        val h = even(r.height().toInt())
        if (kotlin.math.abs(w - mapW) < 8 && kotlin.math.abs(h - mapH) < 8) return@Runnable
        val old = mapReader
        val reader = newMapReader(w, h)
        mapReader = reader
        mapW = w
        mapH = h
        val dpi = carDpi
        shell.execute {
            try {
                ShellClient.setDisplaySurface(ShellProtocol.KIND_MAP, reader.surface)
                ShellClient.resizeDisplay(ShellProtocol.KIND_MAP, w, h, dpi)
            } catch (e: Exception) {
                AynaLog.log("Harita boyutlandırılamadı: ${e.message}")
            }
            render.post { old?.close() }
        }
    }

    private fun even(v: Int) = maxOf(2, v and 1.inv())

    /** Shizuku servisi öldüğünde: sahne zaten yok, yalnızca kendi durumumuzu temizle. */
    private fun forgetStage() {
        isStageActive = false
        stageApp = null
        val reader = stageReader
        stageReader = null
        render.post { reader?.close(); stageBitmap = null }
        if (mode == Mode.STAGE) mode = Mode.HOME
        if (isMapOpen) {
            isMapOpen = false
            isMapVisible = false
            val mr = mapReader
            mapReader = null
            render.post { mr?.close(); mapBitmap = null }
        }
        markPhoneScreenOn()
        message("Gelişmiş mod bağlantısı koptu. Shizuku'yu yeniden başlatın.")
    }

    // ------------------------------------------------------------------
    // Telefon ekranı: söndür / yak (Shizuku) — kilitliyken çalışma
    // ------------------------------------------------------------------
    private var wakeLock: PowerManager.WakeLock? = null

    @Suppress("DEPRECATION")
    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        if (wakeLock == null) {
            val pm = appContext.getSystemService(PowerManager::class.java)
            wakeLock = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "Ayna:ekran")
                .apply { setReferenceCounted(false) }
        }
        wakeLock?.acquire()
    }

    private fun releaseWakeLock() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
    }

    // Ekran durumu takibi:
    //  - isPhoneScreenOff: panel Ayna tarafından karartıldı (sistem kendini "açık" sanıyor).
    //  - pendingPanelOff: kilitlenme sonrası uyandırdık; ekran tamamen açılınca paneli karartacağız.
    private var pendingPanelOff = false
    private var selfWakeAt = 0L

    /** Panel karanlık tutulurken sistem kendiliğinden yakarsa (bildirim vb.) yeniden karart. */
    private val panelGuard = object : Runnable {
        override fun run() {
            if (!isPhoneScreenOff) return
            if (!pendingPanelOff && canUseStage) shell.execute {
                try { ShellClient.setScreenPower(false) } catch (_: Exception) {}
            }
            main.postDelayed(this, 4000)
        }
    }

    private fun startPanelGuard() {
        main.removeCallbacks(panelGuard)
        main.postDelayed(panelGuard, 4000)
    }

    private fun stopPanelGuard() = main.removeCallbacks(panelGuard)

    /** Telefonun ekran panelini söndürür; sistem uyanık kalır, araçta görüntü sürer. */
    fun setPhoneScreenOff(off: Boolean) = onMain {
        if (off == isPhoneScreenOff) return@onMain
        if (off && !canUseStage) {
            message("Telefon ekranını kapatmak için Shizuku bağlantısı gerekli. Bunun yerine \"Karart\"ı kullanabilirsiniz.")
            return@onMain
        }
        if (off) acquireWakeLock()
        isPhoneScreenOff = off
        pendingPanelOff = false
        if (off) startPanelGuard() else stopPanelGuard()
        notifyListeners()
        shell.execute {
            val ok = try { ShellClient.setScreenPower(!off); true } catch (e: Exception) {
                Log.w(TAG, "Ekran gücü değiştirilemedi", e); false
            }
            main.post {
                if (!off) releaseWakeLock()
                if (!ok && off) {
                    isPhoneScreenOff = false
                    stopPanelGuard()
                    releaseWakeLock()
                    message("Telefon ekranı kapatılamadı.")
                    notifyListeners()
                }
            }
        }
    }

    /** Telefon ekranı artık normal açık: Ayna'nın bildiği durumu sıfırla. */
    private fun markPhoneScreenOn() {
        val changed = isPhoneScreenOff
        isPhoneScreenOff = false
        pendingPanelOff = false
        stopPanelGuard()
        releaseWakeLock()
        if (changed) notifyListeners()
    }

    /** Telefonu gerçekten uyku moduna al (araçtan inildiğinde). */
    private fun sleepPhone() {
        markPhoneScreenOn()
        if (canUseStage) shell.execute {
            try { ShellClient.key(-1, KeyEvent.KEYCODE_SLEEP) } catch (_: Exception) {}
        }
    }

    private val applyPendingPanelOff = Runnable {
        if (pendingPanelOff && isPhoneScreenOff) {
            pendingPanelOff = false
            shell.execute {
                try { ShellClient.setScreenPower(false) } catch (e: Exception) {
                    Log.w(TAG, "Panel karartılamadı", e)
                }
            }
            startPanelGuard()
        }
    }

    // ------------------------------------------------------------------
    // Telefonun kendi ekranı: kullanıcı telefonu her zamanki gibi kullanır
    // ------------------------------------------------------------------

    /** Telefonun ekranı sistem açısından açık mı (güç tuşuyla kapatılmadı mı)? */
    @Volatile var isPhoneInteractive = true; private set

    /** Araç tarafı için: telefonun ekranı şu an karanlık mı (kilitli ya da Ayna karartmış)? */
    val isPhoneDark: Boolean get() = !isPhoneInteractive || isPhoneScreenOff

    /**
     * Sahne, telefon uyurken açık kalabiliyor mu? İlk kilitlemede öğrenilir.
     * null: henüz bilinmiyor, true: kalıyor (ideal), false: kalmıyor (yedek yöntem).
     */
    @Volatile private var stageSurvivesSleep: Boolean? = null

    private val STATE_ON = 2 // android.view.Display.STATE_ON

    /**
     * Araçtaki "Ekranı kapat / Ekranı aç" düğmesi.
     * Sahnede: telefon gerçekten kilitlenir (güç tuşu gibi), araç ekranı açık kalır.
     * Ekran paylaşımında: telefonun görüntüsü gerektiği için yalnızca panel karartılır.
     */
    fun togglePhoneScreen() = onMain {
        if (!canUseStage) {
            message("Telefon ekranını kapatmak için gelişmiş mod (Shizuku) gerekli. Bunun yerine \"Karart\"ı kullanabilirsiniz.")
            return@onMain
        }
        if (isPhoneDark) {
            AynaLog.log("Ekranı aç düğmesi")
            if (isPhoneScreenOff) setPhoneScreenOff(false)
            else shell.execute { try { ShellClient.key(-1, KeyEvent.KEYCODE_WAKEUP) } catch (_: Exception) {} }
            return@onMain
        }
        val stageInUse = isStageActive && mode != Mode.MIRROR
        if (stageInUse && stageSurvivesSleep != false) {
            AynaLog.log("Ekranı kapat düğmesi: telefon kilitleniyor")
            shell.execute { try { ShellClient.key(-1, KeyEvent.KEYCODE_SLEEP) } catch (_: Exception) {} }
        } else {
            AynaLog.log("Ekranı kapat düğmesi: panel karartılıyor")
            setPhoneScreenOff(true)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> onSystemScreenOff()
                Intent.ACTION_SCREEN_ON -> onSystemScreenOn()
            }
        }
    }

    private fun onSystemScreenOff() {
        isPhoneInteractive = false
        if (isMapOpen) main.postDelayed({ relaunchMap() }, 1200)
        AynaLog.log("Telefon ekranı kapandı (sahne: ${if (isStageActive) "açık" else "kapalı"})")
        if (isPhoneScreenOff && !pendingPanelOff) {
            // Panel karartılmışken güç tuşu: kullanıcı telefonu kullanmak istiyor.
            markPhoneScreenOn()
            if (canUseStage) {
                selfWakeAt = SystemClock.uptimeMillis()
                shell.execute { try { ShellClient.key(-1, KeyEvent.KEYCODE_WAKEUP) } catch (_: Exception) {} }
            }
            notifyListeners()
            return
        }
        notifyListeners()
        val stageRunning = isStageActive && isCarConnected
        if (!canUseStage || !AppCatalog.keepRunningWhenLocked || !stageRunning) return
        if (stageSurvivesSleep == false) {
            fallbackKeepAwake()
            return
        }
        // Telefon normal şekilde kilitlensin; araç ekranının açık kaldığını doğrula.
        shell.execute {
            try {
                Thread.sleep(600)
                var state = ShellClient.displayState(ShellProtocol.KIND_STAGE).second
                if (state == STATE_ON) {
                    stageSurvivesSleep = true
                    AynaLog.log("Araç ekranı açık kaldı ✓")
                    return@execute
                }
                AynaLog.log("Araç ekranı uyudu (durum $state); yalnızca onu uyandırıyorum")
                ShellClient.wakeDisplay(ShellProtocol.KIND_STAGE)
                Thread.sleep(500)
                state = ShellClient.displayState(ShellProtocol.KIND_STAGE).second
                if (state == STATE_ON) {
                    stageSurvivesSleep = true
                    AynaLog.log("Araç ekranı uyandırıldı ✓")
                } else {
                    stageSurvivesSleep = false
                    AynaLog.log("Araç ekranı uyanmadı (durum $state); yedek yöntem")
                    main.post { if (!isPhoneInteractive) fallbackKeepAwake() }
                }
            } catch (e: Exception) {
                AynaLog.log("Kilit denetimi hatası: ${e.message}")
            }
        }
        startStageWatchdog()
    }

    /**
     * Yedek yöntem (cihaz sahneyi telefonla birlikte uyutuyorsa): sistemi uyandırıp
     * telefonun panelini karanlık tutarız. Telefon kilit ekranında kalır.
     */
    private fun fallbackKeepAwake() {
        AynaLog.log("Yedek: telefon uyandırılıp panel karartılıyor")
        acquireWakeLock()
        isPhoneScreenOff = true
        pendingPanelOff = true
        selfWakeAt = SystemClock.uptimeMillis()
        notifyListeners()
        shell.execute { try { ShellClient.key(-1, KeyEvent.KEYCODE_WAKEUP) } catch (_: Exception) {} }
        main.removeCallbacks(applyPendingPanelOff)
        main.postDelayed(applyPendingPanelOff, 1500)
    }

    /** Telefon uykudayken araç ekranını ara ara denetle; uyumuşsa yeniden uyandır. */
    private val stageWatchdog = object : Runnable {
        override fun run() {
            if (isPhoneInteractive || !isStageActive || !canUseStage) return
            shell.execute {
                try {
                    if (ShellClient.displayState(ShellProtocol.KIND_STAGE).second != STATE_ON) {
                        AynaLog.log("Denetim: araç ekranı uyumuş, uyandırılıyor")
                        ShellClient.wakeDisplay(ShellProtocol.KIND_STAGE)
                    }
                    if (isMapOpen && ShellClient.displayState(ShellProtocol.KIND_MAP).second != STATE_ON) {
                        ShellClient.wakeDisplay(ShellProtocol.KIND_MAP)
                    }
                } catch (_: Exception) {}
            }
            main.postDelayed(this, 10_000)
        }
    }

    private fun startStageWatchdog() {
        main.removeCallbacks(stageWatchdog)
        main.postDelayed(stageWatchdog, 10_000)
    }

    private fun onSystemScreenOn() {
        isPhoneInteractive = true
        main.removeCallbacks(stageWatchdog)
        AynaLog.log("Telefon ekranı açıldı")
        if (pendingPanelOff) {
            // Kendi uyandırmamız (yedek yöntem): ekran tamamen açıldıktan hemen sonra karart.
            main.removeCallbacks(applyPendingPanelOff)
            main.postDelayed(applyPendingPanelOff, 300)
        } else if (isPhoneScreenOff && SystemClock.uptimeMillis() - selfWakeAt > 2500) {
            // Ekran bizim dışımızda bir yolla açıldı: artık karanlık değil.
            markPhoneScreenOn()
        }
        notifyListeners()
    }

    // ------------------------------------------------------------------
    // Araç ekranından gelen dokunuşlar
    // ------------------------------------------------------------------

    fun onCarClick(x: Float, y: Float) = onMain {
        // Önce harita penceresi (en üstte).
        if (isMapVisible && canUseStage) {
            val r = mapRectCopy()
            if (r.contains(x, y) && r.width() > 0f) {
                lastTouchOnMap = true
                val (zoomIn, zoomOut) = mapZoomButtons(r)
                when {
                    zoomIn.contains(x, y) -> mapZoom(true)
                    zoomOut.contains(x, y) -> mapZoom(false)
                    mapEmpty -> relaunchMap()
                    else -> tap(ShellProtocol.DISPLAY_MAP, (x - r.left) * mapW / r.width(), (y - r.top) * mapH / r.height())
                }
                requestDraw()
                return@onMain
            }
        }
        if (lastTouchOnMap) {
            lastTouchOnMap = false
            requestDraw()
        }
        when (mode) {
            Mode.HOME -> onHomeClick(x, y)
            Mode.STAGE -> {
                if (!canUseStage) return@onMain
                val (sx, sy) = carToStage(x, y)
                tap(ShellProtocol.DISPLAY_STAGE, sx, sy)
            }
            Mode.MIRROR -> {
                if (!canUseStage) return@onMain
                val p = carToPhone(x, y) ?: return@onMain
                tap(0, p.first, p.second)
            }
        }
    }

    fun onCarScroll(distanceX: Float, distanceY: Float) = onMain {
        if (!canUseStage) return@onMain
        if (lastTouchOnMap && isMapVisible) {
            val r = mapRectCopy()
            if (r.width() > 0f) {
                drag(ShellProtocol.DISPLAY_MAP, mapW.toFloat(), mapH.toFloat(),
                    -distanceX * mapW / r.width(), -distanceY * mapH / r.height(), 1f)
            }
            return@onMain
        }
        when (mode) {
            Mode.STAGE -> drag(ShellProtocol.DISPLAY_STAGE, stageW.toFloat(), stageH.toFloat(), -distanceX, -distanceY, 1f)
            Mode.MIRROR -> {
                val phone = phoneSize()
                val scale = phoneScale(phone)
                if (scale > 0f) drag(0, phone.x.toFloat(), phone.y.toFloat(), -distanceX / scale, -distanceY / scale, 1f)
            }
            Mode.HOME -> {}
        }
    }

    /** İki parmak hareketi (kaydırma modunda): harita açıksa pencereyi büyütür/küçültür. */
    fun onCarScale(scaleFactor: Float) = onMain {
        if (isMapVisible && scaleFactor > 0f) scaleMap(scaleFactor)
    }

    private fun onHomeClick(x: Float, y: Float) {
        val tile = synchronized(surfaceLock) { homeTiles.firstOrNull { it.rect.contains(x, y) } } ?: return
        pressedTile = tile.id
        requestDraw()
        main.postDelayed({ pressedTile = null; requestDraw() }, 180)
        when (tile.kind) {
            HomeRenderer.TileKind.PHONE -> showPhoneScreen()
            HomeRenderer.TileKind.APP -> tile.packageName?.let { openApp(it, fromCar = true) }
            HomeRenderer.TileKind.MORE -> moreAppsRequested?.invoke()
        }
    }

    /** Araç ekranındaki "Tümü" kutucuğu: uygulama listesini aç (AynaCarScreen bağlar). */
    @Volatile var moreAppsRequested: (() -> Unit)? = null

    private fun carToStage(x: Float, y: Float): Pair<Float, Float> {
        if (carWidth <= 0 || stageW <= 0) return x to y
        return x * stageW / carWidth to y * stageH / carHeight
    }

    private fun phoneSize(): Point {
        val p = Point()
        @Suppress("DEPRECATION")
        appContext.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(p)
        return p
    }

    /** Telefon ekranı, araç karesine sığdırılırken kullanılan ölçek. */
    private fun phoneScale(phone: Point): Float {
        if (phone.x <= 0 || phone.y <= 0 || carWidth <= 0) return 0f
        return minOf(carWidth.toFloat() / phone.x, carHeight.toFloat() / phone.y)
    }

    private fun carToPhone(x: Float, y: Float): Pair<Float, Float>? {
        val phone = phoneSize()
        val s = phoneScale(phone)
        if (s <= 0f) return null
        val ox = (carWidth - phone.x * s) / 2f
        val oy = (carHeight - phone.y * s) / 2f
        val px = (x - ox) / s
        val py = (y - oy) / s
        if (px < 0 || py < 0 || px > phone.x || py > phone.y) return null
        return px to py
    }

    private fun tap(displayId: Int, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        sendTouch(displayId, MotionEvent.ACTION_DOWN, t, x, y)
        sendTouch(displayId, MotionEvent.ACTION_UP, t, x, y)
    }

    // Kaydırma: Android Auto yalnızca kayma miktarını verir; parmağı ekranın ortasından başlatırız.
    private var dragActive = false
    private var dragDisplay = 0
    private var dragDown = 0L
    private var dragX = 0f
    private var dragY = 0f
    private var dragMaxX = 0f
    private var dragMaxY = 0f
    private val dragEnd = Runnable {
        if (dragActive) {
            dragActive = false
            sendTouch(dragDisplay, MotionEvent.ACTION_UP, dragDown, dragX, dragY)
        }
    }

    private fun drag(displayId: Int, width: Float, height: Float, dx: Float, dy: Float, @Suppress("SameParameterValue") factor: Float) {
        if (width <= 0f || height <= 0f) return
        if (!dragActive || dragDisplay != displayId) {
            dragActive = true
            dragDisplay = displayId
            dragDown = SystemClock.uptimeMillis()
            dragX = width / 2f
            dragY = height / 2f
            dragMaxX = width - 1f
            dragMaxY = height - 1f
            sendTouch(displayId, MotionEvent.ACTION_DOWN, dragDown, dragX, dragY)
        }
        dragX = (dragX + dx * factor).coerceIn(1f, dragMaxX)
        dragY = (dragY + dy * factor).coerceIn(1f, dragMaxY)
        sendTouch(displayId, MotionEvent.ACTION_MOVE, dragDown, dragX, dragY)
        main.removeCallbacks(dragEnd)
        main.postDelayed(dragEnd, 220)
    }

    private fun sendTouch(displayId: Int, action: Int, downTime: Long, x: Float, y: Float) {
        shell.execute {
            try { ShellClient.touch(displayId, action, downTime, floatArrayOf(x), floatArrayOf(y)) } catch (e: Exception) {
                Log.w(TAG, "Dokunma gönderilemedi", e)
            }
        }
    }

    private fun sendKey(displayId: Int, keyCode: Int) {
        shell.execute {
            try { ShellClient.key(displayId, keyCode) } catch (e: Exception) {
                Log.w(TAG, "Tuş gönderilemedi", e)
            }
        }
    }

    // ------------------------------------------------------------------
    // Çizim (render iş parçacığı)
    // ------------------------------------------------------------------
    private var mirrorBitmap: Bitmap? = null
    private var mirrorW = 0
    private var mirrorH = 0
    private var stageBitmap: Bitmap? = null
    private var stageFrameW = 0
    private var stageFrameH = 0
    private var copyBuffer: ByteBuffer? = null
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** Ana ekrandaki kutucuklar (dokunma için). surfaceLock ile korunur. */
    private var homeTiles: List<HomeRenderer.Tile> = emptyList()
    @Volatile private var pressedTile: String? = null

    private fun onMirrorFrame(reader: ImageReader) {
        val image = try { reader.acquireLatestImage() } catch (_: Exception) { null } ?: return
        try {
            mirrorBitmap = copyToBitmap(image, mirrorBitmap)
            mirrorW = image.width
            mirrorH = image.height
        } catch (e: Exception) {
            Log.w(TAG, "Kare kopyalanamadı", e)
        } finally {
            image.close()
        }
        if (mode == Mode.MIRROR) drawFrame()
    }

    private fun onStageFrame(reader: ImageReader) {
        val image = try { reader.acquireLatestImage() } catch (_: Exception) { null } ?: return
        try {
            stageBitmap = copyToBitmap(image, stageBitmap)
            stageFrameW = image.width
            stageFrameH = image.height
        } catch (e: Exception) {
            Log.w(TAG, "Sahne karesi kopyalanamadı", e)
        } finally {
            image.close()
        }
        if (mode == Mode.STAGE) drawFrame()
    }

    private var mapBitmap: Bitmap? = null
    private var mapFrameW = 0
    private var mapFrameH = 0
    private val mapShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(110, 0, 0, 0) }
    private val mapBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val mapPlaceholderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(28, 32, 48) }

    private fun onMapFrame(reader: ImageReader) {
        val image = try { reader.acquireLatestImage() } catch (_: Exception) { null } ?: return
        try {
            val bmp = copyToBitmap(image, mapBitmap)
            mapBitmap = bmp
            mapFrameW = image.width
            mapFrameH = image.height
            mapEmpty = looksEmpty(bmp, image.width, image.height)
        } catch (e: Exception) {
            Log.w(TAG, "Harita karesi kopyalanamadı", e)
        } finally {
            image.close()
        }
        if (isMapVisible) drawFrame()
    }

    /** Kare neredeyse tamamen siyahsa pencere boştur (Haritalar başka yere taşınmış). */
    private fun looksEmpty(bmp: Bitmap, w: Int, h: Int): Boolean {
        if (w < 4 || h < 4) return true
        val points = listOf(0.2f to 0.2f, 0.5f to 0.5f, 0.8f to 0.3f, 0.3f to 0.8f, 0.7f to 0.7f, 0.5f to 0.15f)
        return points.all { (fx, fy) ->
            val c = bmp.getPixel((w * fx).toInt(), (h * fy).toInt())
            Color.red(c) < 14 && Color.green(c) < 14 && Color.blue(c) < 14
        }
    }

    private val mapButtonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(235, 255, 255, 255) }
    private val mapButtonShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(70, 0, 0, 0) }
    private val mapGlyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(60, 64, 67)
        strokeCap = Paint.Cap.ROUND
    }
    private val mapHintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
    }

    /** Harita penceresini her şeyin üstüne çizer: yuvarlak köşe, gölge, ince çerçeve. */
    private fun drawMapWindow(canvas: Canvas) {
        if (!isMapOpen || !isMapVisible) return
        val r = RectF(mapRect)
        if (r.width() <= 0f) return
        val radius = minOf(r.width(), r.height()) * 0.06f
        val sh = radius * 0.35f
        canvas.drawRoundRect(RectF(r.left + sh * 0.3f, r.top + sh, r.right + sh * 0.3f, r.bottom + sh * 1.4f), radius, radius, mapShadowPaint)
        val clip = android.graphics.Path().apply { addRoundRect(r, radius, radius, android.graphics.Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(clip)
        val bmp = mapBitmap
        if (bmp != null && mapFrameW > 0) {
            canvas.drawBitmap(bmp, Rect(0, 0, mapFrameW, mapFrameH), r, bitmapPaint)
        } else {
            canvas.drawRect(r, mapPlaceholderPaint)
        }
        if (bmp == null || mapEmpty) {
            mapHintPaint.textSize = (r.height() * 0.075f).coerceAtLeast(14f)
            canvas.drawText("Harita telefonda açık", r.centerX(), r.centerY() - mapHintPaint.textSize * 0.3f, mapHintPaint)
            mapHintPaint.textSize *= 0.8f
            canvas.drawText("Geri getirmek için dokunun", r.centerX(), r.centerY() + mapHintPaint.textSize * 1.2f, mapHintPaint)
        } else {
            // Yakınlaştır / uzaklaştır düğmeleri
            val (zoomIn, zoomOut) = mapZoomButtons(r)
            for ((rect, plus) in listOf(zoomIn to true, zoomOut to false)) {
                val rad = rect.width() / 2f
                canvas.drawCircle(rect.centerX(), rect.centerY() + rad * 0.08f, rad, mapButtonShadow)
                canvas.drawCircle(rect.centerX(), rect.centerY(), rad, mapButtonPaint)
                mapGlyphPaint.strokeWidth = rad * 0.16f
                val g = rad * 0.45f
                canvas.drawLine(rect.centerX() - g, rect.centerY(), rect.centerX() + g, rect.centerY(), mapGlyphPaint)
                if (plus) canvas.drawLine(rect.centerX(), rect.centerY() - g, rect.centerX(), rect.centerY() + g, mapGlyphPaint)
            }
        }
        canvas.restore()
        mapBorderPaint.strokeWidth = if (lastTouchOnMap) maxOf(3f, r.width() * 0.008f) else maxOf(1.5f, r.width() * 0.004f)
        mapBorderPaint.color = if (lastTouchOnMap) Color.rgb(103, 232, 249) else Color.argb(80, 255, 255, 255)
        canvas.drawRoundRect(r, radius, radius, mapBorderPaint)
    }

    private fun copyToBitmap(image: Image, existing: Bitmap?): Bitmap {
        val plane = image.planes[0]
        val bmpWidth = plane.rowStride / plane.pixelStride
        val bmpHeight = image.height
        val bmp = if (existing != null && existing.width == bmpWidth && existing.height == bmpHeight) existing
        else {
            existing?.recycle()
            Bitmap.createBitmap(bmpWidth, bmpHeight, Bitmap.Config.ARGB_8888)
        }
        val src = plane.buffer
        val needed = bmp.byteCount
        if (src.remaining() >= needed) {
            bmp.copyPixelsFromBuffer(src)
        } else {
            val tmp = copyBuffer?.takeIf { it.capacity() >= needed }
                ?: ByteBuffer.allocateDirect(needed).also { copyBuffer = it }
            tmp.clear()
            tmp.limit(needed)
            tmp.put(src)
            tmp.rewind()
            bmp.copyPixelsFromBuffer(tmp)
        }
        return bmp
    }

    private var drawPending = false

    /** Herhangi bir iş parçacığından yeniden çizim iste (art arda istekler birleşir). */
    fun requestDraw() {
        render.post {
            if (drawPending) return@post
            drawPending = true
            render.post { drawPending = false; drawFrame() }
        }
    }

    private fun scheduleClockTick() {
        render.postDelayed({
            if (mode == Mode.HOME) drawFrame()
            scheduleClockTick()
        }, 20_000)
    }

    private fun drawFrame() {
        drawOnCar { w, h, canvas ->
            when (mode) {
                Mode.HOME -> {
                    val area = synchronized(surfaceLock) { Rect(visibleArea) }
                    if (area.isEmpty) area.set(0, 0, w, h)
                    val tiles = HomeRenderer.drawHome(
                        canvas, w, h, area,
                        HomeRenderer.HomeState(
                            apps = AppCatalog.favorites(),
                            isProjecting = isProjecting,
                            advanced = canUseStage,
                            stageApp = stageApp,
                            pressedTile = pressedTile,
                        )
                    )
                    synchronized(surfaceLock) { homeTiles = tiles }
                }
                Mode.MIRROR -> {
                    val bmp = mirrorBitmap
                    if (isProjecting && bmp != null && mirrorW > 0) {
                        canvas.drawColor(Color.BLACK)
                        drawFit(canvas, bmp, mirrorW, mirrorH, w, h)
                    } else {
                        HomeRenderer.drawMessage(
                            canvas, w, h,
                            "Ekran paylaşımı bekleniyor",
                            "Telefonda Ayna'yı açıp \"Ekranı paylaş\"a dokunun"
                        )
                    }
                }
                Mode.STAGE -> {
                    val bmp = stageBitmap
                    if (bmp != null && stageFrameW > 0) {
                        canvas.drawColor(Color.BLACK)
                        drawFit(canvas, bmp, stageFrameW, stageFrameH, w, h)
                    } else {
                        val app = stageApp?.let { AppCatalog.find(it) }
                        HomeRenderer.drawLoading(canvas, w, h, app)
                    }
                }
            }
            drawMapWindow(canvas)
        }
    }

    private fun drawFit(canvas: Canvas, bmp: Bitmap, srcW: Int, srcH: Int, w: Int, h: Int) {
        val scale = minOf(w.toFloat() / srcW, h.toFloat() / srcH)
        val dw = srcW * scale
        val dh = srcH * scale
        val left = (w - dw) / 2f
        val top = (h - dh) / 2f
        canvas.drawBitmap(bmp, Rect(0, 0, srcW, srcH), RectF(left, top, left + dw, top + dh), bitmapPaint)
    }

    private inline fun drawOnCar(block: (Int, Int, Canvas) -> Unit) {
        synchronized(surfaceLock) {
            val s = carSurface ?: return
            if (!s.isValid) return
            val canvas = try {
                s.lockHardwareCanvas()
            } catch (_: Exception) {
                try { s.lockCanvas(null) } catch (_: Exception) { return }
            }
            try {
                block(canvas.width, canvas.height, canvas)
            } catch (e: Exception) {
                Log.w(TAG, "Çizim hatası", e)
            } finally {
                try { s.unlockCanvasAndPost(canvas) } catch (_: Exception) {}
            }
        }
    }
}
