package com.glvietsub

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.json.JSONObject
import java.net.URI

class DailymotionExtractor : ExtractorApi() {
    override val name = "Dailymotion"
    override val mainUrl = "https://www.dailymotion.com"
    override val requiresReferer = false

    private val userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private fun extractVideoId(url: String): String? {
        val clean = url.replace("&amp;", "&")
        return Regex("""[?&]video=([a-zA-Z0-9]+)""").find(clean)?.groupValues?.get(1)
            ?: Regex("""(?:video|embed/video)/([a-zA-Z0-9]+)""").find(clean)?.groupValues?.get(1)
            ?: Regex("""dai\.ly/([a-zA-Z0-9]+)""").find(clean)?.groupValues?.get(1)
    }

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val videoId = extractVideoId(url) ?: return
        val metadataApiUrl = "https://www.dailymotion.com/player/metadata/video/$videoId"

        val metadataResponse = try {
            app.get(
                metadataApiUrl,
                headers = mapOf(
                    "User-Agent" to userAgent,
                    "Referer" to "https://www.dailymotion.com/"
                )
            ).text
        } catch (_: Throwable) {
            return
        }

        try {
            val masterM3u8Url = try {
                val json = JSONObject(metadataResponse)
                val autoArr = json.optJSONObject("qualities")?.optJSONArray("auto")
                autoArr?.optJSONObject(0)?.optString("url")?.ifEmpty { null }
            } catch (_: Throwable) {
                null
            } ?: Regex(""""url"\s*:\s*"([^"]+\.m3u8[^"]*)"""").find(metadataResponse)?.groupValues?.get(1)
                ?: return

            val cleanMasterUrl = masterM3u8Url.replace("\\/", "/").replace("&amp;", "&")

            val m3u8Content = try {
                app.get(
                    cleanMasterUrl,
                    headers = mapOf(
                        "User-Agent" to userAgent,
                        "Referer" to "https://www.dailymotion.com/"
                    )
                ).text
            } catch (_: Throwable) {
                return
            }

            if (m3u8Content.isEmpty() || !m3u8Content.contains("#EXT-X-STREAM-INF")) return

            val lines = m3u8Content.lines()
            var best1080pUrl: String? = null
            var bestHeight = 0
            var hasSeparateAudio = false

            // CHỈ nhận biến thể có độ phân giải thực tế >= 1080p FHD (loại bỏ hoàn toàn 380p/480p/720p)
            for (i in lines.indices) {
                val line = lines[i].trim()
                if (!line.startsWith("#EXT-X-STREAM-INF")) continue
                val nextUrl = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") }?.trim() ?: continue

                val height = Regex("""RESOLUTION=\d+x(\d+)""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.get(1)?.toIntOrNull()
                    ?: Regex("""NAME="(\d{3,4})"""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.get(1)?.toIntOrNull()
                    ?: 0

                if (height >= 1080 && height >= bestHeight) {
                    bestHeight = height
                    hasSeparateAudio = line.contains("AUDIO=", ignoreCase = true)
                    best1080pUrl = try {
                        URI(cleanMasterUrl).resolve(nextUrl).toString()
                    } catch (_: Throwable) {
                        nextUrl
                    }
                }
            }

            // Không có biến thể >= 1080p -> bỏ qua hoàn toàn, không phát luồng thấp giả nhãn 1080p
            val finalUrl = when {
                best1080pUrl == null -> return
                hasSeparateAudio -> cleanMasterUrl
                else -> best1080pUrl
            }

            callback.invoke(
                newExtractorLink(
                    source = name,
                    name = "Server DL (Dailymotion) - 1080p FHD",
                    url = finalUrl,
                    type = ExtractorLinkType.M3U8
                ) {
                    this.quality = Qualities.P1080.value
                    this.referer = "https://www.dailymotion.com/"
                    this.headers = mapOf(
                        "Referer" to "https://www.dailymotion.com/",
                        "User-Agent" to userAgent
                    )
                }
            )
        } catch (_: Throwable) {}
    }
}
