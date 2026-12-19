package com.aisub.player.media

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.aisub.player.remote.RemoteClient
import com.aisub.player.remote.RemoteItem
import com.aisub.player.remote.Server
import com.aisub.player.remote.ServerType
import com.aisub.player.remote.cloud.LibrarySort
import com.aisub.player.remote.cloud.MediaBrowser
import com.aisub.player.remote.cloud.ServerHub
import com.aisub.player.remote.cloud.ServerItem
import com.aisub.player.remote.cloud.ServerSection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

class VideoQueueResolverTest {

    private fun fakeContext(): Context {
        val stores = ConcurrentHashMap<String, InMemoryPrefs>()
        return object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                stores.getOrPut(name) { InMemoryPrefs() }
        }
    }

    @Test
    fun appStoreSavesAndRestoresNasAndScopedLocalVideoQueues() {
        val store = AppStore(fakeContext())
        val nasEps = (1..4).map { n ->
            MediaEntry("http://192.168.1.10:5005/dav/Drama/S01E0$n.mkv", "S01E0$n.mkv", isVideo = true)
        }
        store.saveVideoQueue(nasEps, 2)
        val restored = store.videoQueueFor(nasEps[2].uri)
        assertNotNull(restored)
        assertEquals(nasEps.map { it.uri }, restored!!.map { it.uri })

        // 跨文件夹的本地全部视频列表只保存同目录剧集，不把无关文件夹混在一起
        val mixedLocal = listOf(
            MediaEntry("content://media/1", "Show.S01E01.mkv", isVideo = true, folder = "Movies/Show"),
            MediaEntry("content://media/2", "Show.S01E02.mkv", isVideo = true, folder = "Movies/Show"),
            MediaEntry("content://media/3", "OtherMovie.mp4", isVideo = true, folder = "Download"),
        )
        store.saveVideoQueue(mixedLocal, 0)
        val localRestored = store.videoQueueFor("content://media/1")
        assertNotNull(localRestored)
        assertEquals(listOf("content://media/1", "content://media/2"), localRestored!!.map { it.uri })

        store.clearHistory(music = false)
        assertNull(store.videoQueueFor(nasEps[2].uri))
    }

    @Test
    fun resolvesWebDavAndOpenListNasSiblingsInNaturalOrder() = runBlocking {
        val webdav = Server(
            id = "nas-dav",
            type = ServerType.WEBDAV,
            name = "NAS",
            baseUrl = "https://nas.home.arpa:5006/dav",
            lanUrl = "http://192.168.1.8:5005/dav",
        )
        val startDav = MediaEntry(
            uri = "http://192.168.1.8:5005/dav/%E5%89%A7%E9%9B%86/E2.mkv",
            title = "E2.mkv",
            isVideo = true,
        )
        val davQueue = VideoQueueResolver.resolveFromNas(
            servers = listOf(webdav),
            start = startDav,
            clientProvider = {
                object : RemoteClient {
                    override suspend fun list(path: String): List<RemoteItem> {
                        assertEquals("/剧集", path)
                        return listOf(
                            RemoteItem("E10.mkv", "/剧集/E10.mkv", false, 50L, "https://nas.home.arpa:5006/dav/%E5%89%A7%E9%9B%86/E10.mkv"),
                            RemoteItem("E2.mkv", "/剧集/E2.mkv", false, 50L, "https://nas.home.arpa:5006/dav/%E5%89%A7%E9%9B%86/E2.mkv"),
                            RemoteItem("E1.mkv", "/剧集/E1.mkv", false, 50L, "https://nas.home.arpa:5006/dav/%E5%89%A7%E9%9B%86/E1.mkv"),
                            RemoteItem("E1.srt", "/剧集/E1.srt", false, 2L, "https://nas.home.arpa:5006/dav/%E5%89%A7%E9%9B%86/E1.srt"),
                        )
                    }
                }
            },
        )
        assertNotNull(davQueue)
        assertEquals(listOf("E1.mkv", "E2.mkv", "E10.mkv"), davQueue!!.entries.map { it.title })
        assertEquals(1, davQueue.index)
        assertEquals(startDav.uri, davQueue.entries[1].uri)

        val openlist = Server(
            id = "nas-ol",
            type = ServerType.OPENLIST,
            name = "OpenList",
            baseUrl = "http://192.168.1.8:5244",
        )
        val startOl = MediaEntry(
            uri = "http://192.168.1.8:5244/d/NAS/TV/第2集.mkv?sign=expired",
            title = "第2集.mkv",
            isVideo = true,
        )
        val olQueue = VideoQueueResolver.resolveFromNas(
            servers = listOf(openlist),
            start = startOl,
            clientProvider = {
                object : RemoteClient {
                    override suspend fun list(path: String): List<RemoteItem> {
                        assertEquals("/NAS/TV", path)
                        return listOf(
                            RemoteItem("第10集.mkv", "/NAS/TV/第10集.mkv", false, 50L, "http://192.168.1.8:5244/d/NAS/TV/%E7%AC%AC10%E9%9B%86.mkv?sign=s3"),
                            RemoteItem("第1集.mkv", "/NAS/TV/第1集.mkv", false, 50L, "http://192.168.1.8:5244/d/NAS/TV/%E7%AC%AC1%E9%9B%86.mkv?sign=s1"),
                            RemoteItem("第2集.mkv", "/NAS/TV/第2集.mkv", false, 50L, "http://192.168.1.8:5244/d/NAS/TV/%E7%AC%AC2%E9%9B%86.mkv?sign=s2"),
                        )
                    }
                }
            },
        )
        assertNotNull(olQueue)
        assertEquals(listOf("第1集.mkv", "第2集.mkv", "第10集.mkv"), olQueue!!.entries.map { it.title })
        assertEquals(1, olQueue.index)
        assertEquals(startOl.uri, olQueue.entries[1].uri)
    }

    @Test
    fun mediaServerEpisodeFallsBackToGrandparentForVirtualSeasons() = runBlocking {
        val browser = object : MediaBrowser {
            override suspend fun sections(): List<ServerSection> = emptyList()
            override suspend fun hubs(): List<ServerHub> = emptyList()
            override suspend fun library(sectionKey: String, sort: LibrarySort, unwatchedOnly: Boolean): List<ServerItem> = emptyList()
            override suspend fun item(ratingKey: String): ServerItem? = null
            override suspend fun children(ratingKey: String): List<ServerItem> = when (ratingKey) {
                "virtual-season" -> emptyList()
                "series-1" -> listOf(
                    ServerItem("s1", "season", "Season 1", index = 1),
                )
                "s1" -> listOf(
                    ServerItem("e1", "episode", "Ep 1", index = 1, parentIndex = 1, fileName = "Ep1.mkv", playUrl = "cloud://srv/e1|Videos"),
                    ServerItem("e2", "episode", "Ep 2", index = 2, parentIndex = 1, fileName = "Ep2.mkv", playUrl = "cloud://srv/e2|Videos"),
                )
                else -> emptyList()
            }
            override suspend fun setWatched(ratingKey: String, watched: Boolean) = Unit
            override fun timeline(ratingKey: String, state: String, timeMs: Long, durationMs: Long) = Unit
            override fun folderPath(section: ServerSection): String = section.key
            override fun transcodeUrl(ratingKey: String): String = ""
        }
        val ep = ServerItem(
            ratingKey = "e2",
            type = "episode",
            title = "Ep 2",
            index = 2,
            parentIndex = 1,
            parentRatingKey = "virtual-season",
            grandparentRatingKey = "series-1",
            fileName = "Ep2.mkv",
            playUrl = "cloud://srv/e2|Videos",
        )
        val eps = VideoQueueResolver.fetchSeasonEpisodes(browser, ep)
        assertEquals(listOf("e1", "e2"), eps.map { it.ratingKey })
    }

    private class InMemoryPrefs : SharedPreferences {
        private val map = ConcurrentHashMap<String, Any>()
        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String, defValue: String?): String? = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = map[key] as? MutableSet<String> ?: defValues
        override fun getInt(key: String, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = HashMap<String, Any?>()
            private var clearAll = false
            override fun putString(key: String, value: String?) = apply { pending[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { pending[key] = values }
            override fun putInt(key: String, value: Int) = apply { pending[key] = value }
            override fun putLong(key: String, value: Long) = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
            override fun remove(key: String) = apply { pending[key] = null }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                if (clearAll) map.clear()
                pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
                return true
            }
            override fun apply() {
                commit()
            }
        }
    }
}
