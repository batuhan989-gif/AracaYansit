package com.aracayansit

import android.app.Application
import com.aracayansit.shell.ShellClient

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        MirrorManager.init(this)
        ShellClient.init()
    }
}
