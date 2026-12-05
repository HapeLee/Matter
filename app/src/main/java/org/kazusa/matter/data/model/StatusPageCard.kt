package org.kazusa.matter.data.model

/**
 * 正文下方附带的「页内卡片」类型。
 *
 * 这三类内容在 m.weibo.cn 的响应里都塞在 `page_info` 里，此前 Matter 只从
 * `page_info` 取视频，其余类型整块丢弃 —— 用户看到的就是「这条微博只剩一句正文」。
 */
enum class StatusPageCardKind(val label: String) {
    /** 头条文章（`weibo.com/ttarticle/p/show`）。 */
    ARTICLE("头条文章"),

    /** 投票（官方客户端判据 `object_type = "hudongvote"`）。 */
    VOTE("投票"),

    /** 问答（官方客户端判据 `object_type = "wenda"`，数据在 `cards[]` 里成对出现）。 */
    QA("问答")
}

/**
 * 页内卡片的展示模型。
 *
 * 只保留渲染需要的字段：标题、副标题、封面、跳转地址；投票额外带 [vote]，
 * 因为它的选项与票数在 `page_info.card_info` 里，渲染前就要用到，不能退化成「点开外链」。
 */
data class StatusPageCard(
    val kind: StatusPageCardKind,
    val title: String,
    /** 作者名 / 投票说明 / 问答补充；没有就不占位。 */
    val subtitle: String? = null,
    val coverUrl: String? = null,
    /** 打开原文的地址；缺失时卡片仍可展示，但不可点击。 */
    val url: String? = null,
    /** 投票的结构化数据；仅 [StatusPageCardKind.VOTE] 且响应带 `card_info.vote_object` 时非空。 */
    val vote: StatusVote? = null
) {
    /**
     * 投票句柄：优先用 `card_info.vote_object.id`，没有就退回归一化 `page_url` 的 `vote_id`。
     *
     * 非投票卡片、或两处都没给时为 null。
     */
    val voteId: String?
        get() {
            if (kind != StatusPageCardKind.VOTE) return null
            vote?.id?.takeIf { it.isNotBlank() }?.let { return it }
            val query = url?.substringAfter('?', missingDelimiterValue = "") ?: return null
            return query.split('&')
                .firstOrNull { it.startsWith("vote_id=") }
                ?.substringAfter('=')
                ?.takeIf { it.isNotBlank() }
        }
}

/**
 * 微博投票的展示态。
 *
 * 数据全部来自微博正文响应里的 `page_info.card_info.vote_object`（真实抓包 2026-11-23），
 * 所以离线也能画出选项与结果；票数只是服务端快照，投完票后需要重新拉这条微博才会更新。
 */
data class StatusVote(
    /** 投票句柄（`2026_11687382_-_db18a6`）。 */
    val id: String,
    val title: String,
    /** 发起人昵称。 */
    val authorName: String? = null,
    /** 参与人次。 */
    val participantCount: Int = 0,
    /** 计数单位，服务端给「票」，缺失时按「票」。 */
    val participantUnit: String = "票",
    val multiSelect: Boolean = false,
    val minChoices: Int = 1,
    val maxChoices: Int = 1,
    /** 当前账号是否已经投过。 */
    val hasVoted: Boolean = false,
    /** 截止时间（毫秒）；null 表示服务端没给，按「不限期」处理。 */
    val expireAtMillis: Long? = null,
    /** 服务端自己的结束标记（投票页 `status = 0`）；手动结束的投票没有截止时间也可能已结束。 */
    val endedByServer: Boolean = false,
    val options: List<StatusVoteOption> = emptyList()
) {
    /** 是否已结束：服务端判定结束，或过了截止时间。此时只能看结果。 */
    fun isExpired(nowMillis: Long): Boolean =
        endedByServer || expireAtMillis?.let { nowMillis >= it } ?: false

    /** 结果（票数与占比）是否应该展示：投过票或已结束才展示，进行中且未投时微博本身也不给结果。 */
    fun shouldShowResult(nowMillis: Long): Boolean = hasVoted || isExpired(nowMillis)
}

/** 单个投票选项。[ratio] 是 0f..1f 的占比。 */
data class StatusVoteOption(
    val id: String,
    val text: String,
    val votes: Int = 0,
    val ratio: Float = 0f,
    val selected: Boolean = false
)
