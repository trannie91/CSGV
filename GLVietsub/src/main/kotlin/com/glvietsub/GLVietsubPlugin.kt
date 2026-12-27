package com.glvietsub

import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import android.content.Context

@CloudstreamPlugin
class GLVietsubPlugin: Plugin() {
    override fun load(context: Context) {
        // Đăng ký Provider chính chỉ lấy duy nhất Catalog Phim BL từ https://www.glvietsubz.com/the-loai/phim-bl-dam-my
        registerMainAPI(GLVietsubProvider())

        // Đăng ký các Extractor trích xuất link >= 1080p FHD, loại bỏ toàn bộ luồng dưới 1080p
        registerExtractorAPI(OkRuExtractor())
        registerExtractorAPI(VkExtractor())
        registerExtractorAPI(DailymotionExtractor())
    }
}
