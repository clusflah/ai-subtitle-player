package com.aisub.player

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.imePadding
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.aisub.player.ui.FileDetailScreen
import com.aisub.player.ui.ImageViewerScreen
import com.aisub.player.ui.LiveScreen
import com.aisub.player.ui.WebScreen
import com.aisub.player.ui.MangaOpen
import com.aisub.player.ui.MangaReadScreen
import com.aisub.player.ui.MangaScreen
import com.aisub.player.ui.TelegramScreen
import com.aisub.player.ui.TelegramChatScreen
import com.aisub.player.ui.TelegramSavedScreen
import com.aisub.player.ui.LocalOpenDetail
import com.aisub.player.ui.LocalTv
import com.aisub.player.ui.ProvideScreenClass
import com.aisub.player.ui.isTvDevice
import com.aisub.player.ui.restorePortraitIfPhone
import androidx.compose.foundation.layout.padding
import com.aisub.player.ui.toRemoteItem
import androidx.core.content.ContextCompat
import com.aisub.player.media.MediaEntry
import com.aisub.player.media.MediaLibrary
import com.aisub.player.meta.FolderContext
import com.aisub.player.ui.AppTheme
import com.aisub.player.ui.appMainBackground
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.aisub.player.ui.HistoryScreen
import com.aisub.player.ui.HomeScreen
import com.aisub.player.ui.LinkScreen
import com.aisub.player.ui.LocalFolderScreen
import com.aisub.player.ui.Navigator
import com.aisub.player.ui.PlayerScreen
import com.aisub.player.ui.PipState
import com.aisub.player.ui.NowPlayingBar
import com.aisub.player.ui.OnboardingScreen
import com.aisub.player.ui.PlaylistDetailScreen
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aisub.player.ui.ServerDetailScreen
import com.aisub.player.ui.ServerHomeScreen
import com.aisub.player.ui.ServerLibraryScreen
import com.aisub.player.ui.RemoteFolderScreen
import com.aisub.player.ui.Screen
import com.aisub.player.ui.SettingsScreen

class MainActivity : ComponentActivity() {

    private val main: MainViewModel by viewModels()
    /** 处于画中画或系统小窗时离开/切后台，待重新回到前台全屏态再补一次竖屏恢复 */
    private var restorePortraitOnStart = false

    override fun onStart() {
        super.onStart()
        if (restorePortraitOnStart && !isInPopoutMode()) {
            restorePortraitOnStart = false
            restorePortraitIfPhone()
        }
    }
    private val lib: LibraryViewModel by viewModels()
    private val nav = Navigator()

    private val mediaPermissions: Array<String>
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO)
        } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    private fun hasMediaPermission(): Boolean =
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            mediaPermissions.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
        } else {
            mediaPermissions.any { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 有新版本时提示（一天最多查一次）
        com.aisub.player.update.appUpdater.autoCheck(this)
        // 续播、播放列表里可能有 Telegram 的视频：先记下 Context，用到时再启动
        com.aisub.player.telegram.Telegram.init(this)
        // 初始化首页自定义刮削媒体库与多端自动同步
        com.aisub.player.media.CustomMediaLibraryStore.ensureInit(this)
        com.aisub.player.sync.MultiDeviceSync.onSyncedReload = {
            lib.reloadStored()
            com.aisub.player.media.CustomMediaLibraryStore.reload(this)
            main.reloadSettings()
        }
        com.aisub.player.sync.MultiDeviceSync.triggerStartupSyncIfEnabled(this)
        // 小组件在后台放着歌：界面接着放（先于 handleIntent，点通知栏进来时能直接打开播放页）
        main.resumeWidgetPlayback()
        if (savedInstanceState == null) handleIntent(intent)

        setContent { ProvideScreenClass {
            val ui by main.state.collectAsState()
            val permissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) { result -> lib.onPermission(result.values.any { it }) }
            val imagePermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
            val imagePermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                lib.onImagePermission(it)
            }

            // 第一次打开先看说明，再申请权限；已经授权过的老用户直接进
            val appPrefs = remember { getSharedPreferences("app", MODE_PRIVATE) }
            var onboarding by remember { mutableStateOf(!appPrefs.getBoolean("onboarded", false) && !hasMediaPermission()) }
            LaunchedEffect(Unit) {
                if (hasMediaPermission()) lib.onPermission(true) else if (!onboarding) permissionLauncher.launch(mediaPermissions)
                if (ContextCompat.checkSelfPermission(this@MainActivity, imagePermission) == PackageManager.PERMISSION_GRANTED) lib.onImagePermission(true)
            }
            if (onboarding) {
                AppTheme(ui.settings.appBackground, ui.settings.appDarkMode, ui.settings.liquidGlass) {
                    OnboardingScreen(
                        onStart = {
                            appPrefs.edit().putBoolean("onboarded", true).apply()
                            onboarding = false
                            permissionLauncher.launch(mediaPermissions)
                        },
                        onLater = {
                            appPrefs.edit().putBoolean("onboarded", true).apply()
                            onboarding = false
                        },
                    )
                }
                return@ProvideScreenClass
            }

            val play: (List<MediaEntry>, Int) -> Unit = { list, i ->
                main.play(list, i)
                nav.push(Screen.Player)
            }
            val back: () -> Unit = {
                if (nav.current == Screen.Player) leavePlayer()
                nav.pop()
            }
            BackHandler(enabled = nav.stack.size > 1, onBack = back)

            val openDetail: (MediaEntry) -> Unit = { e -> nav.push(Screen.FileDetail(null, e.toRemoteItem(), listOf(e), 0)) }
            AppTheme(ui.settings.appBackground, ui.settings.appDarkMode, ui.settings.liquidGlass) {
                val view = LocalView.current
                val isDark = androidx.compose.material3.MaterialTheme.colorScheme.background.luminance() < 0.5f
                val darkCanvas = nav.current == Screen.Player || nav.current is Screen.MangaRead || nav.current is Screen.ImageViewer
                SideEffect {
                    val lightBars = !darkCanvas && !isDark
                    runCatching {
                        WindowCompat.getInsetsController(window, view).apply {
                            isAppearanceLightStatusBars = lightBars
                            isAppearanceLightNavigationBars = lightBars
                        }
                    }
                }
                CompositionLocalProvider(
                    LocalOpenDetail provides openDetail,
                    com.aisub.player.ui.LocalOpenItemDetail provides { item, queue, i -> nav.push(Screen.FileDetail(null, item, queue, i)) },
                ) {
                  // 全面屏下 adjustResize 不会自动给键盘让位：最外层统一留出键盘高度，输入框（搜索、链接、设置里的 Key 等）不会被键盘盖住
                  Column(Modifier.fillMaxSize().appMainBackground().imePadding()) {
                   // 电视：播放页以外留出安全边距（部分电视有过扫描，贴边的内容会被切掉）
                   val tvSafe = if (LocalTv.current && nav.current != Screen.Player) Modifier.padding(horizontal = 40.dp, vertical = 20.dp) else Modifier
                   Box(Modifier.weight(1f).then(tvSafe)) {
                    androidx.compose.runtime.key(nav.stack.lastIndex) {
                    when (val screen = nav.current) {
                        Screen.Home -> HomeScreen(lib, main, nav, onRequestPermission = { permissionLauncher.launch(mediaPermissions) },
                            onRequestImagePermission = { imagePermissionLauncher.launch(imagePermission) })
                        Screen.Player -> PlayerScreen(main, onBack = back, onOpenSettings = { nav.push(Screen.Settings) }, lib = lib)
                        Screen.Settings -> SettingsScreen(main, onBack = { nav.pop() })
                        Screen.HiddenFolders -> com.aisub.player.ui.HiddenFoldersScreen(lib, back)
                        Screen.Downloads -> com.aisub.player.ui.DownloadsScreen(
                            main = main,
                            onBack = back,
                            play = play,
                            openImages = { images, i -> nav.push(Screen.ImageViewer(null, images, i)) },
                            openManga = { nav.push(Screen.MangaRead(it)) },
                            openLinkProgress = { if (nav.current != Screen.Link) nav.push(Screen.Link) },
                        )
                        Screen.Link -> LinkScreen(
                            main, onBack = { nav.pop() },
                            onDone = {
                                nav.pop()
                                nav.push(Screen.Player)
                            },
                        )
                        is Screen.History -> HistoryScreen(lib, screen.music, back, play)
                        Screen.Live -> LiveScreen(back, play)
                        Screen.Web -> WebScreen(
                            main = main,
                            onBack = back,
                            play = play,
                            lib = lib,
                            openServer = { s ->
                                if (s.type.isMediaServer) nav.push(Screen.ServerHome(s.id, s.name))
                                else nav.push(Screen.Remote(s.id, s.rootPath, s.name))
                            },
                        )
                        Screen.Manga -> MangaScreen(
                            back,
                            openWeb = { url -> com.aisub.player.web.WebLaunch.open(url, mangaMode = true); nav.push(Screen.Web) },
                            open = { nav.push(Screen.MangaRead(it)) },
                        )
                        is Screen.MangaRead -> MangaReadScreen(screen.open, lib, back)
                        Screen.Books -> com.aisub.player.ui.BooksScreen(back) { t, u -> nav.push(Screen.MangaRead(MangaOpen.Archive(t, u))) }
                        Screen.Telegram -> TelegramScreen(back, openSaved = { nav.push(Screen.TelegramSaved) }) { chat -> nav.push(Screen.TelegramChat(chat.id, chat.title)) }
                        Screen.TelegramSaved -> TelegramSavedScreen(lib, back, play)
                        is Screen.TelegramChat -> TelegramChatScreen(screen.chatId, screen.title, lib, back, play)
                        is Screen.LocalFolder -> LocalFolderScreen(
                            lib, screen.path, screen.title, back,
                            openFolder = { path, title -> nav.push(Screen.LocalFolder(path, title)) },
                            play = play,
                        )
                        is Screen.Remote -> RemoteFolderScreen(
                            lib, screen.serverId, screen.path, screen.title, back,
                            openFolder = { dir -> nav.push(Screen.Remote(screen.serverId, dir.path, dir.name)) },
                            play = play,
                            openDetail = { item, queue, i, siblings ->
                                // 上一级目录是页面栈里的前一个同服务器目录页
                                val parent = nav.stack.filterIsInstance<Screen.Remote>().dropLast(1).lastOrNull()
                                    ?.takeIf { it.serverId == screen.serverId }
                                val folder = FolderContext(siblings, screen.title, parent?.path, parent?.title)
                                nav.push(Screen.FileDetail(screen.serverId, item, queue, i, folder))
                            },
                            openImages = { images, i -> nav.push(Screen.ImageViewer(screen.serverId, images, i)) },
                            openManga = { nav.push(Screen.MangaRead(it)) },
                            openDownloads = { nav.push(Screen.Downloads) },
                            parentPath = nav.stack.filterIsInstance<Screen.Remote>().dropLast(1).lastOrNull()?.takeIf { it.serverId == screen.serverId }?.path,
                            settings = ui.settings,
                        )
                        is Screen.PlaylistDetail -> PlaylistDetailScreen(lib, screen.id, back, play)
                        is Screen.ServerHome -> ServerHomeScreen(
                            lib, screen.serverId, screen.title, back,
                            openLibrary = { s ->
                                // 音乐、照片库还是按文件夹浏览
                                if (s.type == "movie" || s.type == "show") nav.push(Screen.ServerLibrary(screen.serverId, s.key, s.title))
                                else {
                                    val browser = lib.server(screen.serverId)?.let { lib.client(it) as? com.aisub.player.remote.cloud.MediaBrowser }
                                    nav.push(Screen.Remote(screen.serverId, browser?.folderPath(s) ?: s.key, s.title))
                                }
                            },
                            openItem = { nav.push(Screen.ServerDetail(screen.serverId, it.ratingKey)) },
                            openFolders = { nav.push(Screen.Remote(screen.serverId, "", screen.title)) },
                        )
                        is Screen.ServerLibrary -> ServerLibraryScreen(
                            lib, screen.serverId, screen.sectionKey, screen.title, back,
                            openItem = { nav.push(Screen.ServerDetail(screen.serverId, it.ratingKey)) },
                        )
                        is Screen.ServerDetail -> ServerDetailScreen(
                            lib, screen.serverId, screen.ratingKey, back,
                            openItem = { nav.push(Screen.ServerDetail(screen.serverId, it.ratingKey)) },
                            play = play,
                            settings = ui.settings,
                            onUpdateSettings = main::updateSettings,
                            onOpenSettings = { nav.push(Screen.Settings) },
                            onOpenDiscoverDetail = { w -> nav.push(Screen.DiscoverDetail(w)) },
                        )
                        is Screen.CustomLibrary -> com.aisub.player.ui.CustomLibraryScreen(
                            libraryId = screen.libraryId,
                            lib = lib,
                            settings = ui.settings,
                            onBack = back,
                            onOpenItem = { itemId -> nav.push(Screen.CustomLibraryItem(screen.libraryId, itemId)) },
                            onOpenServerDetail = { sid, rk -> nav.push(Screen.ServerDetail(sid, rk)) },
                            onOpenRemote = { srv, path, title ->
                                if (srv.type.isMediaServer && path.isEmpty()) nav.push(Screen.ServerHome(srv.id, srv.name))
                                else nav.push(Screen.Remote(srv.id, path, title))
                            },
                            play = play,
                        )
                        is Screen.CustomLibraryItem -> com.aisub.player.ui.CustomLibraryItemDetailScreen(
                            libraryId = screen.libraryId,
                            itemId = screen.itemId,
                            lib = lib,
                            settings = ui.settings,
                            onUpdateSettings = main::updateSettings,
                            onOpenSettings = { nav.push(Screen.Settings) },
                            onBack = back,
                            play = play,
                            onOpenDiscoverDetail = { w -> nav.push(Screen.DiscoverDetail(w)) },
                            onOpenServerDetail = { sid, rk -> nav.push(Screen.ServerDetail(sid, rk)) },
                            onOpenRemote = { srv, path, title ->
                                if (srv.type.isMediaServer && path.isEmpty()) nav.push(Screen.ServerHome(srv.id, srv.name))
                                else nav.push(Screen.Remote(srv.id, path, title))
                            },
                        )
                        is Screen.FileDetail -> FileDetailScreen(
                            main, lib, screen.serverId, screen.item, screen.queue, screen.index, screen.folder, back,
                            play = play,
                            openImages = { images, i -> nav.push(Screen.ImageViewer(screen.serverId, images, i)) },
                            openFolder = { dir -> screen.serverId?.let { nav.push(Screen.Remote(it, dir.path, dir.name)) } },
                            openSettings = { nav.push(Screen.Settings) },
                            openDiscoverDetail = { w -> nav.push(Screen.DiscoverDetail(w)) },
                        )
                        is Screen.ImageViewer -> ImageViewerScreen(
                            screen.serverId, screen.images, screen.index, back,
                            openDetail = { item -> nav.push(Screen.FileDetail(screen.serverId, item)) },
                            openManga = { images, i ->
                                val pages = images.mapNotNull { it.playUrl }.map { com.aisub.player.manga.MangaPage(it) }
                                val folder = images.firstOrNull()?.path?.substringBeforeLast('/').orEmpty()
                                nav.push(Screen.MangaRead(MangaOpen.Images(folder.substringAfterLast('/').ifEmpty { "图片" }, "images:${screen.serverId ?: "local"}:$folder", pages, i)))
                            },
                        )
                        is Screen.DiscoverDetail -> com.aisub.player.ui.DiscoverDetailScreen(
                            item = screen.item,
                            queue = screen.queue,
                            queueIndex = screen.index,
                            settings = ui.settings,
                            lib = lib,
                            onBack = back,
                            play = play,
                            onOpenTelegramSearch = { q -> nav.push(Screen.TelegramSearch(q)) },
                            onOpenWeb = { url ->
                                com.aisub.player.web.WebLaunch.open(url, mangaMode = false)
                                nav.push(Screen.Web)
                            },
                            onOpenPlayWeb = { url ->
                                com.aisub.player.web.WebLaunch.open(url, mangaMode = false, allowOpenApp = true)
                                nav.push(Screen.Web)
                            },
                            onOpenMagnet = { mag -> com.aisub.player.meta.MagnetLaunch.pending = mag },
                            onOpenSettings = { nav.push(Screen.Settings) },
                            onOpenServerDetail = { serverId, ratingKey ->
                                nav.push(Screen.ServerDetail(serverId, ratingKey))
                            },
                            onOpenRemote = { server, path, title ->
                                if (server.type.isMediaServer && path.isEmpty()) {
                                    nav.push(Screen.ServerHome(server.id, server.name))
                                } else {
                                    nav.push(Screen.Remote(server.id, path, title))
                                }
                            },
                            onOpenLocalLibrary = {
                                lib.homeTab = 2 // Tab.BROWSE
                                while (nav.stack.size > 1) nav.pop()
                                nav.push(Screen.LocalFolder("", "内部存储"))
                            },
                            onOpenMusicLibrary = {
                                lib.homeTab = 3 // Tab.MUSIC
                                while (nav.stack.size > 1) nav.pop()
                            },
                            onOpenCustomItem = { libId, itemId ->
                                nav.push(Screen.CustomLibraryItem(libId, itemId))
                            },
                            onUpdateSettings = main::updateSettings,
                            onSelectWork = { w -> nav.push(Screen.DiscoverDetail(w)) },
                            onSelectWorkWithQueue = { w, q, idx -> nav.push(Screen.DiscoverDetail(w, q, idx)) },
                        )
                        is Screen.DiscoverChart -> com.aisub.player.ui.DiscoverChartScreen(
                            initialChartId = screen.chartId,
                            settings = ui.settings,
                            lib = lib,
                            play = play,
                            onBack = back,
                            onOpenDetail = { item -> nav.push(Screen.DiscoverDetail(item)) },
                            onOpenDetailWithQueue = { item, q, idx -> nav.push(Screen.DiscoverDetail(item, q, idx)) },
                            onOpenSettings = { nav.push(Screen.Settings) },
                            onOpenWeb = { url ->
                                com.aisub.player.web.WebLaunch.open(url, mangaMode = false, allowOpenApp = true)
                                nav.push(Screen.Web)
                            },
                            onOpenServerDetail = { serverId, ratingKey ->
                                nav.push(Screen.ServerDetail(serverId, ratingKey))
                            },
                            onOpenRemote = { server, path, title ->
                                if (server.type.isMediaServer && path.isEmpty()) {
                                    nav.push(Screen.ServerHome(server.id, server.name))
                                } else {
                                    nav.push(Screen.Remote(server.id, path, title))
                                }
                            },
                            onOpenMusicLibrary = {
                                lib.homeTab = 3 // Tab.MUSIC
                                while (nav.stack.size > 1) nav.pop()
                            },
                        )
                        is Screen.DiscoverAiRecommend -> com.aisub.player.ui.DiscoverAiRecommendScreen(
                            initialPrompt = screen.initialPrompt,
                            musicMode = screen.musicMode,
                            settings = ui.settings,
                            lib = lib,
                            play = play,
                            onBack = back,
                            onOpenDetail = { item -> nav.push(Screen.DiscoverDetail(item)) },
                            onOpenDetailWithQueue = { item, q, idx -> nav.push(Screen.DiscoverDetail(item, q, idx)) },
                            onOpenSettings = { nav.push(Screen.Settings) },
                            onUpdateSettings = main::updateSettings,
                        )
                        is Screen.TelegramSearch -> com.aisub.player.ui.TelegramGlobalSearchScreen(
                            initialQuery = screen.query,
                            lib = lib,
                            onBack = back,
                            play = play,
                            openChat = { chatId, title -> nav.push(Screen.TelegramChat(chatId, title)) },
                            openTelegram = { nav.push(Screen.Telegram) },
                            openWeb = { url ->
                                com.aisub.player.web.WebLaunch.open(url, mangaMode = false)
                                nav.push(Screen.Web)
                            },
                            openMagnet = { mag -> com.aisub.player.meta.MagnetLaunch.pending = mag },
                        )
                    }
                    }
                   }
                    // 音乐在播放页外继续放时，页面底部的「正在播放」小条（占自己的位置，不盖住列表），点它回到播放页。
                    // 首页的小条放在底部标签栏上面，由 HomeScreen 自己显示
                    if (nav.current != Screen.Player && nav.current != Screen.Home && nav.current !is Screen.MangaRead) NowPlayingBar(
                        main, bottomPadding = 8.dp, onOpen = { nav.push(Screen.Player) },
                    )
                    com.aisub.player.meta.MagnetLaunch.pending?.let { pendingMagnet ->
                        com.aisub.player.ui.MagnetActionDialog(
                            magnetUri = pendingMagnet,
                            lib = lib,
                            onDismiss = { com.aisub.player.meta.MagnetLaunch.pending = null },
                            onOpenServer = { s ->
                                com.aisub.player.meta.MagnetLaunch.pending = null
                                if (s.type.isMediaServer) nav.push(Screen.ServerHome(s.id, s.name))
                                else nav.push(Screen.Remote(s.id, s.rootPath, s.name))
                            },
                        )
                    }
                  }
                }
            }
        } }
    }

    private fun isInMultiWindowCompat(): Boolean =
        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N && isInMultiWindowMode

    private fun isInPopoutMode(): Boolean =
        PipState.inPip || isInMultiWindowCompat() ||
            (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N && isInPictureInPictureMode)

    private fun handlePopoutModeChanged(inPopout: Boolean) {
        if (inPopout) {
            if (!isTvDevice(this)) restorePortraitOnStart = true
        } else if (!isInPopoutMode()) {
            restorePortraitIfPhone()
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                restorePortraitOnStart = false
            }
        }
    }

    /** 离开播放页：视频暂停；直播彻底停止流连接；音乐（开了后台播放时）继续放，底部显示「正在播放」小条。 */
    private fun leavePlayer() {
        main.stopLiveRecordingIfActive()
        main.stopLiveTasksIfActive()
        if (!main.keepMusicPlayingOutsidePlayer()) {
            if (main.state.value.current?.isLive == true && !isInPopoutMode()) {
                main.stopLivePlaybackOnExit()
            } else {
                main.player.pause()
            }
            main.stopPlaybackService()
        }
        main.savePosition()
        lib.reloadStored()
        if (isInPopoutMode()) {
            if (!isTvDevice(this)) restorePortraitOnStart = true
        } else {
            restorePortraitOnStart = false
            restorePortraitIfPhone()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        PipState.inPip = isInPictureInPictureMode
        handlePopoutModeChanged(isInPictureInPictureMode)
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        handlePopoutModeChanged(isInMultiWindowMode)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** 从文件管理器"用此应用打开"视频；下载版还接收其他 App 分享过来的视频链接。 */
    private fun handleIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && main.linkDownloader != null) {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: intent.getStringExtra(Intent.EXTRA_SUBJECT) ?: return
            val url = com.aisub.player.download.extractUrl(text) ?: return
            main.downloadLink(url)
            if (nav.current != Screen.Link) nav.push(Screen.Link)
            return
        }
        if (intent?.action == ACTION_OPEN_PLAYER) {
            if (main.state.value.current != null && nav.current != Screen.Player) nav.push(Screen.Player)
            return
        }
        if (intent?.action == ACTION_OPEN_DOWNLOADS) {
            if (nav.current != Screen.Downloads) nav.push(Screen.Downloads)
            return
        }
        if (intent?.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        if (uri.scheme == "voxtitle" && uri.host == "spotify-callback") {
            com.aisub.player.music.SpotifyAppRemoteBridge.handleOAuthCallback(this, uri)
            return
        }
        val name = mangaFileName(uri)
        val lowerName = name?.lowercase().orEmpty()
        if (main.state.value.videoUri != null &&
            lowerName.substringAfterLast('.', "") in setOf("srt", "ass", "ssa", "vtt", "smi", "sami", "sub", "lrc")
        ) {
            main.importSubtitles(uri)
            if (nav.current != Screen.Player) nav.push(Screen.Player)
            return
        }
        // 漫画压缩包、PDF、电子书（TXT、EPUB、MOBI）：打开后看是漫画还是文字书
        val type = intent.type ?: contentResolver.getType(uri)
        if (com.aisub.player.manga.MangaArchive.isArchiveType(type) ||
            com.aisub.player.manga.MangaArchive.isArchiveName(name.orEmpty()) ||
            type == "text/plain" || com.aisub.player.book.Ebooks.isBookName(name.orEmpty())
        ) {
            nav.push(Screen.MangaRead(MangaOpen.Archive(name?.substringBeforeLast('.') ?: "漫画", uri.toString())))
            return
        }
        main.play(listOf(MediaLibrary.entryFor(this, uri)), 0)
        nav.push(Screen.Player)
    }

    /** 打开的文件名（content:// 要问系统） */
    private fun mangaFileName(uri: android.net.Uri): String? = runCatching {
        if (uri.scheme == "file") return@runCatching uri.lastPathSegment
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    /** 按 Home 或切到别的应用：播放视频且设置为悬浮窗时，缩成画中画继续播放。 */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (nav.current != Screen.Player || !main.wantsAutoPip()) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val size = main.player.videoSize
        val ratio = if (size.width > 0 && size.height > 0) {
            // 系统只接受 1:2.39 到 2.39:1 之间的比例
            val r = (size.width * size.pixelWidthHeightRatio / size.height).coerceIn(1 / 2.39f, 2.39f)
            android.util.Rational((r * 1000).toInt(), 1000)
        } else android.util.Rational(16, 9)
        runCatching { enterPictureInPictureMode(android.app.PictureInPictureParams.Builder().setAspectRatio(ratio).build()) }
    }

    override fun onPause() {
        super.onPause()
        main.savePosition(sync = true)
    }

    /** 应用不可见了（回桌面、锁屏、关掉悬浮窗）：按设置决定继续播放还是暂停。 */
    override fun onStop() {
        super.onStop()
        main.savePosition(sync = true)
        if (!main.keepPlayingInBackground()) {
            main.stopLiveTasksIfActive()
            main.player.pause()
        }
    }

    companion object {
        /** 通知栏、锁屏播放控件点进来：打开播放页 */
        const val ACTION_OPEN_PLAYER = "com.aisub.player.OPEN_PLAYER"
        /** 下载通知点进来：打开下载管理页 */
        const val ACTION_OPEN_DOWNLOADS = "com.aisub.player.OPEN_DOWNLOADS"
    }
}
