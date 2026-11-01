package io.legado.app.model.review

import io.legado.app.model.review.BookCandidateRanker.Candidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [BookCandidateRanker] 的单测。
 *
 * 打分口径对着 `kindle-forge/backend/weread/doc_match.py` 的 `score_book_candidate`。
 * 重点钉住两条会「把评论挂到别人书上」的路径：
 *
 * 1. 作者明确冲突必须扣到 70 分（不达自动绑定线）；
 * 2. 无关书名必须低于候选下限 [BookCandidateRanker.CANDIDATE_MIN_SCORE]，不展示给用户。
 */
class BookCandidateRankerTest {

    // ── 书名归一化 ────────────────────────────────────────────────────

    @Test
    fun normalize_stripsBracketAndFileExtension() {
        assertEquals("诡秘之主", BookCandidateRanker.normalizeBookTitle("诡秘之主（校对版）.epub"))
        assertEquals("诡秘之主", BookCandidateRanker.normalizeBookTitle("《诡秘之主》"))
        assertEquals("诡秘之主", BookCandidateRanker.normalizeBookTitle("诡秘之主【插图版】"))
    }

    @Test
    fun normalize_stripsVersionNoise() {
        assertEquals("诡秘之主", BookCandidateRanker.normalizeBookTitle("诡秘之主精校版"))
        assertEquals("诡秘之主", BookCandidateRanker.normalizeBookTitle("诡秘之主全本"))
    }

    // ── 书名打分 ──────────────────────────────────────────────────────

    @Test
    fun score_exactTitleIsFull() {
        assertEquals(
            100,
            BookCandidateRanker.score("诡秘之主", null, Candidate("诡秘之主"))
        )
    }

    /** ISBN 相同是最强证据，书名不一样也给满分（不同版本的改名）。 */
    @Test
    fun score_sameIsbnWinsRegardlessOfTitle() {
        assertEquals(
            100,
            BookCandidateRanker.score(
                localTitle = "诡秘之主",
                localAuthor = null,
                candidate = Candidate("另一个书名", isbn = "9787536694015"),
                localIsbn = "978-7-5366-9401-5"
            )
        )
    }

    @Test
    fun score_substringGetsSeventy() {
        assertEquals(
            70,
            BookCandidateRanker.score("宿命之环", null, Candidate("宿命之环 番外"))
        )
    }

    /** 作者明确冲突 -30：仍能展示，但**不够自动绑定**。 */
    @Test
    fun score_authorConflictDropsBelowAutoBind() {
        val value = BookCandidateRanker.score(
            "诡秘之主", "爱潜水的乌贼", Candidate("诡秘之主", "某个盗版作者")
        )
        assertEquals(70, value)
        assertFalse(BookCandidateRanker.canAutoBind(value, 0.9f))
    }

    @Test
    fun score_authorMatchStaysCappedAtHundred() {
        assertEquals(
            100,
            BookCandidateRanker.score(
                "诡秘之主", "爱潜水的乌贼", Candidate("诡秘之主", "爱潜水的乌贼")
            )
        )
    }

    /** 「宿命之环」vs「环之宿命」：字面全同但语序不同，二元组只共享 1 个。 */
    @Test
    fun score_unrelatedWordOrderScoresLow() {
        val value = BookCandidateRanker.score("宿命之环", null, Candidate("环之宿命"))
        assertEquals(20, value)
        assertTrue(
            "低于候选下限，不该展示给用户",
            value < BookCandidateRanker.CANDIDATE_MIN_SCORE
        )
    }

    @Test
    fun score_emptyTitlesAreZero() {
        assertEquals(0, BookCandidateRanker.score("", null, Candidate("诡秘之主")))
        assertEquals(0, BookCandidateRanker.score("诡秘之主", null, Candidate("")))
    }

    // ── 排序与过滤 ────────────────────────────────────────────────────

    @Test
    fun rank_sortsByScoreAndDropsNoise() {
        val candidates = listOf(
            Candidate("诡秘之主", "某个别人", bookUrl = "noise"),
            Candidate("完全不同的书", "另一个作者", bookUrl = "junk"),
            Candidate("诡秘之主", "爱潜水的乌贼", bookUrl = "best")
        )

        val ranked = BookCandidateRanker.rank("诡秘之主", "爱潜水的乌贼", candidates)

        assertEquals("无关书被过滤", 2, ranked.size)
        assertEquals("best", ranked[0].candidate.bookUrl)
        assertEquals(100, ranked[0].score)
        assertEquals("noise", ranked[1].candidate.bookUrl)
        assertEquals(70, ranked[1].score)
    }

    @Test
    fun rank_respectsLimit() {
        val candidates = (1..20).map { Candidate("诡秘之主") }
        val ranked = BookCandidateRanker.rank("诡秘之主", null, candidates, limit = 5)
        assertEquals(5, ranked.size)
    }

    // ── 自动绑定 ──────────────────────────────────────────────────────

    /**
     * 自动绑定要**两个条件同时**满足：分数够 + 章节对齐率够。
     *
     * 书名精确命中但章节几乎对不上 = 不同版本/译本，静默绑上去只会往正文里注入
     * 别的书的内容 ⇒ 必须退回候选列表让用户点一下。
     */
    @Test
    fun canAutoBind_requiresBothScoreAndAlignRatio() {
        assertTrue(BookCandidateRanker.canAutoBind(100, 0.9f))
        assertTrue(BookCandidateRanker.canAutoBind(100, 0.5f))
        assertFalse("分数够但对齐率不够", BookCandidateRanker.canAutoBind(100, 0.3f))
        assertFalse("对齐率够但分数不够", BookCandidateRanker.canAutoBind(90, 0.9f))
    }
}
