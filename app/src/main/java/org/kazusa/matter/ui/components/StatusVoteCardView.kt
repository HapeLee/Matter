package org.kazusa.matter.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.kazusa.matter.core.util.formatInteractionCount
import org.kazusa.matter.data.model.StatusVote
import org.kazusa.matter.data.model.StatusVoteOption
import org.kazusa.matter.ui.theme.MatterShapeTokens
import kotlin.math.roundToInt

/**
 * 投票卡片的原生渲染与提交。
 *
 * 选项、票数、占比、已投状态来自正文响应里的 `page_info.card_info.vote_object`；
 * 提交走 `vote.weibo.com` 的两个接口（见 `WeiboApiService.submitVote` / `getVoteSnapshot`），
 * 投完以后票数一律以服务端回包为准，本地不做估算。
 *
 * 结果展示口径与微博一致：**已结束或本账号已投** 才显示票数与占比；
 * 进行中且未投时只列选项。
 */
@Composable
fun StatusVoteCardView(
    vote: StatusVote,
    modifier: Modifier = Modifier,
    onOpenUrl: (() -> Unit)? = null
) {
    val repository = LocalVoteRepository.current
    val snapshots = LocalVoteState.current
    val actionScope = LocalUserActionScope.current ?: rememberCoroutineScope()
    val snackbarHostState = LocalSnackbarHostState.current

    // 按 vote_id 精确订阅：别的投票投成功不会带着这张卡重组
    val merged by remember(repository, snapshots, vote) {
        derivedStateOf { repository?.voteOf(vote, snapshots.value) ?: vote }
    }
    val pending by remember(repository, snapshots, vote.id) {
        derivedStateOf { repository?.isPending(vote.id, snapshots.value) == true }
    }

    // 截止判定按进入页面时的时间算：列表里停留几十秒不值得每帧读时钟
    val nowMillis = remember(merged.id) { System.currentTimeMillis() }
    val expired = merged.isExpired(nowMillis)
    val showResult = merged.shouldShowResult(nowMillis)
    val canVote = repository != null && !pending && !expired && !merged.hasVoted

    // 多选时先攒选中项，再一次性提交；单选点一下就直接投
    var selection by remember(merged.id) { mutableStateOf<Set<String>>(emptySet()) }

    fun submit(optionIds: List<String>) {
        val repo = repository ?: return
        val target = merged
        actionScope.launch {
            val error = repo.vote(target, optionIds)
            if (error != null) {
                selection = emptySet()
                snackbarHostState?.showSnackbar(error)
            }
        }
    }

    fun onOptionClick(option: StatusVoteOption) {
        if (!canVote) return
        if (!merged.multiSelect) {
            submit(listOf(option.id))
            return
        }
        val next = if (option.id in selection) {
            selection - option.id
        } else {
            if (selection.size >= merged.maxChoices) {
                val limit = merged.maxChoices
                actionScope.launch { snackbarHostState?.showSnackbar("最多只能选 $limit 项") }
                return
            }
            selection + option.id
        }
        selection = next
    }

    MatterCard(
        shape = MatterShapeTokens.listItem,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        // 卡片整体仍可点开投票页（看报告 / 完整结果）；选项自己消费点击
        onClick = onOpenUrl,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "投票",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "${formatVoteCount(merged.participantCount)}${merged.participantUnit}参与",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = if (expired) "已结束" else "进行中",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (expired) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.primary
                    }
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = merged.title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(8.dp))
            merged.options.forEach { option ->
                VoteOptionRow(
                    option = option,
                    showResult = showResult,
                    checked = option.selected || option.id in selection,
                    clickable = canVote,
                    onClick = { onOptionClick(option) }
                )
                Spacer(modifier = Modifier.height(6.dp))
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = buildHint(merged, expired, pending, canVote),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (canVote && merged.multiSelect) {
                    Spacer(modifier = Modifier.weight(1f))
                    TextButton(
                        onClick = { submit(selection.toList()) },
                        enabled = selection.isNotEmpty()
                    ) {
                        Text(
                            text = "投票",
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }
        }
    }
}

/**
 * 底部说明。
 *
 * 未接入提交入口时（列表预览等）必须写明「去微博投票」，不能让用户以为选项点不动是坏了。
 */
private fun buildHint(vote: StatusVote, expired: Boolean, pending: Boolean, canVote: Boolean): String =
    when {
        pending -> "提交中…"
        expired -> "投票已结束"
        vote.hasVoted -> "已投票"
        canVote && vote.multiSelect -> "多选，最多 ${vote.maxChoices} 项"
        canVote -> "选一项即可投票"
        else -> "在微博内投票"
    }

@Composable
private fun VoteOptionRow(
    option: StatusVoteOption,
    showResult: Boolean,
    checked: Boolean,
    clickable: Boolean,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(8.dp)
    val primary = MaterialTheme.colorScheme.primary
    val progressColor = primary.copy(alpha = 0.16f)
    val ratio = option.ratio.coerceIn(0f, 1f)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .drawBehind {
                if (showResult && ratio > 0f) {
                    drawRect(color = progressColor, size = Size(size.width * ratio, size.height))
                }
            }
            .clickable(enabled = clickable, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            if (checked) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = primary,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            Text(
                text = option.text,
                style = MaterialTheme.typography.bodySmall,
                color = if (checked) primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (showResult) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = formatVoteCount(option.votes),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "${(ratio * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (checked) primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun formatVoteCount(count: Int): String = formatInteractionCount(count, "0")
