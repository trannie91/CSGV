package com.glvietsub

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.Normalizer

class GLVietsubProvider : MainAPI() {
    override var mainUrl = "https://www.glvietsubz.com"
    override var name = "GLVietsub"
    override val hasMainPage = true
    override var lang = "vi"
    override val hasQuickSearch = true
    override val supportedTypes = setOf(
        TvType.TvSeries,
        TvType.AsianDrama
    )

    // Chỉ lấy đúng duy nhất Catalog Phim BL theo yêu cầu
    override val mainPage = mainPageOf(
        "the-loai/phim-bl-dam-my" to "Phim BL (Đam Mỹ)"
    )

    private val userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private fun normalizeDomain(url: String): String {
        val trimmed = url.trim().replace("&amp;", "&")
        if (trimmed.isEmpty()) return ""
        return trimmed
            .replace(Regex("""^https?://(?:www\.)?glvietsubz\.net""", RegexOption.IGNORE_CASE), mainUrl)
            .let { if (it.startsWith("//")) "https:$it" else it }
    }

    private fun cleanTitle(str: String): String {
        return str
            .replace(Regex("""^\[+|\]+$"""), "")
            .replace("&#39;", "'")
            .replace("&#8211;", "–")
            .replace("&#8212;", "—")
            .replace("&#8216;", "'")
            .replace("&#8217;", "'")
            .replace("&#8220;", "“")
            .replace("&#8221;", "”")
            .replace("&amp;", "&")
            .replace("&#038;", "&")
            .replace("&quot;", "\"")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace(Regex("""<[^>]+>"""), "")
            .trim()
    }

    private fun removeDiacritics(input: String): String {
        val normalized = Normalizer.normalize(input, Normalizer.Form.NFD)
        return normalized
            .replace(Regex("""\p{InCombiningDiacriticalMarks}+"""), "")
            .replace("đ", "d")
            .replace("Đ", "D")
            .lowercase()
            .trim()
    }

    private fun enhancePoster(url: String): String {
        if (url.isEmpty() || url.startsWith("data:image")) return ""
        val poster = normalizeDomain(url)
        return fixUrl(poster)
    }

    private fun extractPoster(element: Element): String {
        val img = element.selectFirst("img") ?: if (element.tagName() == "img") element else null
        var poster = ""

        if (img != null) {
            val candidates = listOf(
                img.attr("data-src"),
                img.attr("data-lazy-src"),
                img.attr("data-original"),
                img.attr("data-srcset"),
                img.attr("srcset"),
                img.attr("src")
            )

            for (cand in candidates) {
                val trimmed = cand.trim()
                if (trimmed.isNotEmpty() && !trimmed.startsWith("data:image") && !trimmed.contains("blank.gif") && !trimmed.contains("placeholder")) {
                    poster = if (trimmed.contains(",")) {
                        trimmed.split(",").lastOrNull()?.trim()?.split(" ")?.firstOrNull() ?: ""
                    } else if (trimmed.contains(" ")) {
                        trimmed.split(" ").firstOrNull() ?: ""
                    } else {
                        trimmed
                    }
                    if (poster.isNotEmpty() && !poster.startsWith("data:image")) break
                }
            }
        }

        return enhancePoster(poster)
    }

    private fun getBaseOrigin(url: String): String {
        return try {
            val uri = URI(url)
            if (!uri.scheme.isNullOrEmpty() && !uri.host.isNullOrEmpty()) {
                "${uri.scheme}://${uri.host}"
            } else {
                mainUrl
            }
        } catch (_: Throwable) {
            mainUrl
        }
    }

    private fun parseMovieCard(art: Element): SearchResponse? {
        val linkEl = art.selectFirst("a[href*='/phim-bo/'], a[href*='/phim/'], a") ?: return null
        val href = normalizeDomain(fixUrl(linkEl.attr("href")))
        if (href.isEmpty() || href == "$mainUrl/" || href.contains("/the-loai/") || href.contains("/quoc-gia/") || href.contains("/tu-khoa/")) {
            return null
        }

        val rawTitle = art.selectFirst(".dtinfo-title a, .data h3, h3 a, h4 a, .title a")?.text()?.trim()
            ?.ifEmpty { null }
            ?: art.selectFirst("img")?.attr("alt")?.trim()?.ifEmpty { null }
            ?: return null

        val title = cleanTitle(rawTitle)
        if (title.isEmpty()) return null
        val poster = extractPoster(art)
        val epsSeries = art.selectFirst(".epseries, .quality, .wextra b")?.text()?.trim() ?: ""

        return newTvSeriesSearchResponse(title, href, TvType.AsianDrama) {
            this.posterUrl = poster
            if (epsSeries.isNotEmpty()) {
                this.quality = SearchQuality.HD
            }
        }
    }

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val catalogPath = request.data.ifEmpty { "the-loai/phim-bl-dam-my" }
        val targetUrl = if (page <= 1) {
            "$mainUrl/$catalogPath"
        } else {
            "$mainUrl/$catalogPath/page/$page"
        }

        val items = mutableListOf<SearchResponse>()
        var hasNext = false

        try {
            val doc = app.get(
                targetUrl,
                headers = mapOf(
                    "User-Agent" to userAgent,
                    "Referer" to "$mainUrl/"
                )
            ).document

            // Chỉ chọn bài viết trong lưới phim chính (tránh lấy nhầm widget sidebar .w_item_b)
            val articles = doc.select("article.item, .items article.item")
            for (art in articles) {
                parseMovieCard(art)?.let { items.add(it) }
            }

            val pagination = doc.selectFirst(".pagination")
            if (pagination != null) {
                val nextLink = pagination.selectFirst("a.arrow_pag, a:contains(Sau), a.inactive[href*='/page/${page + 1}']")
                hasNext = nextLink != null
            } else {
                hasNext = items.size >= 20
            }
        } catch (_: Throwable) {}

        val distinctItems = items.distinctBy { it.url }

        return newHomePageResponse(
            listOf(
                HomePageList(
                    name = request.name,
                    list = distinctItems,
                    isHorizontalImages = false
                )
            ),
            hasNext = hasNext
        )
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> {
        return search(query)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty()) return emptyList()

        val results = mutableListOf<SearchResponse>()
        val normalizedQuery = removeDiacritics(trimmedQuery)
        val keywords = normalizedQuery.split(Regex("""\s+""")).filter { it.isNotEmpty() }

        // 1. Tìm kiếm trực tiếp qua endpoint WordPress ?s=... (kết quả trên glvietsubz.com dùng article.w_item_b)
        try {
            val encodedQuery = URLEncoder.encode(trimmedQuery, "UTF-8")
            val searchUrl = "$mainUrl/?s=$encodedQuery"
            val doc = app.get(
                searchUrl,
                headers = mapOf(
                    "User-Agent" to userAgent,
                    "Referer" to "$mainUrl/"
                )
            ).document

            val searchContainers = doc.select("article.item, .result-item article, .content article.w_item_b, .search-page article.w_item_b, main article.w_item_b")
                .ifEmpty { doc.select("article.w_item_b") }

            for (art in searchContainers) {
                val viTitle = art.selectFirst(".dtinfo-title a, .data h3, h3, h4")?.text()?.trim() ?: ""
                val enTitle = art.selectFirst(".itemwbtitle, .subtitle, .original-title")?.text()?.trim() ?: ""
                val imgAlt = art.selectFirst("img")?.attr("alt")?.trim() ?: ""
                val href = art.selectFirst("a[href*='/phim-bo/'], a[href*='/phim/'], a")?.attr("href") ?: ""

                // Lọc lại tránh widget gợi ý ngẫu nhiên không liên quan từ khóa
                val haystack = removeDiacritics("$viTitle $enTitle $imgAlt ${href.replace("-", " ")}")
                val matches = keywords.all { kw -> haystack.contains(kw) } || haystack.contains(normalizedQuery)
                if (!matches && doc.select(".content article.w_item_b, article.item").isEmpty()) continue

                parseMovieCard(art)?.let { results.add(it) }
            }
        } catch (_: Throwable) {}

        // 2. Quét danh mục Phim BL (trang 1–3) để khớp cả tên Tiếng Anh, Tiếng Việt (có dấu & không dấu) và slug
        try {
            for (p in 1..3) {
                val catalogUrl = if (p == 1) "$mainUrl/the-loai/phim-bl-dam-my" else "$mainUrl/the-loai/phim-bl-dam-my/page/$p"
                val catDoc = app.get(
                    catalogUrl,
                    headers = mapOf(
                        "User-Agent" to userAgent,
                        "Referer" to "$mainUrl/"
                    )
                ).document

                val articles = catDoc.select("article.item")
                for (art in articles) {
                    val viTitle = art.selectFirst(".dtinfo-title a, h4 a, h3 a, .title a")?.text()?.trim() ?: ""
                    val enTitle = art.selectFirst(".itemwbtitle, .subtitle, .original-title")?.text()?.trim() ?: ""
                    val imgAlt = art.selectFirst("img")?.attr("alt")?.trim() ?: ""
                    val linkHref = art.selectFirst("a[href*='/phim-bo/'], a[href*='/phim/'], a")?.attr("href") ?: ""
                    val slugText = linkHref.substringAfterLast("/").replace("-", " ")

                    val haystack = removeDiacritics("$viTitle $enTitle $imgAlt $slugText")
                    val matches = keywords.all { kw -> haystack.contains(kw) } || haystack.contains(normalizedQuery)
                    if (matches) {
                        parseMovieCard(art)?.let { results.add(it) }
                    }
                }
            }
        } catch (_: Throwable) {}

        return results.distinctBy { it.url }
    }

    override suspend fun load(url: String): LoadResponse? {
        val targetUrl = normalizeDomain(fixUrl(url))
        val doc = app.get(
            targetUrl,
            headers = mapOf(
                "User-Agent" to userAgent,
                "Referer" to "$mainUrl/"
            )
        ).document

        // 1. Tiêu đề phim
        val rawTitle = doc.selectFirst(".sheader .data h1, .data h1, h1.entry-title, h1")?.text()?.trim()
            ?: doc.selectFirst("title")?.text()?.split("-")?.firstOrNull()?.trim()
            ?: return null
        val title = cleanTitle(rawTitle)

        // 2. Poster phim
        val posterEl = doc.selectFirst("img.posterimage, .poster img, .sheader img")
        val poster = if (posterEl != null) {
            extractPoster(posterEl)
        } else {
            val ogImg = doc.selectFirst("meta[property='og:image'], meta[name='twitter:image']")?.attr("content") ?: ""
            enhancePoster(ogImg)
        }

        // 3. Nội dung mô tả tóm tắt
        val description = doc.selectFirst(".mieuta .mota, [itemprop=description], .wp-content")?.text()?.trim()
            ?: doc.selectFirst("meta[name=description], meta[property='og:description']")?.attr("content")?.trim()
            ?: title

        // 4. Thông tin diễn viên & năm phát hành
        val year = doc.selectFirst(".thongtin span:contains(20), .show-year")?.text()?.let {
            Regex("""\d{4}""").find(it)?.value?.toIntOrNull()
        }
        val actors = doc.select(".cast, [itemprop=actor]").map { it.text().trim() }.filter { it.isNotEmpty() }
        val tags = doc.select(".danhmuctheloai a, a[href*='/the-loai/']").map { it.text().trim() }.distinct()

        // 5. Trích xuất toàn bộ tập phim từ danh sách #episodes
        val episodes = mutableListOf<Episode>()
        val epElements = doc.select("#episodes .episodios li, .episodios li, li[class*='mark-']")

        for ((idx, epEl) in epElements.withIndex()) {
            val aTag = epEl.selectFirst(".episodiotitle a, a") ?: continue
            val watchUrl = normalizeDomain(fixUrl(aTag.attr("href")))
            if (watchUrl.isEmpty()) continue

            val rawEpText = aTag.text().trim()
            val epNumMatch = Regex("""\d+""").find(rawEpText)
            val epNum = epNumMatch?.value?.toIntOrNull() ?: (idx + 1)

            val epName = if (rawEpText.isNotEmpty()) {
                cleanTitle(rawEpText)
            } else {
                "Tập $epNum"
            }

            episodes.add(
                newEpisode(watchUrl) {
                    this.name = epName
                    this.episode = epNum
                }
            )
        }

        // Trường hợp phim lẻ hoặc trang xem trực tiếp không có danh sách #episodes
        if (episodes.isEmpty()) {
            val watchLink = doc.selectFirst("a[href*='/xem-phim/']")?.attr("href")?.let { normalizeDomain(fixUrl(it)) } ?: targetUrl
            episodes.add(
                newEpisode(watchLink) {
                    this.name = "Full Movie (1080p FHD)"
                    this.episode = 1
                }
            )
        }

        val distinctEpisodes = episodes.distinctBy { it.data }.sortedBy { it.episode }

        return newTvSeriesLoadResponse(title, targetUrl, TvType.AsianDrama, distinctEpisodes) {
            this.posterUrl = poster
            this.plot = description
            this.year = year
            this.tags = tags
            this.actors = actors.map { ActorData(Actor(it)) }
        }
    }

    /**
     * Kiểm tra luồng Rumble CDN:
     * - .haa.tar = 1080p FHD (cho phép)
     * - .iaa/.jaa/.kaa/.oaa/.uaa.tar = >= 1080p (cho phép)
     * - .gaa.tar (720p), .faa.tar (480p), .eaa/.caa.tar (360p), .baa.tar (240p), .aaa.tar (144p) -> LOẠI BỎ
     */
    private fun isRumbleSub1080p(streamUrl: String): Boolean {
        val lower = streamUrl.lowercase()
        if (!lower.contains("rumble.cloud") && !lower.contains("rumble.com")) return false
        return Regex("""\.(aaa|baa|caa|daa|eaa|faa|gaa)\.tar\b""").containsMatchIn(lower)
    }

    private fun isLowQualityUrl(url: String): Boolean {
        val lower = url.lowercase()
        return Regex("""(?:^|[/?_.\-&=])(144|240|360|380|480|540|720)p?(?:$|[/?_.\-&=])""").containsMatchIn(lower)
    }

    /**
     * Xác minh playlist HLS có luồng >= 1080p hay không.
     * Nếu là master playlist (#EXT-X-STREAM-INF), chỉ trả về URL đạt >= 1080p (hoặc masterUrl nếu âm thanh tách rời).
     * Trả về null nếu không đạt 1080p FHD.
     */
    private suspend fun verifyAndPick1080pM3u8(m3u8Url: String, referer: String): String? {
        return try {
            val content = app.get(
                m3u8Url,
                headers = mapOf(
                    "User-Agent" to userAgent,
                    "Referer" to referer
                )
            ).text

            if (!content.contains("#EXTM3U")) return null

            if (!content.contains("#EXT-X-STREAM-INF")) {
                // Direct chunklist.m3u8 (như Rumble Cloud .haa.tar)
                return m3u8Url
            }

            val lines = content.lines()
            var bestUrl: String? = null
            var bestHeight = 0
            var bestHasSeparateAudio = false

            for (i in lines.indices) {
                val line = lines[i].trim()
                if (!line.startsWith("#EXT-X-STREAM-INF")) continue
                val nextLine = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") }?.trim() ?: continue

                val resMatch = Regex("""RESOLUTION=\d+x(\d+)""", RegexOption.IGNORE_CASE).find(line)
                val height = resMatch?.groupValues?.get(1)?.toIntOrNull()
                    ?: Regex("""(?:NAME|QUALITY)=["']?(\d{3,4})p?["']?""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.get(1)?.toIntOrNull()
                    ?: 0

                if (height >= 1080 && height >= bestHeight) {
                    bestHeight = height
                    bestHasSeparateAudio = line.contains("AUDIO=", ignoreCase = true)
                    bestUrl = try {
                        URI(m3u8Url).resolve(nextLine).toString()
                    } catch (_: Throwable) {
                        nextLine
                    }
                }
            }

            if (bestUrl == null) return null
            if (bestHasSeparateAudio) m3u8Url else bestUrl
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun processEmbedUrl(
        embedRaw: String,
        watchUrl: String,
        siteOrigin: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        var embedUrl = embedRaw.replace("\\/", "/").replace("&amp;", "&").trim()
        if (embedUrl.isEmpty()) return false

        // Bóc tách src nếu embed_url được bọc trong thẻ <iframe> (hỗ trợ cả dấu nháy đơn & kép)
        val iframeSrc = Regex("""src\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(embedUrl)?.groupValues?.get(1)
        if (!iframeSrc.isNullOrEmpty()) {
            embedUrl = iframeSrc.replace("&amp;", "&").trim()
        }
        if (embedUrl.startsWith("//")) {
            embedUrl = "https:$embedUrl"
        }

        // 1. Máy chủ Rumble Cloud FHD 1080p (Server 1 trên glvietsubz.com)
        if (embedUrl.contains("watch?source=")) {
            val sourceParam = Regex("""[?&]source=([^&]+)""").find(embedUrl)?.groupValues?.get(1)
                ?: return false
            val directStreamUrl = URLDecoder.decode(sourceParam, "UTF-8").replace("&amp;", "&").trim()
            if (directStreamUrl.isEmpty()) return false

            // Loại bỏ nghiêm ngặt các luồng Rumble dưới 1080p (.gaa.tar = 720p, .faa.tar = 480p, ...)
            if (isRumbleSub1080p(directStreamUrl)) return false

            val isM3u8 = directStreamUrl.contains(".m3u8") || directStreamUrl.contains("chunklist")
            val isRumble1080p = Regex("""\.(haa|iaa|jaa|kaa|oaa|uaa)\.tar\b""", RegexOption.IGNORE_CASE).containsMatchIn(directStreamUrl)

            val finalUrl = if (isRumble1080p) {
                directStreamUrl
            } else if (isM3u8) {
                verifyAndPick1080pM3u8(directStreamUrl, "$siteOrigin/") ?: return false
            } else if (isLowQualityUrl(directStreamUrl)) {
                return false
            } else {
                directStreamUrl
            }

            callback.invoke(
                newExtractorLink(
                    source = name,
                    name = "Server 1 (Rumble Cloud) - 1080p FHD",
                    url = finalUrl,
                    type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                ) {
                    this.quality = Qualities.P1080.value
                    this.referer = "$siteOrigin/"
                    this.headers = mapOf(
                        "User-Agent" to userAgent,
                        "Referer" to "$siteOrigin/"
                    )
                }
            )
            return true
        }

        // 2. Máy chủ OK.ru (chỉ lấy 'full' 1080p FHD, loại bỏ hoàn toàn hd/720p trở xuống)
        if (embedUrl.contains("ok.ru")) {
            var found = false
            try {
                OkRuExtractor().getUrl(embedUrl, watchUrl, subtitleCallback) { link ->
                    if (link.quality >= Qualities.P1080.value) {
                        found = true
                        callback.invoke(link)
                    }
                }
            } catch (_: Throwable) {}
            return found
        }

        // 3. Máy chủ VK / VK Video (qua al_video.php, chỉ lấy >= 1080p FHD)
        if (embedUrl.contains("vk.com") || embedUrl.contains("vk.ru") || embedUrl.contains("vkvideo.ru")) {
            var found = false
            try {
                VkExtractor().getUrl(embedUrl, watchUrl, subtitleCallback) { link ->
                    if (link.quality >= Qualities.P1080.value) {
                        found = true
                        callback.invoke(link)
                    }
                }
            } catch (_: Throwable) {}
            return found
        }

        // 4. Máy chủ Dailymotion (hỗ trợ cả geo.dailymotion.com?video=ID, chỉ lấy >= 1080p FHD)
        if (embedUrl.contains("dailymotion.com") || embedUrl.contains("dai.ly")) {
            var found = false
            try {
                DailymotionExtractor().getUrl(embedUrl, watchUrl, subtitleCallback) { link ->
                    if (link.quality >= Qualities.P1080.value) {
                        found = true
                        callback.invoke(link)
                    }
                }
            } catch (_: Throwable) {}
            return found
        }

        // 5. Đường dẫn m3u8 / mp4 trực tiếp — chỉ nhận nếu xác minh đạt >= 1080p FHD
        if (embedUrl.contains(".m3u8") || embedUrl.contains(".mp4")) {
            if (isRumbleSub1080p(embedUrl) || isLowQualityUrl(embedUrl)) return false
            val isM3u8 = embedUrl.contains(".m3u8")
            val finalUrl = if (isM3u8) {
                verifyAndPick1080pM3u8(embedUrl, "$siteOrigin/") ?: return false
            } else {
                embedUrl
            }

            callback.invoke(
                newExtractorLink(
                    source = name,
                    name = "Server Dự Phòng - 1080p FHD",
                    url = finalUrl,
                    type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                ) {
                    this.quality = Qualities.P1080.value
                    this.referer = "$siteOrigin/"
                    this.headers = mapOf(
                        "User-Agent" to userAgent,
                        "Referer" to "$siteOrigin/"
                    )
                }
            )
            return true
        }

        return false
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val watchUrl = normalizeDomain(data)
        if (watchUrl.isEmpty()) return false

        var linkFound = false

        try {
            val watchRes = app.get(
                watchUrl,
                headers = mapOf(
                    "User-Agent" to userAgent,
                    "Referer" to "$mainUrl/"
                )
            )
            val watchDoc = watchRes.document
            // Dùng domain thực tế sau redirect (tránh lỗi 301 biến POST thành GET làm rỗng body -> trả về "0")
            val siteOrigin = getBaseOrigin(watchRes.url.ifEmpty { watchUrl })
            val ajaxEndpoint = "$siteOrigin/wp-admin/admin-ajax.php"

            val playerOptions = watchDoc.select("li.dooplay_player_option, li[id*='player-option']")

            for (opt in playerOptions) {
                val post = opt.attr("data-post").ifEmpty {
                    Regex("""data-post=['"]([^'"]+)['"]""").find(opt.outerHtml())?.groupValues?.get(1) ?: ""
                }
                val nume = opt.attr("data-nume").ifEmpty {
                    Regex("""data-nume=['"]([^'"]+)['"]""").find(opt.outerHtml())?.groupValues?.get(1) ?: ""
                }
                val type = opt.attr("data-type").ifEmpty { "tv" }

                if (post.isEmpty() || nume.isEmpty()) continue

                try {
                    var ajaxRes = app.post(
                        ajaxEndpoint,
                        headers = mapOf(
                            "User-Agent" to userAgent,
                            "Content-Type" to "application/x-www-form-urlencoded; charset=UTF-8",
                            "Referer" to watchRes.url.ifEmpty { watchUrl },
                            "X-Requested-With" to "XMLHttpRequest"
                        ),
                        data = mapOf(
                            "action" to "doo_player_ajax",
                            "post" to post,
                            "nume" to nume,
                            "type" to type
                        )
                    ).text.trim()

                    // Dự phòng nếu site chuyển domain lần nữa làm POST bị đổi thành GET và trả về "0"
                    if ((ajaxRes.isEmpty() || ajaxRes == "0") && ajaxEndpoint != "$mainUrl/wp-admin/admin-ajax.php") {
                        ajaxRes = app.post(
                            "$mainUrl/wp-admin/admin-ajax.php",
                            headers = mapOf(
                                "User-Agent" to userAgent,
                                "Content-Type" to "application/x-www-form-urlencoded; charset=UTF-8",
                                "Referer" to watchUrl,
                                "X-Requested-With" to "XMLHttpRequest"
                            ),
                            data = mapOf(
                                "action" to "doo_player_ajax",
                                "post" to post,
                                "nume" to nume,
                                "type" to type
                            )
                        ).text.trim()
                    }

                    if (!ajaxRes.startsWith("{")) continue
                    val json = JSONObject(ajaxRes)
                    val embedUrl = json.optString("embed_url")
                    if (embedUrl.isEmpty()) continue

                    if (processEmbedUrl(embedUrl, watchUrl, siteOrigin, subtitleCallback, callback)) {
                        linkFound = true
                    }
                } catch (_: Throwable) {}
            }

            // Dự phòng: trường hợp trang phát nhúng trực tiếp thẻ iframe thay vì gọi AJAX
            if (!linkFound) {
                val directIframes = watchDoc.select(".pframe iframe, .playex iframe, #playcontainer iframe, .dooplay_player iframe")
                for (iframe in directIframes) {
                    val src = iframe.attr("src").ifEmpty { iframe.attr("data-src") }
                    if (src.isNotEmpty() && processEmbedUrl(src, watchUrl, siteOrigin, subtitleCallback, callback)) {
                        linkFound = true
                    }
                }
            }
        } catch (_: Throwable) {}

        return linkFound
    }
}
