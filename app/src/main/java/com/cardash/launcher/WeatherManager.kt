package com.cardash.launcher

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.roundToInt

data class WeatherResult(val tempC: Int, val description: String)

object WeatherManager {
    suspend fun fetchTemperature(lat: Double, lon: Double): WeatherResult? = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            val urlStr = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current_weather=true"
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 6000
                requestMethod = "GET"
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return@withContext null

            val json = conn.inputStream.bufferedReader().use { it.readText() }
            val current = JSONObject(json).getJSONObject("current_weather")
            val temp = current.getDouble("temperature").roundToInt()
            val code = current.getInt("weathercode")
            WeatherResult(temp, mapWeatherCode(code))
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun mapWeatherCode(code: Int): String = when (code) {
        0 -> "سماء صافية"
        1, 2, 3 -> "غائم جزئياً"
        45, 48 -> "شبورة / ضباب"
        51, 53, 55, 61, 63, 65 -> "أمطار"
        71, 73, 75 -> "ثلوج"
        80, 81, 82 -> "زخات مطر"
        95, 96, 99 -> "عواصف رعدية"
        else -> "طقس معتدل"
    }
}
