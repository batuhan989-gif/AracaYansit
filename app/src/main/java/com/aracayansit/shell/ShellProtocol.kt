package com.aracayansit.shell

import android.os.IBinder

/** Uygulama ile ShellService arasındaki Binder işlem kodları. */
object ShellProtocol {
    const val DESCRIPTOR = "com.aracayansit.shell.IShellService"

    const val TX_FIRST = IBinder.FIRST_CALL_TRANSACTION
    const val TX_SCREEN_POWER = TX_FIRST
    const val TX_CREATE_DISPLAY = TX_FIRST + 1
    const val TX_SET_SURFACE = TX_FIRST + 2
    const val TX_RESIZE_DISPLAY = TX_FIRST + 3
    const val TX_RELEASE_DISPLAY = TX_FIRST + 4
    const val TX_START_ACTIVITY = TX_FIRST + 5
    const val TX_TOUCH = TX_FIRST + 6
    const val TX_INSTALL_APK = TX_FIRST + 7
    const val TX_KEY = TX_FIRST + 8
    const val TX_STAGE_DISPLAY_ID = TX_FIRST + 9
    const val TX_LAST = TX_STAGE_DISPLAY_ID

    /** Dokunma/tuş için "sahne ekranı" anlamına gelen özel ekran numarası. */
    const val DISPLAY_STAGE = -100

    /** Shizuku, servisi kapatırken bu kodu gönderir (AIDL'deki "destroy = 16777114"). */
    const val TX_DESTROY = IBinder.FIRST_CALL_TRANSACTION + 16777114
    const val TX_DESTROY_ALT = 16777114
}
