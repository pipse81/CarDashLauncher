package com.cardash.launcher

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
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
    private var isNightDimmed = false

    private val prefs by lazy { getSharedPreferences("car_dash_prefs", MODE_PRIVATE) }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        ) {
            speedometerManager.start()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Keep screen awake continuously while driving
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableImmersiveFullscreen()

        // Keep launcher active on back press
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Intentionally consumed for Car Launcher mode
            }
        })

        setupClockFromSettings()
        restoreCachedWeather()
        setupSidebar()
        setupMapsButtons()
        setupMediaPlayer()
        setupSpeedAndWeather()
        requestNeededPermissions()
        updateLayoutForMultiWindow(isInMultiWindowMode)

        binding.btnSettings.setOnClickListener { showSettingsDialog() }
        binding.btnNightDim.setOnClickListener { toggleNightDim() }
        binding.btnQuickMaps.setOnClickListener { launchGoogleMapsSplit() }
        binding.clockCard.setOnClickListener { toggleClockStyle() }
        binding.weatherCard.setOnClickListener { forceWeatherRefresh() }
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

    // === 1. القائمة الجانبية لكل برامج التابلت ===
    private fun setupSidebar() {
        appAdapter = AppSidebarAdapter { app ->
            launchApp(app.packageName)
        }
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

    // === 2. خرائط جوجل وتقسيم الشاشة ===
    private fun setupMapsButtons() {
        binding.btnLaunchMapsSplit.setOnClickListener { launchGoogleMapsSplit() }
        binding.btnLaunchMapsFull.setOnClickListener { launchApp("com.google.android.apps.maps") }
    }

    private fun launchGoogleMapsSplit() {
        val mapsIntent = packageManager.getLaunchIntentForPackage("com.google.android.apps.maps")
        if (mapsIntent != null) {
            mapsIntent.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(mapsIntent)
        } else {
            Toast.makeText(this, "تطبيق خرائط جوجل غير مثبت على التابلت", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        updateLayoutForMultiWindow(isInMultiWindowMode)
    }

    private fun updateLayoutForMultiWindow(inMultiWindow: Boolean) {
        binding.mapsZoneContainer.visibility = if (inMultiWindow) View.GONE else View.VISIBLE
    }

    // === 3. السرعة ودرجة الحرارة اللحظية ===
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
        val cachedTemp = prefs.getString("cached_temp", null)
        val cachedDesc = prefs.getString("cached_weather_desc", null)
        if (cachedTemp != null && cachedDesc != null) {
            binding.tvTemperature.text = cachedTemp
            binding.tvWeatherStatus.text = cachedDesc
        }
    }

    private fun forceWeatherRefresh() {
        val coords = speedometerManager.getLastCoordinates()
        if (coords != null) {
            binding.tvWeatherStatus.text = "جاري التحديث..."
            fetchAndDisplayWeather(coords.first, coords.second)
        } else {
            Toast.makeText(this, "في انتظار إشارة الموقع (GPS)...", Toast.LENGTH_SHORT).show()
        }
    }

    private fun fetchAndDisplayWeather(lat: Double, lon: Double) {
        lifecycleScope.launch {
            val weather = WeatherManager.fetchTemperature(lat, lon)
            if (weather != null) {
                val tempStr = "${weather.tempC}°C"
                binding.tvTemperature.text = tempStr
                binding.tvWeatherStatus.text = weather.description
                prefs.edit()
                    .putString("cached_temp", tempStr)
                    .putString("cached_weather_desc", weather.description)
                    .apply()
            }
        }
    }

    // === 4. الساعة (رقمي / أنالوج) ===
    private fun setupClockFromSettings() {
        val isAnalog = prefs.getBoolean("clock_analog", false)
        binding.analogClock.visibility = if (isAnalog) View.VISIBLE else View.GONE
        binding.digitalClockContainer.visibility = if (isAnalog) View.GONE else View.VISIBLE
    }

    private fun toggleClockStyle() {
        val isAnalog = prefs.getBoolean("clock_analog", false)
        prefs.edit().putBoolean("clock_analog", !isAnalog).apply()
        setupClockFromSettings()
    }

    // === 5. خفض إضاءة الشاشة للقيادة الليلية ===
    private fun toggleNightDim() {
        isNightDimmed = !isNightDimmed
        val lp = window.attributes
        lp.screenBrightness = if (isNightDimmed) 0.18f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
        binding.btnNightDim.isSelected = isNightDimmed
    }

    // === 6. مركز الميديا (راديو FM محلي + موسيقى + فيديو + يوتيوب) ===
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
            openBuiltInFmRadio()
        }

        binding.btnTabMusic.setOnClickListener {
            selectMediaTab(binding.btnTabMusic)
            loadAndPlayLocalMedia(isVideo = false)
        }

        binding.btnTabVideo.setOnClickListener {
            selectMediaTab(binding.btnTabVideo)
            loadAndPlayLocalMedia(isVideo = true)
        }

        binding.btnTabYoutube.setOnClickListener {
            selectMediaTab(binding.btnTabYoutube)
            exoPlayer?.pause()
            openYoutubeApp()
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

    private fun openBuiltInFmRadio() {
        val savedRadioPkg = prefs.getString("fm_radio_package", null)
        val radioPkg = savedRadioPkg ?: installedApps.firstOrNull {
            val pkg = it.packageName.lowercase()
            val lbl = it.label.lowercase()
            pkg.contains("fmradio") || pkg.endsWith(".fm") || pkg.contains(".fm.") ||
                lbl.contains("fm") || lbl.contains("راديو") || lbl.contains("radio")
        }?.packageName

        if (radioPkg != null) {
            binding.tvNowPlaying.text = "جاري تشغيل الراديو المحلي المدمج (FM)..."
            launchApp(radioPkg)
        } else {
            Toast.makeText(this, "اختر تطبيق الراديو المدمج من القائمة", Toast.LENGTH_LONG).show()
            showAppPickerDialog("اختر تطبيق الراديو المحلي (FM)", "fm_radio_package")
        }
    }

    private fun openYoutubeApp() {
        val savedYtPkg = prefs.getString("youtube_package", null) ?: "com.google.android.youtube"
        val intent = packageManager.getLaunchIntentForPackage(savedYtPkg)
        if (intent != null) {
            binding.tvNowPlaying.text = "جاري فتح يوتيوب..."
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } else {
            Toast.makeText(this, "اختر تطبيق يوتيوب المثبت على الجهاز", Toast.LENGTH_LONG).show()
            showAppPickerDialog("اختر تطبيق يوتيوب", "youtube_package")
        }
    }

    private fun loadAndPlayLocalMedia(isVideo: Boolean) {
        lifecycleScope.launch(Dispatchers.IO) {
            val items = if (isVideo) {
                LocalMediaHelper.loadLocalVideo(this@MainActivity)
            } else {
                LocalMediaHelper.loadLocalAudio(this@MainActivity)
            }

            withContext(Dispatchers.Main) {
                if (items.isEmpty()) {
                    currentPlaylist = emptyList()
                    binding.tvNowPlaying.text = if (isVideo) {
                        "لا توجد ملفات فيديو في الذاكرة الداخلية"
                    } else {
                        "لا توجد ملفات موسيقى في الذاكرة الداخلية"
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
        binding.tvNowPlaying.text = "${currentTrackIndex + 1}/${currentPlaylist.size}  •  ${item.title}"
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
        val titles = currentPlaylist.map { it.title }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("اختر الملف للتشغيل")
            .setItems(titles) { _, index ->
                currentTrackIndex = index
                playCurrentTrack()
            }
            .show()
    }

    // === 7. الإعدادات ===
    private fun showSettingsDialog() {
        val isAnalog = prefs.getBoolean("clock_analog", false)
        val options = arrayOf(
            if (isAnalog) "نوع الساعة: تغيير إلى رقمية (Digital)" else "نوع الساعة: تغيير إلى عقارب (Analog)",
            "تحديد برنامج الراديو المحلي (FM) المدمج",
            "تحديد برنامج يوتيوب الافتراضي",
            "تحديث قائمة تطبيقات القائمة الجانبية",
            "إعدادات نظام أندرويد"
        )

        AlertDialog.Builder(this)
            .setTitle("إعدادات شاشة السيارة (CarDash Pro)")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> toggleClockStyle()
                    1 -> showAppPickerDialog("اختر تطبيق الراديو المحلي المدمج", "fm_radio_package")
                    2 -> showAppPickerDialog("اختر تطبيق يوتيوب", "youtube_package")
                    3 -> {
                        loadInstalledApps()
                        Toast.makeText(this, "تم تحديث القائمة الجانبية", Toast.LENGTH_SHORT).show()
                    }
                    4 -> startActivity(Intent(Settings.ACTION_SETTINGS))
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

    private fun launchApp(pkgName: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkgName)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } else {
            Toast.makeText(this, "التطبيق غير متاح على الجهاز", Toast.LENGTH_SHORT).show()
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
        speedometerManager.stop()
        exoPlayer?.release()
        exoPlayer = null
    }
}
