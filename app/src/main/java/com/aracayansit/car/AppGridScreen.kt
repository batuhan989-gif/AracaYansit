package com.aracayansit.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.ItemList
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import com.aracayansit.AppCatalog
import com.aracayansit.AynaEngine
import com.aracayansit.R

/** Araç ekranında uygulama listesi (Android Auto'nun kendi ızgara görünümü). */
class AppGridScreen(carContext: CarContext) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val limit = try {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_GRID)
        } catch (_: Exception) {
            6
        }.coerceAtLeast(2)

        val list = ItemList.Builder()
        list.addItem(
            GridItem.Builder()
                .setTitle("Telefon Ekranı")
                .setImage(
                    CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_car_phone)).build(),
                    GridItem.IMAGE_TYPE_LARGE
                )
                .setOnClickListener {
                    AynaEngine.showPhoneScreen()
                    screenManager.pop()
                }
                .build()
        )

        val apps = AppCatalog.favorites().ifEmpty { AppCatalog.installedApps() }
        apps.take(limit - 1).forEach { app ->
            val bitmap = AppCatalog.icon(app.packageName, 144)
            val icon = if (bitmap != null) IconCompat.createWithBitmap(bitmap)
            else IconCompat.createWithResource(carContext, R.drawable.ic_car_phone)
            list.addItem(
                GridItem.Builder()
                    .setTitle(app.label)
                    .setImage(CarIcon.Builder(icon).build(), GridItem.IMAGE_TYPE_LARGE)
                    .setOnClickListener {
                        AynaEngine.openApp(app.packageName, fromCar = true)
                        screenManager.pop()
                    }
                    .build()
            )
        }

        return GridTemplate.Builder()
            .setTitle("Uygulamalar")
            .setHeaderAction(Action.BACK)
            .setSingleList(list.build())
            .build()
    }
}
