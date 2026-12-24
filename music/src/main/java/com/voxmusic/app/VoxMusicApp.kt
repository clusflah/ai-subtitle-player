package com.voxmusic.app

import android.app.Application
import androidx.media3.common.util.UnstableApi
import com.voxmusic.app.muse.MuseScheduleEngine
import com.voxmusic.app.muse.MuseStore
import com.voxmusic.app.muse.MuseSync
import com.voxmusic.app.net.AppProxy

@androidx.annotation.OptIn(UnstableApi::class)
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
        MuseStore.ensureInit(this)
        MuseScheduleEngine.reschedule(this)
        MuseSync.schedule(this)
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
