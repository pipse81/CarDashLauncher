package com.cardash.launcher

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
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
import android.view.WindowManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewAssetLoader
import com.cardash.launcher.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
    private val mainHandler = Handler(Looper.getMainLooper())

    private var cachedInstalledAppsJson: String = "[]"
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var isPageReady = false
    private var isDayTheme = false
    private var hasAutoTriggeredSplit = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        ) {
            startNativeGps()
        }
    }

    // Native Android File & USB-C/OTG Picker for Music & Video tabs inside CarDash Ultra
    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = filePathCallback
        filePathCallback = null
        if (callback == null) return@registerForActivityResult

        if (result.resultCode != Activity.RESULT_OK || result.data == null) {
            callback.onReceiveValue(null)
            return@registerForActivityResult
        }

        val data = result.data!!
        val uris = mutableListOf<Uri>()
        val clipData = data.clipData
        if (clipData != null) {
            for (i in 0 until clipData.itemCount) {
                clipData.getItemAt(i).uri?.let { uris.add(it) }
            }
        } else {
            data.data?.let { uris.add(it) }
        }
        callback.onReceiveValue(if (uris.isNotEmpty()) uris.toTypedArray() else null)
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val connected = intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED ||
                intent?.action == Intent.ACTION_MEDIA_MOUNTED
            if (isPageReady) {
                mainHandler.post {
                    binding.webView.evaluateJavascript("window.onNativeUsbChanged && window.onNativeUsbChanged($connected);", null)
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

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.webView.canGoBack()) {
                    binding.webView.goBack()
                }
            }
        })

        // Preload installed Android apps & icons asynchronously on background thread
        preloadInstalledApps()

        setupWebView()
        registerUsbReceivers()
        requestNeededPermissions()
        applySystemBars(dayMode = false)

        // Auto-split with Google Maps on startup if Accessibility Service is enabled
        if (!isInMultiWindowMode && !hasAutoTriggeredSplit && CarSplitAccessibilityService.isEnabled()) {
            hasAutoTriggeredSplit = true
            mainHandler.postDelayed({
                if (!isFinishing && !isDestroyed && !isInMultiWindowMode) {
                    CarSplitAccessibilityService.startSplitWithGoogleMaps { }
                }
            }, 600L)
        }
    }

    override fun onResume() {
        super.onResume()
        binding.webView.onResume()
        CarSplitAccessibilityService.onMainActivityVisibilityChanged(visible = true, inSplit = isInMultiWindowMode)
        CarSplitAccessibilityService.setKeepScreenAwake(true)
        startNativeGps()
    }

    override fun onPause() {
        super.onPause()
        CarSplitAccessibilityService.onMainActivityVisibilityChanged(visible = false, inSplit = isInMultiWindowMode)
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        CarSplitAccessibilityService.onMainActivityVisibilityChanged(visible = true, inSplit = isInMultiWindowMode)
    }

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
        ws.userAgentString = ws.userAgentString + " CarDashUltraAndroid/5.0"

        binding.webView.setBackgroundColor(Color.parseColor("#060912"))
        binding.webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")

        binding.webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? {
                return assetLoader.shouldInterceptRequest(request.url)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                if (url.startsWith("https://appassets.androidplatform.net/")) return false
                // External links (e.g. Walk to My Car Google Maps link or YouTube search)
                if (url.startsWith("https://www.google.com/maps") || url.startsWith("comgooglemaps://")) {
                    try {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(intent)
                        return true
                    } catch (_: Exception) {
                    }
                }
                return false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                isPageReady = true
                // Push last known GPS immediately once page finishes loading
                pushLastKnownGps()
            }
        }

        binding.webView.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: GeolocationPermissions.Callback?
            ) {
                callback?.invoke(origin, true, false)
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback

                val acceptTypes = fileChooserParams?.acceptTypes ?: arrayOf("*/*")
                val mime = acceptTypes.firstOrNull { it.isNotBlank() } ?: "*/*"

                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = mime
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
                return try {
                    fileChooserLauncher.launch(intent)
                    true
                } catch (_: Exception) {
                    this@MainActivity.filePathCallback = null
                    false
                }
            }
        }

        binding.webView.loadUrl(ASSET_URL)
    }

    // === Native GPS Provider -> Pushes live speed, heading & coordinates directly into CarDash UI ===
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
        mainHandler.post {
            binding.webView.evaluateJavascript(js, null)
        }
    }

    // === Installed Android Apps Scanner (48x48 lightweight Base64 icons for Sidebar) ===
    private fun preloadInstalledApps() {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val pm = packageManager
                val intent = Intent(Intent.ACTION_MAIN, null).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                }
                val resolved = pm.queryIntentActivities(intent, 0)
                val seen = HashSet<String>()
                val items = resolved
                    .filter { it.activityInfo.packageName != packageName && seen.add(it.activityInfo.packageName) }
                    .map { ri ->
                        val label = ri.loadLabel(pm).toString()
                        val pkg = ri.activityInfo.packageName
                        val iconB64 = drawableToSmallBase64(ri.loadIcon(pm))
                        Triple(label, pkg, iconB64)
                    }
                    .sortedBy { it.first.lowercase() }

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
                        binding.webView.evaluateJavascript("if (typeof renderCustomSidebar === 'function') renderCustomSidebar();", null)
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

    // === Native System Bars + Night Mode Sync ===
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
                        Toast.makeText(this, "Use Recents -> Split Screen if auto-split is blocked.", Toast.LENGTH_LONG).show()
                    }
                }
            }
        } else {
            AlertDialog.Builder(this)
                .setTitle("Enable Auto Split-Screen")
                .setMessage(
                    "Enable 'CarDash Auto Split-Screen' in Android Accessibility once to:\n\n" +
                        "1. Open Google Maps & CarDash side-by-side in 1 tap.\n" +
                        "2. Keep the screen permanently awake while driving.\n" +
                        "3. Show the floating '⌂ Dash' button to return from any app."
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

    private fun registerUsbReceivers() {
        val usbFilter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(this, usbReceiver, usbFilter, ContextCompat.RECEIVER_EXPORTED)

        val mediaFilter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addDataScheme("file")
        }
        ContextCompat.registerReceiver(this, usbReceiver, mediaFilter, ContextCompat.RECEIVER_EXPORTED)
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
            unregisterReceiver(usbReceiver)
        } catch (_: Exception) {
        }
        try {
            locationManager.removeUpdates(gpsListener)
        } catch (_: Exception) {
        }
        binding.webView.destroy()
    }

    // === JavaScript <-> Native Android Bridge ===
    inner class AndroidBridge {
        @JavascriptInterface
        fun getInstalledAppsJson(): String = cachedInstalledAppsJson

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
    }
}
