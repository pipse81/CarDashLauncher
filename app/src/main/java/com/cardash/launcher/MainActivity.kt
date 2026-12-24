package com.cardash.launcher

import android.Manifest
import android.app.ActivityOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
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
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.LinearLayoutManager
import com.cardash.launcher.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var speedometerManager: SpeedometerManager
    private lateinit var appAdapter: AppSidebarAdapter
    private var exoPlayer: ExoPlayer? = null

    private var installedApps = listOf<AppItem>()
    private var currentPlaylist = listOf<LocalMediaItem>()
    private var currentTrackIndex = 0
    private var currentMediaIsVideo = false
    private var usbOnlyFilter = false
    private var isUsbConnected = false
    private var isNightDimmed = false
    private var isMapsPinned = false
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

    // لاختيار مجلد الفلاشة يدوياً كخيار احتياطي لأندرويد 11+ إذا منع النظام القراءة المباشرة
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

    // مستقبِل توصيل وفصل الفلاشة USB تلقائياً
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
                // Keep launcher active as car desktop
            }
        })

        setupClockFromSettings()
        restoreCachedWeather()
        setupSidebar()
        setupMapsButtons()
        setupMediaPlayer()
        setupSpeedAndWeather()
        registerUsbReceivers()
        requestNeededPermissions()
        updateLayoutForSplitScreen(isInMultiWindowMode)

        binding.btnSettings.setOnClickListener { showSettingsDialog() }
        binding.btnNightDim.setOnClickListener { toggleNightDim() }
        binding.btnQuickMaps.setOnClickListener {
            if (isInMultiWindowMode) {
                launchMapsAdjacentInSplitScreen()
            } else {
                launchGoogleMapsInLeftZone()
            }
        }
        binding.btnQuickMaps.setOnLongClickListener {
            isMapsPinned = !isMapsPinned
            updateFreeformStatusBadge()
            val msg = if (isMapsPinned) "تم تثبيت خرائط جوجل تلقائياً" else "تم إيقاف التثبيت التلقائي للخرائط"
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            true
        }
        binding.clockCard.setOnClickListener { toggleClockStyle() }
        binding.weatherCard.setOnClickListener { showInteractiveWeatherDialog() }
        binding.tvFreeformStatus.setOnClickListener { openDeveloperOptions() }
    }

    override fun onResume() {
        super.onResume()
        updateLayoutForSplitScreen(isInMultiWindowMode)
        updateFreeformStatusBadge()
        checkUsbAndUpdateBadge(autoLoadIfAttached = false)
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        updateLayoutForSplitScreen(isInMultiWindowMode)
    }

    private fun updateLayoutForSplitScreen(inSplitScreen: Boolean) {
        // في وضع تقسيم الشاشة الأصلي (Split-Screen)، خرائط جوجل تكون في النصف الأيسر
        // فيختفي مربع الخرائط داخل اللانشر ليتمدد الداشبورد والميديا والقائمة الجانبية على كامل النصف الأيمن
        binding.mapsZoneContainer.visibility = if (inSplitScreen) View.GONE else View.VISIBLE
        if (inSplitScreen) {
            isMapsPinned = false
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

    // === مراقبة الفلاشة USB تلقائياً ===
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
        if (isUsbConnected) {
            binding.btnUsbFilter.text = if (usbOnlyFilter) "USB فقط" else "USB ●"
            binding.btnUsbFilter.setTextColor(ContextCompat.getColor(this, R.color.accent_green))
        } else {
            usbOnlyFilter = false
            binding.btnUsbFilter.text = "USB ○"
            binding.btnUsbFilter.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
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

    // === محرك النوافذ الحرة + التثبيت التلقائي للخرائط + التوافق مع تقسيم الشاشة ===
    private fun isFreeformModeEnabled(): Boolean {
        return try {
            val freeform = Settings.Global.getInt(contentResolver, "enable_freeform_support", 0)
            val resizable = Settings.Global.getInt(contentResolver, "force_resizable_activities", 0)
            freeform == 1 && resizable == 1
        } catch (_: Exception) {
            false
        }
    }

    private fun updateFreeformStatusBadge() {
        if (isFreeformModeEnabled()) {
            val pinLabel = if (isMapsPinned) " | تثبيت الخرائط: نشط" else ""
            binding.tvFreeformStatus.text = "وضع النوافذ المتعددة (Freeform): مفعّل ✓$pinLabel"
            binding.tvFreeformStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_green))
        } else {
            binding.tvFreeformStatus.text = "تنبيه: فعّل (النوافذ الحرة + فرض تغيير الحجم)\nمن خيارات المطور ثم أعد تشغيل التابلت (اضغط هنا)"
            binding.tvFreeformStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_amber))
        }
    }

    private fun openDeveloperOptions() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun isAutoPinMapsEnabled(): Boolean {
        return prefs.getBoolean("auto_pin_maps", true)
    }

    /**
     * يعيد إظهار خرائط جوجل في القسم الأيسر تلقائياً فوق اللانشر عند التفاعل مع الميديا الداخلية
     * حتى لا تختفي الخرائط خلف شاشة اللانشر.
     */
    private fun resurfacePinnedMapsIfNeeded(delayMs: Long = 240L) {
        if (isInMultiWindowMode || !isMapsPinned || !isAutoPinMapsEnabled()) return
        mainHandler.postDelayed({
            if (!isInMultiWindowMode && isMapsPinned) {
                launchFreeformSingle("com.google.android.apps.maps", binding.mapsZoneContainer, silent = true)
            }
        }, delayMs)
    }

    /**
     * يفتح التطبيق المطلوب في النصف الأيمن أو مربع الميديا:
     * - في وضع تقسيم الشاشة (Split-Screen): يفتح التطبيق مباشرة داخل النصف الأيمن دون المساس بجوجل ماب باليسار.
     * - في وضع النوافذ الحرة (Freeform): يعيد إظهار خرائط جوجل في اليسار ثم يفتح التطبيق الجديد في اليمين ليبقيا ظاهرين معاً.
     */
    private fun launchAppInZone(pkgName: String, targetView: View) {
        val intent = packageManager.getLaunchIntentForPackage(pkgName)
        if (intent == null) {
            Toast.makeText(this, "التطبيق غير مثبت على التابلت", Toast.LENGTH_SHORT).show()
            return
        }

        // 1. إذا كان التابلت في وضع تقسيم الشاشة الأصلي (Split-Screen)
        if (isInMultiWindowMode) {
            if (pkgName == "com.google.android.apps.maps") {
                launchMapsAdjacentInSplitScreen()
            } else {
                // فتح التطبيق داخل نفس النصف (الأيمن) ليظل جوجل ماب مفتوحاً وثابتاً باليسار،
                // وعند إغلاقه بزر الرجوع يعود مباشرة إلى CarDash Pro
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    startActivity(intent)
                } catch (_: Exception) {
                }
            }
            return
        }

        // 2. إذا كنا نفتح خرائط جوجل نفسها
        if (pkgName == "com.google.android.apps.maps") {
            isMapsPinned = true
            updateFreeformStatusBadge()
            launchFreeformSingle(pkgName, binding.mapsZoneContainer, silent = false)
            return
        }

        // 3. فتح تطبيق آخر (راديو / يوتيوب / قائمة جانبية) مع الحفاظ على خرائط جوجل ظاهرة باليسار
        if (isMapsPinned && isAutoPinMapsEnabled() && isFreeformModeEnabled()) {
            // أولاً: إعادة رفع نافذة خرائط جوجل فوق اللانشر في القسم الأيسر
            launchFreeformSingle("com.google.android.apps.maps", binding.mapsZoneContainer, silent = true)
            // ثانياً: فتح التطبيق المطلوب في القسم الأيمن بعد 320 مللي ثانية ليظلا ظاهرين جنباً إلى جنب
            mainHandler.postDelayed({
                launchFreeformSingle(pkgName, targetView, silent = false)
            }, 320L)
        } else {
            launchFreeformSingle(pkgName, targetView, silent = false)
        }
    }

    private fun launchFreeformSingle(pkgName: String, targetView: View, silent: Boolean) {
        val intent = packageManager.getLaunchIntentForPackage(pkgName)
        if (intent == null) {
            if (!silent) Toast.makeText(this, "التطبيق غير مثبت على التابلت", Toast.LENGTH_SHORT).show()
            return
        }

        if (!silent && !isFreeformModeEnabled()) {
            Toast.makeText(
                this,
                "للتشغيل داخل هذا القسم: فعّل (النوافذ الحرة) من خيارات المطور وأعد تشغيل التابلت",
                Toast.LENGTH_LONG
            ).show()
        }

        val loc = IntArray(2)
        targetView.getLocationOnScreen(loc)
        val bounds = Rect(
            loc[0],
            loc[1],
            loc[0] + targetView.width,
            loc[1] + targetView.height
        )

        intent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                Intent.FLAG_ACTIVITY_NO_ANIMATION
        )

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
            startActivity(intent, bundle)
        } catch (_: Exception) {
            try {
                startActivity(intent)
            } catch (_: Exception) {
            }
        }
    }

    private fun launchMapsAdjacentInSplitScreen() {
        val mapsIntent = packageManager.getLaunchIntentForPackage("com.google.android.apps.maps")
        if (mapsIntent != null) {
            mapsIntent.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(mapsIntent)
        } else {
            Toast.makeText(this, "تطبيق خرائط جوجل غير مثبت على التابلت", Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchAppFullscreen(pkgName: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkgName)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val options = ActivityOptions.makeBasic()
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

    // === 1. القائمة الجانبية ===
    private fun setupSidebar() {
        appAdapter = AppSidebarAdapter(
            onAppClick = { app ->
                if (app.packageName == "com.google.android.apps.maps") {
                    launchAppInZone(app.packageName, binding.mapsZoneContainer)
                } else {
                    launchAppInZone(app.packageName, binding.dashboardContainer)
                }
            },
            onAppLongClick = { app ->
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

    // === 2. خرائط جوجل ===
    private fun setupMapsButtons() {
        binding.btnLaunchMapsSplit.setOnClickListener { launchGoogleMapsInLeftZone() }
        binding.btnLaunchMapsFull.setOnClickListener {
            isMapsPinned = false
            updateFreeformStatusBadge()
            launchAppFullscreen("com.google.android.apps.maps")
        }
    }

    private fun launchGoogleMapsInLeftZone() {
        launchAppInZone("com.google.android.apps.maps", binding.mapsZoneContainer)
    }

    // === 3. السرعة والطقس الطبيعي التفاعلي ===
    private fun setupSpeedAndWeather() {
        speedometerManager = SpeedometerManager(
            context = this,
            onSpeedUpdate = { speed ->
                binding.speedGaugeView.setSpeed(speed)
            },
            onGpsStateChanged = { active ->
                binding.tvGpsStatus.text = if (active) "GPS ●" else "GPS ○"
                val colorRes = if (active) R.color.accent_green else R.color.accent_amber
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
            }
        }
    }

    // === 4. الساعة المكبّرة (رقمي / أنالوج) ===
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

    // === 5. الوضع الليلي ===
    private fun toggleNightDim() {
        isNightDimmed = !isNightDimmed
        val lp = window.attributes
        lp.screenBrightness = if (isNightDimmed) 0.18f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
        binding.btnNightDim.isSelected = isNightDimmed
        resurfacePinnedMapsIfNeeded()
    }

    // === 6. مركز الميديا (راديو FM + موسيقى/فيديو داخلي وفلاشة USB + يوتيوب) ===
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
            currentMediaIsVideo = false
            selectMediaTab(binding.btnTabMusic)
            loadAndPlayLocalMedia(isVideo = false)
            resurfacePinnedMapsIfNeeded(350L)
        }

        binding.btnTabVideo.setOnClickListener {
            currentMediaIsVideo = true
            selectMediaTab(binding.btnTabVideo)
            loadAndPlayLocalMedia(isVideo = true)
            resurfacePinnedMapsIfNeeded(350L)
        }

        binding.btnTabYoutube.setOnClickListener {
            selectMediaTab(binding.btnTabYoutube)
            exoPlayer?.pause()
            openYoutubeInMediaBox()
        }

        binding.btnUsbFilter.setOnClickListener {
            if (isUsbConnected) {
                usbOnlyFilter = !usbOnlyFilter
                updateUsbButtonVisual()
                val msg = if (usbOnlyFilter) "عرض ملفات الفلاشة USB فقط" else "عرض ملفات الذاكرة الداخلية + الفلاشة"
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                loadAndPlayLocalMedia(isVideo = currentMediaIsVideo)
                resurfacePinnedMapsIfNeeded(350L)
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
            resurfacePinnedMapsIfNeeded()
        }

        binding.btnMediaNext.setOnClickListener {
            if (currentPlaylist.isNotEmpty()) {
                currentTrackIndex = (currentTrackIndex + 1) % currentPlaylist.size
                playCurrentTrack()
            }
            resurfacePinnedMapsIfNeeded()
        }

        binding.btnMediaPrev.setOnClickListener {
            if (currentPlaylist.isNotEmpty()) {
                currentTrackIndex = if (currentTrackIndex > 0) currentTrackIndex - 1 else currentPlaylist.lastIndex
                playCurrentTrack()
            }
            resurfacePinnedMapsIfNeeded()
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
            binding.tvNowPlaying.text = "الراديو المحلي (FM) يعمل داخل نافذة الميديا"
            launchAppInZone(radioPkg, getMediaTargetZone())
        } else {
            Toast.makeText(this, "اختر تطبيق الراديو المدمج من القائمة", Toast.LENGTH_LONG).show()
            showAppPickerDialog("اختر تطبيق الراديو المحلي (FM)", "fm_radio_package")
        }
    }

    private fun openYoutubeInMediaBox() {
        val savedYtPkg = prefs.getString("youtube_package", null) ?: "com.google.android.youtube"
        val intent = packageManager.getLaunchIntentForPackage(savedYtPkg)
        if (intent != null) {
            binding.tvNowPlaying.text = "يوتيوب يعمل داخل نافذة الميديا"
            launchAppInZone(savedYtPkg, getMediaTargetZone())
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
                resurfacePinnedMapsIfNeeded()
            }
            .show()
    }

    // === 7. الإعدادات ===
    private fun showSettingsDialog() {
        val isAnalog = prefs.getBoolean("clock_analog", false)
        val is24h = prefs.getBoolean("clock_24h", false)
        val fullRight = prefs.getBoolean("media_apps_full_right", false)
        val autoPlayUsb = prefs.getBoolean("auto_play_usb", true)
        val autoPinMaps = isAutoPinMapsEnabled()

        val options = arrayOf(
            if (autoPinMaps) "تثبيت خرائط جوجل تلقائياً فوق اللانشر: مفعّل ✓" else "تثبيت خرائط جوجل تلقائياً فوق اللانشر: معطّل",
            if (isAnalog) "نوع الساعة: تغيير إلى رقمية مكبّرة (Digital)" else "نوع الساعة: تغيير إلى عقارب (Analog)",
            if (is24h) "نظام الوقت: تغيير إلى 12 ساعة (AM/PM)" else "نظام الوقت: تغيير إلى 24 ساعة",
            if (autoPlayUsb) "الفلاشة USB: التشغيل التلقائي عند التوصيل (مفعّل)" else "الفلاشة USB: التشغيل التلقائي عند التوصيل (معطّل)",
            "ربط مجلد الفلاشة USB يدوياً (خيار احتياطي)",
            if (fullRight) "حجم نافذة الراديو ويوتيوب: تغيير إلى مربع الميديا فقط" else "حجم نافذة الراديو ويوتيوب: تغيير إلى النصف الأيمن بالكامل",
            "تحديد برنامج الراديو المحلي (FM) المدمج",
            "تحديد برنامج يوتيوب الافتراضي",
            "فتح خيارات المطور (لتفعيل النوافذ الحرة)",
            "تحديث قائمة التطبيقات وإعدادات النظام"
        )

        AlertDialog.Builder(this)
            .setTitle("إعدادات شاشة السيارة (CarDash Pro v3.2)")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        prefs.edit().putBoolean("auto_pin_maps", !autoPinMaps).apply()
                        if (autoPinMaps) isMapsPinned = false
                        updateFreeformStatusBadge()
                        Toast.makeText(this, "تم تحديث إعداد تثبيت الخرائط", Toast.LENGTH_SHORT).show()
                    }
                    1 -> toggleClockStyle()
                    2 -> {
                        prefs.edit().putBoolean("clock_24h", !is24h).apply()
                        setupClockFromSettings()
                    }
                    3 -> {
                        prefs.edit().putBoolean("auto_play_usb", !autoPlayUsb).apply()
                        Toast.makeText(this, "تم تحديث إعداد التشغيل التلقائي للفلاشة", Toast.LENGTH_SHORT).show()
                    }
                    4 -> usbFolderPicker.launch(null)
                    5 -> {
                        prefs.edit().putBoolean("media_apps_full_right", !fullRight).apply()
                        Toast.makeText(this, "تم تحديث حجم نافذة الراديو ويوتيوب", Toast.LENGTH_SHORT).show()
                    }
                    6 -> showAppPickerDialog("اختر تطبيق الراديو المحلي المدمج", "fm_radio_package")
                    7 -> showAppPickerDialog("اختر تطبيق يوتيوب", "youtube_package")
                    8 -> openDeveloperOptions()
                    9 -> {
                        loadInstalledApps()
                        startActivity(Intent(Settings.ACTION_SETTINGS))
                    }
                }
            }
            .show()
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
