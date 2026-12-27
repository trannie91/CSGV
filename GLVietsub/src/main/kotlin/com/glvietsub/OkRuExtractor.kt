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

class OkRuExtractor : ExtractorApi() {
    override val name = "OK.ru"
    override val mainUrl = "https://ok.ru"
    override val requiresReferer = false

    private val userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private fun cleanStreamUrl(raw: String): String {
        return raw
            .replace("\\u0026", "&")
            .replace("&amp;", "&")
            .replace("&quot;", "")
            .replace("\\/", "/")
            .trim()
    }

    private suspend fun pick1080pFromHls(hlsUrl: String): String? {
        return try {
            val content = app.get(
                hlsUrl,
                headers = mapOf(
                    "User-Agent" to userAgent,
                    "Referer" to "https://ok.ru/"
                )
            ).text
            if (!content.contains("#EXT-X-STREAM-INF")) return null

            val lines = content.lines()
            var bestUrl: String? = null
            var bestHeight = 0
            var hasSeparateAudio = false

            for (i in lines.indices) {
                val line = lines[i].trim()
                if (!line.startsWith("#EXT-X-STREAM-INF")) continue
                val nextLine = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") }?.trim() ?: continue

                val height = Regex("""RESOLUTION=\d+x(\d+)""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.get(1)?.toIntOrNull()
                    ?: Regex("""QUALITY=full""", RegexOption.IGNORE_CASE).let { if (it.containsMatchIn(line)) 1080 else 0 }

                if (height >= 1080 && height >= bestHeight) {
                    bestHeight = height
                    hasSeparateAudio = line.contains("AUDIO=", ignoreCase = true)
                    bestUrl = try {
                        URI(hlsUrl).resolve(nextLine).toString()
                    } catch (_: Throwable) {
                        nextLine
                    }
                }
            }

            if (bestUrl == null) return null
            if (hasSeparateAudio) hlsUrl else bestUrl
        } catch (_: Throwable) {
            null
        }
    }

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val cleanUrl = url.replace("&amp;", "&")
        val videoId = Regex("""(?:videoembed|/video/|/ok/)/?(\d+)""").find(cleanUrl)?.groupValues?.get(1)
        val targetUrl = if (!videoId.isNullOrEmpty()) {
            "https://ok.ru/videoembed/$videoId"
        } else if (cleanUrl.contains("videoembed")) {
            cleanUrl.split("?")[0]
        } else {
            cleanUrl
        }

        val html = try {
            app.get(
                targetUrl,
                headers = mapOf(
                    "User-Agent" to userAgent,
                    "Referer" to "https://ok.ru/"
                )
            ).text
        } catch (_: Throwable) {
            try {
                app.get(
                    targetUrl,
                    headers = mapOf(
                        "User-Agent" to userAgent,
                        "Referer" to (referer ?: "https://www.glvietsubz.com/")
                    )
                ).text
            } catch (_: Throwable) {
                ""
            }
        }

        if (html.isEmpty()) return

        var fullUrl: String? = null
        var hlsUrl: String? = null

        val optMatch = Regex("""data-options="([^"]+)"""").find(html)?.groupValues?.get(1)
            ?: Regex("""data-options='([^']+)'""").find(html)?.groupValues?.get(1)

        if (!optMatch.isNullOrEmpty()) {
            val decoded = optMatch
                .replace("&quot;", "\"")
                .replace("&#34;", "\"")
                .replace("&amp;", "&")

            // 1. Parse JSON chuẩn từ flashvars.metadata (loại bỏ lỗi escaped quotes)
            try {
                val root = JSONObject(decoded)
                val flashvars = root.optJSONObject("flashvars")
                val metaRaw = flashvars?.opt("metadata")
                val metadata = when (metaRaw) {
                    is JSONObject -> metaRaw
                    is String -> JSONObject(metaRaw)
                    else -> null
                }

                if (metadata != null) {
                    val videos = metadata.optJSONArray("videos")
                    if (videos != null) {
                        for (i in 0 until videos.length()) {
                            val item = videos.optJSONObject(i) ?: continue
                            val qName = item.optString("name").lowercase()
                            val vUrl = item.optString("url")
                            // CHỈ lấy chất lượng "full" (1080p FHD), loại bỏ hoàn toàn hd (720p), sd (480p), low, lowest, mobile
                            if ((qName == "full" || qName == "ultra" || qName == "quad") && vUrl.isNotEmpty()) {
                                fullUrl = vUrl
                                break
                            }
                        }
                    }

                    val hlsCandidate = metadata.optString("hlsManifestUrl")
                    if (hlsCandidate.isNotEmpty()) {
                        hlsUrl = hlsCandidate
                    }
                }
            } catch (_: Throwable) {
                // Fallback regex nếu cấu trúc JSON đặc biệt
                val fullM = Regex(""""name"\s*:\s*"full"\s*,\s*"url"\s*:\s*"([^"]+)"""").find(decoded)
                    ?: Regex(""""url"\s*:\s*"([^"]+)"\s*,\s*"name"\s*:\s*"full"""").find(decoded)
                if (fullM != null) {
                    fullUrl = fullM.groupValues[1]
                }

                val hlsM = Regex(""""hlsManifestUrl"\s*:\s*"([^"]+)"""").find(decoded)
                if (hlsM != null) {
                    hlsUrl = hlsM.groupValues[1]
                }
            }
        }

        // 1. Phát luồng 1080p FHD Direct MP4 từ máy chủ OK.ru (Độc quyền 1080p FHD)
        if (!fullUrl.isNullOrEmpty()) {
            val cleanedFull = cleanStreamUrl(fullUrl!!)
            callback.invoke(
                newExtractorLink(
                    source = name,
                    name = "Server OK (OK.ru) - 1080p FHD",
                    url = cleanedFull,
                    type = ExtractorLinkType.VIDEO
                ) {
                    this.quality = Qualities.P1080.value
                    this.referer = "https://ok.ru/"
                    this.headers = mapOf(
                        "Referer" to "https://ok.ru/",
                        "User-Agent" to userAgent
                    )
                }
            )
        }

        // 2. Chỉ phát luồng HLS nếu xác minh thực sự có biến thể >= 1080p FHD
        if (!hlsUrl.isNullOrEmpty()) {
            val cleanedHls = cleanStreamUrl(hlsUrl!!)
            val hls1080 = pick1080pFromHls(cleanedHls)
            if (!hls1080.isNullOrEmpty()) {
                callback.invoke(
                    newExtractorLink(
                        source = name,
                        name = "Server OK (OK.ru) - 1080p FHD (HLS)",
                        url = hls1080,
                        type = ExtractorLinkType.M3U8
                    ) {
                        this.quality = Qualities.P1080.value
                        this.referer = "https://ok.ru/"
                        this.headers = mapOf(
                            "Referer" to "https://ok.ru/",
                            "User-Agent" to userAgent
                        )
                    }
                )
            }
        }
    }
}
