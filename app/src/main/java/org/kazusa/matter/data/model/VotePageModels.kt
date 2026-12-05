package org.kazusa.matter.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 投票 H5 页（`vote.weibo.com/h5/index/index?vote_id=…`）内嵌的 `window.__DATA__`。
 *
 * 抓包依据（2026-11-23，vote_id=2026_11687382_-_db18a6）：页面服务端渲染，
 * 数据直接写在 `<script>window.__DATA__ = {…}</script>` 里，没有独立的 JSON 接口。
 *
 * 展示用的选项与票数在微博正文的 `page_info.card_info.vote_object` 里已经有了，
 * 这里取投票页主要是为了拿 [sk] —— 提交投票必须带它。
 */
@Serializable
data class VotePageDto(
    /** 提交投票 / 取消投票的令牌，随页面下发。 */
    val sk: String = "",
    @SerialName("vote_info") val voteInfo: VoteInfoDto? = null
)

/** 投票页里的 `vote_info`。字段全部是字符串（服务端模板直出）。 */
@Serializable
data class VoteInfoDto(
    val id: String = "",
    val title: String = "",
    /** `"0"` = 已结束；其余按进行中处理。 */
    @Serializable(with = FlexibleStringSerializer::class) val status: String = "1",
    /** 页面自己的结果文案，如「投票已结束」。 */
    @Serializable(with = FlexibleStringSerializer::class) @SerialName("show_str") val showStr: String = "",
    /** `"1"` = 当前账号已投过。 */
    @Serializable(with = FlexibleStringSerializer::class) val parted: String = "0",
    /** 参与人次。 */
    @Serializable(with = FlexibleStringSerializer::class) @SerialName("part_num") val partNum: String = "0",
    /** 最多可选几项；`> 1` 即多选。 */
    @Serializable(with = FlexibleStringSerializer::class) val limited: String = "1",
    @Serializable(with = FlexibleStringSerializer::class) @SerialName("end_time_str") val endTimeStr: String = "",
    @SerialName("option_list") val options: List<VoteOptionDto> = emptyList()
)

/** 投票页里的单个选项；[partNum] 带单位（`"267票"`），[partRatio] 是 0..100 的百分数。 */
@Serializable
data class VoteOptionDto(
    val id: String = "",
    val title: String = "",
    val pic: String = "",
    @Serializable(with = FlexibleStringSerializer::class) val selected: String = "0",
    @Serializable(with = FlexibleStringSerializer::class) @SerialName("part_num") val partNum: String = "0票",
    @Serializable(with = FlexibleStringSerializer::class) @SerialName("part_ratio") val partRatio: String = "0"
)

/** 一次投票读取的结果：可直接渲染的状态 + 提交时要用的令牌。 */
data class VoteSnapshot(
    val vote: StatusVote,
    val sk: String
)

/**
 * 从投票页 HTML 里取出 `window.__DATA__` 的 JSON 文本。
 *
 * 页面是服务端模板，`__DATA__` 后面紧跟 `</script>`；用「起点 + 结束标记」切片，
 * 比正则匹配整段 JSON 更抗字段变化（JSON 里本身也可能出现 `</script>` 之外的转义字符）。
 */
internal fun extractVotePageJson(html: String): String? {
    val marker = "window.__DATA__"
    val start = html.indexOf(marker)
    if (start < 0) return null
    val assign = html.indexOf('=', start)
    if (assign < 0) return null
    val brace = html.indexOf('{', assign)
    if (brace < 0) return null
    val end = html.indexOf("</script>", brace)
    if (end < 0) return null
    return html.substring(brace, end).trim().trimEnd(';').trim()
}

/**
 * 投票页数据 → 展示模型。
 *
 * `status = "0"` 表示已结束（此时只能看结果）；`limited` 是可选上限，`> 1` 即多选。
 */
internal fun VoteInfoDto.toStatusVote(fallbackId: String = ""): StatusVote? {
    val voteId = id.ifBlank { fallbackId }.ifBlank { return null }
    val maxChoices = limited.trim().toIntOrNull()?.takeIf { it > 0 } ?: 1
    val mapped = options.mapNotNull { option ->
        val optionId = option.id.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        StatusVoteOption(
            id = optionId,
            text = option.title,
            votes = option.partNum.filter { it.isDigit() }.toIntOrNull() ?: 0,
            ratio = ((option.partRatio.trim().toFloatOrNull() ?: 0f) / 100f).coerceIn(0f, 1f),
            selected = option.selected == "1"
        )
    }
    if (mapped.isEmpty()) return null
    return StatusVote(
        id = voteId,
        title = title,
        participantCount = partNum.filter { it.isDigit() }.toIntOrNull()
            ?: mapped.sumOf { it.votes },
        multiSelect = maxChoices > 1,
        maxChoices = maxChoices,
        hasVoted = parted == "1" || mapped.any { it.selected },
        endedByServer = status.trim() == "0",
        options = mapped
    )
}
