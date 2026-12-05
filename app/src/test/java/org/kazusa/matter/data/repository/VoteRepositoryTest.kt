package org.kazusa.matter.data.repository

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kazusa.matter.core.network.ApiResult
import org.kazusa.matter.data.model.StatusVote
import org.kazusa.matter.data.model.StatusVoteOption
import org.kazusa.matter.data.model.VoteSnapshot

@OptIn(ExperimentalCoroutinesApi::class)
class VoteRepositoryTest {

    private val vote = StatusVote(
        id = "2026_11687382_-_db18a6",
        title = "你给gta6打几分",
        participantCount = 1950,
        options = listOf(
            StatusVoteOption(id = "30803336", text = "满分"),
            StatusVoteOption(id = "30803337", text = "四分")
        )
    )

    private val votedResult = vote.copy(
        hasVoted = true,
        participantCount = 1951,
        options = listOf(
            StatusVoteOption(id = "30803336", text = "满分", votes = 268, ratio = 0.14f, selected = true),
            StatusVoteOption(id = "30803337", text = "四分", votes = 374, ratio = 0.19f)
        )
    )

    @Test
    fun submitsWithFetchedTokenAndKeepsServerResult() = runTest {
        val submitted = mutableListOf<Pair<String, String>>()
        val repository = VoteRepository(
            fetchSnapshot = { ApiResult.Success(VoteSnapshot(vote = vote, sk = "sk-1")) },
            submitVote = { _, ids, sk ->
                submitted += ids.joinToString(",") to sk
                ApiResult.Success(votedResult)
            }
        )

        assertNull(repository.vote(vote, listOf("30803336")))

        assertEquals(listOf("30803336" to "sk-1"), submitted)
        val state = repository.state.value
        assertEquals(votedResult, state.votes[vote.id])
        assertFalse(vote.id in state.pending)
        // 票数以服务端为准，不做本地 +1 估算
        assertEquals(1951, repository.voteOf(vote).participantCount)
    }

    @Test
    fun tokenIsFetchedOncePerVote() = runTest {
        var fetchCount = 0
        val repository = VoteRepository(
            fetchSnapshot = {
                fetchCount++
                ApiResult.Success(VoteSnapshot(vote = vote, sk = "sk-1"))
            },
            submitVote = { _, _, _ -> ApiResult.Success(votedResult) }
        )

        repository.vote(vote, listOf("30803336"))
        repository.vote(votedResult, listOf("30803337"))

        assertEquals(1, fetchCount)
    }

    @Test
    fun fetchFailureDoesNotSubmitAndSurfacesMessage() = runTest {
        var submitCount = 0
        val repository = VoteRepository(
            fetchSnapshot = { ApiResult.Error(message = "投票页读取失败") },
            submitVote = { _, _, _ ->
                submitCount++
                ApiResult.Success(votedResult)
            }
        )

        assertEquals("投票页读取失败", repository.vote(vote, listOf("30803336")))
        assertEquals(0, submitCount)
        assertTrue(repository.state.value.votes.isEmpty())
        assertFalse(vote.id in repository.state.value.pending)
    }

    @Test
    fun submitFailureLeavesStateUnchanged() = runTest {
        val repository = VoteRepository(
            fetchSnapshot = { ApiResult.Success(VoteSnapshot(vote = vote, sk = "sk-1")) },
            submitVote = { _, _, _ -> ApiResult.Error(code = 100001, message = "投票已结束") }
        )

        assertEquals("投票已结束", repository.vote(vote, listOf("30803336")))
        assertTrue(repository.state.value.votes.isEmpty())
        assertFalse(vote.id in repository.state.value.pending)
        assertEquals(1950, repository.voteOf(vote).participantCount)
    }

    @Test
    fun repeatedClickWhilePendingIsIgnored() = runTest {
        var submitCount = 0
        val repository = VoteRepository(
            fetchSnapshot = { ApiResult.Success(VoteSnapshot(vote = vote, sk = "sk-1")) },
            submitVote = { _, _, _ ->
                submitCount++
                delay(1_000)
                ApiResult.Success(votedResult)
            }
        )

        val first = launch { repository.vote(vote, listOf("30803336")) }
        runCurrent()
        assertTrue(vote.id in repository.state.value.pending)

        // 同一个选项连点：必须直接返回，不能再打一次写请求
        assertNull(repository.vote(vote, listOf("30803336")))
        first.join()

        assertEquals(1, submitCount)
        assertFalse(vote.id in repository.state.value.pending)
    }

    @Test
    fun switchingAccountDropsLateResult() = runTest {
        val repository = VoteRepository(
            fetchSnapshot = { ApiResult.Success(VoteSnapshot(vote = vote, sk = "sk-1")) },
            submitVote = { _, _, _ ->
                delay(1_000)
                ApiResult.Success(votedResult)
            }
        )

        val job = launch { repository.vote(vote, listOf("30803336")) }
        runCurrent()
        // 换账号：旧账号的在途结果不能再写回新会话
        repository.clear()
        job.join()

        assertTrue(repository.state.value.votes.isEmpty())
        assertTrue(repository.state.value.pending.isEmpty())
    }
}
