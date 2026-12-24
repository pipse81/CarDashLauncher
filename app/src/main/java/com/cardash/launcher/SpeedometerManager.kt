package com.cardash.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import kotlin.math.roundToInt

class SpeedometerManager(
    context: Context,
    private val onSpeedUpdate: (Int) -> Unit,
    private val onGpsStateChanged: (Boolean) -> Unit,
    private val onLocationReady: (Double, Double) -> Unit
) {
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private var lastWeatherUpdateMillis = 0L
    private var lastLat: Double? = null
    private var lastLon: Double? = null

    private val gpsListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            onGpsStateChanged(true)
            lastLat = location.latitude
            lastLon = location.longitude

            val speedKmh = if (location.hasSpeed()) (location.speed * 3.6f).roundToInt() else 0
            // Noise filter below 3 km/h to prevent idle GPS drift
            onSpeedUpdate(if (speedKmh < 3) 0 else speedKmh)

            val now = System.currentTimeMillis()
            if (now - lastWeatherUpdateMillis > 15 * 60 * 1000L) {
                lastWeatherUpdateMillis = now
                onLocationReady(location.latitude, location.longitude)
            }
        }

        override fun onProviderEnabled(provider: String) {
            onGpsStateChanged(true)
        }

        override fun onProviderDisabled(provider: String) {
            onGpsStateChanged(false)
            onSpeedUpdate(0)
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        try {
            val lastKnown = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            if (lastKnown != null) {
                lastLat = lastKnown.latitude
                lastLon = lastKnown.longitude
                lastWeatherUpdateMillis = System.currentTimeMillis()
                onLocationReady(lastKnown.latitude, lastKnown.longitude)
            }

            if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    1000L,
                    1f,
                    gpsListener
                )
            } else {
                onGpsStateChanged(false)
            }
        } catch (_: Exception) {
            onGpsStateChanged(false)
        }
    }

    fun getLastCoordinates(): Pair<Double, Double>? {
        val lat = lastLat
        val lon = lastLon
        return if (lat != null && lon != null) Pair(lat, lon) else null
    }

    fun stop() {
        try {
            locationManager.removeUpdates(gpsListener)
        } catch (_: Exception) {
        }
    }
}
