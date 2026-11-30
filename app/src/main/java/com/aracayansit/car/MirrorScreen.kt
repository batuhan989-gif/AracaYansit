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

/**
 * Araç ekranı. "Navigasyon" şablonu kullanılır çünkü Android Auto yalnızca
 * navigasyon uygulamalarına ekrana serbestçe çizim yapma (Surface) ve
 * dokunma olaylarını alma izni verir.
 *
 * Düğmeler (sağ üst):  Harita | Taşı/Kullan | Ekranı kapat/aç | Durdur
 * Harita penceresi açıkken sağ alttaki "kaydır" (✥) düğmesine basınca
 * sürükleme ve iki parmak hareketleri etkinleşir.
 */
class MirrorScreen(carContext: CarContext) : Screen(carContext) {

    private var lastState: String? = null

    private fun stateKey() = with(MirrorManager) {
        "$isProjecting|$isMapOpen|$isWindowMode|$isPhoneScreenOff"
    }

    private val stateListener: () -> Unit = {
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

        override fun onClick(x: Float, y: Float) {
            MirrorManager.onCarClick(x, y)
        }

        override fun onScroll(distanceX: Float, distanceY: Float) {
            MirrorManager.onCarScroll(distanceX, distanceY)
        }

        override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
            MirrorManager.onCarScale(focusX, focusY, scaleFactor)
        }
    }

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                carContext.getCarService(AppManager::class.java).setSurfaceCallback(surfaceCallback)
                MirrorManager.addListener(stateListener)
                MirrorManager.addMessageListener(messageListener)
            }

            override fun onDestroy(owner: LifecycleOwner) {
                MirrorManager.removeListener(stateListener)
                MirrorManager.removeMessageListener(messageListener)
                MirrorManager.clearCarSurface()
            }
        })
    }

    private fun action(title: String, onClick: () -> Unit): Action =
        Action.Builder().setTitle(title).setOnClickListener { onClick() }.build()

    override fun onGetTemplate(): Template {
        lastState = stateKey()
        val m = MirrorManager

        val strip = ActionStrip.Builder()
        strip.addAction(action(if (m.isMapOpen) "Haritayı kapat" else "Harita") { m.toggleMap() })
        if (m.isMapOpen) {
            strip.addAction(action(if (m.isWindowMode) "Haritayı kullan" else "Pencereyi taşı") {
                m.toggleWindowMode()
                CarToast.makeText(
                    carContext,
                    if (m.isWindowMode) "Sürükle: pencereyi taşı • İki parmak: boyutlandır"
                    else "Sürükle: haritayı kaydır • İki parmak: yakınlaştır",
                    CarToast.LENGTH_SHORT
                ).show()
            })
        }
        if (m.isProjecting) {
            strip.addAction(action(if (m.isPhoneScreenOff) "Ekranı aç" else "Ekranı kapat") {
                m.setPhoneScreenOff(!m.isPhoneScreenOff)
            })
            strip.addAction(action("Durdur") { m.stop() })
        } else {
            strip.addAction(action("Yardım") {
                CarToast.makeText(
                    carContext,
                    "Telefonda Araca Yansıt'ı açıp BAŞLAT'a dokunun",
                    CarToast.LENGTH_LONG
                ).show()
            })
        }

        val builder = NavigationTemplate.Builder().setActionStrip(strip.build())
        if (m.isMapOpen) {
            // PAN düğmesi: Android Auto sürükleme/iki parmak hareketlerini ancak bu modda gönderir.
            builder.setMapActionStrip(ActionStrip.Builder().addAction(Action.PAN).build())
        }
        return builder.build()
    }
}
