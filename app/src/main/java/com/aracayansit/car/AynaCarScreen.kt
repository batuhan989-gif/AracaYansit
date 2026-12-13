package com.aracayansit.car

import android.graphics.Rect
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.aracayansit.AynaEngine
import com.aracayansit.PhoneControls

/**
 * Araç ekranı. "Navigasyon" şablonu kullanılır çünkü Android Auto yalnızca navigasyon
 * uygulamalarına ekrana serbestçe çizim yapma ve dokunuşları alma izni verir.
 * Ekranın tamamını AynaEngine çizer; sağ üstte duruma göre düğmeler bulunur.
 */
class AynaCarScreen(carContext: CarContext) : Screen(carContext) {

    private var lastState: String? = null

    private fun stateKey(): String = listOf(
        AynaEngine.mode, AynaEngine.isProjecting, AynaEngine.canUseStage,
        AynaEngine.isPhoneScreenOff, PhoneControls.isDimmed, PhoneControls.hasOverlayPermission
    ).joinToString("|")

    private val stateListener: () -> Unit = {
        if (lastState != stateKey()) invalidate()
    }

    private val messageListener: (String) -> Unit = { text ->
        CarToast.makeText(carContext, text, CarToast.LENGTH_LONG).show()
    }

    private val surfaceCallback = object : SurfaceCallback {
        override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
            AynaEngine.setCarSurface(
                surfaceContainer.surface,
                surfaceContainer.width,
                surfaceContainer.height,
                surfaceContainer.dpi
            )
        }

        override fun onVisibleAreaChanged(visibleArea: Rect) {
            AynaEngine.setVisibleArea(visibleArea)
        }

        override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
            AynaEngine.clearCarSurface()
        }

        override fun onClick(x: Float, y: Float) {
            AynaEngine.onCarClick(x, y)
        }

        override fun onScroll(distanceX: Float, distanceY: Float) {
            AynaEngine.onCarScroll(distanceX, distanceY)
        }
    }

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                carContext.getCarService(AppManager::class.java).setSurfaceCallback(surfaceCallback)
                AynaEngine.addListener(stateListener)
                AynaEngine.addMessageListener(messageListener)
                PhoneControls.addListener(stateListener)
                AynaEngine.moreAppsRequested = { screenManager.push(AppGridScreen(carContext)) }
            }

            override fun onDestroy(owner: LifecycleOwner) {
                AynaEngine.removeListener(stateListener)
                AynaEngine.removeMessageListener(messageListener)
                PhoneControls.removeListener(stateListener)
                AynaEngine.moreAppsRequested = null
                AynaEngine.clearCarSurface()
            }
        })
    }

    private fun action(title: String, onClick: () -> Unit): Action =
        Action.Builder().setTitle(title).setOnClickListener { onClick() }.build()

    /** Telefon ekranı düğmesi: Shizuku varsa paneli söndürür, yoksa karartır. */
    private fun powerAction(): Action? = when {
        AynaEngine.canUseStage ->
            action(if (AynaEngine.isPhoneScreenOff) "Ekranı aç" else "Ekranı kapat") {
                AynaEngine.setPhoneScreenOff(!AynaEngine.isPhoneScreenOff)
            }
        AynaEngine.isProjecting && PhoneControls.hasOverlayPermission ->
            action(if (PhoneControls.isDimmed) "Aydınlat" else "Karart") {
                PhoneControls.setDimmed(!PhoneControls.isDimmed)
            }
        else -> null
    }

    override fun onGetTemplate(): Template {
        lastState = stateKey()
        val strip = ActionStrip.Builder()
        val power = powerAction()

        when (AynaEngine.mode) {
            AynaEngine.Mode.HOME -> {
                strip.addAction(action("Uygulamalar") { screenManager.push(AppGridScreen(carContext)) })
                strip.addAction(action("Telefon") { AynaEngine.showPhoneScreen() })
                power?.let { strip.addAction(it) }
            }
            AynaEngine.Mode.STAGE -> {
                strip.addAction(action("Ana ekran") { AynaEngine.goHome() })
                strip.addAction(action("Geri") { AynaEngine.back() })
                power?.let { strip.addAction(it) }
                strip.addAction(action("Kapat") { AynaEngine.closeCurrent() })
            }
            AynaEngine.Mode.MIRROR -> {
                strip.addAction(action("Ana ekran") { AynaEngine.goHome() })
                if (AynaEngine.canUseStage) strip.addAction(action("Geri") { AynaEngine.back() })
                power?.let { strip.addAction(it) }
                strip.addAction(action("Durdur") { AynaEngine.closeCurrent() })
            }
        }

        val builder = NavigationTemplate.Builder().setActionStrip(strip.build())
        val touchable = AynaEngine.canUseStage &&
            (AynaEngine.mode == AynaEngine.Mode.STAGE || AynaEngine.mode == AynaEngine.Mode.MIRROR)
        if (touchable) {
            // "Kaydır" düğmesi: Android Auto sürükleme hareketlerini ancak bu modda gönderir.
            builder.setMapActionStrip(ActionStrip.Builder().addAction(Action.PAN).build())
        }
        return builder.build()
    }
}
