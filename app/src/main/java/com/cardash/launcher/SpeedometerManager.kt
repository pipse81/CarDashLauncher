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
    private val onLocationFix: (Location) -> Unit,
    private val onWeatherCoordinatesReady: (Double, Double) -> Unit
) {
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private var lastWeatherUpdateMillis = 0L
    private var lastLocation: Location? = null

    private val gpsListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            onGpsStateChanged(true)
            lastLocation = location
            onLocationFix(location)

            val speedKmh = if (location.hasSpeed()) (location.speed * 3.6f).roundToInt() else 0
            onSpeedUpdate(if (speedKmh < 3) 0 else speedKmh)

            val now = System.currentTimeMillis()
            if (now - lastWeatherUpdateMillis > 15 * 60 * 1000L) {
                lastWeatherUpdateMillis = now
                onWeatherCoordinatesReady(location.latitude, location.longitude)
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
                lastLocation = lastKnown
                onLocationFix(lastKnown)
                lastWeatherUpdateMillis = System.currentTimeMillis()
                onWeatherCoordinatesReady(lastKnown.latitude, lastKnown.longitude)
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
        val loc = lastLocation ?: return null
        return Pair(loc.latitude, loc.longitude)
    }

    fun getLastLocation(): Location? = lastLocation

    fun stop() {
        try {
            locationManager.removeUpdates(gpsListener)
        } catch (_: Exception) {
        }
    }
}
