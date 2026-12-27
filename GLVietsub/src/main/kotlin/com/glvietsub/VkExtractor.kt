package com.glvietsub

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import java.net.URI

class VkExtractor : ExtractorApi() {
    override val name = "VK"
    override val mainUrl = "https://vk.com"
    override val requiresReferer = false

    private val userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private fun cleanVkUrl(raw: String): String {
        return raw
            .replace("\\u0026", "&")
            .replace("&amp;", "&")
            .replace("&quot;", "")
            .replace("\\/", "/")
            .trim()
    }

    private suspend fun pick1080pFromHls(hlsUrl: String): Pair<String, Int>? {
        return try {
            val content = app.get(
                hlsUrl,
                headers = mapOf(
                    "User-Agent" to userAgent,
                    "Referer" to "https://vk.com/"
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
            Pair(if (hasSeparateAudio) hlsUrl else bestUrl, bestHeight)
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
        val cleanInput = url.replace("&amp;", "&")
            .replace("vkvideo.ru", "vk.com")
            .replace("vk.ru", "vk.com")

        // Trích xuất oid, id và hash (giữ nguyên hash nếu có)
        val queryOid = Regex("""[?&]oid=(-?\d+)""").find(cleanInput)?.groupValues?.get(1)
        val queryId = Regex("""[?&]id=(\d+)""").find(cleanInput)?.groupValues?.get(1)
        val queryHash = Regex("""[?&]hash=([a-zA-Z0-9]+)""").find(cleanInput)?.groupValues?.get(1)
        val pathMatch = Regex("""video(-?\d+)_(\d+)""").find(cleanInput)

        val oid = queryOid ?: pathMatch?.groupValues?.get(1)
        val id = queryId ?: pathMatch?.groupValues?.get(2)

        var response = ""

        // 1. Ưu tiên gọi API nội bộ al_video.php?act=show (vì video_ext.php mới của VK chuyển sang BFF SPA không còn nhúng url1080)
        if (!oid.isNullOrEmpty() && !id.isNullOrEmpty()) {
            val videoKey = "${oid}_${id}"
            val formData = mutableMapOf(
                "al" to "1",
                "autoplay" to "1",
                "list" to "",
                "module" to "direct",
                "video" to videoKey
            )
            if (!queryHash.isNullOrEmpty()) {
                formData["hash"] = queryHash
            }

            response = try {
                app.post(
                    "https://vk.com/al_video.php?act=show",
                    headers = mapOf(
                        "User-Agent" to userAgent,
                        "Content-Type" to "application/x-www-form-urlencoded",
                        "X-Requested-With" to "XMLHttpRequest",
                        "Referer" to "https://vk.com/video$videoKey"
                    ),
                    data = formData
                ).text
            } catch (_: Throwable) {
                ""
            }
        }

        // 2. Dự phòng gọi video_ext.php (giữ nguyên hash) nếu al_video.php không trả về dữ liệu
        if (response.isEmpty() || (!response.contains("url1080") && !response.contains("url1440") && !response.contains("url2160") && !response.contains(".m3u8"))) {
            val extUrl = if (!oid.isNullOrEmpty() && !id.isNullOrEmpty()) {
                buildString {
                    append("https://vk.com/video_ext.php?oid=").append(oid).append("&id=").append(id)
                    if (!queryHash.isNullOrEmpty()) append("&hash=").append(queryHash)
                }
            } else {
                cleanInput
            }

            response = try {
                app.get(
                    extUrl,
                    headers = mapOf(
                        "User-Agent" to userAgent,
                        "Referer" to (referer ?: "https://www.glvietsubz.com/")
                    )
                ).text
            } catch (_: Throwable) {
                return
            }
        }

        if (response.isEmpty() || response.contains("Video not found") || response.contains("Access denied")) {
            return
        }

        // 1. Quét tìm luồng MP4 chất lượng >= 1080p FHD (loại bỏ hoàn toàn url720/url480/url360/url240)
        val highQualities = listOf(
            Triple("url2160", "4K UHD", Qualities.P2160.value),
            Triple("url1440", "1440p QHD", Qualities.P1440.value),
            Triple("url1080", "1080p FHD", Qualities.P1080.value)
        )

        var emittedDirect = false
        for ((key, label, qVal) in highQualities) {
            val match = Regex("""["']$key["']\s*[:=]\s*["'](https?[^"']+)["']""").find(response)?.groupValues?.get(1)
                ?: Regex("""\\?"$key\\?"\s*:\s*\\?"(https?[^"\\]+)\\?""").find(response)?.groupValues?.get(1)
            if (!match.isNullOrEmpty()) {
                val videoUrl = cleanVkUrl(match)
                callback.invoke(
                    newExtractorLink(
                        source = name,
                        name = "Server VK - $label",
                        url = videoUrl,
                        type = ExtractorLinkType.VIDEO
                    ) {
                        this.quality = qVal
                        this.referer = "https://vk.com/"
                        this.headers = mapOf(
                            "Referer" to "https://vk.com/",
                            "User-Agent" to userAgent
                        )
                    }
                )
                emittedDirect = true
                break
            }
        }

        // 2. Chỉ phát luồng HLS m3u8 nếu xác minh thực sự có biến thể >= 1080p FHD
        val hlsMatch = Regex("""["']hls["']\s*[:=]\s*["'](https?[^"']+\.m3u8[^"']*)["']""").find(response)?.groupValues?.get(1)
            ?: Regex("""https?://[^\s'"]+\.m3u8[^\s'"]*""").find(response)?.value

        if (!hlsMatch.isNullOrEmpty()) {
            val hlsUrl = cleanVkUrl(hlsMatch)
            val picked = pick1080pFromHls(hlsUrl)
            if (picked != null) {
                val (finalHlsUrl, height) = picked
                val qLabel = when {
                    height >= 2160 -> "4K UHD"
                    height >= 1440 -> "1440p QHD"
                    else -> "1080p FHD"
                }
                val qVal = when {
                    height >= 2160 -> Qualities.P2160.value
                    height >= 1440 -> Qualities.P1440.value
                    else -> Qualities.P1080.value
                }
                callback.invoke(
                    newExtractorLink(
                        source = name,
                        name = "Server VK - $qLabel (HLS)",
                        url = finalHlsUrl,
                        type = ExtractorLinkType.M3U8
                    ) {
                        this.quality = qVal
                        this.referer = "https://vk.com/"
                        this.headers = mapOf(
                            "Referer" to "https://vk.com/",
                            "User-Agent" to userAgent
                        )
                    }
                )
            } else if (!emittedDirect) {
                // Không có biến thể >= 1080p -> loại bỏ hoàn toàn
                return
            }
        }
    }
}
