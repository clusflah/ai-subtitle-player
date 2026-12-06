package com.voxmusic.app

import android.app.Application
import com.voxmusic.app.net.AppProxy

class VoxMusicApp : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        com.voxmusic.app.ui.ImageLoader.configureForDevice(this)
        AppProxy.install(this)
        val settings = SettingsRepository(this).load()
        AppProxy.apply(
            this,
            settings.proxyType,
            settings.proxyHost,
            settings.proxyPort,
            settings.proxyBypassCn,
            settings.proxyUsername,
            settings.proxyPassword,
        )
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        com.voxmusic.app.ui.ImageLoader.trimMemory(level)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        com.voxmusic.app.ui.ImageLoader.clearMemoryCache()
    }

    companion object {
        lateinit var instance: VoxMusicApp
            private set
    }
}
