package com.cardash.launcher

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

data class RadioStation(
    val name: String,
    val frequencyMhz: Float,
    val streamUrl: String,
    val backupUrl: String = "",
    val subtitle: String,
    val isLockedPreset: Boolean = false
)

object RadioRepository {

    val defaultEgyptStations = listOf(
        RadioStation(
            name = "Quran Kareem — Cairo",
            frequencyMhz = 98.2f,
            streamUrl = "https://stream.radiojar.com/8s5u5tpdtwzuv",
            backupUrl = "https://n0e.radiojar.com/8s5u5tpdtwzuv",
            subtitle = "Cairo • 98.2 FM (Live)",
            isLockedPreset = true
        ),
        RadioStation(
            name = "Nogoum FM",
            frequencyMhz = 100.6f,
            streamUrl = "https://audio.nrpstream.com/listen/nogoumfm/radio.mp3",
            backupUrl = "https://nogoumfm.ice.infomaniak.ch/nogoumfm-128.mp3",
            subtitle = "Cairo • 100.6 FM",
            isLockedPreset = true
        ),
        RadioStation(
            name = "Nile FM",
            frequencyMhz = 104.2f,
            streamUrl = "https://audio.nrpstream.com/listen/nile_fm/radio.mp3",
            backupUrl = "https://nilefm.ice.infomaniak.ch/nilefm-128.mp3",
            subtitle = "Cairo • 104.2 FM",
            isLockedPreset = true
        ),
        RadioStation(
            name = "Radio 9090",
            frequencyMhz = 90.9f,
            streamUrl = "https://9090streaming.mobtada.com/9090FMEGYPT",
            backupUrl = "http://9090streaming.mobtada.com/9090FMEGYPT",
            subtitle = "Egypt • 90.9 FM",
            isLockedPreset = true
        ),
        RadioStation(
            name = "Mega FM",
            frequencyMhz = 92.7f,
            streamUrl = "https://nebula.shoutca.st/proxy/megafm?mp=/stream",
            backupUrl = "https://stream.radiojar.com/megafm",
            subtitle = "Cairo • 92.7 FM",
            isLockedPreset = true
        ),
        RadioStation(
            name = "Radio Hits",
            frequencyMhz = 88.2f,
            streamUrl = "https://stream.radiojar.com/0tpy1h0kxtzuv",
            backupUrl = "https://n0a.radiojar.com/0tpy1h0kxtzuv",
            subtitle = "Cairo • 88.2 FM",
            isLockedPreset = true
        ),
        RadioStation(
            name = "Nagham FM",
            frequencyMhz = 105.3f,
            streamUrl = "https://ahmsamir.radioca.st/stream",
            backupUrl = "https://stream.radiojar.com/naghamfm",
            subtitle = "Cairo • 105.3 FM",
            isLockedPreset = true
        ),
        RadioStation(
            name = "Shaabi FM",
            frequencyMhz = 95.0f,
            streamUrl = "https://radio95.radioca.st/stream/1/",
            backupUrl = "http://radio95.radioca.st/stream/1/",
            subtitle = "Cairo • 95.0 FM",
            isLockedPreset = true
        )
    )

    private val apiMirrors = listOf(
        "https://de1.api.radio-browser.info/json/stations/bycountrycodeexact/EG?hidebroken=true&order=votes&reverse=true&limit=30",
        "https://nl1.api.radio-browser.info/json/stations/bycountrycodeexact/EG?hidebroken=true&order=votes&reverse=true&limit=30",
        "https://at1.api.radio-browser.info/json/stations/bycountrycodeexact/EG?hidebroken=true&order=votes&reverse=true&limit=30"
    )

    suspend fun fetchLiveEgyptStations(): List<RadioStation> = withContext(Dispatchers.IO) {
        val merged = LinkedHashMap<String, RadioStation>()
        defaultEgyptStations.forEach { merged[it.name.lowercase()] = it }

        for (mirrorUrl in apiMirrors) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(mirrorUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 5000
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "CarDashPro/8.1 (Android)")
                }
                if (conn.responseCode != HttpURLConnection.HTTP_OK) continue

                val jsonText = conn.inputStream.bufferedReader().use { it.readText() }
                val arr = JSONArray(jsonText)
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    if (obj.optInt("lastcheckok", 1) == 0) continue
                    val rawName = obj.optString("name", "").trim()
                    val url = obj.optString("url_resolved", "").ifBlank { obj.optString("url", "") }.trim()
                    if (rawName.isBlank() || url.isBlank()) continue
                    if (!url.startsWith("http://") && !url.startsWith("https://")) continue

                    val cleanName = rawName.take(34)
                    val lower = cleanName.lowercase()

                    // Never overwrite locked official Egypt FM presets (keeps Cairo 98.2 FM exact!)
                    val duplicate = merged.values.any {
                        it.streamUrl == url || it.backupUrl == url || it.name.lowercase() == lower
                    }
                    if (duplicate) continue

                    if (merged.size < 22) {
                        val freq = extractFrequencyOrDefault(rawName, 88.0f + (i * 0.7f) % 19f)
                        val bitrate = obj.optInt("bitrate", 0)
                        val sub = if (bitrate > 0) "Live • ${bitrate}kbps" else "Egypt Live"
                        merged[lower] = RadioStation(
                            name = cleanName,
                            frequencyMhz = freq,
                            streamUrl = url,
                            subtitle = sub,
                            isLockedPreset = false
                        )
                    }
                }
                break
            } catch (_: Exception) {
            } finally {
                conn?.disconnect()
            }
        }

        merged.values.toList()
    }

    private fun extractFrequencyOrDefault(text: String, fallback: Float): Float {
        val match = Regex("""\b(8[7-9]|9\d|10[0-8])\.\d\b""").find(text)
        return match?.value?.toFloatOrNull() ?: ((fallback * 10).toInt() / 10f)
    }
}
