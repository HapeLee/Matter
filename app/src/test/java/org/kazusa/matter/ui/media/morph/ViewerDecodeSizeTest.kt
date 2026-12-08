package org.kazusa.matter.ui.media.morph

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 全屏查看器的解码尺寸：长图必须保留屏幕宽度，而不是为了塞进屏幕高度把宽度压窄。
 */
class ViewerDecodeSizeTest {

    @Test
    fun longImageKeepsScreenWidth() {
        val size = computeViewerDecodeSize(containerWidth = 1080, imageRatio = 0.18f)

        assertEquals(1080, size?.width)
        assertEquals(6000, size?.height)
    }

    @Test
    fun normalImageFollowsItsAspectRatio() {
        val size = computeViewerDecodeSize(containerWidth = 1080, imageRatio = 1.5f)

        assertEquals(1080, size?.width)
        assertEquals(720, size?.height)
    }

    @Test
    fun extremeHeightIsCappedWithoutBreakingAspectRatio() {
        val size = computeViewerDecodeSize(containerWidth = 1080, imageRatio = 0.01f)
        val actual = requireNotNull(size)

        assertTrue(actual.height <= 16_384)
        assertTrue(actual.width in 150..200)
        val ratio = actual.width.toFloat() / actual.height.toFloat()
        assertTrue(kotlin.math.abs(ratio - 0.01f) < 0.002f)
    }

    @Test
    fun unknownDimensionsFallBackToCoilDefault() {
        assertNull(computeViewerDecodeSize(containerWidth = 0, imageRatio = 0.5f))
        assertNull(computeViewerDecodeSize(containerWidth = 1080, imageRatio = 0f))
        assertNull(computeViewerDecodeSize(containerWidth = 1080, imageRatio = Float.NaN))
    }
}
