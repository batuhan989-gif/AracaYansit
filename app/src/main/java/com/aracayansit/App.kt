package com.aracayansit

import android.app.Application
import com.aracayansit.shell.ShellClient

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        AppCatalog.init(this)
        AynaEngine.init(this)
        PhoneControls.init(this)
        ShellClient.init()
    }
}
