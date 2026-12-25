package com.cardash.launcher

import android.Manifest
import android.app.ActivityOptions
import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.LinearLayoutManager
import com.cardash.launcher.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar

class MainActivity : AppCompatActivity() {

    companion object {
        private const val MAPS_PKG = "com.google.android.apps.maps"
        private const val THEME_NIGHT = 0
        private const val THEME_DAY = 1
        private const val THEME_AUTO = 2

        private const val MEDIA_MODE_RADIO = 0
        private const val MEDIA_MODE_MUSIC = 1
        private const val MEDIA_MODE_VIDEO = 2
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var speedometerManager: SpeedometerManager
    private lateinit var appAdapter: AppSidebarAdapter
    private var exoPlayer: ExoPlayer? = null

    private var installedApps = listOf<AppItem>()
    private var radioStations: List<RadioStation> = RadioRepository.defaultEgyptStations
    private var currentStationIndex = 0

    private var currentPlaylist = listOf<LocalMediaItem>()
    private var currentTrackIndex = 0
    private var activeMediaMode = MEDIA_MODE_RADIO
    private var usbOnlyFilter = false
    private var isUsbConnected = false

    private var isCurrentlyDayTheme = false
    private var lastWeatherResult: WeatherResult? = null
    private var hasAutoTriggeredSplit = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("car_dash_prefs", MODE_PRIVATE) }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        ) {
            speedometerManager.start()
        }
        checkUsbAndUpdateBadge(autoLoadIfAttached = false)
    }

    private val usbFolderPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            try {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
                contentResolver.takePersistableUriPermission(treeUri, flags)
            } catch (_: Exception) {
            }
            prefs.edit().putString("usb_tree_uri", treeUri.toString()).apply()
            Toast.makeText(this, "USB folder linked successfully", Toast.LENGTH_SHORT).show()
            checkUsbAndUpdateBadge(autoLoadIfAttached = true)
        }
    }

    private val mediaMountReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_MEDIA_MOUNTED,
                Intent.ACTION_MEDIA_SCANNER_FINISHED -> {
                    Toast.makeText(this@MainActivity, "USB Drive detected — scanning media...", Toast.LENGTH_SHORT).show()
                    scheduleUsbRescan(autoLoad = true)
                }
                Intent.ACTION_MEDIA_UNMOUNTED,
                Intent.ACTION_MEDIA_EJECT,
                Intent.ACTION_MEDIA_REMOVED -> {
                    usbOnlyFilter = false
                    checkUsbAndUpdateBadge(autoLoadIfAttached = false)
                    Toast.makeText(this@MainActivity, "USB Drive disconnected", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private val usbHardwareReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    Toast.makeText(this@MainActivity, "USB device connected...", Toast.LENGTH_SHORT).show()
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableImmersiveFullscreen()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Keep dashboard open while driving
            }
        })

        currentStationIndex = prefs.getInt("last_radio_index", 0)
            .coerceIn(0, radioStations.lastIndex)

        setupClockFromSettings()
        restoreCachedWeather()
        setupSidebar()
        setupMapsButtons()
        setupMediaCenter()
        setupSpeedAndWeather()
        registerUsbReceivers()
        requestNeededPermissions()
        updateLayoutForSplitScreen(isInMultiWindowMode)

        // Apply Day/Night theme
        applySelectedThemeMode(syncSystem = true)

        // Refresh live Egyptian FM streams in background (free Radio-Browser directory)
        refreshLiveRadioDirectory()

        binding.btnSettings.setOnClickListener { showSettingsDialog() }
        binding.btnDayNight.setOnClickListener { toggleDayNightQuick() }
        binding.btnDayNight.setOnLongClickListener {
            prefs.edit().putInt("theme_mode", THEME_AUTO).apply()
            applySelectedThemeMode(syncSystem = true)
            Toast.makeText(this, "Auto Day/Night theme enabled", Toast.LENGTH_SHORT).show()
            true
        }
        binding.btnQuickMaps.setOnClickListener { triggerSplitScreenWithGoogleMaps() }
        binding.clockCard.setOnClickListener { toggleClockStyle() }
        binding.weatherCard.setOnClickListener { showInteractiveWeatherDialog() }

        // Auto-start Native Split-Screen with Google Maps if Accessibility Service is enabled
        if (prefs.getBoolean("auto_split_on_start", true) && !isInMultiWindowMode && !hasAutoTriggeredSplit) {
            if (CarSplitAccessibilityService.isEnabled()) {
                hasAutoTriggeredSplit = true
                mainHandler.postDelayed({
                    if (!isFinishing && !isDestroyed && !isInMultiWindowMode) {
                        CarSplitAccessibilityService.startSplitWithGoogleMaps { }
                    }
                }, 600L)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateLayoutForSplitScreen(isInMultiWindowMode)
        updateSplitHintStatus()
        checkUsbAndUpdateBadge(autoLoadIfAttached = false)
        if (prefs.getInt("theme_mode", THEME_NIGHT) == THEME_AUTO) {
            applySelectedThemeMode(syncSystem = false)
        }
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        updateLayoutForSplitScreen(isInMultiWindowMode)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        enableImmersiveFullscreen()
    }

    private fun updateLayoutForSplitScreen(inSplitScreen: Boolean) {
        // When docked beside Google Maps in Native Split-Screen, hide the launch card so
        // Dashboard + Unified Media + Sidebar fill 100% of the right pane cleanly.
        binding.mapsZoneContainer.visibility = if (inSplitScreen) View.GONE else View.VISIBLE
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enableImmersiveFullscreen()
    }

    private fun enableImmersiveFullscreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            )
        }
    }

    // === Styled Dialog Builder (Matches Day & Night Theme — Never Brown/Broken) ===
    private fun themedDialog(): AlertDialog.Builder {
        val styleRes = if (isCurrentlyDayTheme) R.style.Theme_CarDash_Dialog_Day else R.style.Theme_CarDash_Dialog_Dark
        return AlertDialog.Builder(this, styleRes)
    }

    // === 1. Native Split-Screen Launcher with Google Maps ===
    private fun setupMapsButtons() {
        binding.btnLaunchMapsSplit.setOnClickListener { triggerSplitScreenWithGoogleMaps() }
        binding.btnLaunchMapsFull.setOnClickListener { launchAppInCurrentPane(MAPS_PKG) }
        updateSplitHintStatus()
    }

    private fun updateSplitHintStatus() {
        if (CarSplitAccessibilityService.isEnabled()) {
            binding.tvSplitHint.text = "1-Tap Auto Split-Screen is Ready ✓\nTap below to lock Google Maps on the left with zero title bars."
        } else {
            binding.tvSplitHint.text = "Native Split-Screen keeps Google Maps permanently visible on the left.\nTap below to enable 1-Tap Split-Screen or start manually."
        }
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
            CarSplitAccessibilityService.startSplitWithGoogleMaps { success ->
                if (!success) {
                    Toast.makeText(this, "Could not auto-split. Use Recents -> Split Screen.", Toast.LENGTH_LONG).show()
                }
            }
        } else {
            themedDialog()
                .setTitle("Start Native Split-Screen")
                .setMessage(
                    "Native Split-Screen locks Google Maps on the left permanently (zero grey bars, never disappears).\n\n" +
                        "Option 1 (Recommended): Enable 'CarDash Auto Split-Screen' in Accessibility once for 1-Tap & automatic startup.\n\n" +
                        "Option 2 (Manual): Open Google Maps → tap Recents (Square) → tap Maps icon → Split screen → select CarDash Pro."
                )
                .setPositiveButton("Enable 1-Tap Auto Split") { _, _ ->
                    try {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    } catch (_: Exception) {
                        startActivity(Intent(Settings.ACTION_SETTINGS))
                    }
                }
                .setNeutralButton("Open Google Maps") { _, _ ->
                    launchAppInCurrentPane(MAPS_PKG)
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    // === 2. Eye-Friendly Matte Day Mode & Obsidian Night Mode ===
    private fun toggleDayNightQuick() {
        val nextMode = if (isCurrentlyDayTheme) THEME_NIGHT else THEME_DAY
        prefs.edit().putInt("theme_mode", nextMode).apply()
        applySelectedThemeMode(syncSystem = true)
        val label = if (nextMode == THEME_DAY) "Day Mode" else "Night Mode"
        Toast.makeText(this, "Switched to $label", Toast.LENGTH_SHORT).show()
    }

    private fun shouldUseDayTheme(mode: Int): Boolean {
        return when (mode) {
            THEME_DAY -> true
            THEME_NIGHT -> false
            else -> {
                val w = lastWeatherResult
                if (w != null) {
                    w.isDay
                } else {
                    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                    hour in 6..17
                }
            }
        }
    }

    private fun applySelectedThemeMode(syncSystem: Boolean) {
        val mode = prefs.getInt("theme_mode", THEME_NIGHT)
        val dayMode = shouldUseDayTheme(mode)
        isCurrentlyDayTheme = dayMode

        val bgResColor = if (dayMode) R.color.bg_day_light else R.color.bg_deep_dark
        val cardBgRes = if (dayMode) R.drawable.bg_card_light else R.drawable.bg_card_dark
        val tabBgRes = if (dayMode) R.drawable.bg_tab_selector_light else R.drawable.bg_tab_selector
        val usbBgRes = if (dayMode) R.drawable.bg_usb_badge_light else R.drawable.bg_usb_badge
        val primaryText = ContextCompat.getColor(this, if (dayMode) R.color.text_primary_day else R.color.text_primary)
        val secondaryText = ContextCompat.getColor(this, if (dayMode) R.color.text_secondary_day else R.color.text_secondary)
        val accentMain = ContextCompat.getColor(this, if (dayMode) R.color.accent_day_blue else R.color.accent_cyan)
        val accentGreen = ContextCompat.getColor(this, if (dayMode) R.color.accent_day_green else R.color.accent_green)
        val accentAmber = ContextCompat.getColor(this, if (dayMode) R.color.accent_day_amber else R.color.accent_amber)
        val strokeColor = ContextCompat.getColor(this, if (dayMode) R.color.card_stroke_day else R.color.card_stroke)

        val rootColor = ContextCompat.getColor(this, bgResColor)
        binding.rootContainer.setBackgroundColor(rootColor)
        window.statusBarColor = rootColor
        window.navigationBarColor = rootColor

        // Cards
        binding.mapsZoneContainer.setBackgroundResource(cardBgRes)
        binding.speedCard.setBackgroundResource(cardBgRes)
        binding.clockCard.setBackgroundResource(cardBgRes)
        binding.weatherCard.setBackgroundResource(cardBgRes)
        binding.mediaCardContainer.setBackgroundResource(cardBgRes)
        binding.sidebarContainer.setBackgroundResource(cardBgRes)
        binding.sidebarDivider.setBackgroundColor(strokeColor)

        // Maps launch card
        ImageViewCompat.setImageTintList(binding.ivMapsIcon, ColorStateList.valueOf(accentMain))
        binding.tvMapsTitle.setTextColor(primaryText)
        binding.tvSplitHint.setBackgroundResource(tabBgRes)
        binding.tvSplitHint.setTextColor(secondaryText)
        binding.btnLaunchMapsSplit.setBackgroundResource(if (dayMode) R.drawable.bg_button_primary_light else R.drawable.bg_button_primary)
        binding.btnLaunchMapsSplit.setTextColor(if (dayMode) Color.WHITE else Color.parseColor("#090D16"))
        binding.btnLaunchMapsFull.setBackgroundResource(if (dayMode) R.drawable.bg_tab_selector_light else R.drawable.bg_button_secondary)
        binding.btnLaunchMapsFull.setTextColor(primaryText)

        // Sidebar buttons
        binding.btnSettings.setBackgroundResource(tabBgRes)
        ImageViewCompat.setImageTintList(binding.btnSettings, ColorStateList.valueOf(accentMain))

        binding.btnDayNight.setBackgroundResource(tabBgRes)
        binding.btnDayNight.text = when (mode) {
            THEME_AUTO -> "Auto"
            THEME_DAY -> "Day"
            else -> "Night"
        }
        binding.btnDayNight.setTextColor(accentAmber)

        binding.btnQuickMaps.setBackgroundResource(tabBgRes)
        ImageViewCompat.setImageTintList(binding.btnQuickMaps, ColorStateList.valueOf(accentGreen))

        // Clock, Speedometer, Weather, Sidebar Apps
        binding.digitalClock.setTextColor(primaryText)
        if (dayMode) {
            binding.digitalClock.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
        } else {
            binding.digitalClock.setShadowLayer(8f, 0f, 0f, Color.parseColor("#6600E5FF"))
        }
        binding.digitalAmPm.setTextColor(accentMain)
        binding.tvClockDot.setTextColor(secondaryText)
        binding.digitalDate.setTextColor(secondaryText)

        binding.speedGaugeView.setDayTheme(dayMode)
        binding.analogClock.setDayTheme(dayMode)
        binding.weatherVisualView.setDayTheme(dayMode)
        binding.radioDialView.setDayTheme(dayMode)
        appAdapter.setDayTheme(dayMode)

        // Unified Media Center Tabs (100% consistent in Day and Night!)
        listOf(binding.btnTabRadio, binding.btnTabMusic, binding.btnTabVideo, binding.btnTabYoutube).forEach { btn ->
            btn.setBackgroundResource(tabBgRes)
            btn.setTextColor(primaryText)
        }
        binding.btnUsbFilter.setBackgroundResource(usbBgRes)
        updateUsbButtonVisual()

        // Inner Media Surface (Matte Alabaster in Day Mode — Zero Black Box!)
        val innerSurfaceColor = Color.parseColor(if (dayMode) "#DCE5F0" else "#0B111E")
        binding.mediaDisplayCard.setCardBackgroundColor(innerSurfaceColor)
        binding.mediaDisplayCard.strokeColor = strokeColor

        // Native Radio Tuner Colors
        binding.tvRadioBadge.setTextColor(accentMain)
        binding.tvRadioFreq.setTextColor(primaryText)
        binding.tvRadioStationName.setTextColor(secondaryText)
        binding.btnHwFmRadio.setBackgroundResource(tabBgRes)
        binding.btnHwFmRadio.setTextColor(secondaryText)

        // Native Music Display Colors
        binding.tvMusicSourceBadge.setTextColor(accentMain)
        binding.tvMusicTitleBig.setTextColor(primaryText)
        binding.tvMusicCounter.setTextColor(secondaryText)

        // Video overlay bar
        binding.tvNowPlaying.setBackgroundColor(Color.parseColor(if (dayMode) "#DDE7EEF5" else "#B8090D16"))
        binding.tvNowPlaying.setTextColor(primaryText)

        // Control buttons
        listOf(binding.btnPlaylist, binding.btnMediaPrev, binding.btnMediaPlayPause, binding.btnMediaNext).forEach { btn ->
            btn.setBackgroundResource(tabBgRes)
        }
        ImageViewCompat.setImageTintList(binding.btnPlaylist, ColorStateList.valueOf(secondaryText))
        ImageViewCompat.setImageTintList(binding.btnMediaPrev, ColorStateList.valueOf(primaryText))
        ImageViewCompat.setImageTintList(binding.btnMediaPlayPause, ColorStateList.valueOf(accentMain))
        ImageViewCompat.setImageTintList(binding.btnMediaNext, ColorStateList.valueOf(primaryText))

        if (prefs.getBoolean("auto_brightness_theme", false)) {
            val lp = window.attributes
            lp.screenBrightness = if (dayMode) 0.85f else 0.25f
            window.attributes = lp
        }

        if (syncSystem) {
            syncSystemNightModeForGoogleMaps(isNight = !dayMode)
        }
    }

    private fun syncSystemNightModeForGoogleMaps(isNight: Boolean) {
        val targetUiMode = if (isNight) UiModeManager.MODE_NIGHT_YES else UiModeManager.MODE_NIGHT_NO
        val uiModeManager = getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        try {
            uiModeManager?.enableCarMode(0)
            uiModeManager?.nightMode = targetUiMode
        } catch (_: Exception) {
        }
        try {
            Settings.Secure.putInt(contentResolver, "ui_night_mode", if (isNight) 2 else 1)
        } catch (_: Exception) {
        }
    }

    // === 3. Unified Media Center (Integrated Radio + Music + Video + YouTube + USB) ===
    private fun setupMediaCenter() {
        exoPlayer = ExoPlayer.Builder(this).build().also { player ->
            binding.mediaPlayerView.player = player
            player.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    val icon = if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
                    binding.btnMediaPlayPause.setImageResource(icon)
                    binding.radioDialView.setPlaying(isPlaying && activeMediaMode == MEDIA_MODE_RADIO)
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED &&
                        (activeMediaMode == MEDIA_MODE_MUSIC || activeMediaMode == MEDIA_MODE_VIDEO) &&
                        currentPlaylist.isNotEmpty()
                    ) {
                        currentTrackIndex = (currentTrackIndex + 1) % currentPlaylist.size
                        playCurrentLocalTrack()
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (activeMediaMode == MEDIA_MODE_RADIO) {
                        binding.tvRadioBadge.text = "STREAM OFFLINE"
                        Toast.makeText(
                            this@MainActivity,
                            "Stream unavailable — try Next station or Offline FM",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            })
        }

        // Start cleanly in Native Radio tab
        switchMediaSurface(MEDIA_MODE_RADIO)
        displayCurrentRadioStation(autoPlay = false)

        binding.btnTabRadio.setOnClickListener {
            switchMediaSurface(MEDIA_MODE_RADIO)
            displayCurrentRadioStation(autoPlay = true)
        }

        binding.btnTabMusic.setOnClickListener {
            switchMediaSurface(MEDIA_MODE_MUSIC)
            loadAndPlayLocalMedia(isVideo = false)
        }

        binding.btnTabVideo.setOnClickListener {
            switchMediaSurface(MEDIA_MODE_VIDEO)
            loadAndPlayLocalMedia(isVideo = true)
        }

        binding.btnTabYoutube.setOnClickListener {
            exoPlayer?.pause()
            openYoutubeInRightPane()
        }

        // Discreet Offline Hardware FM button (for when there is zero internet)
        binding.btnHwFmRadio.setOnClickListener {
            exoPlayer?.pause()
            openBuiltInHardwareFm()
        }

        binding.btnUsbFilter.setOnClickListener {
            if (isUsbConnected) {
                usbOnlyFilter = !usbOnlyFilter
                updateUsbButtonVisual()
                val msg = if (usbOnlyFilter) "Showing USB files only" else "Showing Internal + USB files"
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                if (activeMediaMode == MEDIA_MODE_RADIO) {
                    switchMediaSurface(MEDIA_MODE_MUSIC)
                    loadAndPlayLocalMedia(isVideo = false)
                } else {
                    loadAndPlayLocalMedia(isVideo = (activeMediaMode == MEDIA_MODE_VIDEO))
                }
            } else {
                themedDialog()
                    .setTitle("No USB Drive Detected")
                    .setMessage(
                        "Connect a USB drive via OTG to automatically load your Music & Video files.\n\n" +
                            "If your USB drive is connected but restricted by Android, tap 'Select USB Folder' to grant direct access."
                    )
                    .setPositiveButton("Select USB Folder") { _, _ -> usbFolderPicker.launch(null) }
                    .setNegativeButton("Rescan") { _, _ -> checkUsbAndUpdateBadge(autoLoadIfAttached = true) }
                    .show()
            }
        }

        binding.btnMediaPlayPause.setOnClickListener {
            when (activeMediaMode) {
                MEDIA_MODE_RADIO -> {
                    val p = exoPlayer ?: return@setOnClickListener
                    if (p.isPlaying) {
                        p.pause()
                    } else if (p.currentMediaItem != null) {
                        p.play()
                    } else {
                        displayCurrentRadioStation(autoPlay = true)
                    }
                }
                else -> {
                    val p = exoPlayer ?: return@setOnClickListener
                    if (currentPlaylist.isEmpty()) {
                        loadAndPlayLocalMedia(isVideo = (activeMediaMode == MEDIA_MODE_VIDEO))
                    } else if (p.isPlaying) {
                        p.pause()
                    } else {
                        p.play()
                    }
                }
            }
        }

        binding.btnMediaNext.setOnClickListener {
            when (activeMediaMode) {
                MEDIA_MODE_RADIO -> {
                    if (radioStations.isNotEmpty()) {
                        currentStationIndex = (currentStationIndex + 1) % radioStations.size
                        displayCurrentRadioStation(autoPlay = true)
                    }
                }
                else -> {
                    if (currentPlaylist.isNotEmpty()) {
                        currentTrackIndex = (currentTrackIndex + 1) % currentPlaylist.size
                        playCurrentLocalTrack()
                    }
                }
            }
        }

        binding.btnMediaPrev.setOnClickListener {
            when (activeMediaMode) {
                MEDIA_MODE_RADIO -> {
                    if (radioStations.isNotEmpty()) {
                        currentStationIndex = if (currentStationIndex > 0) currentStationIndex - 1 else radioStations.lastIndex
                        displayCurrentRadioStation(autoPlay = true)
                    }
                }
                else -> {
                    if (currentPlaylist.isNotEmpty()) {
                        currentTrackIndex = if (currentTrackIndex > 0) currentTrackIndex - 1 else currentPlaylist.lastIndex
                        playCurrentLocalTrack()
                    }
                }
            }
        }

        binding.btnPlaylist.setOnClickListener {
            if (activeMediaMode == MEDIA_MODE_RADIO) {
                showRadioStationsDialog()
            } else {
                showPlaylistDialog()
            }
        }
    }

    private fun switchMediaSurface(mode: Int) {
        activeMediaMode = mode
        binding.btnTabRadio.isSelected = (mode == MEDIA_MODE_RADIO)
        binding.btnTabMusic.isSelected = (mode == MEDIA_MODE_MUSIC)
        binding.btnTabVideo.isSelected = (mode == MEDIA_MODE_VIDEO)
        binding.btnTabYoutube.isSelected = false

        binding.radioTunerContainer.visibility = if (mode == MEDIA_MODE_RADIO) View.VISIBLE else View.GONE
        binding.musicDisplayContainer.visibility = if (mode == MEDIA_MODE_MUSIC) View.VISIBLE else View.GONE
        binding.mediaPlayerView.visibility = if (mode == MEDIA_MODE_VIDEO) View.VISIBLE else View.GONE
        binding.tvNowPlaying.visibility = if (mode == MEDIA_MODE_VIDEO) View.VISIBLE else View.GONE
    }

    private fun refreshLiveRadioDirectory() {
        lifecycleScope.launch {
            val liveList = RadioRepository.fetchLiveEgyptStations()
            if (liveList.isNotEmpty()) {
                radioStations = liveList
                currentStationIndex = currentStationIndex.coerceIn(0, radioStations.lastIndex)
                if (activeMediaMode == MEDIA_MODE_RADIO && exoPlayer?.isPlaying != true) {
                    displayCurrentRadioStation(autoPlay = false)
                }
            }
        }
    }

    private fun displayCurrentRadioStation(autoPlay: Boolean) {
        val station = radioStations.getOrNull(currentStationIndex) ?: return
        prefs.edit().putInt("last_radio_index", currentStationIndex).apply()

        binding.tvRadioBadge.text = if (autoPlay) "LIVE FM • TUNING" else "LIVE FM • READY"
        binding.tvRadioFreq.text = String.format("%.1f FM", station.frequencyMhz)
        binding.tvRadioStationName.text = station.name
        binding.radioDialView.setFrequency(station.frequencyMhz)

        if (autoPlay) {
            exoPlayer?.apply {
                stop()
                setMediaItem(MediaItem.fromUri(station.streamUrl))
                prepare()
                play()
            }
            binding.tvRadioBadge.text = "LIVE FM • ${station.subtitle}"
        }
    }

    private fun showRadioStationsDialog() {
        val items = radioStations.map {
            String.format("%.1f FM  •  %s", it.frequencyMhz, it.name)
        }.toTypedArray()

        themedDialog()
            .setTitle("FM Radio Stations")
            .setSingleChoiceItems(items, currentStationIndex) { dialog, index ->
                currentStationIndex = index
                switchMediaSurface(MEDIA_MODE_RADIO)
                displayCurrentRadioStation(autoPlay = true)
                dialog.dismiss()
            }
            .setNeutralButton("Offline HW FM") { _, _ ->
                exoPlayer?.pause()
                openBuiltInHardwareFm()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun openBuiltInHardwareFm() {
        val savedRadioPkg = prefs.getString("fm_radio_package", null)
        val radioPkg = savedRadioPkg ?: installedApps.firstOrNull {
            val pkg = it.packageName.lowercase()
            val lbl = it.label.lowercase()
            pkg.contains("fmradio") || pkg.endsWith(".fm") || pkg.contains(".fm.") ||
                lbl.contains("fm") || lbl.contains("radio")
        }?.packageName

        if (radioPkg != null) {
            launchAppInCurrentPane(radioPkg)
        } else {
            Toast.makeText(this, "Select your tablet's Hardware FM app", Toast.LENGTH_SHORT).show()
            showAppPickerDialog("Select Hardware FM Radio App", "fm_radio_package")
        }
    }

    private fun openYoutubeInRightPane() {
        val savedYtPkg = prefs.getString("youtube_package", null) ?: "com.google.android.youtube"
        val intent = packageManager.getLaunchIntentForPackage(savedYtPkg)
        if (intent != null) {
            launchAppInCurrentPane(savedYtPkg)
        } else {
            Toast.makeText(this, "Select your YouTube app", Toast.LENGTH_SHORT).show()
            showAppPickerDialog("Select YouTube App", "youtube_package")
        }
    }

    private fun hasStoragePermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun loadAndPlayLocalMedia(isVideo: Boolean) {
        if (!hasStoragePermission()) {
            requestNeededPermissions()
            Toast.makeText(this, "Grant storage permission, then tap again", Toast.LENGTH_SHORT).show()
            return
        }

        val savedTree = prefs.getString("usb_tree_uri", null)
        if (isVideo) {
            binding.tvNowPlaying.text = "Scanning Internal & USB Video..."
        } else {
            binding.tvMusicTitleBig.text = "Scanning Internal & USB Audio..."
            binding.tvMusicCounter.text = "Please wait"
        }

        lifecycleScope.launch(Dispatchers.IO) {
            val items = if (isVideo) {
                LocalMediaHelper.loadLocalVideo(this@MainActivity, usbOnly = usbOnlyFilter, savedUsbTreeUri = savedTree)
            } else {
                LocalMediaHelper.loadLocalAudio(this@MainActivity, usbOnly = usbOnlyFilter, savedUsbTreeUri = savedTree)
            }
            val usbFound = LocalMediaHelper.isUsbStorageConnected(this@MainActivity, savedTree) || items.any { it.isFromUsb }

            withContext(Dispatchers.Main) {
                isUsbConnected = usbFound
                updateUsbButtonVisual()

                if (items.isEmpty()) {
                    currentPlaylist = emptyList()
                    val emptyMsg = when {
                        usbOnlyFilter && isVideo -> "No video files found on USB drive"
                        usbOnlyFilter && !isVideo -> "No music files found on USB drive"
                        isVideo -> "No video files in Internal or USB storage"
                        else -> "No music files in Internal or USB storage"
                    }
                    if (isVideo) {
                        binding.tvNowPlaying.text = emptyMsg
                    } else {
                        binding.tvMusicTitleBig.text = emptyMsg
                        binding.tvMusicCounter.text = "Connect USB or add MP3 files"
                    }
                } else {
                    currentPlaylist = items
                    currentTrackIndex = 0
                    playCurrentLocalTrack()
                }
            }
        }
    }

    private fun playCurrentLocalTrack() {
        val item = currentPlaylist.getOrNull(currentTrackIndex) ?: return
        val sourceTag = if (item.isFromUsb) "USB" else "LOCAL"

        if (activeMediaMode == MEDIA_MODE_VIDEO) {
            binding.tvNowPlaying.text = "${currentTrackIndex + 1}/${currentPlaylist.size}  •  [$sourceTag] ${item.title}"
        } else {
            binding.tvMusicSourceBadge.text = "$sourceTag AUDIO  •  ${currentTrackIndex + 1} / ${currentPlaylist.size}"
            binding.tvMusicTitleBig.text = item.title
            binding.tvMusicCounter.text = if (item.isFromUsb) "Playing from USB Drive" else "Playing from Internal Storage"
        }

        exoPlayer?.apply {
            stop()
            setMediaItem(MediaItem.fromUri(item.uri))
            prepare()
            play()
        }
    }

    private fun showPlaylistDialog() {
        if (currentPlaylist.isEmpty()) {
            Toast.makeText(this, "No tracks loaded yet", Toast.LENGTH_SHORT).show()
            return
        }
        val titles = currentPlaylist.map { item ->
            val prefix = if (item.isFromUsb) "USB  |  " else "Local  |  "
            prefix + item.title
        }.toTypedArray()

        themedDialog()
            .setTitle("Playlist (USB & Internal)")
            .setSingleChoiceItems(titles, currentTrackIndex) { dialog, index ->
                currentTrackIndex = index
                playCurrentLocalTrack()
                dialog.dismiss()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    // === 4. USB Automatic Detection ===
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
                updateUsbButtonVisual()
                if (connected && autoLoadIfAttached) {
                    autoHandleUsbAttached()
                }
            }
        }
    }

    private fun updateUsbButtonVisual() {
        binding.btnUsbFilter.isSelected = isUsbConnected
        val greenRes = if (isCurrentlyDayTheme) R.color.accent_day_green else R.color.accent_green
        val secRes = if (isCurrentlyDayTheme) R.color.text_secondary_day else R.color.text_secondary
        if (isUsbConnected) {
            binding.btnUsbFilter.text = if (usbOnlyFilter) "USB Only" else "USB ●"
            binding.btnUsbFilter.setTextColor(ContextCompat.getColor(this, greenRes))
        } else {
            usbOnlyFilter = false
            binding.btnUsbFilter.text = "USB ○"
            binding.btnUsbFilter.setTextColor(ContextCompat.getColor(this, secRes))
        }
    }

    private fun autoHandleUsbAttached() {
        val autoPlayUsb = prefs.getBoolean("auto_play_usb", true)
        val savedTree = prefs.getString("usb_tree_uri", null)
        lifecycleScope.launch(Dispatchers.IO) {
            val usbAudio = LocalMediaHelper.loadLocalAudio(this@MainActivity, usbOnly = true, savedUsbTreeUri = savedTree)
            val usbVideo = LocalMediaHelper.loadLocalVideo(this@MainActivity, usbOnly = true, savedUsbTreeUri = savedTree)

            withContext(Dispatchers.Main) {
                val chosenItems = when {
                    activeMediaMode == MEDIA_MODE_VIDEO && usbVideo.isNotEmpty() -> usbVideo
                    usbAudio.isNotEmpty() -> {
                        switchMediaSurface(MEDIA_MODE_MUSIC)
                        usbAudio
                    }
                    usbVideo.isNotEmpty() -> {
                        switchMediaSurface(MEDIA_MODE_VIDEO)
                        usbVideo
                    }
                    else -> emptyList()
                }

                if (chosenItems.isNotEmpty()) {
                    currentPlaylist = chosenItems
                    currentTrackIndex = 0
                    if (autoPlayUsb && exoPlayer?.isPlaying != true) {
                        playCurrentLocalTrack()
                    } else if (activeMediaMode == MEDIA_MODE_MUSIC) {
                        binding.tvMusicTitleBig.text = "USB Ready (${chosenItems.size} files)"
                        binding.tvMusicCounter.text = "Tap Play to start"
                    }
                }
            }
        }
    }

    // === 5. App Sidebar (Opens apps cleanly inside the RIGHT pane without ever hiding Google Maps on the left!) ===
    private fun setupSidebar() {
        appAdapter = AppSidebarAdapter(
            onAppClick = { app ->
                if (app.packageName == MAPS_PKG) {
                    triggerSplitScreenWithGoogleMaps()
                } else {
                    launchAppInCurrentPane(app.packageName)
                }
            },
            onAppLongClick = { app ->
                launchAppInCurrentPane(app.packageName)
            }
        )
        binding.rvSidebarApps.layoutManager = LinearLayoutManager(this)
        binding.rvSidebarApps.setHasFixedSize(true)
        binding.rvSidebarApps.adapter = appAdapter

        loadInstalledApps()
    }

    private fun launchAppInCurrentPane(pkgName: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkgName)
        if (intent == null) {
            Toast.makeText(this, "App not installed on this tablet", Toast.LENGTH_SHORT).show()
            return
        }
        // In Native Split-Screen, launching without FLAG_ACTIVITY_LAUNCH_ADJACENT opens the app
        // strictly inside the RIGHT pane, keeping Google Maps 100% visible on the LEFT!
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        if (!isInMultiWindowMode) {
            val options = ActivityOptions.makeBasic()
            try {
                val method = ActivityOptions::class.java.getMethod(
                    "setLaunchWindowingMode",
                    Int::class.javaPrimitiveType
                )
                method.invoke(options, 1) // Clean fullscreen (never old Freeform grey window)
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

    private fun loadInstalledApps() {
        lifecycleScope.launch(Dispatchers.IO) {
            val intent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val pm = packageManager
            val resolved = pm.queryIntentActivities(intent, 0)
            val list = resolved
                .filter { it.activityInfo.packageName != packageName }
                .map {
                    AppItem(
                        label = it.loadLabel(pm).toString(),
                        packageName = it.activityInfo.packageName,
                        icon = it.loadIcon(pm)
                    )
                }
                .distinctBy { it.packageName }
                .sortedBy { it.label.lowercase() }

            installedApps = list
            withContext(Dispatchers.Main) {
                appAdapter.submitList(list)
            }
        }
    }

    // === 6. Speedometer & Natural Weather ===
    private fun setupSpeedAndWeather() {
        speedometerManager = SpeedometerManager(
            context = this,
            onSpeedUpdate = { speed ->
                binding.speedGaugeView.setSpeed(speed)
            },
            onGpsStateChanged = { active ->
                binding.tvGpsStatus.text = if (active) "GPS ●" else "GPS ○"
                val colorRes = if (active) {
                    if (isCurrentlyDayTheme) R.color.accent_day_green else R.color.accent_green
                } else {
                    if (isCurrentlyDayTheme) R.color.accent_day_amber else R.color.accent_amber
                }
                binding.tvGpsStatus.setTextColor(ContextCompat.getColor(this, colorRes))
            },
            onLocationReady = { lat, lon ->
                fetchAndDisplayWeather(lat, lon)
            }
        )
    }

    private fun restoreCachedWeather() {
        if (!prefs.contains("cached_temp_int")) return
        val cached = WeatherResult(
            tempC = prefs.getInt("cached_temp_int", 22),
            feelsLikeC = prefs.getInt("cached_feels_int", 22),
            humidity = prefs.getInt("cached_humidity_int", 50),
            windKmh = prefs.getInt("cached_wind_int", 8),
            weatherCode = prefs.getInt("cached_code_int", 0),
            isDay = prefs.getBoolean("cached_is_day", true),
            description = prefs.getString("cached_weather_desc", "Mild Weather") ?: "Mild Weather"
        )
        lastWeatherResult = cached
        binding.weatherVisualView.updateWeather(cached)
    }

    private fun showInteractiveWeatherDialog() {
        val w = lastWeatherResult
        val message = if (w != null) {
            "Condition: ${w.description}\n" +
                "Temperature: ${w.tempC}°C\n" +
                "Feels Like: ${w.feelsLikeC}°C\n" +
                "Humidity: ${w.humidity}%\n" +
                "Wind Speed: ${w.windKmh} km/h\n" +
                "Period: ${if (w.isDay) "Daytime" else "Nighttime"}"
        } else {
            "Waiting for GPS & internet to load live weather."
        }

        themedDialog()
            .setTitle("Live Weather")
            .setMessage(message)
            .setPositiveButton("Refresh Now") { _, _ -> forceWeatherRefresh() }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun forceWeatherRefresh() {
        val coords = speedometerManager.getLastCoordinates()
        if (coords != null) {
            binding.weatherVisualView.setStatusMessage("Updating...")
            fetchAndDisplayWeather(coords.first, coords.second)
        } else {
            Toast.makeText(this, "Waiting for GPS signal...", Toast.LENGTH_SHORT).show()
        }
    }

    private fun fetchAndDisplayWeather(lat: Double, lon: Double) {
        lifecycleScope.launch {
            val weather = WeatherManager.fetchTemperature(lat, lon)
            if (weather != null) {
                lastWeatherResult = weather
                binding.weatherVisualView.updateWeather(weather)
                prefs.edit()
                    .putInt("cached_temp_int", weather.tempC)
                    .putInt("cached_feels_int", weather.feelsLikeC)
                    .putInt("cached_humidity_int", weather.humidity)
                    .putInt("cached_wind_int", weather.windKmh)
                    .putInt("cached_code_int", weather.weatherCode)
                    .putBoolean("cached_is_day", weather.isDay)
                    .putString("cached_weather_desc", weather.description)
                    .apply()

                if (prefs.getInt("theme_mode", THEME_NIGHT) == THEME_AUTO) {
                    applySelectedThemeMode(syncSystem = true)
                }
            }
        }
    }

    // === 7. Clock ===
    private fun setupClockFromSettings() {
        val isAnalog = prefs.getBoolean("clock_analog", false)
        val is24Hour = prefs.getBoolean("clock_24h", false)
        binding.analogClock.visibility = if (isAnalog) View.VISIBLE else View.GONE
        binding.digitalClockContainer.visibility = if (isAnalog) View.GONE else View.VISIBLE

        if (is24Hour) {
            binding.digitalClock.format12Hour = "HH:mm"
            binding.digitalClock.format24Hour = "HH:mm"
            binding.digitalAmPm.visibility = View.GONE
            binding.tvClockDot.visibility = View.GONE
        } else {
            binding.digitalClock.format12Hour = "hh:mm"
            binding.digitalClock.format24Hour = "hh:mm"
            binding.digitalAmPm.format12Hour = "a"
            binding.digitalAmPm.format24Hour = "a"
            binding.digitalAmPm.visibility = View.VISIBLE
            binding.tvClockDot.visibility = View.VISIBLE
        }
    }

    private fun toggleClockStyle() {
        val isAnalog = prefs.getBoolean("clock_analog", false)
        prefs.edit().putBoolean("clock_analog", !isAnalog).apply()
        setupClockFromSettings()
    }

    // === 8. English Settings Menu ===
    private fun showSettingsDialog() {
        val themeMode = prefs.getInt("theme_mode", THEME_NIGHT)
        val themeLabel = when (themeMode) {
            THEME_DAY -> "Day (Matte Daylight)"
            THEME_AUTO -> "Auto (Time-Based)"
            else -> "Night (Dark)"
        }
        val autoSplit = prefs.getBoolean("auto_split_on_start", true)
        val autoBrightness = prefs.getBoolean("auto_brightness_theme", false)
        val isAnalog = prefs.getBoolean("clock_analog", false)
        val is24h = prefs.getBoolean("clock_24h", false)
        val autoPlayUsb = prefs.getBoolean("auto_play_usb", true)

        val options = arrayOf(
            "Theme Mode: $themeLabel",
            "Start Split-Screen with Google Maps",
            if (autoSplit) "Auto Split-Screen on Startup: ON" else "Auto Split-Screen on Startup: OFF",
            "1-Tap Split-Screen Accessibility Settings",
            "System Display Settings (Toggle Device Dark Theme for Maps)",
            if (autoBrightness) "Auto Screen Brightness with Theme: ON" else "Auto Screen Brightness with Theme: OFF",
            if (isAnalog) "Clock Style: Switch to Digital" else "Clock Style: Switch to Analog",
            if (is24h) "Time Format: Switch to 12-Hour (AM/PM)" else "Time Format: Switch to 24-Hour",
            if (autoPlayUsb) "USB Auto-Play on Connect: ON" else "USB Auto-Play on Connect: OFF",
            "Link USB Drive Folder Manually",
            "Refresh Live FM Radio Stations",
            "Select Offline Hardware FM App",
            "Select YouTube App",
            "Developer Options (Disable Freeform Windows)"
        )

        themedDialog()
            .setTitle("CarDash Pro v7 — Settings")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showThemeModeDialog()
                    1 -> triggerSplitScreenWithGoogleMaps()
                    2 -> {
                        prefs.edit().putBoolean("auto_split_on_start", !autoSplit).apply()
                        Toast.makeText(this, "Updated Auto Split-Screen setting", Toast.LENGTH_SHORT).show()
                    }
                    3 -> {
                        try {
                            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        } catch (_: Exception) {
                            startActivity(Intent(Settings.ACTION_SETTINGS))
                        }
                    }
                    4 -> startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS))
                    5 -> {
                        prefs.edit().putBoolean("auto_brightness_theme", !autoBrightness).apply()
                        applySelectedThemeMode(syncSystem = false)
                    }
                    6 -> toggleClockStyle()
                    7 -> {
                        prefs.edit().putBoolean("clock_24h", !is24h).apply()
                        setupClockFromSettings()
                    }
                    8 -> {
                        prefs.edit().putBoolean("auto_play_usb", !autoPlayUsb).apply()
                        Toast.makeText(this, "Updated USB Auto-Play setting", Toast.LENGTH_SHORT).show()
                    }
                    9 -> usbFolderPicker.launch(null)
                    10 -> {
                        Toast.makeText(this, "Refreshing Egypt FM stations...", Toast.LENGTH_SHORT).show()
                        refreshLiveRadioDirectory()
                    }
                    11 -> showAppPickerDialog("Select Offline Hardware FM App", "fm_radio_package")
                    12 -> showAppPickerDialog("Select YouTube App", "youtube_package")
                    13 -> {
                        try {
                            startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                        } catch (_: Exception) {
                            startActivity(Intent(Settings.ACTION_SETTINGS))
                        }
                    }
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showThemeModeDialog() {
        val items = arrayOf(
            "Night Mode (Deep Obsidian Dark)",
            "Day Mode (Eye-Friendly Matte Daylight)",
            "Auto (Daylight morning, Dark evening)"
        )
        val current = prefs.getInt("theme_mode", THEME_NIGHT)
        themedDialog()
            .setTitle("Select Theme Mode")
            .setSingleChoiceItems(items, current) { dialog, which ->
                prefs.edit().putInt("theme_mode", which).apply()
                applySelectedThemeMode(syncSystem = true)
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAppPickerDialog(title: String, prefKey: String) {
        if (installedApps.isEmpty()) return
        val names = installedApps.map { it.label }.toTypedArray()
        themedDialog()
            .setTitle(title)
            .setItems(names) { _, index ->
                val chosen = installedApps[index]
                prefs.edit().putString(prefKey, chosen.packageName).apply()
                Toast.makeText(this, "Saved: ${chosen.label}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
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
            speedometerManager.start()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacksAndMessages(null)
        try {
            unregisterReceiver(mediaMountReceiver)
            unregisterReceiver(usbHardwareReceiver)
        } catch (_: Exception) {
        }
        speedometerManager.stop()
        exoPlayer?.release()
        exoPlayer = null
    }
}
