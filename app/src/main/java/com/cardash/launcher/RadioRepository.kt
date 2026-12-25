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
    val subtitle: String
)

object RadioRepository {

    val defaultEgyptStations = listOf(
        RadioStation(
            name = "Quran Kareem Radio",
            frequencyMhz = 98.2f,
            streamUrl = "https://n0e.radiojar.com/8s5u5tpdtwzuv",
            backupUrl = "https://stream.radiojar.com/8s5u5tpdtwzuv",
            subtitle = "Cairo • 98.2 FM"
        ),
        RadioStation(
            name = "Nogoum FM",
            frequencyMhz = 100.6f,
            streamUrl = "https://audio.nrpstream.com/listen/nogoumfm/radio.mp3",
            backupUrl = "https://nogoumfm.ice.infomaniak.ch/nogoumfm-128.mp3",
            subtitle = "Cairo • 100.6 FM"
        ),
        RadioStation(
            name = "Nile FM",
            frequencyMhz = 104.2f,
            streamUrl = "https://audio.nrpstream.com/listen/nile_fm/radio.mp3",
            backupUrl = "https://nilefm.ice.infomaniak.ch/nilefm-128.mp3",
            subtitle = "Cairo • 104.2 FM"
        ),
        RadioStation(
            name = "Radio 9090",
            frequencyMhz = 90.9f,
            streamUrl = "https://9090streaming.mobtada.com/9090FMEGYPT",
            backupUrl = "http://9090streaming.mobtada.com/9090FMEGYPT",
            subtitle = "Egypt • 90.9 FM"
        ),
        RadioStation(
            name = "Mega FM",
            frequencyMhz = 92.7f,
            streamUrl = "https://nebula.shoutca.st/proxy/megafm?mp=/stream",
            backupUrl = "https://stream.radiojar.com/megafm",
            subtitle = "Cairo • 92.7 FM"
        ),
        RadioStation(
            name = "Radio Hits",
            frequencyMhz = 88.2f,
            streamUrl = "https://stream.radiojar.com/0tpy1h0kxtzuv",
            backupUrl = "https://n0a.radiojar.com/0tpy1h0kxtzuv",
            subtitle = "Cairo • 88.2 FM"
        ),
        RadioStation(
            name = "Nagham FM",
            frequencyMhz = 105.3f,
            streamUrl = "https://ahmsamir.radioca.st/stream",
            backupUrl = "https://stream.radiojar.com/naghamfm",
            subtitle = "Cairo • 105.3 FM"
        ),
        RadioStation(
            name = "Shaabi FM",
            frequencyMhz = 95.0f,
            streamUrl = "https://radio95.radioca.st/stream/1/",
            backupUrl = "http://radio95.radioca.st/stream/1/",
            subtitle = "Cairo • 95.0 FM"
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
                    setRequestProperty("User-Agent", "CarDashPro/8.0 (Android)")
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

                    val freq = extractFrequencyOrDefault(rawName, 88.0f + (i * 0.7f) % 19f)
                    val cleanName = rawName.take(34)
                    val bitrate = obj.optInt("bitrate", 0)
                    val sub = if (bitrate > 0) "Live • ${bitrate}kbps" else "Egypt Live"

                    val lower = cleanName.lowercase()
                    val matchingKey = merged.keys.firstOrNull { key ->
                        (key.contains("quran") && (lower.contains("quran") || lower.contains("قرآن") || lower.contains("قران") || lower.contains("98.2"))) ||
                            (key.contains("nogoum") && (lower.contains("nogoum") || lower.contains("نجوم") || lower.contains("100.6"))) ||
                            (key.contains("nile") && (lower.contains("nile fm") || lower.contains("النيل") || lower.contains("104.2"))) ||
                            (key.contains("9090") && lower.contains("9090")) ||
                            (key.contains("mega") && (lower.contains("mega") || lower.contains("ميجا") || lower.contains("92.7"))) ||
                            (key.contains("nagham") && (lower.contains("nagham") || lower.contains("نغم") || lower.contains("105.3"))) ||
                            (key.contains("hits") && (lower.contains("hits") || lower.contains("هيتس") || lower.contains("88.2"))) ||
                            (key.contains("shaabi") && (lower.contains("shaabi") || lower.contains("شعبي") || lower.contains("شعبى") || lower.contains("95.0")))
                    }
                    if (matchingKey != null) {
                        val existing = merged[matchingKey]!!
                        merged[matchingKey] = existing.copy(
                            streamUrl = url,
                            backupUrl = existing.streamUrl
                        )
                    } else if (merged.size < 22) {
                        merged[lower] = RadioStation(
                            name = cleanName,
                            frequencyMhz = freq,
                            streamUrl = url,
                            subtitle = sub
                        )
                    }
                }
                // Succeeded on this mirror, no need to query others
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
