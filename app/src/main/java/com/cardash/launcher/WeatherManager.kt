package com.cardash.launcher

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.roundToInt

data class WeatherResult(
    val tempC: Int,
    val feelsLikeC: Int,
    val humidity: Int,
    val windKmh: Int,
    val weatherCode: Int,
    val isDay: Boolean,
    val description: String
)

object WeatherManager {
    suspend fun fetchTemperature(lat: Double, lon: Double): WeatherResult? = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            val urlStr = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,relative_humidity_2m,apparent_temperature,is_day,weather_code,wind_speed_10m" +
                "&timezone=auto"
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 6000
                requestMethod = "GET"
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return@withContext null

            val json = conn.inputStream.bufferedReader().use { it.readText() }
            val current = JSONObject(json).getJSONObject("current")
            val temp = current.getDouble("temperature_2m").roundToInt()
            val feelsLike = current.optDouble("apparent_temperature", temp.toDouble()).roundToInt()
            val humidity = current.optInt("relative_humidity_2m", 0)
            val wind = current.optDouble("wind_speed_10m", 0.0).roundToInt()
            val code = current.optInt("weather_code", 0)
            val isDay = current.optInt("is_day", 1) == 1

            WeatherResult(
                tempC = temp,
                feelsLikeC = feelsLike,
                humidity = humidity,
                windKmh = wind,
                weatherCode = code,
                isDay = isDay,
                description = mapWeatherCode(code, isDay)
            )
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun mapWeatherCode(code: Int, isDay: Boolean): String = when (code) {
        0 -> if (isDay) "Clear & Sunny" else "Clear Night"
        1, 2 -> "Partly Cloudy"
        3 -> "Overcast"
        45, 48 -> "Foggy"
        51, 53, 55 -> "Light Drizzle"
        61, 63, 65 -> "Rain"
        71, 73, 75 -> "Snow"
        80, 81, 82 -> "Rain Showers"
        95, 96, 99 -> "Thunderstorm"
        else -> "Mild Weather"
    }
}
