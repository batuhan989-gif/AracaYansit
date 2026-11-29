package com.aracayansit

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Telefon ekranı (MediaProjection) ile araç ekranı (Android Auto yüzeyi) arasındaki köprü.
 *
 * Akış: MediaProjection -> VirtualDisplay -> ImageReader -> Bitmap -> araç yüzeyine çizim.
 * Telefon ve araç tarafı hangi sırayla hazır olursa olsun, ikisi de hazır olunca yansıtma başlar.
 */
object MirrorManager {
    private const val TAG = "AracaYansit"

    private val main = Handler(Looper.getMainLooper())
    private val renderThread = HandlerThread("araca-yansit-render").apply { start() }
    private val render = Handler(renderThread.looper)

    /** Araç yüzeyine erişimi korur (ana iş parçacığı ile çizim iş parçacığı arasında). */
    private val surfaceLock = Any()

    // --- Yalnızca ana iş parçacığında değişir ---
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var carWidth = 0
    private var carHeight = 0
    private var carDpi = 160

    // --- surfaceLock ile korunur ---
    private var carSurface: Surface? = null

    // --- Yalnızca çizim iş parçacığında kullanılır ---
    private var frameBitmap: Bitmap? = null
    private var copyBuffer: ByteBuffer? = null
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
    }

    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    @Volatile
    var isProjecting = false
        private set

    @Volatile
    var isCarConnected = false
        private set

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    private fun notifyListeners() = onMain { listeners.forEach { it() } }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            // Kullanıcı durum çubuğundan durdurdu ya da sistem durdurdu.
            Log.i(TAG, "MediaProjection durduruldu")
            stop()
        }
    }

    // ------------------------------------------------------------------
    // Telefon tarafı
    // ------------------------------------------------------------------

    /** MirrorService, kullanıcı izni verdikten sonra çağırır. */
    fun start(p: MediaProjection) = onMain {
        if (projection != null) stopInternal()
        projection = p
        // Android 14+: createVirtualDisplay'den önce callback kaydı zorunlu.
        p.registerCallback(projectionCallback, main)
        isProjecting = true
        ensureVirtualDisplay()
        notifyListeners()
    }

    /** Yansıtmayı tamamen durdurur (telefon butonu, araç butonu veya bildirim). */
    fun stop() = onMain {
        if (projection == null) return@onMain
        stopInternal()
        drawIdleScreen()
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
    }

    // ------------------------------------------------------------------
    // Araç (Android Auto) tarafı
    // ------------------------------------------------------------------

    fun setCarSurface(surface: Surface?, width: Int, height: Int, dpi: Int) = onMain {
        if (surface == null || width <= 0 || height <= 0) return@onMain
        synchronized(surfaceLock) { carSurface = surface }
        carWidth = width
        carHeight = height
        carDpi = if (dpi > 0) dpi else 160
        isCarConnected = true
        if (projection == null) drawIdleScreen() else ensureVirtualDisplay()
        notifyListeners()
    }

    fun clearCarSurface() = onMain {
        synchronized(surfaceLock) { carSurface = null }
        isCarConnected = false
        // VirtualDisplay açık kalır; araç ekranı geri gelince yansıtma kaldığı yerden sürer.
        notifyListeners()
    }

    // ------------------------------------------------------------------
    // VirtualDisplay yönetimi
    // ------------------------------------------------------------------

    private fun ensureVirtualDisplay() {
        val p = projection ?: return
        if (carWidth <= 0 || carHeight <= 0) return

        val current = imageReader
        if (current != null && current.width == carWidth && current.height == carHeight) return

        val reader = ImageReader.newInstance(carWidth, carHeight, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ onFrame(it) }, render)

        val vd = virtualDisplay
        if (vd == null) {
            // Android 14+: aynı izinle yalnızca bir kez oluşturulabilir; sonra resize/setSurface.
            virtualDisplay = try {
                p.createVirtualDisplay(
                    "AracaYansit",
                    carWidth, carHeight, carDpi,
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

    // ------------------------------------------------------------------
    // Çizim (render iş parçacığı)
    // ------------------------------------------------------------------

    private fun onFrame(reader: ImageReader) {
        val image = try { reader.acquireLatestImage() } catch (_: Exception) { null } ?: return
        try {
            val plane = image.planes[0]
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val bmpWidth = rowStride / pixelStride
            val bmpHeight = image.height

            val bmp = obtainBitmap(bmpWidth, bmpHeight)

            val src = plane.buffer
            val needed = bmp.byteCount
            if (src.remaining() >= needed) {
                bmp.copyPixelsFromBuffer(src)
            } else {
                // Son satırda dolgu eksik olabilir; tam boyutlu tampona kopyala.
                val tmp = obtainCopyBuffer(needed)
                tmp.put(src)
                tmp.rewind()
                bmp.copyPixelsFromBuffer(tmp)
            }

            val srcRect = Rect(0, 0, image.width, image.height)
            drawOnCar { canvasW, canvasH, canvas ->
                canvas.drawColor(Color.BLACK)
                // Oranı koruyarak ortala.
                val scale = minOf(canvasW.toFloat() / srcRect.width(), canvasH.toFloat() / srcRect.height())
                val w = (srcRect.width() * scale).toInt()
                val h = (srcRect.height() * scale).toInt()
                val left = (canvasW - w) / 2
                val top = (canvasH - h) / 2
                canvas.drawBitmap(bmp, srcRect, Rect(left, top, left + w, top + h), bitmapPaint)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Kare çizilemedi", e)
        } finally {
            image.close()
        }
    }

    private fun obtainBitmap(width: Int, height: Int): Bitmap {
        val existing = frameBitmap
        if (existing != null && existing.width == width && existing.height == height) return existing
        existing?.recycle()
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { frameBitmap = it }
    }

    private fun obtainCopyBuffer(size: Int): ByteBuffer {
        val existing = copyBuffer
        val buf = if (existing != null && existing.capacity() >= size) existing
        else ByteBuffer.allocateDirect(size).also { copyBuffer = it }
        buf.clear()
        buf.limit(size)
        return buf
    }

    /** Telefon tarafı başlamadıysa araç ekranında bilgi mesajı gösterir. */
    private fun drawIdleScreen() {
        render.post {
            drawOnCar { w, h, canvas ->
                canvas.drawColor(Color.rgb(16, 24, 40))
                textPaint.textSize = h / 11f
                textPaint.isFakeBoldText = true
                canvas.drawText("Araca Yansıt", w / 2f, h * 0.38f, textPaint)
                textPaint.textSize = h / 20f
                textPaint.isFakeBoldText = false
                canvas.drawText("Telefonda uygulamayı açıp BAŞLAT'a dokunun", w / 2f, h * 0.55f, textPaint)
                canvas.drawText("ve \"Tüm ekranı paylaş\" seçeneğini onaylayın.", w / 2f, h * 0.64f, textPaint)
            }
        }
    }

    private inline fun drawOnCar(block: (Int, Int, android.graphics.Canvas) -> Unit) {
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
            } finally {
                try { s.unlockCanvasAndPost(canvas) } catch (_: Exception) {}
            }
        }
    }
}
