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
 * navigasyon uygulamalarına ekrana serbestçe çizim yapma (Surface) izni verir.
 */
class MirrorScreen(carContext: CarContext) : Screen(carContext) {

    private var lastProjecting: Boolean? = null

    private val stateListener: () -> Unit = {
        // Sadece buton durumu değiştiğinde şablonu yenile (gereksiz yenilemeden kaçın).
        if (lastProjecting != MirrorManager.isProjecting) invalidate()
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
            }

            override fun onDestroy(owner: LifecycleOwner) {
                MirrorManager.removeListener(stateListener)
                MirrorManager.clearCarSurface()
            }
        })
    }

    override fun onGetTemplate(): Template {
        val projecting = MirrorManager.isProjecting
        lastProjecting = projecting

        val action = if (projecting) {
            Action.Builder()
                .setTitle("Durdur")
                .setOnClickListener { MirrorManager.stop() }
                .build()
        } else {
            Action.Builder()
                .setTitle("Yardım")
                .setOnClickListener {
                    CarToast.makeText(
                        carContext,
                        "Telefonda Araca Yansıt'ı açıp BAŞLAT'a dokunun",
                        CarToast.LENGTH_LONG
                    ).show()
                }
                .build()
        }

        return NavigationTemplate.Builder()
            .setActionStrip(ActionStrip.Builder().addAction(action).build())
            .build()
    }
}
