package org.kazusa.matter.ui.media.morph

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * 显式解码尺寸必须进入内存缓存键：否则宫格/飞行层先解码的小位图会把全屏大图请求顶掉
 * （Coil 设置自定义 memoryCacheKey 后不再写入 coil#size，尺寸校验会直接放行）。
 */
class StableImageMemoryCacheKeyTest {

    private val url = "https://wx1.sinaimg.cn/large/abc.jpg"

    @Test
    fun withoutExplicitSizeFallsBackToDataUrl() {
        assertEquals(url, stableImageMemoryCacheKey(url))
        assertEquals(url, stableImageMemoryCacheKey(url, targetWidth = 1080, targetHeight = 0))
        assertEquals(url, stableImageMemoryCacheKey(url, targetWidth = 0, targetHeight = 2400))
    }

    @Test
    fun explicitSizeGetsItsOwnKey() {
        val fullScreen = stableImageMemoryCacheKey(url, targetWidth = 1080, targetHeight = 1440)
        val thumbnail = stableImageMemoryCacheKey(url, targetWidth = 160, targetHeight = 160)

        assertNotEquals(url, fullScreen)
        assertNotEquals(thumbnail, fullScreen)
        assertEquals(fullScreen, stableImageMemoryCacheKey(url, targetWidth = 1080, targetHeight = 1440))
    }
}
