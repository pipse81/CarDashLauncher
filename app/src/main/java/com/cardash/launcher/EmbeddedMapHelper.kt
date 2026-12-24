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
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import java.io.File

class EmbeddedMapHelper(
    private val context: Context,
    private val mapView: MapView
) {
    companion object {
        /**
         * يجب استدعاء هذه الدالة قبل inflate/setContentView حتى يستخدم MapView كاش التطبيق الداخلي
         * وهوية User-Agent صحيحة على أندرويد 10+ بدون أي مشاكل في تحميل بلاطات الخريطة.
         */
        fun preConfigureOsm(context: Context) {
            val osmConfig = Configuration.getInstance()
            osmConfig.userAgentValue = "${context.packageName}/5.0"
            val baseDir = File(context.cacheDir, "osmdroid")
            val tileDir = File(baseDir, "tiles")
            if (!tileDir.exists()) tileDir.mkdirs()
            osmConfig.osmdroidBasePath = baseDir
            osmConfig.osmdroidTileCache = tileDir
            osmConfig.tileFileSystemCacheMaxBytes = 55L * 1024L * 1024L
            osmConfig.tileFileSystemCacheTrimBytes = 40L * 1024L * 1024L
            osmConfig.cacheMapTileCount = 12.toShort()
        }

        // خريطة HD ليلية أصلية (تشبه شاشات تسلا و CarPlay)
        private val CARTO_DARK_SOURCE = XYTileSource(
            "CartoDarkMatter",
            2,
            19,
            256,
            ".png",
            arrayOf(
                "https://a.basemaps.cartocdn.com/dark_all/",
                "https://b.basemaps.cartocdn.com/dark_all/",
                "https://c.basemaps.cartocdn.com/dark_all/"
            )
        )

        // خريطة HD نهارية أصلية صافية وواضحة تحت الشمس
        private val CARTO_VOYAGER_SOURCE = XYTileSource(
            "CartoVoyager",
            2,
            19,
            256,
            ".png",
            arrayOf(
                "https://a.basemaps.cartocdn.com/rastertiles/voyager/",
                "https://b.basemaps.cartocdn.com/rastertiles/voyager/",
                "https://c.basemaps.cartocdn.com/rastertiles/voyager/"
            )
        )

        // فلتر ليلي كحلي احترافي لخريطة OpenStreetMap العربية
        private val NIGHT_NAVY_COLOR_FILTER = ColorMatrixColorFilter(
            ColorMatrix(
                floatArrayOf(
                    -0.88f, 0f, 0f, 0f, 232f,
                    0f, -0.84f, 0f, 0f, 236f,
                    0f, 0f, -0.76f, 0f, 245f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
    }

    private var carMarker: Marker? = null
    private var lastPoint: GeoPoint = GeoPoint(30.0131, 31.2089)
    private var isFollowingCar = true
    private var useArabicOsmTiles = false
    private var isDayTheme = false

    fun initialize(dayTheme: Boolean, arabicOsm: Boolean, savedLat: Double, savedLon: Double) {
        isDayTheme = dayTheme
        useArabicOsmTiles = arabicOsm
        lastPoint = GeoPoint(savedLat, savedLon)

        mapView.setMultiTouchControls(true)
        mapView.zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        mapView.minZoomLevel = 4.0
        mapView.maxZoomLevel = 19.0
        mapView.isTilesScaledToDpi = true

        applyMapAppearance(dayTheme, arabicOsm)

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

    fun applyMapAppearance(dayTheme: Boolean, arabicOsm: Boolean) {
        isDayTheme = dayTheme
        useArabicOsmTiles = arabicOsm

        // منع ظهور خلفية رمادية فاتحة أثناء تحميل بلاطات الخريطة في الوضع الليلي
        val tilesOverlay = mapView.overlayManager.tilesOverlay
        tilesOverlay.loadingBackgroundColor = Color.parseColor(if (dayTheme) "#E2E8F0" else "#090D16")
        tilesOverlay.loadingLineColor = Color.parseColor(if (dayTheme) "#CBD5E1" else "#1E293B")

        if (arabicOsm) {
            mapView.setTileSource(TileSourceFactory.MAPNIK)
            tilesOverlay.setColorFilter(if (dayTheme) null else NIGHT_NAVY_COLOR_FILTER)
        } else {
            tilesOverlay.setColorFilter(null)
            mapView.setTileSource(if (dayTheme) CARTO_VOYAGER_SOURCE else CARTO_DARK_SOURCE)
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
