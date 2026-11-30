package com.aracayansit

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Telefon tarafındaki ek özellikler (özel yetki gerektirmez):
 *  - Ekranı karart: parlaklık en alta iner, ekran kendiliğinden kapanıp kilitlenmez.
 *  - Harita: Google Haritalar'ı telefonda küçük açılır pencerede açar (araç ekranına da yansır).
 *
 * İkisi de "Diğer uygulamaların üzerinde göster" iznini kullanır: yansıtma sürerken
 * köşede 1 piksellik görünmez bir pencere tutulur.
 */
object PhoneControls {
    private const val TAG = "AracaYansit"
    const val MAPS_PACKAGE = "com.google.android.apps.maps"

    private val main = Handler(Looper.getMainLooper())
    private lateinit var appContext: Context
    private var overlay: View? = null

    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val messageListeners = CopyOnWriteArraySet<(String) -> Unit>()

    @Volatile
    var isDimmed = false
        private set

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    fun addMessageListener(l: (String) -> Unit) { messageListeners.add(l) }
    fun removeMessageListener(l: (String) -> Unit) { messageListeners.remove(l) }

    private fun notifyListeners() = onMain { listeners.forEach { it() } }
    private fun message(text: String) = onMain { messageListeners.forEach { it(text) } }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        // Yansıtma başlayınca görünmez pencereyi ekle, bitince kaldır.
        MirrorManager.addListener {
            if (MirrorManager.isProjecting) attachOverlay() else detachOverlay()
        }
    }

    val hasOverlayPermission: Boolean
        get() = Settings.canDrawOverlays(appContext)

    // ------------------------------------------------------------------
    // Ekranı karart
    // ------------------------------------------------------------------

    fun setDimmed(dim: Boolean) = onMain {
        if (dim && !hasOverlayPermission) {
            message("Önce telefondaki uygulamadan \"Diğer uygulamaların üzerinde göster\" iznini verin.")
            return@onMain
        }
        isDimmed = dim
        if (overlay == null) attachOverlay() else updateOverlay()
        notifyListeners()
    }

    private fun overlayParams() = WindowManager.LayoutParams(
        1, 1,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        screenBrightness = if (isDimmed) 0f
        else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    }

    private fun attachOverlay() = onMain {
        if (overlay != null || !hasOverlayPermission) return@onMain
        val view = View(appContext)
        try {
            appContext.getSystemService(WindowManager::class.java).addView(view, overlayParams())
            overlay = view
        } catch (e: Exception) {
            Log.w(TAG, "Üst katman eklenemedi", e)
        }
    }

    private fun updateOverlay() {
        val view = overlay ?: return
        try {
            appContext.getSystemService(WindowManager::class.java).updateViewLayout(view, overlayParams())
        } catch (e: Exception) {
            Log.w(TAG, "Üst katman güncellenemedi", e)
        }
    }

    private fun detachOverlay() = onMain {
        val view = overlay ?: return@onMain
        overlay = null
        try {
            appContext.getSystemService(WindowManager::class.java).removeView(view)
        } catch (_: Exception) {}
        if (isDimmed) {
            isDimmed = false
            notifyListeners()
        }
    }

    // ------------------------------------------------------------------
    // Harita penceresi
    // ------------------------------------------------------------------

    fun openMaps() = onMain {
        val intent = appContext.packageManager.getLaunchIntentForPackage(MAPS_PACKAGE)
        if (intent == null) {
            message("Google Haritalar telefonda yüklü değil.")
            return@onMain
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        // Ekranın alt yarısına (yataysa sağ yarısına) küçük bir pencere.
        val size = Point()
        @Suppress("DEPRECATION")
        appContext.getSystemService(DisplayManager::class.java)
            .getDisplay(Display.DEFAULT_DISPLAY).getRealSize(size)
        val w = size.x
        val h = size.y
        val bounds = if (w < h) {
            Rect((w * 0.05f).toInt(), (h * 0.45f).toInt(), (w * 0.95f).toInt(), (h * 0.90f).toInt())
        } else {
            Rect((w * 0.50f).toInt(), (h * 0.08f).toInt(), (w * 0.97f).toInt(), (h * 0.92f).toInt())
        }
        val options = ActivityOptions.makeBasic().setLaunchBounds(bounds)
        requestPopupWindow(options)

        try {
            appContext.startActivity(intent, options.toBundle())
            message("Harita açıldı. Pencereyi telefondan taşıyıp boyutlandırabilirsiniz.")
        } catch (e: Exception) {
            Log.w(TAG, "Harita açılamadı", e)
            message("Harita açılamadı. Telefondan Google Haritalar'ı açabilirsiniz.")
        }
    }

    /** Açılır (serbest boyutlu) pencere iste; cihaz desteklemezse sessizce tam ekran açılır. */
    private fun requestPopupWindow(options: ActivityOptions) {
        try {
            ActivityOptions::class.java
                .getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
                .invoke(options, 5 /* WINDOWING_MODE_FREEFORM */)
        } catch (_: Throwable) {
        }
    }
}
