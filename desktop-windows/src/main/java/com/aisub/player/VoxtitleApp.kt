package com.aisub.player

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import com.aisub.player.media.AppStore
import com.aisub.player.net.AppProxy
import com.aisub.player.remote.Endpoints
import com.aisub.player.remote.cloud.CloudRegistry

class VoxtitleApp : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        // 应用内代理：在任何网络客户端创建之前装好
        AppProxy.install(this)
        SettingsRepository(this).load().let {
            AppProxy.apply(this, it.proxyType, it.proxyHost, it.proxyPort, it.proxyBypassCn, it.proxyUsername, it.proxyPassword)
        }
        // 网盘客户端刷新 token 后写回存储；播放器按 ID 找账号
        val store = AppStore(this)
        CloudRegistry.serverLookup = { id -> store.servers().firstOrNull { it.id == id } }
        CloudRegistry.serverSaver = { server -> store.updateServerCredentials(server) }
        // 初始化应用内下载管理器
        com.aisub.player.media.Downloads.init(this)
        // 连上 / 断开网络后重新判断走内网还是外网
        getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = Endpoints.invalidate()
            override fun onLost(network: Network) = Endpoints.invalidate()
        })
    }

    companion object {
        /** 设置里创建翻译服务时用 */
        lateinit var instance: VoxtitleApp
            private set
    }
}
