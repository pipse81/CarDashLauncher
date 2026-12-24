package com.cardash.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.location.Location
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import java.io.File

class EmbeddedMapHelper(
    private val context: Context,
    private val mapView: MapView
) {
    companion object {
        const val STYLE_OSM_ARABIC = 0
        const val STYLE_ESRI_STREETS = 1
        const val STYLE_ESRI_SATELLITE = 2

        /**
         * تهيئة مسار الكاش وهوية التطبيق قبل إنشاء MapView لمنع أي حظر أو تأخير في تحميل الخرائط.
         */
        fun preConfigureOsm(context: Context) {
            val osmConfig = Configuration.getInstance()
            osmConfig.userAgentValue = "CarDashProLauncher/5.1 (${context.packageName})"
            val baseDir = File(context.cacheDir, "osmdroid")
            val tileDir = File(baseDir, "tiles")
            if (!tileDir.exists()) tileDir.mkdirs()
            osmConfig.osmdroidBasePath = baseDir
            osmConfig.osmdroidTileCache = tileDir
            osmConfig.tileFileSystemCacheMaxBytes = 60L * 1024L * 1024L
            osmConfig.tileFileSystemCacheTrimBytes = 45L * 1024L * 1024L
            osmConfig.cacheMapTileCount = 12.toShort()
        }

        // خريطة طرق مجانية 100% بدون API Key (Esri World Street Map - ترتيب z/y/x)
        private val ESRI_STREETS_SOURCE = object : OnlineTileSourceBase(
            "EsriWorldStreetMap",
            2,
            19,
            256,
            "",
            arrayOf("https://server.arcgisonline.com/ArcGIS/rest/services/World_Street_Map/MapServer/tile/")
        ) {
            override fun getTileURLString(pMapTileIndex: Long): String {
                val z = MapTileIndex.getZoom(pMapTileIndex)
                val y = MapTileIndex.getY(pMapTileIndex)
                val x = MapTileIndex.getX(pMapTileIndex)
                return "$baseUrl$z/$y/$x"
            }
        }

        // خريطة قمر صناعي مجانية 100% بدون API Key (Esri World Imagery - ترتيب z/y/x)
        private val ESRI_SATELLITE_SOURCE = object : OnlineTileSourceBase(
            "EsriWorldImagery",
            2,
            18,
            256,
            "",
            arrayOf("https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/")
        ) {
            override fun getTileURLString(pMapTileIndex: Long): String {
                val z = MapTileIndex.getZoom(pMapTileIndex)
                val y = MapTileIndex.getY(pMapTileIndex)
                val x = MapTileIndex.getX(pMapTileIndex)
                return "$baseUrl$z/$y/$x"
            }
        }

        // فلتر ليلي كحلي احترافي يحافظ على تدرج ألوان الطرق والمياه والحدائق ويجعل الخلفية داكنة متطابقة مع اللانشر
        private val NIGHT_CAR_COLOR_FILTER = ColorMatrixColorFilter(
            ColorMatrix(
                floatArrayOf(
                    0.330f, -0.963f, -0.187f, 0f, 228f,
                    -0.490f, -0.143f, -0.187f, 0f, 234f,
                    -0.490f, -0.963f, 0.633f, 0f, 248f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )

        // تخفيف خفيف لسطوع القمر الصناعي في الوضع الليلي حتى لا يجهد العين
        private val NIGHT_SATELLITE_DIM_FILTER = ColorMatrixColorFilter(
            ColorMatrix(
                floatArrayOf(
                    0.68f, 0f, 0f, 0f, 0f,
                    0f, 0.70f, 0f, 0f, 0f,
                    0f, 0f, 0.78f, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
    }

    private var carMarker: Marker? = null
    private var lastPoint: GeoPoint = GeoPoint(30.0131, 31.2089)
    private var isFollowingCar = true
    private var mapStyle = STYLE_OSM_ARABIC
    private var isDayTheme = false

    fun initialize(dayTheme: Boolean, style: Int, savedLat: Double, savedLon: Double) {
        isDayTheme = dayTheme
        mapStyle = style
        lastPoint = GeoPoint(savedLat, savedLon)

        mapView.setMultiTouchControls(true)
        mapView.zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        mapView.minZoomLevel = 4.0
        mapView.maxZoomLevel = 19.0
        mapView.isTilesScaledToDpi = true

        applyMapAppearance(dayTheme, style)

        mapView.controller.setZoom(16.0)
        mapView.controller.setCenter(lastPoint)

        val marker = Marker(mapView).apply {
            position = lastPoint
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            icon = createCarArrowDrawable(dayTheme)
            isFlat = true
            infoWindow = null
        }
        carMarker = marker
        mapView.overlays.add(marker)
        mapView.invalidate()
    }

    fun applyMapAppearance(dayTheme: Boolean, style: Int) {
        isDayTheme = dayTheme
        mapStyle = style

        val tilesOverlay = mapView.overlayManager.tilesOverlay
        tilesOverlay.loadingBackgroundColor = Color.parseColor(if (dayTheme) "#E2E8F0" else "#090D16")
        tilesOverlay.loadingLineColor = Color.parseColor(if (dayTheme) "#CBD5E1" else "#1E293B")

        when (style) {
            STYLE_ESRI_SATELLITE -> {
                mapView.setTileSource(ESRI_SATELLITE_SOURCE)
                tilesOverlay.setColorFilter(if (dayTheme) null else NIGHT_SATELLITE_DIM_FILTER)
            }
            STYLE_ESRI_STREETS -> {
                mapView.setTileSource(ESRI_STREETS_SOURCE)
                tilesOverlay.setColorFilter(if (dayTheme) null else NIGHT_CAR_COLOR_FILTER)
            }
            else -> {
                // خريطة OpenStreetMap العربية المجانية بالكامل (صفر API Key)
                mapView.setTileSource(TileSourceFactory.MAPNIK)
                tilesOverlay.setColorFilter(if (dayTheme) null else NIGHT_CAR_COLOR_FILTER)
            }
        }

        carMarker?.icon = createCarArrowDrawable(dayTheme)
        mapView.invalidate()
    }

    fun updateCarLocation(location: Location) {
        val point = GeoPoint(location.latitude, location.longitude)
        lastPoint = point

        carMarker?.apply {
            position = point
            if (location.hasBearing() && location.speed > 1.2f) {
                rotation = -location.bearing
            }
        }

        if (isFollowingCar) {
            mapView.controller.animateTo(point)
            if (location.hasBearing() && location.speed > 2.2f) {
                mapView.mapOrientation = -location.bearing
            }
        }
        mapView.invalidate()
    }

    fun setFollowingCar(follow: Boolean) {
        isFollowingCar = follow
        if (follow) {
            mapView.controller.animateTo(lastPoint)
            if (mapView.zoomLevelDouble < 15.0) {
                mapView.controller.setZoom(16.0)
            }
        }
        mapView.invalidate()
    }

    fun isFollowing(): Boolean = isFollowingCar

    fun zoomIn() {
        mapView.controller.zoomIn()
    }

    fun zoomOut() {
        mapView.controller.zoomOut()
    }

    fun onResume() {
        mapView.onResume()
    }

    fun onPause() {
        mapView.onPause()
    }

    private fun createCarArrowDrawable(dayMode: Boolean): Drawable {
        val density = context.resources.displayMetrics.density
        val size = (44f * density).toInt().coerceAtLeast(44)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = size / 2f
        val cy = size / 2f

        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor(if (dayMode) "#330284C7" else "#4400E5FF")
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, size * 0.44f, haloPaint)

        val arrowPath = Path().apply {
            moveTo(cx, size * 0.14f)
            lineTo(size * 0.78f, size * 0.78f)
            lineTo(cx, size * 0.64f)
            lineTo(size * 0.22f, size * 0.78f)
            close()
        }

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 3f * density
            strokeJoin = Paint.Join.ROUND
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor(if (dayMode) "#0284C7" else "#00E5FF")
            style = Paint.Style.FILL
        }

        canvas.drawPath(arrowPath, strokePaint)
        canvas.drawPath(arrowPath, fillPaint)

        return BitmapDrawable(context.resources, bmp)
    }
}
