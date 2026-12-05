package org.kazusa.matter.data.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 页内卡片（文章 / 投票 / 问答）的解析口径。
 *
 * 样本来自 2026-11-23 对 m.weibo.cn 的真实抓取：
 * - 文章：`page_info.type = "article"`、`object_type = 5`（数字）、`page_pic` 是对象。
 * - 投票 / 问答：m.weibo.cn 未采到样本，结构按官方客户端的 `object_type` 判据构造，
 *   用于锁住「字段变了也不能崩、不能误判成视频」这条底线。
 */
class StatusPageCardTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private fun status(pageInfo: String): WeiboStatusDto =
        json.decodeFromString("""{"id":1,"text":"","page_info":$pageInfo}""")

    @Test
    fun `文章卡取 content1 作标题、page_title 作作者`() {
        // 真实样本：id=5354593653358864，机器之心Pro 的头条文章
        val card = status(
            """
            {
              "type": "article",
              "object_type": 5,
              "page_pic": {"height": "450", "url": "https://wx2.sinaimg.cn/large/ee3b7d6c.jpg", "width": "800"},
              "page_url": "https://weibo.com/ttarticle/p/show?id=2309405354593650868379",
              "page_title": "机器之心Pro",
              "url_ori": "http://t.cn/AXlY23Sl",
              "content1": "神经网络可解释性被AI解决了？90%神经元只有一个功能",
              "content2": ""
            }
            """.trimIndent()
        ).pageCard

        assertEquals(StatusPageCardKind.ARTICLE, card?.kind)
        assertEquals("神经网络可解释性被AI解决了？90%神经元只有一个功能", card?.title)
        assertEquals("机器之心Pro", card?.subtitle)
        // page_pic 是对象，必须由 WeiboPagePicSerializer 取出 url
        assertEquals("https://wx2.sinaimg.cn/large/ee3b7d6c.jpg", card?.coverUrl)
        assertEquals("https://weibo.com/ttarticle/p/show?id=2309405354593650868379", card?.url)
    }

    @Test
    fun `投票的真实样本带出选项与票数`() {
        // 真实样本：weibo.com/5955106173/5368125046656614（stage1st宅社区，2026-11-23 抓取）
        // type 是数字串 "23"，选项不在 page_info 顶层而在 card_info.vote_object 里
        val card = status(
            """
            {
              "type": "23",
              "object_type": "hudongvote",
              "page_id": "2317162026_11687382_-_db18a6",
              "page_title": "你给gta6打几分",
              "page_desc": "",
              "page_pic": "https://h5.sinaimg.cn/upload/100/721/2019/03/14/vote.png",
              "page_url": "https://vote.weibo.com/h5/index/index?vote_id=2026_11687382_-_db18a6&from=1FFFF96039&weiboauthoruid=5955106173",
              "object_id": "1022:2317162026_11687382_-_db18a6",
              "card_info": {
                "card_type": 122,
                "page_id": "2317162026_11687382_-_db18a6",
                "vote_object": {
                  "id": "2026_11687382_-_db18a6",
                  "content": "你给gta6打几分",
                  "user_id": 5955106173,
                  "user_nick": "stage1st宅社区",
                  "vote_type": 0,
                  "state": 0,
                  "expire_date": 1795430604,
                  "is_multi_select": 0,
                  "minimum": 1,
                  "maximum": 1,
                  "part_num_unitname": "票",
                  "part_info": 1950,
                  "parted": 0,
                  "vote_list": [
                    {"id": "30803336", "content": "世一游，是奇迹 满分5分", "selected": 0, "part_num": "267", "part_ratio": "0.14"},
                    {"id": "30803337", "content": "好玩，但有的地方难绷 4分", "selected": 0, "part_num": "374", "part_ratio": "0.19"}
                  ]
                }
              }
            }
            """.trimIndent()
        ).pageCard

        assertEquals(StatusPageCardKind.VOTE, card?.kind)
        assertEquals("你给gta6打几分", card?.title)
        assertEquals("2026_11687382_-_db18a6", card?.voteId)

        val vote = card?.vote
        assertEquals("2026_11687382_-_db18a6", vote?.id)
        assertEquals("stage1st宅社区", vote?.authorName)
        assertEquals(1950, vote?.participantCount)
        assertEquals("票", vote?.participantUnit)
        assertEquals(false, vote?.multiSelect)
        assertEquals(1795430604_000L, vote?.expireAtMillis)
        assertEquals(false, vote?.hasVoted)

        val options = vote?.options.orEmpty()
        assertEquals(2, options.size)
        assertEquals("世一游，是奇迹 满分5分", options[0].text)
        assertEquals(267, options[0].votes)
        assertEquals(0.14f, options[0].ratio)
        assertEquals(374, options[1].votes)
        // 截止时间已过：结果要能落到「已结束」
        assertEquals(true, vote?.isExpired(1795430604_000L))
        assertEquals(true, vote?.shouldShowResult(1795430604_000L))
    }

    @Test
    fun `投票与问答按 object_type 识别`() {
        val vote = status(
            """{"type":"vote","object_type":"hudongvote","content1":"你支持哪一方？",
               "content2":"已有 1234 人参与","page_url":"https://m.weibo.cn/p/index?containerid=xxx"}"""
        ).pageCard
        assertEquals(StatusPageCardKind.VOTE, vote?.kind)
        assertEquals("你支持哪一方？", vote?.title)
        assertEquals("已有 1234 人参与", vote?.subtitle)

        val qa = status(
            """{"type":"wenda","object_type":"wenda","content1":"为什么天空是蓝的？",
               "content2":"瑞利散射","page_url":"https://m.weibo.cn/p/index?containerid=yyy"}"""
        ).pageCard
        assertEquals(StatusPageCardKind.QA, qa?.kind)
        assertEquals("为什么天空是蓝的？", qa?.title)
    }

    @Test
    fun `视频与话题不产生页内卡片`() {
        // 视频由 media_info 承载，已经进了媒体宫格，不能再画一张卡
        assertNull(
            status(
                """{"type":"video","object_type":11,
                   "page_title":"视频标题","media_info":{"duration":30}}"""
            ).pageCard
        )
        // 话题 / 搜索话题 / 地点：正文里已有链接样式
        assertNull(status("""{"type":"topic","object_type":0,"page_title":"#话题#"}""").pageCard)
        assertNull(status("""{"type":"search_topic","object_type":0,"page_title":"#话题#"}""").pageCard)
        assertNull(status("""{"type":"place","page_title":"某地"}""").pageCard)
    }

    @Test
    fun `字段缺失或类型异常时不崩也不误判`() {
        assertNull(status("""{"type":"article"}""").pageCard) // 没有标题也没有链接
        assertNull(status("""{"object_type":null}""").pageCard)
        // object_type 为数字时统一读成字符串，不被当成 article
        assertNull(status("""{"object_type":5}""").pageCard)
    }

    @Test
    fun `列表裁剪成 webpage 时按 page_url 认出投票与文章`() {
        // 搜索 / 话题 / 推荐流只下发 `type = "webpage"`，object_type 已丢，
        // 只剩 page_url；这类响应此前会退化成正文里的一条网页链接。
        val vote = status(
            """{"type":"webpage",
               "page_url":"https://vote.weibo.com/h5/index/index?vote_id=2026_11563712_-_fe7b22",
               "content1":"你们给 GTA6 怎么打分"}"""
        ).pageCard
        assertEquals(StatusPageCardKind.VOTE, vote?.kind)
        assertEquals("2026_11563712_-_fe7b22", vote?.voteId)

        val article = status(
            """{"type":"webpage",
               "page_url":"https://weibo.com/ttarticle/p/show?id=2309405354593650868379",
               "content1":"文章标题"}"""
        ).pageCard
        assertEquals(StatusPageCardKind.ARTICLE, article?.kind)
        // 文章没有投票句柄
        assertNull(article?.voteId)

        // 普通网页链接不能因为放宽判据就冒出一张卡
        assertNull(
            status("""{"type":"webpage","page_url":"https://example.com/a","content1":"标题"}""").pageCard
        )
    }

    @Test
    fun `page_url 缺失时用正文短链兜底`() {
        val card = status(
            """{"type":"article","content1":"标题","url_ori":"http://t.cn/ABC"}"""
        ).pageCard
        assertEquals("http://t.cn/ABC", card?.url)
    }
}
