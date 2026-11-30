package com.aracayansit.car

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
import com.aracayansit.MirrorManager
import com.aracayansit.PhoneControls

/**
 * Araç ekranı. "Navigasyon" şablonu kullanılır çünkü Android Auto yalnızca
 * navigasyon uygulamalarına ekrana serbestçe çizim yapma (Surface) izni verir.
 */
class MirrorScreen(carContext: CarContext) : Screen(carContext) {

    private var lastState: String? = null

    private fun stateKey() = "${MirrorManager.isProjecting}|${PhoneControls.isDimmed}"

    private val stateListener: () -> Unit = {
        // Sadece düğme durumu değiştiğinde şablonu yenile (gereksiz yenilemeden kaçın).
        if (lastState != stateKey()) invalidate()
    }

    private val messageListener: (String) -> Unit = { text ->
        CarToast.makeText(carContext, text, CarToast.LENGTH_LONG).show()
    }

    private val surfaceCallback = object : SurfaceCallback {
        override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
            MirrorManager.setCarSurface(
                surfaceContainer.surface,
                surfaceContainer.width,
                surfaceContainer.height,
                surfaceContainer.dpi
            )
        }

        override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
            MirrorManager.clearCarSurface()
        }
    }

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                carContext.getCarService(AppManager::class.java).setSurfaceCallback(surfaceCallback)
                MirrorManager.addListener(stateListener)
                PhoneControls.addListener(stateListener)
                PhoneControls.addMessageListener(messageListener)
            }

            override fun onDestroy(owner: LifecycleOwner) {
                MirrorManager.removeListener(stateListener)
                PhoneControls.removeListener(stateListener)
                PhoneControls.removeMessageListener(messageListener)
                MirrorManager.clearCarSurface()
            }
        })
    }

    private fun action(title: String, onClick: () -> Unit): Action =
        Action.Builder().setTitle(title).setOnClickListener { onClick() }.build()

    override fun onGetTemplate(): Template {
        lastState = stateKey()
        val strip = ActionStrip.Builder()

        strip.addAction(action("Harita") { PhoneControls.openMaps() })

        if (MirrorManager.isProjecting) {
            strip.addAction(action(if (PhoneControls.isDimmed) "Aydınlat" else "Karart") {
                PhoneControls.setDimmed(!PhoneControls.isDimmed)
            })
            strip.addAction(action("Durdur") { MirrorManager.stop() })
        } else {
            strip.addAction(action("Yardım") {
                CarToast.makeText(
                    carContext,
                    "Telefonda Araca Yansıt'ı açıp BAŞLAT'a dokunun",
                    CarToast.LENGTH_LONG
                ).show()
            })
        }

        return NavigationTemplate.Builder()
            .setActionStrip(strip.build())
            .build()
    }
}
