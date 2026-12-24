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
import android.graphics.Rect
import android.hardware.usb.UsbManager
import android.net.Uri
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
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.LinearLayoutManager
import com.cardash.launcher.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar

class MainActivity : AppCompatActivity(), BezelOverlayManager.OverlayCallbacks {

    companion object {
        private const val MAPS_PKG = "com.google.android.apps.maps"
        private const val THEME_NIGHT = 0
        private const val THEME_DAY = 1
        private const val THEME_AUTO = 2
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var speedometerManager: SpeedometerManager
    private lateinit var bezelOverlay: BezelOverlayManager
    private lateinit var appAdapter: AppSidebarAdapter
    private var exoPlayer: ExoPlayer? = null

    private var installedApps = listOf<AppItem>()
    private var currentPlaylist = listOf<LocalMediaItem>()
    private var currentTrackIndex = 0
    private var currentMediaIsVideo = false
    private var usbOnlyFilter = false
    private var isUsbConnected = false

    private var isMapsPinned = false
    private var hasAutoLaunchedMaps = false
    private var activeRightPkg: String? = null
    private var activeRightLabel: String = "الراديو FM"

    private var isCurrentlyDayTheme = false
    private var lastWeatherResult: WeatherResult? = null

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
            Toast.makeText(this, "تم ربط الفلاشة بنجاح - جاري عرض الملفات", Toast.LENGTH_SHORT).show()
            checkUsbAndUpdateBadge(autoLoadIfAttached = true)
        }
    }

    private val mediaMountReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_MEDIA_MOUNTED,
                Intent.ACTION_MEDIA_SCANNER_FINISHED -> {
                    Toast.makeText(this@MainActivity, "تم اكتشاف فلاشة USB - جاري قراءة الملفات تلقائياً", Toast.LENGTH_SHORT).show()
                    scheduleUsbRescan(autoLoad = true)
                }
                Intent.ACTION_MEDIA_UNMOUNTED,
                Intent.ACTION_MEDIA_EJECT,
                Intent.ACTION_MEDIA_REMOVED -> {
                    usbOnlyFilter = false
                    checkUsbAndUpdateBadge(autoLoadIfAttached = false)
                    Toast.makeText(this@MainActivity, "تم فصل الفلاشة USB", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private val usbHardwareReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    Toast.makeText(this@MainActivity, "تم توصيل جهاز USB - جاري التعرف على الملفات...", Toast.LENGTH_SHORT).show()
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
                // يبقى اللانشر مفتوحاً كشاشة سيارة رئيسية
            }
        })

        bezelOverlay = BezelOverlayManager(this).apply {
            setCallbacks(this@MainActivity)
        }

        setupClockFromSettings()
        restoreCachedWeather()
        setupSidebar()
        setupMapsButtons()
        setupMediaPlayer()
        setupSpeedAndWeather()
        registerUsbReceivers()
        requestNeededPermissions()
        updateLayoutForSplitScreen(isInMultiWindowMode)

        // تطبيق الوضع الليلي (الافتراضي) ومزامنة النظام
        applySelectedThemeMode(syncSystem = true)

        binding.btnSettings.setOnClickListener { showSettingsDialog() }
        binding.btnDayNight.setOnClickListener { toggleDayNightQuick() }
        binding.btnDayNight.setOnLongClickListener {
            prefs.edit().putInt("theme_mode", THEME_AUTO).apply()
            applySelectedThemeMode(syncSystem = true)
            Toast.makeText(this, "تم تفعيل المظهر التلقائي (نهاري/ليلي حسب الوقت)", Toast.LENGTH_SHORT).show()
            true
        }
        binding.btnQuickMaps.setOnClickListener { launchGoogleMapsInLeftZone() }
        binding.clockCard.setOnClickListener { toggleClockStyle() }
        binding.weatherCard.setOnClickListener { showInteractiveWeatherDialog() }
        binding.tvOverlayStatus.setOnClickListener { requestOverlayPermission() }
        binding.tvFreeformStatus.setOnClickListener { openDeveloperOptions() }

        // تشغيل خرائط جوجل أوتوماتيكياً داخل البرواز عند البدء
        scheduleAutoLaunchGoogleMapsOnStartup()
    }

    override fun onStart() {
        super.onStart()
        // استعادة البراويز تلقائياً عند العودة لشاشة السيارة
        bezelOverlay.restoreAllIfActive()
    }

    override fun onResume() {
        super.onResume()
        updateLayoutForSplitScreen(isInMultiWindowMode)
        updateStatusBadges()
        checkUsbAndUpdateBadge(autoLoadIfAttached = false)
        if (prefs.getInt("theme_mode", THEME_NIGHT) == THEME_AUTO) {
            applySelectedThemeMode(syncSystem = false)
        }
    }

    override fun onStop() {
        super.onStop()
        // إخفاء البراويز تلقائياً عندما يغطي شاشة السيارة تطبيق بملء الشاشة (مثل الإعدادات)
        bezelOverlay.hideAllTemporarily()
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
        binding.mapsZoneContainer.visibility = if (inSplitScreen) View.GONE else View.VISIBLE
        if (inSplitScreen) {
            bezelOverlay.hideAllTemporarily()
        }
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

    // === استجابات أزرار البرواز العلوي (تعمل بدون فقدان التركيز أو إخفاء خرائط جوجل!) ===
    override fun onToggleDayNight() {
        toggleDayNightQuick()
    }

    override fun onMapsFullscreen() {
        bezelOverlay.hideAllTemporarily()
        launchAppFullscreen(MAPS_PKG)
    }

    override fun onMapsDarkDimToggle() {
        val current = prefs.getBoolean("maps_night_dim", false)
        prefs.edit().putBoolean("maps_night_dim", !current).apply()
        syncBezelOverlayStyle()
        val msg = if (!current) "تم تفعيل التعتيم الليلي فوق الخريطة" else "تم إيقاف التعتيم فوق الخريطة"
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onHideMapsOverlay() {
        isMapsPinned = false
        bezelOverlay.hideMapsBezel(keepBounds = false)
        bringSelfToFrontClean()
    }

    override fun onSelectRadio() {
        exoPlayer?.pause()
        selectMediaTab(binding.btnTabRadio)
        openBuiltInFmRadioInMediaBox()
    }

    override fun onSelectMusic() {
        activeRightPkg = null
        bezelOverlay.hideRightBezel(keepBounds = false)
        currentMediaIsVideo = false
        selectMediaTab(binding.btnTabMusic)
        loadAndPlayLocalMedia(isVideo = false)
        bringSelfThenKeepMaps()
    }

    override fun onSelectVideo() {
        activeRightPkg = null
        bezelOverlay.hideRightBezel(keepBounds = false)
        currentMediaIsVideo = true
        selectMediaTab(binding.btnTabVideo)
        loadAndPlayLocalMedia(isVideo = true)
        bringSelfThenKeepMaps()
    }

    override fun onSelectYoutube() {
        exoPlayer?.pause()
        selectMediaTab(binding.btnTabYoutube)
        openYoutubeInMediaBox()
    }

    override fun onHideRightOverlay() {
        activeRightPkg = null
        bezelOverlay.hideRightBezel(keepBounds = false)
        bringSelfThenKeepMaps()
    }

    private fun bringSelfToFrontClean() {
        val selfIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION
        }
        startActivity(selfIntent)
    }

    private fun bringSelfThenKeepMaps() {
        bringSelfToFrontClean()
        if (isMapsPinned && isFreeformModeEnabled()) {
            mainHandler.postDelayed({
                launchFreeformClean(MAPS_PKG, binding.mapsZoneContainer, silent = true)
                bezelOverlay.showMapsBezel(getViewScreenRect(binding.mapsZoneContainer))
            }, 140L)
        }
    }

    // === 0. تشغيل خرائط جوجل تلقائياً مع بدء التشغيل ===
    private fun scheduleAutoLaunchGoogleMapsOnStartup() {
        val autoLaunch = prefs.getBoolean("auto_launch_maps_on_start", true)
        if (!autoLaunch || hasAutoLaunchedMaps || isInMultiWindowMode) return

        binding.mapsZoneContainer.post {
            mainHandler.postDelayed({
                if (!isFinishing && !isDestroyed && !hasAutoLaunchedMaps && !isInMultiWindowMode) {
                    if (isFreeformModeEnabled() && packageManager.getLaunchIntentForPackage(MAPS_PKG) != null) {
                        hasAutoLaunchedMaps = true
                        launchGoogleMapsInLeftZone()
                    }
                }
            }, 650L)
        }
    }

    // === 1. المظهر النهاري / الليلي / التلقائي + البرواز ===
    private fun toggleDayNightQuick() {
        val nextMode = if (isCurrentlyDayTheme) THEME_NIGHT else THEME_DAY
        prefs.edit().putInt("theme_mode", nextMode).apply()
        applySelectedThemeMode(syncSystem = true)
        val label = if (nextMode == THEME_DAY) "الوضع النهاري" else "الوضع الليلي"
        Toast.makeText(this, "تم التحويل إلى $label", Toast.LENGTH_SHORT).show()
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

    private fun syncBezelOverlayStyle() {
        val captionDp = prefs.getInt("bezel_caption_dp", 38)
        val dimMaps = prefs.getBoolean("maps_night_dim", false)
        bezelOverlay.updateStyle(
            dayTheme = isCurrentlyDayTheme,
            captionHeightDp = captionDp,
            nightDimMaps = dimMaps
        )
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
        val dividerColor = ContextCompat.getColor(this, if (dayMode) R.color.card_stroke_day else R.color.card_stroke)

        val rootColor = ContextCompat.getColor(this, bgResColor)
        binding.rootContainer.setBackgroundColor(rootColor)
        window.statusBarColor = rootColor
        window.navigationBarColor = rootColor

        binding.sidebarContainer.setBackgroundResource(cardBgRes)
        binding.mapsZoneContainer.setBackgroundResource(cardBgRes)
        binding.speedCard.setBackgroundResource(cardBgRes)
        binding.clockCard.setBackgroundResource(cardBgRes)
        binding.weatherCard.setBackgroundResource(cardBgRes)
        binding.mediaCardContainer.setBackgroundResource(cardBgRes)
        binding.sidebarDivider.setBackgroundColor(dividerColor)

        binding.btnSettings.setBackgroundResource(tabBgRes)
        ImageViewCompat.setImageTintList(binding.btnSettings, ColorStateList.valueOf(accentMain))

        binding.btnDayNight.setBackgroundResource(tabBgRes)
        binding.btnDayNight.text = when (mode) {
            THEME_AUTO -> if (dayMode) "تلقائي☀" else "تلقائي🌙"
            THEME_DAY -> "نهاري"
            else -> "ليلي"
        }
        binding.btnDayNight.setTextColor(if (dayMode) accentAmber else ContextCompat.getColor(this, R.color.accent_amber))

        binding.btnQuickMaps.setBackgroundResource(tabBgRes)
        ImageViewCompat.setImageTintList(binding.btnQuickMaps, ColorStateList.valueOf(accentGreen))

        ImageViewCompat.setImageTintList(binding.ivMapsIcon, ColorStateList.valueOf(accentMain))
        binding.tvMapsTitle.setTextColor(primaryText)
        binding.tvOverlayStatus.setBackgroundResource(tabBgRes)
        binding.tvFreeformStatus.setBackgroundResource(tabBgRes)
        binding.btnLaunchMapsFull.setBackgroundResource(if (dayMode) R.drawable.bg_tab_selector_light else R.drawable.bg_button_secondary)
        binding.btnLaunchMapsFull.setTextColor(primaryText)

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
        appAdapter.setDayTheme(dayMode)

        listOf(binding.btnTabRadio, binding.btnTabMusic, binding.btnTabVideo, binding.btnTabYoutube).forEach { btn ->
            btn.setBackgroundResource(tabBgRes)
            btn.setTextColor(primaryText)
        }
        binding.btnUsbFilter.setBackgroundResource(usbBgRes)
        updateUsbButtonVisual()

        binding.mediaDisplayFrame.setBackgroundColor(Color.parseColor(if (dayMode) "#E2E8F0" else "#060911"))
        binding.tvNowPlaying.setBackgroundColor(Color.parseColor(if (dayMode) "#D9FFFFFF" else "#BD090D16"))
        binding.tvNowPlaying.setTextColor(primaryText)

        binding.btnPlaylist.setBackgroundResource(tabBgRes)
        binding.btnMediaPrev.setBackgroundResource(tabBgRes)
        binding.btnMediaPlayPause.setBackgroundResource(tabBgRes)
        binding.btnMediaNext.setBackgroundResource(tabBgRes)

        ImageViewCompat.setImageTintList(binding.btnPlaylist, ColorStateList.valueOf(secondaryText))
        ImageViewCompat.setImageTintList(binding.btnMediaPrev, ColorStateList.valueOf(primaryText))
        ImageViewCompat.setImageTintList(binding.btnMediaPlayPause, ColorStateList.valueOf(accentMain))
        ImageViewCompat.setImageTintList(binding.btnMediaNext, ColorStateList.valueOf(primaryText))

        syncBezelOverlayStyle()
        updateStatusBadges()

        if (prefs.getBoolean("auto_brightness_theme", false)) {
            val lp = window.attributes
            lp.screenBrightness = if (dayMode) 0.90f else 0.25f
            window.attributes = lp
        }

        if (syncSystem) {
            syncSystemNightMode(isNight = !dayMode)
        }
    }

    private fun syncSystemNightMode(isNight: Boolean) {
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

    // === 2. الفحص والصلاحيات (صلاحية البرواز التغطية + النوافذ الحرة) ===
    private fun isFreeformModeEnabled(): Boolean {
        return try {
            val freeform = Settings.Global.getInt(contentResolver, "enable_freeform_support", 0)
            val resizable = Settings.Global.getInt(contentResolver, "force_resizable_activities", 0)
            freeform == 1 && resizable == 1
        } catch (_: Exception) {
            false
        }
    }

    private fun isDefaultHomeLauncher(): Boolean {
        return try {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val resolveInfo = packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            resolveInfo?.activityInfo?.packageName == packageName
        } catch (_: Exception) {
            false
        }
    }

    private fun updateStatusBadges() {
        val greenRes = if (isCurrentlyDayTheme) R.color.accent_day_green else R.color.accent_green
        val amberRes = if (isCurrentlyDayTheme) R.color.accent_day_amber else R.color.accent_amber

        if (bezelOverlay.canDraw()) {
            binding.tvOverlayStatus.text = "برواز التغطية الدائري (إخفاء التايتل بار): مفعّل ✓"
            binding.tvOverlayStatus.setTextColor(ContextCompat.getColor(this, greenRes))
        } else {
            binding.tvOverlayStatus.text = "اضغط هنا لتفعيل صلاحية (العرض فوق التطبيقات)\nلتغطية حواف وشريط خرائط جوجل والراديو"
            binding.tvOverlayStatus.setTextColor(ContextCompat.getColor(this, amberRes))
        }

        if (isFreeformModeEnabled()) {
            binding.tvFreeformStatus.text = "النوافذ الحرة (Freeform): مفعّل ✓"
            binding.tvFreeformStatus.setTextColor(ContextCompat.getColor(this, greenRes))
        } else {
            binding.tvFreeformStatus.text = "فعّل (Enable freeform windows) من خيارات المطور وأعد التشغيل"
            binding.tvFreeformStatus.setTextColor(ContextCompat.getColor(this, amberRes))
        }
    }

    private fun requestOverlayPermission() {
        if (bezelOverlay.canDraw()) {
            Toast.makeText(this, "صلاحية البرواز التغطية مفعّلة بالفعل ✓", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun openDeveloperOptions() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun getViewScreenRect(view: View): Rect {
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        return Rect(loc[0], loc[1], loc[0] + view.width, loc[1] + view.height)
    }

    // === 3. تشغيل خرائط جوجل والراديو داخل البرواز الدائري ===
    private fun launchGoogleMapsInLeftZone() {
        isMapsPinned = true
        val bounds = getViewScreenRect(binding.mapsZoneContainer)
        launchFreeformClean(MAPS_PKG, binding.mapsZoneContainer, silent = false)
        if (bezelOverlay.canDraw()) {
            mainHandler.postDelayed({
                bezelOverlay.showMapsBezel(bounds)
            }, 120L)
        }
    }

    private fun launchRightAppInZone(pkgName: String, label: String, targetView: View) {
        if (packageManager.getLaunchIntentForPackage(pkgName) == null) {
            Toast.makeText(this, "التطبيق غير مثبت على التابلت", Toast.LENGTH_SHORT).show()
            return
        }

        activeRightPkg = pkgName
        activeRightLabel = label
        val rightRect = getViewScreenRect(targetView)

        val needResurfaceMaps = isMapsPinned && isFreeformModeEnabled() && !isDefaultHomeLauncher()
        if (needResurfaceMaps) {
            val mapsRect = getViewScreenRect(binding.mapsZoneContainer)
            launchFreeformClean(MAPS_PKG, binding.mapsZoneContainer, silent = true)
            mainHandler.postDelayed({
                launchFreeformClean(pkgName, targetView, silent = false)
                if (bezelOverlay.canDraw()) {
                    bezelOverlay.showMapsBezel(mapsRect)
                    bezelOverlay.showRightBezel(rightRect, label)
                }
            }, 110L)
        } else {
            launchFreeformClean(pkgName, targetView, silent = false)
            if (bezelOverlay.canDraw()) {
                mainHandler.postDelayed({
                    bezelOverlay.showRightBezel(rightRect, label)
                    if (isMapsPinned) {
                        bezelOverlay.showMapsBezel(getViewScreenRect(binding.mapsZoneContainer))
                    }
                }, 120L)
            }
        }
    }

    private fun launchFreeformClean(pkgName: String, targetView: View, silent: Boolean) {
        val resolvedIntent = packageManager.getLaunchIntentForPackage(pkgName)
        if (resolvedIntent == null) {
            if (!silent) Toast.makeText(this, "التطبيق غير مثبت على التابلت", Toast.LENGTH_SHORT).show()
            return
        }

        val bounds = getViewScreenRect(targetView)
        val cleanIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            component = resolvedIntent.component
            `package` = pkgName
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_NO_ANIMATION
        }

        val options = ActivityOptions.makeBasic()
        if (bounds.width() > 100 && bounds.height() > 100) {
            options.setLaunchBounds(bounds)
        }

        try {
            val method = ActivityOptions::class.java.getMethod(
                "setLaunchWindowingMode",
                Int::class.javaPrimitiveType
            )
            method.invoke(options, 5)
        } catch (_: Exception) {
        }

        val bundle = options.toBundle()
        bundle.putInt("android.activity.windowingMode", 5)

        try {
            startActivity(cleanIntent, bundle)
        } catch (_: Exception) {
            try {
                startActivity(resolvedIntent)
            } catch (_: Exception) {
            }
        }
    }

    private fun launchAppFullscreen(pkgName: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkgName)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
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
            } catch (_: Exception) {
                startActivity(intent)
            }
        } else {
            Toast.makeText(this, "التطبيق غير متاح على الجهاز", Toast.LENGTH_SHORT).show()
        }
    }

    // === 4. مراقبة الفلاشة USB تلقائياً ===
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
            binding.btnUsbFilter.text = if (usbOnlyFilter) "USB فقط" else "USB ●"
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
                    currentMediaIsVideo && usbVideo.isNotEmpty() -> {
                        selectMediaTab(binding.btnTabVideo)
                        usbVideo
                    }
                    usbAudio.isNotEmpty() -> {
                        currentMediaIsVideo = false
                        selectMediaTab(binding.btnTabMusic)
                        usbAudio
                    }
                    usbVideo.isNotEmpty() -> {
                        currentMediaIsVideo = true
                        selectMediaTab(binding.btnTabVideo)
                        usbVideo
                    }
                    else -> emptyList()
                }

                if (chosenItems.isNotEmpty()) {
                    activeRightPkg = null
                    bezelOverlay.hideRightBezel(keepBounds = false)
                    currentPlaylist = chosenItems
                    currentTrackIndex = 0
                    if (autoPlayUsb && exoPlayer?.isPlaying != true) {
                        playCurrentTrack()
                    } else {
                        binding.tvNowPlaying.text = "فلاشة USB جاهزة (${chosenItems.size} ملف) - اضغط تشغيل"
                    }
                }
            }
        }
    }

    // === 5. القائمة الجانبية ===
    private fun setupSidebar() {
        appAdapter = AppSidebarAdapter(
            onAppClick = { app ->
                if (app.packageName == MAPS_PKG) {
                    launchGoogleMapsInLeftZone()
                } else {
                    launchRightAppInZone(app.packageName, app.label, binding.dashboardContainer)
                }
            },
            onAppLongClick = { app ->
                bezelOverlay.hideAllTemporarily()
                launchAppFullscreen(app.packageName)
            }
        )
        binding.rvSidebarApps.layoutManager = LinearLayoutManager(this)
        binding.rvSidebarApps.setHasFixedSize(true)
        binding.rvSidebarApps.adapter = appAdapter

        loadInstalledApps()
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

    // === 6. أزرار الخرائط ===
    private fun setupMapsButtons() {
        binding.btnLaunchMapsSplit.setOnClickListener { launchGoogleMapsInLeftZone() }
        binding.btnLaunchMapsFull.setOnClickListener {
            isMapsPinned = false
            bezelOverlay.hideAllTemporarily()
            launchAppFullscreen(MAPS_PKG)
        }
    }

    // === 7. السرعة والطقس ===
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
            tempC = prefs.getInt("cached_temp_int", 24),
            feelsLikeC = prefs.getInt("cached_feels_int", 24),
            humidity = prefs.getInt("cached_humidity_int", 45),
            windKmh = prefs.getInt("cached_wind_int", 10),
            weatherCode = prefs.getInt("cached_code_int", 0),
            isDay = prefs.getBoolean("cached_is_day", true),
            description = prefs.getString("cached_weather_desc", "طقس معتدل") ?: "طقس معتدل"
        )
        lastWeatherResult = cached
        binding.weatherVisualView.updateWeather(cached)
    }

    private fun showInteractiveWeatherDialog() {
        val w = lastWeatherResult
        val message = if (w != null) {
            "الحالة الآن: ${w.description}\n" +
                "درجة الحرارة: ${w.tempC}°C\n" +
                "الحرارة المحسوسة: ${w.feelsLikeC}°C\n" +
                "نسبة الرطوبة: ${w.humidity}%\n" +
                "سرعة الرياح: ${w.windKmh} كم/ساعة\n" +
                "الفترة: ${if (w.isDay) "نهاراً" else "ليلاً"}"
        } else {
            "لم يتم تحديث بيانات الطقس بعد. تأكد من الاتصال بالإنترنت وإشارة الـ GPS."
        }

        AlertDialog.Builder(this)
            .setTitle("حالة الطقس المباشرة")
            .setMessage(message)
            .setPositiveButton("تحديث الآن") { _, _ -> forceWeatherRefresh() }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun forceWeatherRefresh() {
        val coords = speedometerManager.getLastCoordinates()
        if (coords != null) {
            binding.weatherVisualView.setStatusMessage("جاري التحديث...")
            fetchAndDisplayWeather(coords.first, coords.second)
        } else {
            Toast.makeText(this, "في انتظار إشارة الموقع (GPS)...", Toast.LENGTH_SHORT).show()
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

    // === 8. الساعة ===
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

    // === 9. مركز الميديا ===
    private fun setupMediaPlayer() {
        exoPlayer = ExoPlayer.Builder(this).build().also { player ->
            binding.mediaPlayerView.player = player
            player.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    val icon = if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
                    binding.btnMediaPlayPause.setImageResource(icon)
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED && currentPlaylist.isNotEmpty()) {
                        currentTrackIndex = (currentTrackIndex + 1) % currentPlaylist.size
                        playCurrentTrack()
                    }
                }
            })
        }

        binding.btnTabRadio.setOnClickListener {
            selectMediaTab(binding.btnTabRadio)
            exoPlayer?.pause()
            openBuiltInFmRadioInMediaBox()
        }

        binding.btnTabMusic.setOnClickListener {
            activeRightPkg = null
            bezelOverlay.hideRightBezel(keepBounds = false)
            currentMediaIsVideo = false
            selectMediaTab(binding.btnTabMusic)
            loadAndPlayLocalMedia(isVideo = false)
        }

        binding.btnTabVideo.setOnClickListener {
            activeRightPkg = null
            bezelOverlay.hideRightBezel(keepBounds = false)
            currentMediaIsVideo = true
            selectMediaTab(binding.btnTabVideo)
            loadAndPlayLocalMedia(isVideo = true)
        }

        binding.btnTabYoutube.setOnClickListener {
            selectMediaTab(binding.btnTabYoutube)
            exoPlayer?.pause()
            openYoutubeInMediaBox()
        }

        binding.btnUsbFilter.setOnClickListener {
            if (isUsbConnected) {
                activeRightPkg = null
                bezelOverlay.hideRightBezel(keepBounds = false)
                usbOnlyFilter = !usbOnlyFilter
                updateUsbButtonVisual()
                val msg = if (usbOnlyFilter) "عرض ملفات الفلاشة USB فقط" else "عرض ملفات الذاكرة الداخلية + الفلاشة"
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                loadAndPlayLocalMedia(isVideo = currentMediaIsVideo)
            } else {
                AlertDialog.Builder(this)
                    .setTitle("فلاشة USB غير متصلة")
                    .setMessage("وصّل الفلاشة بالتابلت ليتم اكتشاف ملفات الفيديو والموسيقى تلقائياً.\n\nإذا كانت الفلاشة متصلة بالفعل ولم تظهر بسبب قيود أندرويد، اضغط (تحديد مجلد الفلاشة) لربطها مباشرة.")
                    .setPositiveButton("تحديد مجلد الفلاشة") { _, _ -> usbFolderPicker.launch(null) }
                    .setNegativeButton("فحص مجدداً") { _, _ -> checkUsbAndUpdateBadge(autoLoadIfAttached = true) }
                    .show()
            }
        }

        binding.btnMediaPlayPause.setOnClickListener {
            exoPlayer?.let { if (it.isPlaying) it.pause() else it.play() }
        }

        binding.btnMediaNext.setOnClickListener {
            if (currentPlaylist.isNotEmpty()) {
                currentTrackIndex = (currentTrackIndex + 1) % currentPlaylist.size
                playCurrentTrack()
            }
        }

        binding.btnMediaPrev.setOnClickListener {
            if (currentPlaylist.isNotEmpty()) {
                currentTrackIndex = if (currentTrackIndex > 0) currentTrackIndex - 1 else currentPlaylist.lastIndex
                playCurrentTrack()
            }
        }

        binding.btnPlaylist.setOnClickListener { showPlaylistDialog() }
    }

    private fun selectMediaTab(selected: View) {
        listOf(binding.btnTabRadio, binding.btnTabMusic, binding.btnTabVideo, binding.btnTabYoutube)
            .forEach { it.isSelected = (it == selected) }
    }

    private fun getMediaTargetZone(): View {
        val useFullRightHalf = prefs.getBoolean("media_apps_full_right", false)
        return if (useFullRightHalf) binding.dashboardContainer else binding.mediaCardContainer
    }

    private fun openBuiltInFmRadioInMediaBox() {
        val savedRadioPkg = prefs.getString("fm_radio_package", null)
        val radioPkg = savedRadioPkg ?: installedApps.firstOrNull {
            val pkg = it.packageName.lowercase()
            val lbl = it.label.lowercase()
            pkg.contains("fmradio") || pkg.endsWith(".fm") || pkg.contains(".fm.") ||
                lbl.contains("fm") || lbl.contains("راديو") || lbl.contains("radio")
        }?.packageName

        if (radioPkg != null) {
            binding.tvNowPlaying.text = "الراديو المحلي (FM) يعمل داخل البرواز"
            launchRightAppInZone(radioPkg, "الراديو FM", getMediaTargetZone())
        } else {
            Toast.makeText(this, "اختر تطبيق الراديو المدمج من القائمة", Toast.LENGTH_LONG).show()
            showAppPickerDialog("اختر تطبيق الراديو المحلي (FM)", "fm_radio_package")
        }
    }

    private fun openYoutubeInMediaBox() {
        val savedYtPkg = prefs.getString("youtube_package", null) ?: "com.google.android.youtube"
        val intent = packageManager.getLaunchIntentForPackage(savedYtPkg)
        if (intent != null) {
            binding.tvNowPlaying.text = "يوتيوب يعمل داخل البرواز"
            launchRightAppInZone(savedYtPkg, "يوتيوب", getMediaTargetZone())
        } else {
            Toast.makeText(this, "اختر تطبيق يوتيوب المثبت على الجهاز", Toast.LENGTH_SHORT).show()
            showAppPickerDialog("اختر تطبيق يوتيوب", "youtube_package")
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
            Toast.makeText(this, "وافق على صلاحية الملفات ثم اضغط مرة أخرى", Toast.LENGTH_SHORT).show()
            return
        }

        val savedTree = prefs.getString("usb_tree_uri", null)
        binding.tvNowPlaying.text = "جاري فحص الذاكرة والفلاشة..."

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
                    binding.tvNowPlaying.text = when {
                        usbOnlyFilter && isVideo -> "لا توجد ملفات فيديو على الفلاشة USB"
                        usbOnlyFilter && !isVideo -> "لا توجد ملفات موسيقى على الفلاشة USB"
                        isVideo -> "لا توجد ملفات فيديو في الذاكرة أو الفلاشة"
                        else -> "لا توجد ملفات موسيقى في الذاكرة أو الفلاشة"
                    }
                } else {
                    currentPlaylist = items
                    currentTrackIndex = 0
                    playCurrentTrack()
                }
            }
        }
    }

    private fun playCurrentTrack() {
        val item = currentPlaylist.getOrNull(currentTrackIndex) ?: return
        val sourceTag = if (item.isFromUsb) "[USB] " else "[داخلي] "
        binding.tvNowPlaying.text = "${currentTrackIndex + 1}/${currentPlaylist.size}  •  $sourceTag${item.title}"
        exoPlayer?.apply {
            setMediaItem(MediaItem.fromUri(item.uri))
            prepare()
            play()
        }
    }

    private fun showPlaylistDialog() {
        if (currentPlaylist.isEmpty()) {
            Toast.makeText(this, "اختر (موسيقى) أو (فيديو) أولاً لعرض الملفات", Toast.LENGTH_SHORT).show()
            return
        }
        val titles = currentPlaylist.map { item ->
            val prefix = if (item.isFromUsb) "USB  |  " else "داخلي  |  "
            prefix + item.title
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("قائمة الملفات (الفلاشة + الذاكرة الداخلية)")
            .setItems(titles) { _, index ->
                currentTrackIndex = index
                playCurrentTrack()
            }
            .show()
    }

    // === 10. الإعدادات ===
    private fun showSettingsDialog() {
        val themeMode = prefs.getInt("theme_mode", THEME_NIGHT)
        val themeLabel = when (themeMode) {
            THEME_DAY -> "نهاري"
            THEME_AUTO -> "تلقائي (حسب الوقت)"
            else -> "ليلي (الدارك)"
        }
        val captionDp = prefs.getInt("bezel_caption_dp", 38)
        val dimMaps = prefs.getBoolean("maps_night_dim", false)
        val autoLaunchMaps = prefs.getBoolean("auto_launch_maps_on_start", true)
        val isAnalog = prefs.getBoolean("clock_analog", false)
        val is24h = prefs.getBoolean("clock_24h", false)
        val autoPlayUsb = prefs.getBoolean("auto_play_usb", true)

        val options = arrayOf(
            "المظهر (الشاشة + البرواز): $themeLabel",
            "تفعيل صلاحية البرواز التغطية (العرض فوق التطبيقات)",
            "ضبط سمك تغطية الشريط العلوي للراديو والخرائط (حالياً ${captionDp}dp)",
            if (dimMaps) "تعتيم ليلي إضافي فوق الخريطة: مفعّل ✓" else "تعتيم ليلي إضافي فوق الخريطة: معطّل",
            "فتح إعدادات شاشة النظام (لتشغيل Dark Theme لجوجل ماب)",
            if (autoLaunchMaps) "تشغيل خرائط جوجل تلقائياً عند البدء: مفعّل ✓" else "تشغيل خرائط جوجل تلقائياً عند البدء: معطّل",
            "تعيين CarDash Pro كشاشة رئيسية للسيارة",
            if (isAnalog) "نوع الساعة: تغيير إلى رقمية مكبّرة (Digital)" else "نوع الساعة: تغيير إلى عقارب (Analog)",
            if (is24h) "نظام الوقت: تغيير إلى 12 ساعة (AM/PM)" else "نظام الوقت: تغيير إلى 24 ساعة",
            if (autoPlayUsb) "الفلاشة USB: التشغيل التلقائي عند التوصيل (مفعّل)" else "الفلاشة USB: التشغيل التلقائي عند التوصيل (معطّل)",
            "ربط مجلد الفلاشة USB يدوياً",
            "تحديد برنامج الراديو المحلي (FM) المدمج",
            "تحديد برنامج يوتيوب الافتراضي",
            "فتح خيارات المطور (النوافذ الحرة)"
        )

        AlertDialog.Builder(this)
            .setTitle("إعدادات شاشة السيارة (CarDash Pro v6)")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showThemeModeDialog()
                    1 -> requestOverlayPermission()
                    2 -> showCaptionHeightPickerDialog()
                    3 -> onMapsDarkDimToggle()
                    4 -> startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS))
                    5 -> {
                        prefs.edit().putBoolean("auto_launch_maps_on_start", !autoLaunchMaps).apply()
                        Toast.makeText(this, "تم تحديث التشغيل التلقائي لخرائط جوجل", Toast.LENGTH_SHORT).show()
                    }
                    6 -> openHomeAppSettings()
                    7 -> toggleClockStyle()
                    8 -> {
                        prefs.edit().putBoolean("clock_24h", !is24h).apply()
                        setupClockFromSettings()
                    }
                    9 -> {
                        prefs.edit().putBoolean("auto_play_usb", !autoPlayUsb).apply()
                        Toast.makeText(this, "تم تحديث التشغيل التلقائي للفلاشة", Toast.LENGTH_SHORT).show()
                    }
                    10 -> usbFolderPicker.launch(null)
                    11 -> showAppPickerDialog("اختر تطبيق الراديو المحلي المدمج", "fm_radio_package")
                    12 -> showAppPickerDialog("اختر تطبيق يوتيوب", "youtube_package")
                    13 -> openDeveloperOptions()
                }
            }
            .show()
    }

    private fun showCaptionHeightPickerDialog() {
        val values = arrayOf(30, 34, 38, 42, 46, 50)
        val labels = values.map { "${it}dp ${if (it == 38) "(الافتراضي)" else ""}" }.toTypedArray()
        val current = prefs.getInt("bezel_caption_dp", 38)
        val idx = values.indexOf(current).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle("ضبط ارتفاع تغطية الشريط الرمادي العلوي")
            .setSingleChoiceItems(labels, idx) { dialog, which ->
                prefs.edit().putInt("bezel_caption_dp", values[which]).apply()
                syncBezelOverlayStyle()
                dialog.dismiss()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showThemeModeDialog() {
        val items = arrayOf(
            "الوضع الليلي (الدارك)",
            "الوضع النهاري (فاتح للشمس)",
            "تلقائي (نهاري صباحاً وليلي مساءً)"
        )
        val current = prefs.getInt("theme_mode", THEME_NIGHT)
        AlertDialog.Builder(this)
            .setTitle("اختر المظهر النهاري / الليلي")
            .setSingleChoiceItems(items, current) { dialog, which ->
                prefs.edit().putInt("theme_mode", which).apply()
                applySelectedThemeMode(syncSystem = true)
                dialog.dismiss()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun openHomeAppSettings() {
        try {
            startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun showAppPickerDialog(title: String, prefKey: String) {
        if (installedApps.isEmpty()) return
        val names = installedApps.map { it.label }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(names) { _, index ->
                val chosen = installedApps[index]
                prefs.edit().putString(prefKey, chosen.packageName).apply()
                Toast.makeText(this, "تم الحفظ: ${chosen.label}", Toast.LENGTH_SHORT).show()
            }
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
        bezelOverlay.hideAllTemporarily()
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
