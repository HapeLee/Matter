package org.kazusa.matter.data.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.kazusa.matter.core.network.ApiResult
import org.kazusa.matter.core.network.WeiboApiService
import org.kazusa.matter.data.model.StatusVote
import org.kazusa.matter.data.model.VoteSnapshot

/**
 * 投票的会话级状态：服务端回的新计票结果 + 正在提交的投票。
 *
 * [votes] 按 vote_id 覆盖微博正文里带下来的初始值；[pending] 用于禁用按钮，
 * 同一场投票的并发点击只允许一个请求出去（重复提交在服务端会算两次失败）。
 */
data class VoteUiState(
    val votes: Map<String, StatusVote> = emptyMap(),
    val pending: Set<String> = emptySet()
)

/**
 * 微博投票的唯一事实来源。
 *
 * 展示数据来自正文的 `page_info.card_info.vote_object`，这里只负责「投票」这一写操作：
 * 先取投票页的 `sk` 令牌（缓存到本场投票上），再提交选项，最后以服务端返回的
 * `vote_info` 覆盖本地状态 —— 票数与占比以服务端为准，不做本地估算。
 *
 * 失败不写状态：卡片保持投票前的样子，错误文案交给调用方展示。
 */
class VoteRepository internal constructor(
    private val fetchSnapshot: suspend (voteId: String) -> ApiResult<VoteSnapshot>,
    private val submitVote: suspend (voteId: String, optionIds: List<String>, sk: String) -> ApiResult<StatusVote>
) {
    constructor(apiService: WeiboApiService) : this(
        fetchSnapshot = { voteId -> apiService.getVoteSnapshot(voteId) },
        submitVote = { voteId, optionIds, sk -> apiService.submitVote(voteId, optionIds, sk) }
    )

    private val _state = MutableStateFlow(VoteUiState())

    /** 只读快照；导航根收集一次下发，列表项不要各自订阅。 */
    val state: StateFlow<VoteUiState> = _state.asStateFlow()

    /** 每场投票的 `sk` 令牌，同一页面生命周期内只取一次。 */
    private val skCache = mutableMapOf<String, String>()

    /**
     * 会话代次：切换账号时自增。
     *
     * 仅清空 Map 不够 —— 旧账号在途请求返回后仍会写回，必须校验代次。
     */
    private var generation = 0

    /** 合并服务端覆盖后的投票状态；没有覆盖时用正文带下来的原始值。 */
    fun voteOf(vote: StatusVote, state: VoteUiState = _state.value): StatusVote =
        state.votes[vote.id] ?: vote

    fun isPending(voteId: String, state: VoteUiState = _state.value): Boolean =
        voteId in state.pending

    /**
     * 提交投票；成功返回 null，失败返回可直接展示的提示。
     *
     * [optionIds] 是本次选中的选项 id（单选也走同一条路径，多个即多选）。
     */
    suspend fun vote(vote: StatusVote, optionIds: List<String>): String? {
        val voteId = vote.id.takeIf { it.isNotBlank() } ?: return "投票参数缺失"
        val ids = optionIds.filter { it.isNotBlank() }
        if (ids.isEmpty()) return "请先选择一项"
        if (isPending(voteId)) return null
        val session = generation
        _state.update { it.copy(pending = it.pending + voteId) }

        return try {
            val sk: String
            val cached = skCache[voteId]
            if (cached != null) {
                sk = cached
            } else {
                when (val snapshot = fetchSnapshot(voteId)) {
                    is ApiResult.Success -> {
                        skCache[voteId] = snapshot.data.sk
                        sk = snapshot.data.sk
                    }

                    is ApiResult.Error -> {
                        clearPending(session, voteId)
                        return snapshot.message.ifBlank { "读取投票失败" }
                    }

                    ApiResult.Loading -> {
                        clearPending(session, voteId)
                        return "读取投票失败"
                    }
                }
            }

            when (val result = submitVote(voteId, ids, sk)) {
                is ApiResult.Success -> {
                    if (session == generation) {
                        _state.update { current ->
                            // 服务端没回完整 vote_info 时只把「已投」标上去，别把标题 / 选项抹成空白
                            val updated = if (result.data.options.isEmpty()) {
                                (current.votes[voteId] ?: vote).copy(hasVoted = true)
                            } else {
                                result.data
                            }
                            current.copy(
                                votes = current.votes + (voteId to updated),
                                pending = current.pending - voteId
                            )
                        }
                    }
                    null
                }

                is ApiResult.Error -> {
                    clearPending(session, voteId)
                    result.message.ifBlank { DEFAULT_ERROR }
                }

                ApiResult.Loading -> {
                    clearPending(session, voteId)
                    DEFAULT_ERROR
                }
            }
        } catch (cancelled: CancellationException) {
            clearPending(session, voteId)
            throw cancelled
        } catch (e: Exception) {
            clearPending(session, voteId)
            e.localizedMessage ?: DEFAULT_ERROR
        }
    }

    /** 换账号时清空：覆盖值与缓存的令牌都带着账号身份。 */
    fun clear() {
        generation += 1
        skCache.clear()
        _state.value = VoteUiState()
    }

    private fun clearPending(session: Int, voteId: String) {
        if (session != generation) return
        _state.update { it.copy(pending = it.pending - voteId) }
    }

    private companion object {
        const val DEFAULT_ERROR = "投票失败，请稍后重试"
    }
}
