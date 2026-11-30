package com.aracayansit

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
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
import android.view.MotionEvent
import android.view.Surface
import com.aracayansit.shell.ShellClient
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * Telefon ekranı (MediaProjection), harita penceresi (ikinci sanal ekran) ve
 * araç ekranı (Android Auto yüzeyi) arasındaki köprü.
 *
 * Araç ekranına çizilen her kare: telefonun yansıması + (açıksa) üstte harita penceresi.
 */
object MirrorManager {
    private const val TAG = "AracaYansit"
    const val MAPS_PACKAGE = "com.google.android.apps.maps"

    private val main = Handler(Looper.getMainLooper())
    private val renderThread = HandlerThread("araca-yansit-render").apply { start() }
    private val render = Handler(renderThread.looper)
    /** Shizuku çağrıları sırayla, arka planda. */
    private val shell = Executors.newSingleThreadExecutor()

    /** Araç yüzeyi ve harita penceresi konumu (ana iş parçacığı + çizim iş parçacığı). */
    private val surfaceLock = Any()

    private lateinit var appContext: Context

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    // --- Yansıtma (yalnızca ana iş parçacığında değişir) ---
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var carWidth = 0
    private var carHeight = 0
    private var carDpi = 160

    // --- surfaceLock ile korunur ---
    private var carSurface: Surface? = null
    private val pipRect = RectF()

    // --- Harita penceresi (ana iş parçacığı) ---
    private var pipReader: ImageReader? = null
    private var pipWidth = 0
    private var pipHeight = 0

    // --- Çizim iş parçacığı ---
    private var mirrorBitmap: Bitmap? = null
    private var mirrorW = 0
    private var mirrorH = 0
    private var pipBitmap: Bitmap? = null
    private var pipFrameW = 0
    private var pipFrameH = 0
    private var copyBuffer: ByteBuffer? = null
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
    }

    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val messageListeners = CopyOnWriteArraySet<(String) -> Unit>()

    @Volatile var isProjecting = false; private set
    @Volatile var isCarConnected = false; private set
    @Volatile var isMapOpen = false; private set
    /** true: sürükleme pencereyi taşır, iki parmak boyutlandırır. false: dokunuşlar haritaya gider. */
    @Volatile var isWindowMode = true; private set
    @Volatile var isPhoneScreenOff = false; private set

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    fun addMessageListener(l: (String) -> Unit) { messageListeners.add(l) }
    fun removeMessageListener(l: (String) -> Unit) { messageListeners.remove(l) }

    private fun notifyListeners() = onMain { listeners.forEach { it() } }
    private fun message(text: String) = onMain { messageListeners.forEach { it(text) } }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "MediaProjection durduruldu")
            stop()
        }
    }

    // ==================================================================
    // Telefon yansıtma
    // ==================================================================

    fun start(p: MediaProjection) = onMain {
        if (projection != null) stopInternal()
        projection = p
        p.registerCallback(projectionCallback, main)
        isProjecting = true
        ensureVirtualDisplay()
        notifyListeners()
    }

    fun stop() = onMain {
        if (projection == null) return@onMain
        stopInternal()
        setPhoneScreenOff(false)
        requestDraw()
        notifyListeners()
    }

    private fun stopInternal() {
        val p = projection
        projection = null
        isProjecting = false
        releaseVirtualDisplay()
        if (p != null) {
            try { p.unregisterCallback(projectionCallback) } catch (_: Exception) {}
            try { p.stop() } catch (_: Exception) {}
        }
        render.post { mirrorBitmap = null }
    }

    private fun ensureVirtualDisplay() {
        val p = projection ?: return
        if (carWidth <= 0 || carHeight <= 0) return

        val current = imageReader
        if (current != null && current.width == carWidth && current.height == carHeight) return

        val reader = ImageReader.newInstance(carWidth, carHeight, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ onMirrorFrame(it) }, render)

        val vd = virtualDisplay
        if (vd == null) {
            virtualDisplay = try {
                p.createVirtualDisplay(
                    "AracaYansit", carWidth, carHeight, carDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.surface, null, main
                )
            } catch (e: Exception) {
                Log.e(TAG, "VirtualDisplay oluşturulamadı", e)
                reader.close()
                stop()
                return
            }
        } else {
            vd.surface = reader.surface
            vd.resize(carWidth, carHeight, carDpi)
        }
        imageReader = reader
        if (current != null) render.post { current.close() }
    }

    private fun releaseVirtualDisplay() {
        virtualDisplay?.release()
        virtualDisplay = null
        val r = imageReader
        imageReader = null
        if (r != null) render.post { r.close() }
    }

    // ==================================================================
    // Araç yüzeyi
    // ==================================================================

    fun setCarSurface(surface: Surface?, width: Int, height: Int, dpi: Int) = onMain {
        if (surface == null || width <= 0 || height <= 0) return@onMain
        synchronized(surfaceLock) { carSurface = surface }
        carWidth = width
        carHeight = height
        carDpi = if (dpi > 0) dpi else 160
        isCarConnected = true
        if (isMapOpen) clampPip()
        ensureVirtualDisplay()
        requestDraw()
        notifyListeners()
    }

    fun clearCarSurface() = onMain {
        synchronized(surfaceLock) { carSurface = null }
        isCarConnected = false
        notifyListeners()
    }

    // ==================================================================
    // Telefon ekranını kapat / aç
    // ==================================================================

    private var wakeLock: PowerManager.WakeLock? = null

    @Suppress("DEPRECATION")
    @SuppressLint("WakelockTimeout")
    fun setPhoneScreenOff(off: Boolean) = onMain {
        if (off == isPhoneScreenOff) return@onMain
        if (off && !ShellClient.isConnected) {
            message("Önce telefonda Shizuku bağlantısını kurun.")
            return@onMain
        }
        if (off) {
            // Sistem "ekran açık" sanmaya devam etsin ki telefon uykuya geçmesin.
            if (wakeLock == null) {
                val pm = appContext.getSystemService(PowerManager::class.java)
                wakeLock = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "AracaYansit:ekran")
                    .apply { setReferenceCounted(false) }
            }
            wakeLock?.acquire()
        }
        isPhoneScreenOff = off
        notifyListeners()
        shell.execute {
            val ok = try {
                ShellClient.setScreenPower(!off); true
            } catch (e: Exception) {
                Log.w(TAG, "Ekran gücü değiştirilemedi", e)
                false
            }
            main.post {
                if (!off) releaseWakeLock()
                if (!ok && off) {
                    isPhoneScreenOff = false
                    releaseWakeLock()
                    message("Telefon ekranı kapatılamadı.")
                    notifyListeners()
                }
            }
        }
    }

    private fun releaseWakeLock() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
    }

    // ==================================================================
    // Harita penceresi
    // ==================================================================

    fun toggleMap() = onMain { if (isMapOpen) closeMap() else openMap() }

    fun toggleWindowMode() = onMain {
        isWindowMode = !isWindowMode
        requestDraw()
        notifyListeners()
    }

    private fun openMap() {
        if (!ShellClient.isConnected) {
            message("Harita için telefonda Shizuku bağlantısı gerekli.")
            return
        }
        if (carWidth <= 0 || carHeight <= 0) return
        val component = appContext.packageManager.getLaunchIntentForPackage(MAPS_PACKAGE)?.component
        if (component == null) {
            message("Google Haritalar telefonda yüklü değil.")
            return
        }

        val w = carWidth * 0.42f
        val h = carHeight * 0.70f
        val margin = carWidth * 0.02f
        synchronized(surfaceLock) {
            pipRect.set(carWidth - w - margin, (carHeight - h) / 2f, carWidth - margin, (carHeight + h) / 2f)
        }
        pipWidth = even(w.toInt())
        pipHeight = even(h.toInt())
        val reader = newPipReader(pipWidth, pipHeight)
        pipReader = reader
        isMapOpen = true
        isWindowMode = true
        requestDraw()
        notifyListeners()

        val dpi = carDpi
        val pw = pipWidth
        val ph = pipHeight
        shell.execute {
            try {
                ShellClient.createAppDisplay(reader.surface, pw, ph, dpi)
                val out = ShellClient.startActivityOnAppDisplay(component.flattenToShortString())
                Log.i(TAG, "Harita başlatıldı: $out")
                if (out.contains("Error", ignoreCase = true)) message("Harita açılamadı: $out")
            } catch (e: Exception) {
                Log.w(TAG, "Harita açılamadı", e)
                main.post { closeMap() }
                message("Harita açılamadı: ${e.message}")
            }
        }
    }

    private fun closeMap() {
        if (!isMapOpen) return
        isMapOpen = false
        isWindowMode = true
        main.removeCallbacks(resizeRunnable)
        val reader = pipReader
        pipReader = null
        shell.execute {
            try { ShellClient.releaseAppDisplay() } catch (_: Exception) {}
            render.post {
                reader?.close()
                pipBitmap = null
            }
        }
        requestDraw()
        notifyListeners()
    }

    private fun newPipReader(w: Int, h: Int): ImageReader =
        ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2).apply {
            setOnImageAvailableListener({ onPipFrame(it) }, render)
        }

    private fun even(v: Int) = maxOf(2, v and 1.inv())

    /** Pencere boyutu değişince sanal ekranı da yeni boyuta getir (harita yeniden yerleşsin). */
    private val resizeRunnable = Runnable {
        if (!isMapOpen) return@Runnable
        val r = pipRectCopy()
        val w = even(r.width().toInt())
        val h = even(r.height().toInt())
        if (kotlin.math.abs(w - pipWidth) < 8 && kotlin.math.abs(h - pipHeight) < 8) return@Runnable
        val old = pipReader
        val reader = newPipReader(w, h)
        pipReader = reader
        pipWidth = w
        pipHeight = h
        val dpi = carDpi
        shell.execute {
            try {
                ShellClient.setAppDisplaySurface(reader.surface)
                ShellClient.resizeAppDisplay(w, h, dpi)
            } catch (e: Exception) {
                Log.w(TAG, "Harita penceresi boyutlandırılamadı", e)
            }
            render.post { old?.close() }
        }
    }

    private fun pipRectCopy(): RectF = synchronized(surfaceLock) { RectF(pipRect) }

    private fun clampPip() {
        synchronized(surfaceLock) {
            val minW = carWidth * 0.2f
            val minH = carHeight * 0.25f
            var w = pipRect.width().coerceIn(minW, carWidth.toFloat())
            var h = pipRect.height().coerceIn(minH, carHeight.toFloat())
            if (w.isNaN()) w = minW
            if (h.isNaN()) h = minH
            val left = pipRect.left.coerceIn(0f, carWidth - w)
            val top = pipRect.top.coerceIn(0f, carHeight - h)
            pipRect.set(left, top, left + w, top + h)
        }
    }

    // ==================================================================
    // Araç ekranından gelen dokunuşlar
    // ==================================================================

    fun onCarClick(x: Float, y: Float) = onMain {
        if (!isMapOpen) return@onMain
        val r = pipRectCopy()
        if (!r.contains(x, y)) return@onMain
        val vx = (x - r.left) * pipWidth / r.width()
        val vy = (y - r.top) * pipHeight / r.height()
        val t = SystemClock.uptimeMillis()
        sendTouch(MotionEvent.ACTION_DOWN, t, vx, vy)
        sendTouch(MotionEvent.ACTION_UP, t, vx, vy)
    }

    /** distanceX/Y: Android Auto'nun verdiği kaydırma miktarı (parmak hareketinin tersi). */
    fun onCarScroll(distanceX: Float, distanceY: Float) = onMain {
        if (!isMapOpen) return@onMain
        if (isWindowMode) {
            synchronized(surfaceLock) { pipRect.offset(-distanceX, -distanceY) }
            clampPip()
            requestDraw()
        } else {
            mapDrag(-distanceX, -distanceY)
        }
    }

    fun onCarScale(focusX: Float, focusY: Float, scaleFactor: Float) = onMain {
        if (!isMapOpen || scaleFactor <= 0f) return@onMain
        if (isWindowMode) {
            synchronized(surfaceLock) {
                val cx = pipRect.centerX()
                val cy = pipRect.centerY()
                val w = pipRect.width() * scaleFactor
                val h = pipRect.height() * scaleFactor
                pipRect.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
            }
            clampPip()
            requestDraw()
            main.removeCallbacks(resizeRunnable)
            main.postDelayed(resizeRunnable, 400)
        } else {
            mapPinch(scaleFactor)
        }
    }

    // --- Haritayı parmakla kaydırma (tek parmak) ---
    private var dragActive = false
    private var dragDown = 0L
    private var dragX = 0f
    private var dragY = 0f
    private val dragEnd = Runnable {
        if (dragActive) {
            dragActive = false
            sendTouch(MotionEvent.ACTION_UP, dragDown, dragX, dragY)
        }
    }

    private fun mapDrag(fingerDx: Float, fingerDy: Float) {
        val r = pipRectCopy()
        if (r.width() <= 0f) return
        val sx = pipWidth / r.width()
        val sy = pipHeight / r.height()
        if (!dragActive) {
            dragActive = true
            dragDown = SystemClock.uptimeMillis()
            dragX = pipWidth / 2f
            dragY = pipHeight / 2f
            sendTouch(MotionEvent.ACTION_DOWN, dragDown, dragX, dragY)
        }
        dragX = (dragX + fingerDx * sx).coerceIn(1f, pipWidth - 1f)
        dragY = (dragY + fingerDy * sy).coerceIn(1f, pipHeight - 1f)
        sendTouch(MotionEvent.ACTION_MOVE, dragDown, dragX, dragY)
        main.removeCallbacks(dragEnd)
        main.postDelayed(dragEnd, 250)
    }

    // --- Haritayı yakınlaştırma (iki parmak) ---
    private var pinchActive = false
    private var pinchDown = 0L
    private var pinchSpan = 0f
    private val pinchEnd = Runnable {
        if (pinchActive) {
            pinchActive = false
            val (xs, ys) = pinchPoints()
            sendTouch(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), pinchDown, xs, ys)
            sendTouch(MotionEvent.ACTION_UP, pinchDown, xs[0], ys[0])
        }
    }

    private fun pinchPoints(): Pair<FloatArray, FloatArray> {
        val cx = pipWidth / 2f
        val cy = pipHeight / 2f
        return floatArrayOf(cx - pinchSpan, cx + pinchSpan) to floatArrayOf(cy, cy)
    }

    private fun mapPinch(scaleFactor: Float) {
        val maxSpan = minOf(pipWidth, pipHeight) * 0.45f
        if (!pinchActive) {
            pinchActive = true
            pinchDown = SystemClock.uptimeMillis()
            pinchSpan = minOf(pipWidth, pipHeight) * 0.2f
            val (xs, ys) = pinchPoints()
            sendTouch(MotionEvent.ACTION_DOWN, pinchDown, xs[0], ys[0])
            sendTouch(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), pinchDown, xs, ys)
        }
        pinchSpan = (pinchSpan * scaleFactor).coerceIn(10f, maxSpan)
        val (xs, ys) = pinchPoints()
        sendTouch(MotionEvent.ACTION_MOVE, pinchDown, xs, ys)
        main.removeCallbacks(pinchEnd)
        main.postDelayed(pinchEnd, 250)
    }

    private fun sendTouch(action: Int, downTime: Long, x: Float, y: Float) =
        sendTouch(action, downTime, floatArrayOf(x), floatArrayOf(y))

    private fun sendTouch(action: Int, downTime: Long, xs: FloatArray, ys: FloatArray) {
        shell.execute {
            try { ShellClient.touch(action, downTime, xs, ys) } catch (e: Exception) {
                Log.w(TAG, "Dokunma gönderilemedi", e)
            }
        }
    }

    // ==================================================================
    // Çizim (render iş parçacığı)
    // ==================================================================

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
        drawFrame()
    }

    private fun onPipFrame(reader: ImageReader) {
        val image = try { reader.acquireLatestImage() } catch (_: Exception) { null } ?: return
        try {
            pipBitmap = copyToBitmap(image, pipBitmap)
            pipFrameW = image.width
            pipFrameH = image.height
        } catch (e: Exception) {
            Log.w(TAG, "Harita karesi kopyalanamadı", e)
        } finally {
            image.close()
        }
        drawFrame()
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

    /** Herhangi bir iş parçacığından yeniden çizim iste. */
    private fun requestDraw() {
        render.post {
            if (drawPending) return@post
            drawPending = true
            render.post { drawPending = false; drawFrame() }
        }
    }

    private fun drawFrame() {
        drawOnCar { w, h, canvas ->
            canvas.drawColor(Color.BLACK)

            val mirror = mirrorBitmap
            if (isProjecting && mirror != null && mirrorW > 0 && mirrorH > 0) {
                val src = Rect(0, 0, mirrorW, mirrorH)
                val scale = minOf(w.toFloat() / mirrorW, h.toFloat() / mirrorH)
                val dw = (mirrorW * scale).toInt()
                val dh = (mirrorH * scale).toInt()
                val left = (w - dw) / 2
                val top = (h - dh) / 2
                canvas.drawBitmap(mirror, src, Rect(left, top, left + dw, top + dh), bitmapPaint)
            } else if (!isMapOpen) {
                drawIdle(canvas, w, h)
            }

            if (isMapOpen) {
                val r = RectF(pipRect)
                val pip = pipBitmap
                if (pip != null && pipFrameW > 0 && pipFrameH > 0) {
                    canvas.drawBitmap(pip, Rect(0, 0, pipFrameW, pipFrameH), r, bitmapPaint)
                } else {
                    val bg = Paint().apply { color = Color.rgb(32, 36, 44) }
                    canvas.drawRect(r, bg)
                    textPaint.textSize = h / 22f
                    textPaint.isFakeBoldText = false
                    canvas.drawText("Harita açılıyor…", r.centerX(), r.centerY(), textPaint)
                }
                borderPaint.strokeWidth = maxOf(3f, w / 300f)
                borderPaint.color = if (isWindowMode) Color.rgb(66, 133, 244) else Color.rgb(52, 168, 83)
                canvas.drawRect(r, borderPaint)
            }
        }
    }

    private fun drawIdle(canvas: Canvas, w: Int, h: Int) {
        canvas.drawColor(Color.rgb(16, 24, 40))
        textPaint.textSize = h / 11f
        textPaint.isFakeBoldText = true
        canvas.drawText("Araca Yansıt", w / 2f, h * 0.38f, textPaint)
        textPaint.textSize = h / 20f
        textPaint.isFakeBoldText = false
        canvas.drawText("Telefonda uygulamayı açıp BAŞLAT'a dokunun", w / 2f, h * 0.55f, textPaint)
        canvas.drawText("ve \"Tüm ekranı paylaş\" seçeneğini onaylayın.", w / 2f, h * 0.64f, textPaint)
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
