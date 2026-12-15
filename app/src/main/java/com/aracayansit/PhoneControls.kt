package com.aracayansit

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Telefon tarafındaki özel yetki gerektirmeyen yardımcılar.
 *
 * Ekran paylaşımı sürerken köşede 1 piksellik görünmez bir pencere tutulur
 * ("Diğer uygulamaların üzerinde göster" izniyle). Bu pencere:
 *  - telefon ekranının kendiliğinden kapanıp kilitlenmesini engeller,
 *  - "Karart" açıkken parlaklığı en alta indirir,
 *  - "Yatay mod" açıksa telefonu yatay döndürür (araç ekranını tam doldurur),
 *  - araç ekranından telefonda uygulama açılabilmesini sağlar.
 */
object PhoneControls {
    private const val TAG = "Ayna"

    private val main = Handler(Looper.getMainLooper())
    private lateinit var appContext: Context
    private var overlay: View? = null

    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    @Volatile
    var isDimmed = false
        private set

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun notifyListeners() = onMain { listeners.forEach { it() } }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        AynaEngine.addListener {
            if (AynaEngine.isProjecting) {
                attachOverlay()
                updateOverlay() // mod değişince yatay zorlama açılıp kapansın
            } else {
                detachOverlay()
            }
        }
        AppCatalog.addListener { onMain { updateOverlay() } }
    }

    val hasOverlayPermission: Boolean
        get() = Settings.canDrawOverlays(appContext)

    // ------------------------------------------------------------------
    // Karartma
    // ------------------------------------------------------------------

    fun setDimmed(dim: Boolean) = onMain {
        if (dim && !hasOverlayPermission) {
            AynaEngine.message("Karartma için telefondaki Ayna'dan \"Diğer uygulamaların üzerinde göster\" iznini verin.")
            return@onMain
        }
        if (dim && !AynaEngine.isProjecting) {
            AynaEngine.message("Karartma ekran paylaşımı açıkken kullanılabilir.")
            return@onMain
        }
        isDimmed = dim
        if (overlay == null) attachOverlay() else updateOverlay()
        notifyListeners()
    }

    // ------------------------------------------------------------------
    // Uygulamayı telefonda açma (ekran paylaşımı modunda)
    // ------------------------------------------------------------------

    fun launchOnPhone(app: AppCatalog.AppEntry) = onMain {
        val intent = if (app.url != null) {
            Intent(Intent.ACTION_VIEW, android.net.Uri.parse(app.url))
                .setPackage(app.component.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(app.component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        try {
            appContext.startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Uygulama açılamadı", e)
            AynaEngine.message("${app.label} açılamadı.")
        }
    }

    // ------------------------------------------------------------------
    // Görünmez pencere
    // ------------------------------------------------------------------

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
        screenBrightness = if (isDimmed) 0f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        // Yalnızca araçta telefon ekranı gösterilirken ve ayar açıksa telefonu yatay döndür.
        screenOrientation = if (AppCatalog.forceLandscape && AynaEngine.mode == AynaEngine.Mode.MIRROR)
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    private fun attachOverlay() = onMain {
        if (overlay != null || !hasOverlayPermission) return@onMain
        val view = View(appContext)
        try {
            appContext.getSystemService(WindowManager::class.java).addView(view, overlayParams())
            overlay = view
        } catch (e: Exception) {
            Log.w(TAG, "Görünmez pencere eklenemedi", e)
        }
    }

    private fun updateOverlay() {
        val view = overlay ?: return
        try {
            appContext.getSystemService(WindowManager::class.java).updateViewLayout(view, overlayParams())
        } catch (e: Exception) {
            Log.w(TAG, "Görünmez pencere güncellenemedi", e)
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
}
