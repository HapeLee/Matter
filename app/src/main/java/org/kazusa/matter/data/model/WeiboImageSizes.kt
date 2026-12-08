package org.kazusa.matter.data.model

/**
 * 微博图片 CDN 尺寸档位。
 *
 * 微博图片地址形如 `https://wx1.sinaimg.cn/{size}/{picId}.jpg`，
 * 只替换 `{size}` 路径段即可在「缩略图 / 中等 / 原图」之间切换，
 * 不需要额外请求 API，也不会破坏 Coil 的磁盘缓存（不同档位各自独立缓存）。
 * 档位取自微博 CDN 实际支持的路径段：
 * `thumbnail` / `bmiddle` / `or480` / `orj480` / `orj960` / `orj1080` /
 * `wap360` / `wap720` / `webp360` / `mw690` / `mw2000` / `woriginal` / `large`
 */
enum class WeiboImageSize(val segment: String) {
    /** 信息流宫格缩略图档（约 440px，省流量省内存） */
    THUMBNAIL("bmiddle"),

    /** 查看器中等档（约 720px，长图 / 超大图更省内存） */
    MEDIUM("wap720"),

    /** 标准大图档（约 1080p~2048p，兼容性 100%） */
    LARGE("large"),

    /** 超清 2000px 限宽档 */
    MW2000("mw2000"),

    /** 微相册 / 早期网页原图档 */
    WORIGINAL("woriginal"),

    /** 纯原图档（未经二次压缩的原始上传文件） */
    ORIGINAL("original")
}

private const val WEIBO_IMAGE_HOST_SUFFIX = "sinaimg.cn"

/** 微博 CDN 上所有已知的尺寸路径段 */
private val WEIBO_SIZE_SEGMENTS: Set<String> = setOf(
    "thumb", "thumbnail", "small",
    "bmiddle", "middle", "or480", "or06",
    "orj360", "orj480", "orj960", "orj1080",
    "wap180", "wap360", "wap720",
    "mw690", "mw2000",
    "webp360",
    "woriginal", "large", "original"
)

/** 是否是可切换尺寸档位的微博 CDN 图片（视频封面、外链头像等返回 false） */
val String?.isWeiboCdnImage: Boolean
    get() {
        val url = this ?: return false
        val pathStart = url.indexOf("://").let { if (it < 0) 0 else it + 3 }
        val slash = url.indexOf('/', pathStart)
        if (slash <= pathStart) return false
        return url.substring(pathStart, slash).endsWith(WEIBO_IMAGE_HOST_SUFFIX)
    }

/**
 * 当前地址的尺寸路径段（如 `large` / `bmiddle` / `orj360`）；非微博 CDN 或无法解析时为 null。
 */
fun String?.weiboImageSizeSegment(): String? {
    val url = this ?: return null
    if (url.isBlank()) return null
    val hostStart = url.indexOf("://").let { if (it < 0) 0 else it + 3 }
    val pathStart = url.indexOf('/', hostStart)
    if (pathStart <= hostStart) return null
    val host = url.substring(hostStart, pathStart)
    if (!host.endsWith(WEIBO_IMAGE_HOST_SUFFIX)) return null
    val pathEnd = url.indexOf('/', pathStart + 1).let { if (it < 0) url.length else it }
    return url.substring(pathStart + 1, pathEnd).takeIf { it.isNotBlank() }
}

/**
 * 是否可以从当前档位安全降到 [WeiboImageSize.THUMBNAIL]。
 *
 * 只有服务端明确下发过标准大图档（`large` / `largest` / `original`）时才这么做：
 * 评论楼中楼常见只给 `orj360` / `thumbnail` / `woriginal`，这些地址本身可用，
 * 但 CDN 未必生成了对应的 `bmiddle` 派生图，强行改写会得到一个 404/403 的地址。
 */
private val WEIBO_THUMBNAIL_SOURCE_SEGMENTS = setOf("large", "largest", "mw2000", "original")

/** 是否处于服务端明确下发的标准大图档位。 */
val String?.isStandardWeiboLargeTier: Boolean
    get() = weiboImageSizeSegment()?.let { it in WEIBO_THUMBNAIL_SOURCE_SEGMENTS } == true

val String?.canDowngradeToWeiboThumbnail: Boolean
    get() = isStandardWeiboLargeTier

/**
 * 把微博 CDN 图片地址切换到指定尺寸档位。
 *
 * - 非微博 CDN 地址、或路径段无法识别的地址原样返回，绝不破坏 URL；
 * - `crop.x.x.w.h` 这类裁剪段同样允许替换（裁剪对缩略图不是必需的）。
 */
fun String?.withWeiboImageSize(size: WeiboImageSize): String? {
    val url = this ?: return null
    if (url.isBlank()) return url
    return try {
        val hostStart = url.indexOf("://").let { if (it < 0) 0 else it + 3 }
        val pathStart = url.indexOf('/', hostStart)
        if (pathStart <= hostStart) return url

        val host = url.substring(hostStart, pathStart)
        if (!host.endsWith(WEIBO_IMAGE_HOST_SUFFIX)) return url

        val pathEnd = url.indexOf('/', pathStart + 1).let { if (it < 0) url.length else it }
        val segment = url.substring(pathStart + 1, pathEnd)
        if (segment == size.segment) return url
        if (segment !in WEIBO_SIZE_SEGMENTS && !segment.startsWith("crop.")) return url

        url.substring(0, pathStart + 1) + size.segment + url.substring(pathEnd)
    } catch (_: Exception) {
        url
    }
}

/** 微博图片 ID 可能自带的扩展名；旧格式不带，带上时必须原样保留 */
private val WEIBO_PIC_ID_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp")

/**
 * 由图片 ID 拼出指定档位的微博 CDN 地址。
 *
 * 微博不同接口下发的 picId 有两种形态：旧格式是纯 ID，新格式自带扩展名。
 * 不做判断直接拼 `.jpg` 会拼出 `xxx.jpg.jpg`（CDN 直接 404），
 * 评论楼中楼这类只给 `pic_ids`、不给 `pic_infos` 的返回尤其容易踩到。
 */
fun weiboImageUrlFromId(picId: String, size: WeiboImageSize): String {
    val id = picId.trim()
    val extension = id.substringAfterLast('.', "").lowercase()
    val fileName = if (extension in WEIBO_PIC_ID_EXTENSIONS) id else "$id.jpg"
    return "https://wx1.sinaimg.cn/${size.segment}/$fileName"
}
