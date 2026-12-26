package com.cardash.launcher

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.hardware.usb.UsbManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.webkit.WebViewAssetLoader
import com.cardash.launcher.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    companion object {
        private const val MAPS_PKG = "com.google.android.apps.maps"
        private const val ASSET_URL = "https://appassets.androidplatform.net/assets/index.html"
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var locationManager: LocationManager
    private var exoPlayer: ExoPlayer? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("car_dash_prefs", MODE_PRIVATE) }

    // Installed Apps Cache
    private var installedAppsList: List<Pair<String, String>> = emptyList() // (label, pkg)
    private var cachedInstalledAppsJson: String = "[]"

    // Native Media Engine State (Radio + Local/USB Music + Local/USB Video)
    private var radioStations: List<RadioStation> = RadioRepository.defaultEgyptStations
    private var currentStationIndex = 0
    private var triedBackupStream = false

    private var currentPlaylist: List<LocalMediaItem> = emptyList()
    private var currentTrackIndex = 0
    private var activeMediaMode = "radio" // "radio" | "music" | "video"
    private var usbOnlyFilter = false
    private var isUsbConnected = false

    // Video Viewport State
    private var isVideoFullscreen = false
    private var lastVideoLeft = 0
    private var lastVideoTop = 0
    private var lastVideoW = 0
    private var lastVideoH = 0
    private var lastVideoVisible = false

    private var isPageReady = false
    private var isDayTheme = false
    private var hasAutoTriggeredSplit = false
    private var hasRunStartupAutoPlay = false

    private val mediaProgressTicker = object : Runnable {
        override fun run() {
            if (isPageReady && exoPlayer?.isPlaying == true && activeMediaMode == "music") {
                pushMediaStateToWeb()
            }
            mainHandler.postDelayed(this, 600L)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        ) {
            startNativeGps()
        }
        checkUsbAndUpdateBadge(autoLoadIfAttached = true)
    }

    // Native Android SAF Folder Picker for USB OTG / USB-C Drives
    private val usbFolderPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            try {
                contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
            }
            prefs.edit().putString("usb_tree_uri", treeUri.toString()).apply()
            Toast.makeText(this, "USB folder linked — loading media...", Toast.LENGTH_SHORT).show()
            checkUsbAndUpdateBadge(autoLoadIfAttached = true)
        }
    }

    // Automatic USB Drive Mount / Hardware Attach Receivers
    private val mediaMountReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_MEDIA_MOUNTED,
                Intent.ACTION_MEDIA_SCANNER_FINISHED -> {
                    pushUsbStatusToWeb(true, usbOnlyFilter, "USB Drive detected — auto-scanning media...")
                    scheduleUsbRescan(autoLoad = true)
                }
                Intent.ACTION_MEDIA_UNMOUNTED,
                Intent.ACTION_MEDIA_EJECT,
                Intent.ACTION_MEDIA_REMOVED -> {
                    usbOnlyFilter = false
                    checkUsbAndUpdateBadge(autoLoadIfAttached = false)
                    pushUsbStatusToWeb(false, false, "USB Drive disconnected")
                }
            }
        }
    }

    private val usbHardwareReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    pushUsbStatusToWeb(true, usbOnlyFilter, "USB device connected — scanning...")
                    scheduleUsbRescan(autoLoad = true)
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    usbOnlyFilter = false
                    mainHandler.postDelayed({
                        checkUsbAndUpdateBadge(autoLoadIfAttached = false)
                    }, 800L)
                }
            }
        }
    }

    private val gpsListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            pushLocationToWeb(location)
        }
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyKeepScreenAwakeSetting()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager

        currentStationIndex = prefs.getInt("last_radio_index", 0)
            .coerceIn(0, radioStations.lastIndex)
        activeMediaMode = prefs.getString("last_media_mode", "radio") ?: "radio"

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isVideoFullscreen) {
                    toggleVideoFullscreen(false)
                } else if (binding.webView.canGoBack()) {
                    binding.webView.goBack()
                }
            }
        })

        // Tap native video viewport to toggle Fullscreen Video <-> Embedded Video!
        binding.nativeVideoContainer.setOnClickListener {
            toggleVideoFullscreen(!isVideoFullscreen)
        }

        setupNativeExoPlayer()
        preloadInstalledApps()
        setupWebView()
        registerUsbReceivers()
        requestNeededPermissions()
        refreshLiveRadioDirectory()
        applySystemBars(dayMode = false)

        // Event-driven Auto Split-Screen with Google Maps on Startup
        if (prefs.getBoolean("auto_split_on_start", true) &&
            !isInMultiWindowMode &&
            !hasAutoTriggeredSplit &&
            CarSplitAccessibilityService.isEnabled()
        ) {
            hasAutoTriggeredSplit = true
            mainHandler.postDelayed({
                if (!isFinishing && !isDestroyed && !isInMultiWindowMode) {
                    CarSplitAccessibilityService.startSplitWithGoogleMaps { }
                }
            }, 600L)
        }

        mainHandler.post(mediaProgressTicker)
    }

    override fun onResume() {
        super.onResume()
        binding.webView.onResume()
        CarSplitAccessibilityService.onMainActivityVisibilityChanged(visible = true, inSplit = isInMultiWindowMode)
        applyKeepScreenAwakeSetting()
        startNativeGps()
        checkUsbAndUpdateBadge(autoLoadIfAttached = false)
    }

    override fun onPause() {
        super.onPause()
        CarSplitAccessibilityService.onMainActivityVisibilityChanged(visible = false, inSplit = isInMultiWindowMode)
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        CarSplitAccessibilityService.onMainActivityVisibilityChanged(visible = true, inSplit = isInMultiWindowMode)
    }

    private fun applyKeepScreenAwakeSetting() {
        val keepAwake = prefs.getBoolean("keep_screen_awake", true)
        if (keepAwake) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        CarSplitAccessibilityService.setKeepScreenAwake(keepAwake)
    }

    // === 1. Native Hardware-Accelerated ExoPlayer (Cross-Protocol Radio + Local/USB Audio & Video) ===
    @OptIn(UnstableApi::class)
    private fun setupNativeExoPlayer() {
        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(10_000)
            .setUserAgent("Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36")

        val dataSourceFactory = DefaultDataSource.Factory(this, httpFactory)

        exoPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build()
            .also { player ->
                binding.nativePlayerView.player = player
                player.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        pushMediaStateToWeb()
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_BUFFERING && activeMediaMode == "radio") {
                            pushMediaStateToWeb(statusOverride = "CONNECTING...")
                        } else if (playbackState == Player.STATE_READY) {
                            pushMediaStateToWeb()
                        } else if (playbackState == Player.STATE_ENDED &&
                            (activeMediaMode == "music" || activeMediaMode == "video") &&
                            currentPlaylist.isNotEmpty()
                        ) {
                            currentTrackIndex = (currentTrackIndex + 1) % currentPlaylist.size
                            playCurrentLocalTrack()
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        if (activeMediaMode == "radio") {
                            val st = radioStations.getOrNull(currentStationIndex)
                            if (!triedBackupStream && st != null && st.backupUrl.isNotBlank()) {
                                triedBackupStream = true
                                pushMediaStateToWeb(statusOverride = "TRYING BACKUP...")
                                exoPlayer?.apply {
                                    stop()
                                    setMediaItem(MediaItem.fromUri(st.backupUrl))
                                    prepare()
                                    play()
                                }
                            } else {
                                pushMediaStateToWeb(statusOverride = "STREAM UNAVAILABLE • TAP NEXT")
                            }
                        } else if (currentPlaylist.size > 1) {
                            // Skip corrupt local file automatically
                            currentTrackIndex = (currentTrackIndex + 1) % currentPlaylist.size
                            playCurrentLocalTrack()
                        }
                    }
                })
            }
    }

    private fun refreshLiveRadioDirectory() {
        lifecycleScope.launch {
            val liveList = RadioRepository.fetchLiveEgyptStations()
            if (liveList.isNotEmpty()) {
                radioStations = liveList
                currentStationIndex = currentStationIndex.coerceIn(0, radioStations.lastIndex)
                if (activeMediaMode == "radio" && exoPlayer?.isPlaying != true) {
                    pushMediaStateToWeb()
                }
            }
        }
    }

    private fun playNativeRadioStation(index: Int, autoPlay: Boolean = true) {
        if (radioStations.isEmpty()) return
        activeMediaMode = "radio"
        prefs.edit().putString("last_media_mode", "radio").apply()
        currentStationIndex = ((index % radioStations.size) + radioStations.size) % radioStations.size
        prefs.edit().putInt("last_radio_index", currentStationIndex).apply()
        triedBackupStream = false

        hideNativeVideoSurface()
        val st = radioStations[currentStationIndex]
        if (autoPlay) {
            pushMediaStateToWeb(statusOverride = "CONNECTING...", forceTab = "radio")
            exoPlayer?.apply {
                stop()
                setMediaItem(MediaItem.fromUri(st.streamUrl))
                prepare()
                play()
            }
        } else {
            pushMediaStateToWeb(statusOverride = "LIVE FM • READY", forceTab = "radio")
        }
    }

    private fun hasStoragePermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun loadAndPlayLocalMedia(isVideo: Boolean, autoPlay: Boolean = true, forceTab: String? = null) {
        activeMediaMode = if (isVideo) "video" else "music"
        prefs.edit().putString("last_media_mode", activeMediaMode).apply()

        if (!hasStoragePermission()) {
            requestNeededPermissions()
            pushMediaStateToWeb(statusOverride = "Grant storage permission to scan files", forceTab = forceTab)
            return
        }

        val savedTree = prefs.getString("usb_tree_uri", null)
        pushMediaStateToWeb(statusOverride = "Scanning Internal & USB...", forceTab = forceTab)

        lifecycleScope.launch(Dispatchers.IO) {
            val items = if (isVideo) {
                LocalMediaHelper.loadLocalVideo(this@MainActivity, usbOnly = usbOnlyFilter, savedUsbTreeUri = savedTree)
            } else {
                LocalMediaHelper.loadLocalAudio(this@MainActivity, usbOnly = usbOnlyFilter, savedUsbTreeUri = savedTree)
            }
            val usbFound = LocalMediaHelper.isUsbStorageConnected(this@MainActivity, savedTree) || items.any { it.isFromUsb }

            withContext(Dispatchers.Main) {
                isUsbConnected = usbFound
                pushUsbStatusToWeb(isUsbConnected, usbOnlyFilter, null)

                if (items.isEmpty()) {
                    currentPlaylist = emptyList()
                    hideNativeVideoSurface()
                    val msg = when {
                        usbOnlyFilter && isVideo -> "No video files on USB drive"
                        usbOnlyFilter && !isVideo -> "No music files on USB drive"
                        isVideo -> "No video files in Internal or USB storage"
                        else -> "No music files in Internal or USB storage"
                    }
                    pushMediaStateToWeb(statusOverride = msg, forceTab = forceTab)
                } else {
                    currentPlaylist = items
                    currentTrackIndex = 0
                    if (autoPlay) {
                        playCurrentLocalTrack(forceTab = forceTab)
                    } else {
                        pushMediaStateToWeb(statusOverride = "Ready (${items.size} files)", forceTab = forceTab)
                    }
                }
            }
        }
    }

    private fun playCurrentLocalTrack(forceTab: String? = null) {
        val item = currentPlaylist.getOrNull(currentTrackIndex) ?: return
        exoPlayer?.apply {
            stop()
            setMediaItem(MediaItem.fromUri(item.uri))
            prepare()
            play()
        }
        pushMediaStateToWeb(forceTab = forceTab)
    }

    // === 2. Automatic USB Detection & Auto-Play (Exact v8.1 Behavior!) ===
    private fun registerUsbReceivers() {
        val mediaFilter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_SCANNER_FINISHED)
            addDataScheme("file")
        }
        ContextCompat.registerReceiver(this, mediaMountReceiver, mediaFilter, ContextCompat.RECEIVER_EXPORTED)

        val usbFilter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(this, usbHardwareReceiver, usbFilter, ContextCompat.RECEIVER_EXPORTED)
    }

    private fun scheduleUsbRescan(autoLoad: Boolean) {
        mainHandler.postDelayed({ checkUsbAndUpdateBadge(autoLoadIfAttached = autoLoad) }, 2000L)
        mainHandler.postDelayed({ checkUsbAndUpdateBadge(autoLoadIfAttached = autoLoad) }, 5000L)
    }

    private fun checkUsbAndUpdateBadge(autoLoadIfAttached: Boolean) {
        val savedTree = prefs.getString("usb_tree_uri", null)
        lifecycleScope.launch(Dispatchers.IO) {
            val connected = LocalMediaHelper.isUsbStorageConnected(this@MainActivity, savedTree)
            withContext(Dispatchers.Main) {
                isUsbConnected = connected
                pushUsbStatusToWeb(connected, usbOnlyFilter, null)
                if (connected && autoLoadIfAttached) {
                    autoHandleUsbAttached()
                }
            }
        }
    }

    private fun autoHandleUsbAttached() {
        val autoPlayUsb = prefs.getBoolean("auto_play_usb", true)
        val savedTree = prefs.getString("usb_tree_uri", null)
        lifecycleScope.launch(Dispatchers.IO) {
            val usbAudio = LocalMediaHelper.loadLocalAudio(this@MainActivity, usbOnly = true, savedUsbTreeUri = savedTree)
            val usbVideo = LocalMediaHelper.loadLocalVideo(this@MainActivity, usbOnly = true, savedUsbTreeUri = savedTree)

            withContext(Dispatchers.Main) {
                val (targetMode, chosenItems) = when {
                    activeMediaMode == "video" && usbVideo.isNotEmpty() -> Pair("video", usbVideo)
                    usbAudio.isNotEmpty() -> Pair("music", usbAudio)
                    usbVideo.isNotEmpty() -> Pair("video", usbVideo)
                    else -> Pair(activeMediaMode, emptyList())
                }

                if (chosenItems.isNotEmpty()) {
                    activeMediaMode = targetMode
                    prefs.edit().putString("last_media_mode", targetMode).apply()
                    currentPlaylist = chosenItems
                    currentTrackIndex = 0
                    if (autoPlayUsb && exoPlayer?.isPlaying != true) {
                        playCurrentLocalTrack(forceTab = targetMode)
                    } else {
                        pushMediaStateToWeb(statusOverride = "USB Ready (${chosenItems.size} files)", forceTab = targetMode)
                    }
                }
            }
        }
    }

    // Automatic Startup Media Playback (Plays USB -> or Last Mode automatically when opening app!)
    private fun runStartupAutoPlayIfEnabled() {
        if (hasRunStartupAutoPlay) return
        hasRunStartupAutoPlay = true

        val autoStart = prefs.getBoolean("auto_play_on_start", true)
        val savedTree = prefs.getString("usb_tree_uri", null)

        lifecycleScope.launch(Dispatchers.IO) {
            val usbConnectedNow = LocalMediaHelper.isUsbStorageConnected(this@MainActivity, savedTree)
            withContext(Dispatchers.Main) {
                isUsbConnected = usbConnectedNow
                pushUsbStatusToWeb(usbConnectedNow, usbOnlyFilter, null)

                if (!autoStart) {
                    pushMediaStateToWeb(forceTab = activeMediaMode)
                    return@withContext
                }

                // Priority 1: If USB is plugged in & auto_play_usb is ON -> start USB media automatically
                if (usbConnectedNow && prefs.getBoolean("auto_play_usb", true) && hasStoragePermission()) {
                    autoHandleUsbAttached()
                    return@withContext
                }

                // Priority 2: Resume last media mode automatically (Radio 98.2 FM, Music, or Video)
                when (activeMediaMode) {
                    "music" -> loadAndPlayLocalMedia(isVideo = false, autoPlay = true, forceTab = "music")
                    "video" -> loadAndPlayLocalMedia(isVideo = true, autoPlay = true, forceTab = "video")
                    else -> playNativeRadioStation(currentStationIndex, autoPlay = true)
                }
            }
        }
    }

    // === 3. Push Media & USB States to CarDash Ultra WebView ===
    private fun pushUsbStatusToWeb(connected: Boolean, usbOnly: Boolean, toastMsg: String?) {
        if (!isPageReady) return
        val msgArg = if (toastMsg != null) JSONObject.quote(toastMsg) else "null"
        mainHandler.post {
            binding.webView.evaluateJavascript("window.onNativeUsbStatus && window.onNativeUsbStatus($connected, $usbOnly, $msgArg);", null)
        }
    }

    private fun pushMediaStateToWeb(statusOverride: String? = null, forceTab: String? = null) {
        if (!isPageReady) return
        val p = exoPlayer
        val isPlaying = p?.isPlaying == true
        val posSec = ((p?.currentPosition ?: 0L) / 1000.0).coerceAtLeast(0.0)
        val durMs = p?.duration ?: 0L
        val durSec = if (durMs > 0L) durMs / 1000.0 else 0.0

        val obj = JSONObject()
        obj.put("mode", activeMediaMode)
        obj.put("isPlaying", isPlaying)
        obj.put("positionSec", posSec)
        obj.put("durationSec", durSec)
        if (forceTab != null) obj.put("forceTab", forceTab)

        when (activeMediaMode) {
            "radio" -> {
                val st = radioStations.getOrNull(currentStationIndex)
                obj.put("stationIndex", currentStationIndex)
                obj.put("freqMhz", st?.frequencyMhz?.toDouble() ?: 98.2)
                obj.put("freqText", String.format("%.1f FM", st?.frequencyMhz ?: 98.2f))
                obj.put("title", st?.name ?: "Quran Kareem — Cairo")
                val status = statusOverride ?: when {
                    isPlaying -> "LIVE FM • ${st?.subtitle ?: "ON AIR"}"
                    p?.playbackState == Player.STATE_BUFFERING -> "CONNECTING..."
                    else -> "LIVE FM • READY"
                }
                obj.put("statusText", status)
            }
            "music" -> {
                val item = currentPlaylist.getOrNull(currentTrackIndex)
                val tag = if (item?.isFromUsb == true) "USB" else "LOCAL"
                obj.put("hasTrack", item != null)
                obj.put("badge", if (item != null) "$tag AUDIO • ${currentTrackIndex + 1} / ${currentPlaylist.size}" else "LOCAL & USB AUDIO")
                obj.put("title", item?.title ?: "No music files found")
                obj.put("statusText", statusOverride ?: if (item != null) {
                    if (item.isFromUsb) "Playing from USB Drive" else "Playing from Internal Storage"
                } else "Connect USB or add MP3 files")
            }
            "video" -> {
                val item = currentPlaylist.getOrNull(currentTrackIndex)
                val tag = if (item?.isFromUsb == true) "USB" else "LOCAL"
                obj.put("hasTrack", item != null)
                obj.put("title", if (item != null) "${currentTrackIndex + 1}/${currentPlaylist.size} • [$tag] ${item.title}  (Tap for Fullscreen)" else "")
                obj.put("statusText", statusOverride ?: if (item == null) "Connect USB or add MP4/MKV videos" else "")
            }
        }

        val payload = obj.toString()
        mainHandler.post {
            binding.webView.evaluateJavascript("window.onNativeMediaState && window.onNativeMediaState($payload);", null)
        }
    }

    // === 4. Native Hardware Video Overlay Positioning ===
    private fun applyVideoSurfaceBounds(leftDp: Int, topDp: Int, widthDp: Int, heightDp: Int, visible: Boolean) {
        lastVideoLeft = leftDp
        lastVideoTop = topDp
        lastVideoW = widthDp
        lastVideoH = heightDp
        lastVideoVisible = visible

        if (!visible || widthDp < 30 || heightDp < 30) {
            isVideoFullscreen = false
            binding.nativeVideoContainer.visibility = View.GONE
            return
        }

        if (isVideoFullscreen) {
            val lp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            binding.nativeVideoContainer.layoutParams = lp
            binding.nativeVideoContainer.visibility = View.VISIBLE
            return
        }

        val d = resources.displayMetrics.density
        val lp = FrameLayout.LayoutParams((widthDp * d).roundToInt(), (heightDp * d).roundToInt()).apply {
            gravity = Gravity.TOP or Gravity.START
            leftMargin = (leftDp * d).roundToInt()
            topMargin = (topDp * d).roundToInt()
        }
        binding.nativeVideoContainer.layoutParams = lp
        binding.nativeVideoContainer.visibility = View.VISIBLE
    }

    private fun hideNativeVideoSurface() {
        isVideoFullscreen = false
        lastVideoVisible = false
        mainHandler.post {
            binding.nativeVideoContainer.visibility = View.GONE
        }
    }

    private fun toggleVideoFullscreen(fullscreen: Boolean) {
        isVideoFullscreen = fullscreen
        applyVideoSurfaceBounds(lastVideoLeft, lastVideoTop, lastVideoW, lastVideoH, lastVideoVisible)
    }

    // === 5. WebView Setup (Offline Bundled CarDash Ultra UI) ===
    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        val ws = binding.webView.settings
        ws.javaScriptEnabled = true
        ws.domStorageEnabled = true
        ws.databaseEnabled = true
        ws.allowFileAccess = true
        ws.allowContentAccess = true
        ws.mediaPlaybackRequiresUserGesture = false
        ws.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        ws.setSupportZoom(false)
        ws.builtInZoomControls = false
        ws.displayZoomControls = false
        ws.cacheMode = WebSettings.LOAD_DEFAULT
        ws.userAgentString = ws.userAgentString + " CarDashUltraAndroid/9.0"

        binding.webView.setBackgroundColor(Color.parseColor("#060912"))
        binding.webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")

        binding.webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                return assetLoader.shouldInterceptRequest(request.url)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                if (url.startsWith("https://appassets.androidplatform.net/")) return false
                if (url.startsWith("https://www.google.com/maps") ||
                    url.startsWith("comgooglemaps://") ||
                    url.startsWith("https://wa.me/") ||
                    url.startsWith("whatsapp://") ||
                    url.startsWith("geo:")
                ) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                        return true
                    } catch (_: Exception) {
                    }
                }
                return false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                isPageReady = true
                pushLastKnownGps()
                mainHandler.postDelayed({ runStartupAutoPlayIfEnabled() }, 450L)
            }
        }

        binding.webView.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
                callback?.invoke(origin, true, false)
            }
        }

        binding.webView.loadUrl(ASSET_URL)
    }

    // === 6. Native GPS -> WebView ===
    @SuppressLint("MissingPermission")
    private fun startNativeGps() {
        val hasFine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) return

        try {
            pushLastKnownGps()
            if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 1f, gpsListener)
            }
            if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5000L, 10f, gpsListener)
            }
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun pushLastKnownGps() {
        try {
            val lastKnown = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            if (lastKnown != null) pushLocationToWeb(lastKnown)
        } catch (_: Exception) {
        }
    }

    private fun pushLocationToWeb(loc: Location) {
        if (!isPageReady) return
        val speedKmh = if (loc.hasSpeed()) (loc.speed * 3.6f).roundToInt() else 0
        val heading = if (loc.hasBearing()) loc.bearing.toDouble() else -1.0
        val acc = if (loc.hasAccuracy()) loc.accuracy.toDouble() else 25.0
        val js = "window.onNativeGpsUpdate && window.onNativeGpsUpdate(${loc.latitude}, ${loc.longitude}, $speedKmh, $heading, $acc);"
        mainHandler.post { binding.webView.evaluateJavascript(js, null) }
    }

    // === 7. Installed Apps Scanner ===
    private fun preloadInstalledApps() {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val pm = packageManager
                val intent = Intent(Intent.ACTION_MAIN, null).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
                val resolved = pm.queryIntentActivities(intent, 0)
                val seen = HashSet<String>()
                val items = resolved
                    .filter { it.activityInfo.packageName != packageName && seen.add(it.activityInfo.packageName) }
                    .map { ri ->
                        Triple(ri.loadLabel(pm).toString(), ri.activityInfo.packageName, drawableToSmallBase64(ri.loadIcon(pm)))
                    }
                    .sortedBy { it.first.lowercase() }

                installedAppsList = items.map { Pair(it.first, it.second) }
                val arr = JSONArray()
                for ((label, pkg, iconB64) in items) {
                    val obj = JSONObject()
                    obj.put("label", label)
                    obj.put("packageName", pkg)
                    obj.put("iconBase64", iconB64)
                    arr.put(obj)
                }
                cachedInstalledAppsJson = arr.toString()

                if (isPageReady) {
                    mainHandler.post {
                        binding.webView.evaluateJavascript("window.onNativeAppsLoaded && window.onNativeAppsLoaded();", null)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun drawableToSmallBase64(drawable: Drawable): String {
        return try {
            val size = 48
            val bmp = if (drawable is BitmapDrawable && drawable.bitmap != null) {
                Bitmap.createScaledBitmap(drawable.bitmap, size, size, true)
            } else {
                Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { b ->
                    val canvas = Canvas(b)
                    drawable.setBounds(0, 0, size, size)
                    drawable.draw(canvas)
                }
            }
            val stream = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 80, stream)
            Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
        } catch (_: Exception) {
            ""
        }
    }

    // === 8. System Bars, Brightness, App Launching & Split-Screen ===
    private fun applySystemBars(dayMode: Boolean) {
        isDayTheme = dayMode
        val barColor = Color.parseColor(if (dayMode) "#D4DEE9" else "#060912")
        binding.rootContainer.setBackgroundColor(barColor)
        binding.webView.setBackgroundColor(barColor)
        window.statusBarColor = barColor
        window.navigationBarColor = barColor
        val insets = WindowInsetsControllerCompat(window, window.decorView)
        insets.isAppearanceLightStatusBars = dayMode
        insets.isAppearanceLightNavigationBars = dayMode
        CarSplitAccessibilityService.setDayTheme(dayMode)

        if (prefs.getBoolean("auto_brightness_theme", false)) {
            val lp = window.attributes
            lp.screenBrightness = if (dayMode) 0.85f else 0.25f
            window.attributes = lp
        } else {
            val lp = window.attributes
            lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            window.attributes = lp
        }

        val uiMode = getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        try {
            uiMode?.enableCarMode(0)
            uiMode?.nightMode = if (dayMode) UiModeManager.MODE_NIGHT_NO else UiModeManager.MODE_NIGHT_YES
        } catch (_: Exception) {
        }
        try {
            Settings.Secure.putInt(contentResolver, "ui_night_mode", if (dayMode) 1 else 2)
        } catch (_: Exception) {
        }
    }

    private fun launchAppInCurrentPane(pkgName: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkgName)
        if (intent == null) {
            Toast.makeText(this, "App not installed on this device", Toast.LENGTH_SHORT).show()
            return
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!isInMultiWindowMode) {
            val options = ActivityOptions.makeBasic()
            try {
                val method = ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
                method.invoke(options, 1)
            } catch (_: Exception) {
            }
            val bundle = options.toBundle()
            bundle.putInt("android.activity.windowingMode", 1)
            try {
                startActivity(intent, bundle)
                return
            } catch (_: Exception) {
            }
        }
        startActivity(intent)
    }

    private fun openBuiltInHardwareFm() {
        exoPlayer?.pause()
        val savedRadioPkg = prefs.getString("fm_radio_package", null)
        val radioPkg = savedRadioPkg ?: installedAppsList.firstOrNull { (lbl, pkg) ->
            val p = pkg.lowercase()
            val l = lbl.lowercase()
            p.contains("fmradio") || p.endsWith(".fm") || p.contains(".fm.") || l.contains("fm") || l.contains("radio")
        }?.second

        if (radioPkg != null) {
            launchAppInCurrentPane(radioPkg)
        } else {
            showAppPickerForRole("fm_radio_package", "Select Offline Hardware FM App")
        }
    }

    private fun openYoutubeApp() {
        exoPlayer?.pause()
        val savedYtPkg = prefs.getString("youtube_package", null) ?: "com.google.android.youtube"
        if (packageManager.getLaunchIntentForPackage(savedYtPkg) != null) {
            launchAppInCurrentPane(savedYtPkg)
        } else {
            showAppPickerForRole("youtube_package", "Select YouTube App")
        }
    }

    private fun showAppPickerForRole(prefKey: String, title: String) {
        if (installedAppsList.isEmpty()) return
        val names = installedAppsList.map { it.first }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(names) { _, idx ->
                val chosen = installedAppsList[idx]
                prefs.edit().putString(prefKey, chosen.second).apply()
                Toast.makeText(this, "Saved: ${chosen.first}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun triggerSplitScreenWithGoogleMaps() {
        if (isInMultiWindowMode) {
            val mapsIntent = packageManager.getLaunchIntentForPackage(MAPS_PKG)
            if (mapsIntent != null) {
                mapsIntent.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(mapsIntent)
            }
            return
        }

        if (CarSplitAccessibilityService.isEnabled()) {
            Toast.makeText(this, "Launching Google Maps + CarDash Split-Screen...", Toast.LENGTH_SHORT).show()
            CarSplitAccessibilityService.startSplitWithGoogleMaps { success ->
                if (!success) {
                    mainHandler.post {
                        Toast.makeText(this, "Use Recents -> Split Screen if blocked.", Toast.LENGTH_LONG).show()
                    }
                }
            }
        } else {
            AlertDialog.Builder(this)
                .setTitle("Enable Auto Split-Screen")
                .setMessage(
                    "Enable 'CarDash Auto Split-Screen' in Accessibility once to:\n\n" +
                        "1. Open Google Maps & CarDash side-by-side automatically.\n" +
                        "2. Keep the screen awake permanently while driving.\n" +
                        "3. Show the floating '⌂ Dash' button when opening other apps."
                )
                .setPositiveButton("Open Accessibility") { _, _ -> openAccessibilitySettingsInternal() }
                .setNeutralButton("Open Maps") { _, _ -> launchAppInCurrentPane(MAPS_PKG) }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun openAccessibilitySettingsInternal() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun requestNeededPermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.READ_MEDIA_AUDIO)
            perms.add(Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        } else {
            startNativeGps()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        CarSplitAccessibilityService.onMainActivityVisibilityChanged(visible = false, inSplit = false)
        mainHandler.removeCallbacksAndMessages(null)
        try {
            unregisterReceiver(mediaMountReceiver)
            unregisterReceiver(usbHardwareReceiver)
        } catch (_: Exception) {
        }
        try {
            locationManager.removeUpdates(gpsListener)
        } catch (_: Exception) {
        }
        exoPlayer?.release()
        exoPlayer = null
        binding.webView.destroy()
    }

    // === 9. JavaScript <-> Native Android Full Hybrid Bridge ===
    inner class AndroidBridge {

        @JavascriptInterface
        fun getInstalledAppsJson(): String = cachedInstalledAppsJson

        @JavascriptInterface
        fun getNativeConfigJson(): String {
            val obj = JSONObject()
            obj.put("autoSplit", prefs.getBoolean("auto_split_on_start", true))
            obj.put("autoPlayOnStart", prefs.getBoolean("auto_play_on_start", true))
            obj.put("autoPlayUsb", prefs.getBoolean("auto_play_usb", true))
            obj.put("keepAwake", prefs.getBoolean("keep_screen_awake", true))
            obj.put("autoBrightness", prefs.getBoolean("auto_brightness_theme", false))
            obj.put("accessibilityEnabled", CarSplitAccessibilityService.isEnabled())
            return obj.toString()
        }

        @JavascriptInterface
        fun toggleNativeSetting(key: String) {
            mainHandler.post {
                val cur = when (key) {
                    "auto_brightness_theme" -> prefs.getBoolean(key, false)
                    else -> prefs.getBoolean(key, true)
                }
                prefs.edit().putBoolean(key, !cur).apply()
                when (key) {
                    "keep_screen_awake" -> applyKeepScreenAwakeSetting()
                    "auto_brightness_theme" -> applySystemBars(isDayTheme)
                }
            }
        }

        @JavascriptInterface
        fun launchApp(packageName: String) {
            mainHandler.post { launchAppInCurrentPane(packageName) }
        }

        @JavascriptInterface
        fun startSplitWithGoogleMaps() {
            mainHandler.post { triggerSplitScreenWithGoogleMaps() }
        }

        @JavascriptInterface
        fun openAccessibilitySettings() {
            mainHandler.post { openAccessibilitySettingsInternal() }
        }

        @JavascriptInterface
        fun onThemeChanged(dayMode: Boolean) {
            mainHandler.post { applySystemBars(dayMode) }
        }

        // --- Native Media Bridge ---
        @JavascriptInterface
        fun selectMediaTab(tab: String) {
            mainHandler.post {
                when (tab) {
                    "radio" -> playNativeRadioStation(currentStationIndex, autoPlay = true)
                    "music" -> {
                        hideNativeVideoSurface()
                        loadAndPlayLocalMedia(isVideo = false, autoPlay = true)
                    }
                    "video" -> loadAndPlayLocalMedia(isVideo = true, autoPlay = true)
                    "youtube" -> {
                        hideNativeVideoSurface()
                        exoPlayer?.pause()
                    }
                }
            }
        }

        @JavascriptInterface
        fun playRadioStation(index: Int) {
            mainHandler.post { playNativeRadioStation(index, autoPlay = true) }
        }

        @JavascriptInterface
        fun refreshRadioDirectory() {
            mainHandler.post { refreshLiveRadioDirectory() }
        }

        @JavascriptInterface
        fun getRadioStationsJson(): String {
            val root = JSONObject()
            root.put("activeIndex", currentStationIndex)
            val arr = JSONArray()
            for (st in radioStations) {
                val o = JSONObject()
                o.put("name", st.name)
                o.put("freq", st.frequencyMhz.toDouble())
                arr.put(o)
            }
            root.put("stations", arr)
            return root.toString()
        }

        @JavascriptInterface
        fun getCurrentPlaylistJson(): String {
            val root = JSONObject()
            root.put("activeIndex", currentTrackIndex)
            val arr = JSONArray()
            for (item in currentPlaylist) {
                val o = JSONObject()
                o.put("title", item.title)
                o.put("isFromUsb", item.isFromUsb)
                arr.put(o)
            }
            root.put("items", arr)
            return root.toString()
        }

        @JavascriptInterface
        fun playPlaylistIndex(index: Int) {
            mainHandler.post {
                if (index in currentPlaylist.indices) {
                    currentTrackIndex = index
                    playCurrentLocalTrack()
                }
            }
        }

        @JavascriptInterface
        fun togglePlayPause() {
            mainHandler.post {
                val p = exoPlayer ?: return@post
                if (activeMediaMode == "radio") {
                    if (p.isPlaying) {
                        p.pause()
                        pushMediaStateToWeb(statusOverride = "LIVE FM • PAUSED")
                    } else if (p.currentMediaItem != null && p.playbackState != Player.STATE_IDLE) {
                        p.play()
                    } else {
                        playNativeRadioStation(currentStationIndex, autoPlay = true)
                    }
                } else {
                    if (currentPlaylist.isEmpty()) {
                        loadAndPlayLocalMedia(isVideo = (activeMediaMode == "video"), autoPlay = true)
                    } else if (p.isPlaying) {
                        p.pause()
                    } else {
                        p.play()
                    }
                }
            }
        }

        @JavascriptInterface
        fun mediaNext() {
            mainHandler.post {
                if (activeMediaMode == "radio") {
                    playNativeRadioStation(currentStationIndex + 1, autoPlay = true)
                } else if (currentPlaylist.isNotEmpty()) {
                    currentTrackIndex = (currentTrackIndex + 1) % currentPlaylist.size
                    playCurrentLocalTrack()
                }
            }
        }

        @JavascriptInterface
        fun mediaPrev() {
            mainHandler.post {
                if (activeMediaMode == "radio") {
                    playNativeRadioStation(currentStationIndex - 1, autoPlay = true)
                } else if (currentPlaylist.isNotEmpty()) {
                    currentTrackIndex = if (currentTrackIndex > 0) currentTrackIndex - 1 else currentPlaylist.lastIndex
                    playCurrentLocalTrack()
                }
            }
        }

        @JavascriptInterface
        fun seekToMs(ms: Long) {
            mainHandler.post {
                exoPlayer?.seekTo(ms.coerceAtLeast(0L))
            }
        }

        @JavascriptInterface
        fun setVolume(vol: Float) {
            mainHandler.post {
                exoPlayer?.volume = vol.coerceIn(0f, 1f)
            }
        }

        @JavascriptInterface
        fun updateVideoSurface(leftDp: Int, topDp: Int, widthDp: Int, heightDp: Int, visible: Boolean) {
            mainHandler.post {
                applyVideoSurfaceBounds(leftDp, topDp, widthDp, heightDp, visible)
            }
        }

        @JavascriptInterface
        fun toggleUsbOnlyFilter() {
            mainHandler.post {
                usbOnlyFilter = !usbOnlyFilter
                val msg = if (usbOnlyFilter) "Showing USB files only" else "Showing Internal + USB files"
                pushUsbStatusToWeb(isUsbConnected, usbOnlyFilter, msg)
                val targetIsVideo = (activeMediaMode == "video")
                loadAndPlayLocalMedia(isVideo = targetIsVideo, autoPlay = true, forceTab = if (targetIsVideo) "video" else "music")
            }
        }

        @JavascriptInterface
        fun linkUsbFolder() {
            mainHandler.post { usbFolderPicker.launch(null) }
        }

        @JavascriptInterface
        fun rescanUsb(autoLoad: Boolean) {
            mainHandler.post { checkUsbAndUpdateBadge(autoLoadIfAttached = autoLoad) }
        }

        @JavascriptInterface
        fun openHardwareFmRadio() {
            mainHandler.post { openBuiltInHardwareFm() }
        }

        @JavascriptInterface
        fun launchYoutube() {
            mainHandler.post { openYoutubeApp() }
        }

        @JavascriptInterface
        fun pickAppForRole(prefKey: String, title: String) {
            mainHandler.post { showAppPickerForRole(prefKey, title) }
        }
    }
}
