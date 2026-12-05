package org.kazusa.matter.data.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 投票页（`vote.weibo.com/h5/index/index`）的数据口径。
 *
 * 样本来自 2026-11-23 的真实抓包：vote_id=2026_11687382_-_db18a6（已结束的投票）。
 */
class VotePageModelsTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val html = """
        <html><head><title>微博投票</title></head><body>
        <div id=app></div>
        <script>window.__DATA__ = {
            "sk": "17954417094eb6aa8a38e08cffb9da037a2e746f43",
            "top_title": "微博投票",
            "vote_info": {
                "id": "2026_11687382_-_db18a6",
                "title": "你给gta6打几分",
                "status": "0",
                "show_str": "投票已结束",
                "part_num": "1950",
                "parted": "0",
                "limited": "1",
                "end_time_str": "截止时间 2026年11月23日 18:43",
                "option_list": [
                    {"id": "30803336", "title": "世一游，是奇迹 满分5分", "selected": "0", "part_num": "267票", "part_ratio": "13.69"},
                    {"id": "30803337", "title": "好玩，但有的地方难绷 4分", "selected": "0", "part_num": "374票", "part_ratio": "19.18"}
                ]
            }
        };</script>
        </body></html>
    """.trimIndent()

    @Test
    fun `从页面脚本里取出 __DATA__ 并解析`() {
        val raw = extractVotePageJson(html)
        assertNotNull(raw)
        val page = json.decodeFromString<VotePageDto>(raw!!)
        assertEquals("17954417094eb6aa8a38e08cffb9da037a2e746f43", page.sk)
        assertEquals("2026_11687382_-_db18a6", page.voteInfo?.id)
        assertEquals(2, page.voteInfo?.options?.size)
    }

    @Test
    fun `已结束的投票映射成只能看结果`() {
        val page = json.decodeFromString<VotePageDto>(extractVotePageJson(html)!!)
        val vote = page.voteInfo?.toStatusVote()
        assertNotNull(vote)

        assertEquals("你给gta6打几分", vote?.title)
        assertEquals(1950, vote?.participantCount)
        assertFalse(vote?.multiSelect == true)
        assertFalse(vote?.hasVoted == true)
        // status = 0：即使没有截止时间也要判为已结束
        assertTrue(vote?.isExpired(System.currentTimeMillis()) == true)
        assertTrue(vote?.shouldShowResult(System.currentTimeMillis()) == true)

        val options = vote?.options.orEmpty()
        assertEquals(2, options.size)
        assertEquals(267, options[0].votes)
        assertEquals(0.1369f, options[0].ratio, 0.0001f)
        assertEquals(374, options[1].votes)
    }

    @Test
    fun `多选与已投按 limited 和 parted 判断`() {
        val page = json.decodeFromString<VotePageDto>(
            """
            {"sk":"x","vote_info":{"id":"v1","title":"多选","status":"1","limited":"3","parted":"1",
             "option_list":[
               {"id":"a","title":"A","selected":"1","part_num":"1票","part_ratio":"50"},
               {"id":"b","title":"B","selected":"1","part_num":"1票","part_ratio":"50"},
               {"id":"c","title":"C","selected":"0","part_num":"0票","part_ratio":"0"}
             ]}}
            """.trimIndent()
        )
        val vote = page.voteInfo?.toStatusVote()!!
        assertTrue(vote.multiSelect)
        assertEquals(3, vote.maxChoices)
        assertTrue(vote.hasVoted)
        // 进行中且已投：结果照常展示
        assertFalse(vote.isExpired(System.currentTimeMillis()))
        assertEquals(listOf(true, true, false), vote.options.map { it.selected })
        assertEquals(2, vote.options.count { it.selected })
    }

    @Test
    fun `结构变化时不崩`() {
        assertNull(extractVotePageJson("<html>登录</html>"))
        assertNull(VoteInfoDto(id = "", options = emptyList()).toStatusVote())
        assertNull(VoteInfoDto(id = "v1", options = emptyList()).toStatusVote())
    }
}
