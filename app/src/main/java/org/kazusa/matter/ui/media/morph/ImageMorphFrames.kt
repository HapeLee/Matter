package org.kazusa.matter.ui.media.morph

import android.util.LruCache
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import coil3.request.ImageRequest
import coil3.request.crossfade
import kotlin.math.roundToInt
import kotlin.math.sqrt
import org.kazusa.matter.data.model.WeiboImageSize
import org.kazusa.matter.data.model.canDowngradeToWeiboThumbnail
import org.kazusa.matter.data.model.withWeiboImageSize

val MORPH_SETTLE_SPEC = spring<Float>(
    dampingRatio = 1.0f,
    stiffness = 280f,
    visibilityThreshold = 0.0001f
)

/**
 * 原图纵横比内存缓存，供信息流与形变动画全局共享，杜绝测量尺寸闪烁与跨图裁剪错误
 */
object ImageRatioCache {
    private val cache = object : LruCache<String, Float>(500) {}
    fun get(url: String): Float? = cache.get(url)
    fun put(url: String, ratio: Float) {
        if (ratio > 0f) {
            cache.put(url, ratio)
        }
    }
}

/**
 * 内存缓存键：显式解码尺寸必须进键。
 *
 * Coil 一旦拿到自定义 `memoryCacheKey`，就不再往键上附加 `coil#size`，
 * 而 `isCacheValueValidForSize` 对「没有尺寸记录」的缓存值一律放行
 * （默认 `Precision.INEXACT`）。也就是说沿用同一个 URL 当键时，
 * 信息流宫格、形变飞行层先解码的小位图会直接顶掉全屏层的大图请求，
 * 表现为「查看原图」依旧糊。把尺寸写进键，才能让不同解码尺寸各存一份。
 */
fun stableImageMemoryCacheKey(
    dataUrl: String,
    targetWidth: Int = 0,
    targetHeight: Int = 0
): String =
    if (targetWidth > 0 && targetHeight > 0) "$dataUrl#$targetWidth*$targetHeight" else dataUrl

/**
 * 为全屏形变大图、飞行图片与信息流缩略图构建统一稳定的 Coil 缓存键 ImageRequest：
 * - [dataUrl] 作为真正的请求地址与 disk 缓存键；
 * - 内存缓存键为 [stableImageMemoryCacheKey]：指定解码尺寸时带上尺寸，
 *   未指定时退化为 [dataUrl]，与信息流宫格、占位图共用同一份位图；
 * - [placeholderUrl] 作为占位位图缓存键：信息流已解码的缩略图档位可被全屏原图直接复用，
 *   先显示缩略图再无缝替换为原图，杜绝重解码白屏与闪烁；
 * - 关闭 crossfade，消除多层占位图淡入淡出产生的画面闪烁。
 */
@Composable
fun rememberStableImageRequest(
    dataUrl: String,
    placeholderUrl: String = dataUrl,
    /** 非 0 时显式指定解码尺寸，避免 Coil 按布局约束把超长图压成极窄的位图。 */
    targetWidth: Int = 0,
    targetHeight: Int = 0
): ImageRequest {
    val context = LocalContext.current
    return remember(dataUrl, placeholderUrl, targetWidth, targetHeight) {
        ImageRequest.Builder(context)
            .data(dataUrl)
            .apply {
                if (targetWidth > 0 && targetHeight > 0) {
                    size(targetWidth, targetHeight)
                }
            }
            .memoryCacheKey(stableImageMemoryCacheKey(dataUrl, targetWidth, targetHeight))
            .diskCacheKey(dataUrl)
            .placeholderMemoryCacheKey(placeholderUrl)
            .crossfade(false)
            .build()
    }
}

/**
 * 全屏查看器高分辨率层的解码尺寸。
 *
 * Coil 默认按 Composable 的布局约束（约一屏宽高）解码，并保持纵横比 FIT：
 * 对长图而言，为了塞进屏幕高度会先按高度缩，宽度会被压到一两百像素，
 * 点击「查看原图」后看到的仍然是低分辨率图。这里改为**固定屏幕宽度**、
 * 按真实纵横比推导高度，并给总像素与单边长度设上限，避免超长截图 OOM。
 *
 * @return 解码尺寸；宽高或纵横比未知时返回 null，交给 Coil 默认逻辑。
 */
fun computeViewerDecodeSize(
    containerWidth: Int,
    imageRatio: Float,
    maxPixels: Long = 12_000_000L,
    maxDimension: Int = 16_384
): IntSize? {
    if (containerWidth <= 0 || imageRatio <= 0f || !imageRatio.isFinite()) return null
    var width = containerWidth.toDouble()
    var height = width / imageRatio
    if (!height.isFinite() || height <= 0.0) return null

    // 先限制单边，再限制总像素；两次都按同一比例缩放，保持纵横比。
    val longest = maxOf(width, height)
    if (longest > maxDimension) {
        val scale = maxDimension / longest
        width *= scale
        height *= scale
    }
    val pixels = width * height
    if (pixels > maxPixels) {
        val scale = sqrt(maxPixels / pixels)
        width *= scale
        height *= scale
    }
    return IntSize(
        width = width.roundToInt().coerceAtLeast(1),
        height = height.roundToInt().coerceAtLeast(1)
    )
}

/**
 * 形变飞行图与画廊占位统一使用的缩略图档地址：
 * - 动图（.gif）必须保持原档位，否则会丢失动效；
 * - 其余图片降到缩略图档（bmiddle），可直接复用信息流宫格已解码的内存位图，
 *   保证飞行动画起始帧即有画面，杜绝原图未就绪导致的“动画丢失”。
 */
fun String.morphThumbnailUrl(): String =
    if (contains(".gif", ignoreCase = true)) {
        this
    } else if (canDowngradeToWeiboThumbnail) {
        withWeiboImageSize(WeiboImageSize.THUMBNAIL) ?: this
    } else {
        // 评论楼中楼常见 orj360 / thumbnail / woriginal：保持服务端下发的可用档位，
        // 改写为 bmiddle 可能命中未生成的派生图。
        this
    }

/**
 * 参考 legado-with-MD3 经典形变纯几何计算：
 * 1. 视觉面板使用单一线性或平滑曲线渐变；
 * 2. 封面/图片使用独立双段式缓动：
 *    - 位置分量 e1 = 1 - (1 - t)² （先快后慢，迅速移向目标中心）
 *    - 尺寸分量 e2 = t² （先慢后快，从内部向外自然张开）
 *    - 绝不用一条线性曲线硬等比缩放，避免“一张硬卡片在放大”的呆板感。
 */

const val MORPH_VEIL_START = 0.15f
const val MORPH_VEIL_END = 0.70f

@Immutable
data class FlyingImageFrame(
    val bounds: Rect,
    val cornerRadiusPx: Float,
    val alpha: Float = 1f
)

private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

private fun smoothstep(x: Float): Float {
    val c = x.coerceIn(0f, 1f)
    return c * c * (3f - 2f * c)
}

/** 位置曲线：先快后慢 */
internal fun morphPositionEase(t: Float): Float = 1f - (1f - t) * (1f - t)

/** 尺寸曲线：两端平滑缓动（终点切线水平、导数为 0），完全贴合屏幕边缘，消除最后 5% 的距离跳跃 */
internal fun morphSizeEase(t: Float): Float {
    val c = t.coerceIn(0f, 1f)
    return c * c * (3f - 2f * c)
}

/**
 * 计算飞行封面在进度 progress 下的屏幕坐标矩形与微圆角
 * 支持 dragOffset 拖拽偏移，从用户手指松开的位置顺滑飞回卡片槽位
 */
fun computeFlyingImageFrame(
    progress: Float,
    start: Rect,
    end: Rect,
    startCornerRadiusPx: Float,
    endCornerRadiusPx: Float = 0f,
    dragOffset: Offset = Offset.Zero
): FlyingImageFrame? {
    if (start.isEmpty || end.isEmpty) return null
    val t = progress.coerceIn(0f, 1f)
    val e1 = morphPositionEase(t)
    val e2 = morphSizeEase(t)

    // X 轴与 Y 轴位置从手指释放点 (end + dragOffset) 顺滑飞回卡片起点 start
    val endCx = end.center.x + dragOffset.x * t
    val endCy = end.center.y + dragOffset.y * t

    val cx = lerp(start.center.x, endCx, e1)
    val cy = lerp(start.center.y, endCy, e2)

    // 必须与画廊层跟手时的缩放基准完全一致（都用拖拽向量长度，而不是只看竖向分量），
    // 否则斜向拖拽抬手的那一帧，画廊层（缩得更小）与飞行层（缩得更大）尺寸对不上，
    // 看起来就像「拖拽」和「飞回」两段动画中间被插了一帧跳变。
    val initialDragScale = if (dragOffset != Offset.Zero) {
        (1f - (dragOffset.getDistance() / 1800f)).coerceIn(0.65f, 1f)
    } else {
        1f
    }
    val targetW = end.width * lerp(1f, initialDragScale, t)
    val targetH = end.height * lerp(1f, initialDragScale, t)

    val w = lerp(start.width, targetW, e2)
    val h = lerp(start.height, targetH, e2)

    val maxRadius = minOf(w, h) * 0.5f
    val radius = lerp(startCornerRadiusPx, endCornerRadiusPx, e2).coerceAtMost(maxRadius)

    return FlyingImageFrame(
        bounds = Rect(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f),
        cornerRadiusPx = radius.coerceAtLeast(0f),
        alpha = if (t <= 0.001f) 0f else 1f
    )
}

/**
 * 背景遮罩（深黑 Veil）可见度曲线：
 * 前 15% 保持完全透明，70% 后完全不透明，过渡区间使用 smoothstep 平滑衔接。
 */
fun computeMorphVeil(progress: Float): Float {
    val t = progress.coerceIn(0f, 1f)
    if (t <= MORPH_VEIL_START) return 0f
    if (t >= MORPH_VEIL_END) return 1f
    return smoothstep((t - MORPH_VEIL_START) / (MORPH_VEIL_END - MORPH_VEIL_START))
}

/**
 * 临界阻尼弹簧临近终点的速度限制，防止手势抛掷甩脱
 */
fun computeMorphSettleVelocity(current: Float, target: Float, velocity: Float): Float {
    val distance = kotlin.math.abs(target - current)
    val limit = minOf(4f, kotlin.math.sqrt(280f) * distance)
    return velocity.coerceIn(-limit, limit)
}

/**
 * 计算全屏模式下 ContentScale.Fit 对应的真实几何目标矩形。
 * 只有飞行图片从起点精确生长到这个真实尺寸，全屏与画廊交接时才不会发生任何像素级突变。
 */
fun computeTargetEndBounds(screenBounds: Rect, imageRatio: Float?): Rect {
    if (screenBounds.isEmpty) return screenBounds
    val ratio = if (imageRatio != null && imageRatio > 0f) imageRatio else (screenBounds.width / screenBounds.height)
    val screenW = screenBounds.width
    val screenH = screenBounds.height
    val screenRatio = screenW / screenH

    return if (ratio >= screenRatio) {
        val targetH = screenW / ratio
        val top = screenBounds.top + (screenH - targetH) / 2f
        Rect(screenBounds.left, top, screenBounds.right, top + targetH)
    } else {
        val targetW = screenH * ratio
        val left = screenBounds.left + (screenW - targetW) / 2f
        Rect(left, screenBounds.top, left + targetW, screenBounds.bottom)
    }
}


