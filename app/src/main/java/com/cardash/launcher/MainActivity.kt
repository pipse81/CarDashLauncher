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
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.widget.ImageViewCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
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
    private var triedBackupStream = false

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

        applyKeepScreenAwakeSetting()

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

        // Apply Day/Night theme + flush status/nav bar styling
        applySelectedThemeMode(syncSystem = true)

        // Refresh live verified Egyptian FM streams in background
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

        // Reliable Event-Driven Auto Split-Screen on Startup
        if (prefs.getBoolean("auto_split_on_start", true) && !isInMultiWindowMode && !hasAutoTriggeredSplit) {
            if (CarSplitAccessibilityService.isEnabled()) {
                hasAutoTriggeredSplit = true
                mainHandler.postDelayed({
                    if (!isFinishing && !isDestroyed && !isInMultiWindowMode) {
                        CarSplitAccessibilityService.startSplitWithGoogleMaps { }
                    }
                }, 500L)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        CarSplitAccessibilityService.onMainActivityVisibilityChanged(visible = true, inSplit = isInMultiWindowMode)
        applyKeepScreenAwakeSetting()
        updateLayoutForSplitScreen(isInMultiWindowMode)
        updateSplitHintStatus()
        checkUsbAndUpdateBadge(autoLoadIfAttached = false)
        if (prefs.getInt("theme_mode", THEME_NIGHT) == THEME_AUTO) {
            applySelectedThemeMode(syncSystem = false)
        }
    }

    override fun onPause() {
        super.onPause()
        // Notify Accessibility Service so the floating '⌂ Dash' button appears when Settings/Apps open
        CarSplitAccessibilityService.onMainActivityVisibilityChanged(visible = false, inSplit = isInMultiWindowMode)
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        CarSplitAccessibilityService.onMainActivityVisibilityChanged(visible = true, inSplit = isInMultiWindowMode)
        updateLayoutForSplitScreen(isInMultiWindowMode)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applySystemBarsAppearance(isCurrentlyDayTheme)
    }

    private fun updateLayoutForSplitScreen(inSplitScreen: Boolean) {
        binding.mapsZoneContainer.visibility = if (inSplitScreen) View.GONE else View.VISIBLE
        applySystemBarsAppearance(isCurrentlyDayTheme)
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

    /**
     * Keeps system bars aligned cleanly with Google Maps in Split-Screen (no uneven black gaps!)
     */
    private fun applySystemBarsAppearance(dayMode: Boolean) {
        val barColor = ContextCompat.getColor(this, if (dayMode) R.color.bg_day_light else R.color.bg_deep_dark)
        window.statusBarColor = barColor
        window.navigationBarColor = barColor
        val insetsController = WindowInsetsControllerCompat(window, window.decorView)
        insetsController.isAppearanceLightStatusBars = dayMode
        insetsController.isAppearanceLightNavigationBars = dayMode
    }

    // === High-Contrast Custom Dialogs (100% Crisp & Readable in BOTH Day Mode and Night Mode!) ===
    private fun showThemedListDialog(
        title: String,
        items: Array<String>,
        checkedIndex: Int = -1,
        neutralLabel: String? = null,
        onNeutral: (() -> Unit)? = null,
        onSelect: (Int) -> Unit
    ) {
        val d = resources.displayMetrics.density
        val bgHex = if (isCurrentlyDayTheme) "#E7EEF5" else "#141B2D"
        val strokeHex = if (isCurrentlyDayTheme) "#B3C2D4" else "#24304A"
        val titleHex = if (isCurrentlyDayTheme) "#0F172A" else "#FFFFFF"
        val itemHex = if (isCurrentlyDayTheme) "#132033" else "#F1F5F9"
        val accentHex = if (isCurrentlyDayTheme) "#0369A1" else "#00E5FF"
        val dividerHex = if (isCurrentlyDayTheme) "#CBD5E1" else "#24304A"

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 18f * d
                setColor(Color.parseColor(bgHex))
                setStroke((1.5f * d).toInt(), Color.parseColor(strokeHex))
            }
            background = bg
            setPadding((16 * d).toInt(), (14 * d).toInt(), (16 * d).toInt(), (12 * d).toInt())
        }

        val titleView = TextView(this).apply {
            text = title
            setTextColor(Color.parseColor(titleHex))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding((4 * d).toInt(), 0, (4 * d).toInt(), (10 * d).toInt())
        }
        container.addView(titleView)

        val dialog = AlertDialog.Builder(this).create()

        val listView = ListView(this).apply {
            divider = ColorDrawable(Color.parseColor(dividerHex))
            dividerHeight = (1 * d).toInt().coerceAtLeast(1)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = (convertView as? TextView) ?: TextView(this@MainActivity).apply {
                    minHeight = (48 * d).toInt()
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding((10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                }
                val isChecked = (position == checkedIndex)
                tv.text = if (isChecked) "●  ${items[position]}" else items[position]
                tv.setTextColor(Color.parseColor(if (isChecked) accentHex else itemHex))
                tv.typeface = if (isChecked) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                return tv
            }
        }
        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, position, _ ->
            dialog.dismiss()
            onSelect(position)
        }
        container.addView(listView)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, (10 * d).toInt(), 0, 0)
        }

        if (neutralLabel != null && onNeutral != null) {
            val neutralBtn = createDialogActionButton(neutralLabel, accentHex, d) {
                dialog.dismiss()
                onNeutral()
            }
            btnRow.addView(neutralBtn)
        }

        val closeBtn = createDialogActionButton("Close", accentHex, d) {
            dialog.dismiss()
        }
        btnRow.addView(closeBtn)
        container.addView(btnRow)

        dialog.setView(container)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.show()
    }

    private fun showThemedMessageDialog(
        title: String,
        message: String,
        positiveLabel: String? = null,
        onPositive: (() -> Unit)? = null,
        neutralLabel: String? = null,
        onNeutral: (() -> Unit)? = null,
        negativeLabel: String = "Close"
    ) {
        val d = resources.displayMetrics.density
        val bgHex = if (isCurrentlyDayTheme) "#E7EEF5" else "#141B2D"
        val strokeHex = if (isCurrentlyDayTheme) "#B3C2D4" else "#24304A"
        val titleHex = if (isCurrentlyDayTheme) "#0F172A" else "#FFFFFF"
        val bodyHex = if (isCurrentlyDayTheme) "#1E293B" else "#CBD5E1"
        val accentHex = if (isCurrentlyDayTheme) "#0369A1" else "#00E5FF"

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 18f * d
                setColor(Color.parseColor(bgHex))
                setStroke((1.5f * d).toInt(), Color.parseColor(strokeHex))
            }
            background = bg
            setPadding((18 * d).toInt(), (16 * d).toInt(), (18 * d).toInt(), (14 * d).toInt())
        }

        val titleView = TextView(this).apply {
            text = title
            setTextColor(Color.parseColor(titleHex))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, (10 * d).toInt())
        }
        val bodyView = TextView(this).apply {
            text = message
            setTextColor(Color.parseColor(bodyHex))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setLineSpacing(4f * d, 1f)
            setPadding(0, 0, 0, (14 * d).toInt())
        }
        container.addView(titleView)
        container.addView(bodyView)

        val dialog = AlertDialog.Builder(this).create()

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        if (neutralLabel != null && onNeutral != null) {
            btnRow.addView(createDialogActionButton(neutralLabel, bodyHex, d) {
                dialog.dismiss()
                onNeutral()
            })
        }
        btnRow.addView(createDialogActionButton(negativeLabel, bodyHex, d) {
            dialog.dismiss()
        })
        if (positiveLabel != null && onPositive != null) {
            btnRow.addView(createDialogActionButton(positiveLabel, accentHex, d) {
                dialog.dismiss()
                onPositive()
            })
        }
        container.addView(btnRow)

        dialog.setView(container)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.show()
    }

    private fun createDialogActionButton(label: String, colorHex: String, d: Float, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.parseColor(colorHex))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
            setOnClickListener { onClick() }
        }
    }

    // === 1. Native Split-Screen with Google Maps ===
    private fun setupMapsButtons() {
        binding.btnLaunchMapsSplit.setOnClickListener { triggerSplitScreenWithGoogleMaps() }
        binding.btnLaunchMapsFull.setOnClickListener { launchAppInCurrentPane(MAPS_PKG) }
        updateSplitHintStatus()
    }

    private fun updateSplitHintStatus() {
        if (CarSplitAccessibilityService.isEnabled()) {
            binding.tvSplitHint.text = "Auto Split-Screen + Keep Awake + Quick Return ('⌂ Dash') are Active ✓"
        } else {
            binding.tvSplitHint.text = "Enable 'CarDash Auto Split-Screen' in Accessibility once for automatic split-screen, always-on screen, and the Return-to-Dash button."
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
            Toast.makeText(this, "Launching Google Maps + CarDash Split-Screen...", Toast.LENGTH_SHORT).show()
            CarSplitAccessibilityService.startSplitWithGoogleMaps { success ->
                if (!success) {
                    Toast.makeText(this, "Could not auto-split. Use Recents -> Split Screen.", Toast.LENGTH_LONG).show()
                }
            }
        } else {
            showThemedMessageDialog(
                title = "Enable Auto Split-Screen & Quick Return",
                message = "Turn on 'CarDash Auto Split-Screen' in Android Accessibility once to get:\n\n" +
                    "1. Automatic Split-Screen with Google Maps on startup.\n" +
                    "2. Screen stays awake permanently while driving.\n" +
                    "3. Floating '⌂ Dash' button to return instantly from Settings or any app.",
                positiveLabel = "Open Accessibility",
                onPositive = {
                    try {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    } catch (_: Exception) {
                        startActivity(Intent(Settings.ACTION_SETTINGS))
                    }
                },
                neutralLabel = "Open Maps",
                onNeutral = { launchAppInCurrentPane(MAPS_PKG) },
                negativeLabel = "Cancel"
            )
        }
    }

    // === 2. Day / Night Theme ===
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
        CarSplitAccessibilityService.setDayTheme(dayMode)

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
        applySystemBarsAppearance(dayMode)

        binding.mapsZoneContainer.setBackgroundResource(cardBgRes)
        binding.speedCard.setBackgroundResource(cardBgRes)
        binding.clockCard.setBackgroundResource(cardBgRes)
        binding.weatherCard.setBackgroundResource(cardBgRes)
        binding.mediaCardContainer.setBackgroundResource(cardBgRes)
        binding.sidebarContainer.setBackgroundResource(cardBgRes)
        binding.sidebarDivider.setBackgroundColor(strokeColor)

        ImageViewCompat.setImageTintList(binding.ivMapsIcon, ColorStateList.valueOf(accentMain))
        binding.tvMapsTitle.setTextColor(primaryText)
        binding.tvSplitHint.setBackgroundResource(tabBgRes)
        binding.tvSplitHint.setTextColor(secondaryText)
        binding.btnLaunchMapsSplit.setBackgroundResource(if (dayMode) R.drawable.bg_button_primary_light else R.drawable.bg_button_primary)
        binding.btnLaunchMapsSplit.setTextColor(if (dayMode) Color.WHITE else Color.parseColor("#090D16"))
        binding.btnLaunchMapsFull.setBackgroundResource(if (dayMode) R.drawable.bg_tab_selector_light else R.drawable.bg_button_secondary)
        binding.btnLaunchMapsFull.setTextColor(primaryText)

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

        listOf(binding.btnTabRadio, binding.btnTabMusic, binding.btnTabVideo, binding.btnTabYoutube).forEach { btn ->
            btn.setBackgroundResource(tabBgRes)
            btn.setTextColor(primaryText)
        }
        binding.btnUsbFilter.setBackgroundResource(usbBgRes)
        updateUsbButtonVisual()

        val innerSurfaceColor = Color.parseColor(if (dayMode) "#DCE5F0" else "#0B111E")
        binding.mediaDisplayCard.setCardBackgroundColor(innerSurfaceColor)
        binding.mediaDisplayCard.strokeColor = strokeColor

        binding.tvRadioBadge.setTextColor(accentMain)
        binding.tvRadioFreq.setTextColor(primaryText)
        binding.tvRadioStationName.setTextColor(secondaryText)
        binding.btnHwFmRadio.setBackgroundResource(tabBgRes)
        binding.btnHwFmRadio.setTextColor(secondaryText)

        binding.tvMusicSourceBadge.setTextColor(accentMain)
        binding.tvMusicTitleBig.setTextColor(primaryText)
        binding.tvMusicCounter.setTextColor(secondaryText)

        binding.tvNowPlaying.setBackgroundColor(Color.parseColor(if (dayMode) "#DDE7EEF5" else "#B8090D16"))
        binding.tvNowPlaying.setTextColor(primaryText)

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

    // === 3. Unified Media Center (Fixed Cross-Protocol Redirect ExoPlayer for Live FM!) ===
    @OptIn(UnstableApi::class)
    private fun setupMediaCenter() {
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
                binding.mediaPlayerView.player = player
                player.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        val icon = if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
                        binding.btnMediaPlayPause.setImageResource(icon)
                        binding.radioDialView.setPlaying(isPlaying && activeMediaMode == MEDIA_MODE_RADIO)
                        if (isPlaying && activeMediaMode == MEDIA_MODE_RADIO) {
                            val station = radioStations.getOrNull(currentStationIndex)
                            binding.tvRadioBadge.text = "LIVE FM • ${station?.subtitle ?: "ON AIR"}"
                        }
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (activeMediaMode == MEDIA_MODE_RADIO && playbackState == Player.STATE_BUFFERING) {
                            binding.tvRadioBadge.text = "CONNECTING..."
                        }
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
                            val station = radioStations.getOrNull(currentStationIndex)
                            // Auto-try backup stream URL before showing offline!
                            if (!triedBackupStream && station != null && station.backupUrl.isNotBlank()) {
                                triedBackupStream = true
                                binding.tvRadioBadge.text = "TRYING BACKUP STREAM..."
                                exoPlayer?.apply {
                                    stop()
                                    setMediaItem(MediaItem.fromUri(station.backupUrl))
                                    prepare()
                                    play()
                                }
                            } else {
                                binding.tvRadioBadge.text = "STREAM UNAVAILABLE — TAP NEXT"
                            }
                        }
                    }
                })
            }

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
                showThemedMessageDialog(
                    title = "No USB Drive Detected",
                    message = "Connect a USB drive via OTG to automatically load your Music & Video files.\n\n" +
                        "If your USB drive is connected but restricted by Android, tap 'Select USB Folder' to grant direct access.",
                    positiveLabel = "Select USB Folder",
                    onPositive = { usbFolderPicker.launch(null) },
                    neutralLabel = "Rescan",
                    onNeutral = { checkUsbAndUpdateBadge(autoLoadIfAttached = true) },
                    negativeLabel = "Close"
                )
            }
        }

        binding.btnMediaPlayPause.setOnClickListener {
            when (activeMediaMode) {
                MEDIA_MODE_RADIO -> {
                    val p = exoPlayer ?: return@setOnClickListener
                    if (p.isPlaying) {
                        p.pause()
                    } else if (p.currentMediaItem != null && p.playbackState != Player.STATE_IDLE) {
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
        triedBackupStream = false

        binding.tvRadioBadge.text = if (autoPlay) "CONNECTING..." else "LIVE FM • READY"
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
        }
    }

    private fun showRadioStationsDialog() {
        val items = radioStations.map {
            String.format("%.1f FM  •  %s", it.frequencyMhz, it.name)
        }.toTypedArray()

        showThemedListDialog(
            title = "FM Radio Stations",
            items = items,
            checkedIndex = currentStationIndex,
            neutralLabel = "Offline HW FM",
            onNeutral = {
                exoPlayer?.pause()
                openBuiltInHardwareFm()
            }
        ) { index ->
            currentStationIndex = index
            switchMediaSurface(MEDIA_MODE_RADIO)
            displayCurrentRadioStation(autoPlay = true)
        }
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

        showThemedListDialog(
            title = "Playlist (USB & Internal)",
            items = titles,
            checkedIndex = currentTrackIndex
        ) { index ->
            currentTrackIndex = index
            playCurrentLocalTrack()
        }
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

    // === 5. App Sidebar ===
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
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        if (!isInMultiWindowMode) {
            val options = ActivityOptions.makeBasic()
            try {
                val method = ActivityOptions::class.java.getMethod(
                    "setLaunchWindowingMode",
                    Int::class.javaPrimitiveType
                )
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

        showThemedMessageDialog(
            title = "Live Weather",
            message = message,
            positiveLabel = "Refresh Now",
            onPositive = { forceWeatherRefresh() },
            negativeLabel = "Close"
        )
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

    // === 8. High-Contrast English Settings Menu ===
    private fun showSettingsDialog() {
        val themeMode = prefs.getInt("theme_mode", THEME_NIGHT)
        val themeLabel = when (themeMode) {
            THEME_DAY -> "Day (Matte Daylight)"
            THEME_AUTO -> "Auto (Time-Based)"
            else -> "Night (Dark)"
        }
        val keepAwake = prefs.getBoolean("keep_screen_awake", true)
        val autoSplit = prefs.getBoolean("auto_split_on_start", true)
        val autoBrightness = prefs.getBoolean("auto_brightness_theme", false)
        val isAnalog = prefs.getBoolean("clock_analog", false)
        val is24h = prefs.getBoolean("clock_24h", false)
        val autoPlayUsb = prefs.getBoolean("auto_play_usb", true)

        val options = arrayOf(
            "Theme Mode: $themeLabel",
            if (keepAwake) "Keep Screen Always Awake: ON" else "Keep Screen Always Awake: OFF",
            "Start Split-Screen with Google Maps",
            if (autoSplit) "Auto Split-Screen on Startup: ON" else "Auto Split-Screen on Startup: OFF",
            "Accessibility Settings (Auto Split & '⌂ Dash' Button)",
            "Google Maps Dark/Day Mode Setup Guide",
            "System Display Settings",
            if (autoBrightness) "Auto Brightness with Theme: ON" else "Auto Brightness with Theme: OFF",
            if (isAnalog) "Clock Style: Switch to Digital" else "Clock Style: Switch to Analog",
            if (is24h) "Time Format: Switch to 12-Hour (AM/PM)" else "Time Format: Switch to 24-Hour",
            if (autoPlayUsb) "USB Auto-Play on Connect: ON" else "USB Auto-Play on Connect: OFF",
            "Link USB Drive Folder Manually",
            "Refresh Live FM Radio Stations",
            "Select Offline Hardware FM App",
            "Select YouTube App"
        )

        showThemedListDialog(
            title = "CarDash Pro v8.1 — Settings",
            items = options
        ) { which ->
            when (which) {
                0 -> showThemeModeDialog()
                1 -> {
                    prefs.edit().putBoolean("keep_screen_awake", !keepAwake).apply()
                    applyKeepScreenAwakeSetting()
                    Toast.makeText(this, if (!keepAwake) "Screen will stay awake" else "Default screen timeout restored", Toast.LENGTH_SHORT).show()
                }
                2 -> triggerSplitScreenWithGoogleMaps()
                3 -> {
                    prefs.edit().putBoolean("auto_split_on_start", !autoSplit).apply()
                    Toast.makeText(this, "Updated Auto Split-Screen setting", Toast.LENGTH_SHORT).show()
                }
                4 -> {
                    try {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    } catch (_: Exception) {
                        startActivity(Intent(Settings.ACTION_SETTINGS))
                    }
                }
                5 -> showMapsDarkGuideDialog()
                6 -> startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS))
                7 -> {
                    prefs.edit().putBoolean("auto_brightness_theme", !autoBrightness).apply()
                    applySelectedThemeMode(syncSystem = false)
                }
                8 -> toggleClockStyle()
                9 -> {
                    prefs.edit().putBoolean("clock_24h", !is24h).apply()
                    setupClockFromSettings()
                }
                10 -> {
                    prefs.edit().putBoolean("auto_play_usb", !autoPlayUsb).apply()
                    Toast.makeText(this, "Updated USB Auto-Play setting", Toast.LENGTH_SHORT).show()
                }
                11 -> usbFolderPicker.launch(null)
                12 -> {
                    Toast.makeText(this, "Refreshing Egypt FM stations...", Toast.LENGTH_SHORT).show()
                    refreshLiveRadioDirectory()
                }
                13 -> showAppPickerDialog("Select Offline Hardware FM App", "fm_radio_package")
                14 -> showAppPickerDialog("Select YouTube App", "youtube_package")
            }
        }
    }

    private fun showMapsDarkGuideDialog() {
        showThemedMessageDialog(
            title = "Sync Google Maps Dark/Day Theme",
            message = "Google Maps ignores Dark Mode if its own internal theme is locked to Light.\n\n" +
                "1. Inside Google Maps, tap your Profile photo (top right).\n" +
                "2. Tap Settings → Theme → select 'Same as device theme'.\n" +
                "3. Tap Settings → Navigation settings → Color scheme → select 'Automatic'.\n\n" +
                "Once set, Google Maps will follow your tablet's Dark/Light mode automatically.",
            positiveLabel = "Open Display Settings",
            onPositive = { startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS)) },
            negativeLabel = "Got It"
        )
    }

    private fun showThemeModeDialog() {
        val items = arrayOf(
            "Night Mode (Deep Obsidian Dark)",
            "Day Mode (Eye-Friendly Matte Daylight)",
            "Auto (Daylight morning, Dark evening)"
        )
        val current = prefs.getInt("theme_mode", THEME_NIGHT)
        showThemedListDialog(
            title = "Select Theme Mode",
            items = items,
            checkedIndex = current
        ) { which ->
            prefs.edit().putInt("theme_mode", which).apply()
            applySelectedThemeMode(syncSystem = true)
        }
    }

    private fun showAppPickerDialog(title: String, prefKey: String) {
        if (installedApps.isEmpty()) return
        val names = installedApps.map { it.label }.toTypedArray()
        showThemedListDialog(
            title = title,
            items = names
        ) { index ->
            val chosen = installedApps[index]
            prefs.edit().putString(prefKey, chosen.packageName).apply()
            Toast.makeText(this, "Saved: ${chosen.label}", Toast.LENGTH_SHORT).show()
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
            speedometerManager.start()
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
        speedometerManager.stop()
        exoPlayer?.release()
        exoPlayer = null
    }
}
