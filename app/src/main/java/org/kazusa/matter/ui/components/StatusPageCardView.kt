package org.kazusa.matter.ui.components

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
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import org.kazusa.matter.data.model.StatusPageCard
import org.kazusa.matter.data.model.StatusPageCardKind
import org.kazusa.matter.ui.theme.MatterShapeTokens

/**
 * 正文下方的页内卡片：头条文章 / 投票 / 问答。
 *
 * 这三类内容在接口里都挂在 `page_info` 上，此前只取 `page_info` 的视频，其余整块丢弃，
 * 表现就是「点开一条微博只剩一句正文，看不到它附带的文章或投票」。
 *
 * 视觉沿用列表项的缩略图 + 标题 + 副标题形态，不自造新样式；没有封面时只排文字，
 * 没有链接时整块不可点（不给出点了没反应的假入口）。
 */
@Composable
fun StatusPageCardView(
    card: StatusPageCard,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val url = card.url
    // 投票有结构化数据时直接画原生卡片：选项和票数本来就在响应里，没必要让用户再跳一次网页
    val vote = card.vote
    if (card.kind == StatusPageCardKind.VOTE && vote != null) {
        StatusVoteCardView(
            vote = vote,
            modifier = modifier,
            onOpenUrl = url?.let { target -> { onOpenUrl(target) } }
        )
        return
    }
    MatterCard(
        shape = MatterShapeTokens.listItem,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onClick = url?.let { target -> { onOpenUrl(target) } },
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!card.coverUrl.isNullOrBlank()) {
                AsyncImage(
                    model = card.coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(52.dp)
                        .clip(RoundedCornerShape(8.dp))
                )
                Spacer(modifier = Modifier.width(10.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = card.kind.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = card.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val subtitle = card.subtitle
                if (!subtitle.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (url != null) {
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Default.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
