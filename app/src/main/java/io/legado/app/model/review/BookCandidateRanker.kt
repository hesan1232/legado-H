package io.legado.app.model.review

/**
 * 用「本地书的书名 + 作者」给网文源的搜索结果打分排序（纯算法，无 Android 依赖）。
 *
 * ## 为什么要打分而不是「取第一条」
 *
 * 同一个书名在网文源里可能有多个结果：不同作者的同名书、盗版站的不同版本、
 * 「XX（校对版）」「XX 番外」这类衍生条目。取第一条会把评论挂到**别人的书**上。
 *
 * 参考实现：`kindle-forge/backend/weread/doc_match.py` 的
 * `score_book_candidate` / `rank_book_candidates`。评分口径（0~100）：
 *
 * | 证据 | 分 |
 * |---|---|
 * | ISBN 相同 | 100 |
 * | 归一化书名完全相同 | 100（作者明确冲突 **-30**） |
 * | 一方是另一方子串（都 >= 2 字） | 70 |
 * | 其余按二元组 Dice 相似度 | 0~60 |
 * | 作者一致 / 一方包含另一方 | **+10** |
 * | 作者明确冲突 | **-30** |
 *
 * ## 两个阈值的来由
 *
 * - [AUTO_BIND_SCORE] = 100：只有「ISBN 相同」或「书名完全相同且作者不冲突」才自动绑定。
 * - [AUTO_BIND_MIN_RATIO] = 0.50：书名精确命中但**章节几乎对不上**说明是不同版本/译本，
 *   静默绑上去只会往正文里注入**别的书**的评论 —— 宁可退回候选列表让用户点一下。
 * - [CANDIDATE_MIN_SCORE] = 25：低于此分是同名/同题材的**无关书**
 *   （参考实现实测「力量训练原理」会带出「力量训练基础」这种 17 分的噪声）。
 */
object BookCandidateRanker {

    /** 达到该分数即可**自动绑定**，不必让用户确认。 */
    const val AUTO_BIND_SCORE = 100

    /**
     * 自动绑定的**章节对齐率**下限。
     *
     * 书名精确命中但章节几乎对不上 = 不同版本/译本，静默绑上去只会往正文里注入
     * 别的书的内容。低于此值退回候选列表。
     */
    const val AUTO_BIND_MIN_RATIO = 0.50f

    /** 候选列表的最低分，低于此分视为无关书，不展示。 */
    const val CANDIDATE_MIN_SCORE = 25

    /** 书名里的括号说明：`《诡秘之主》（校对版）` → 去掉括号部分。 */
    private val BRACKET = Regex("[（(\\[【][^）)\\]】]*[）)\\]】]")

    /** 电子书文件后缀。本地书场景很常见（导入的 `书名.epub`）。 */
    private val FILE_EXT = Regex("\\.(?:epub|txt|mobi|azw3|pdf|azw)\\s*$", RegexOption.IGNORE_CASE)

    /** 版本噪声后缀。 */
    private val VERSION_NOISE = Regex("(?:校对版|精校版|校对|全本|完结|未删节|典藏版|收藏版|精排|多看)+$")

    private val NON_ISBN = Regex("[^0-9Xx]")

    /**
     * 一个候选书。
     *
     * 只放打分需要的最小集合 —— 上层用 `SearchBook` 构造它，不需要让算法依赖数据实体。
     *
     * @param name 网文里的书名
     * @param author 网文里的作者
     * @param bookUrl 网文详情页（回传给上层用）
     * @param originName 书源名（展示用）
     * @param isbn ISBN（本地 epub 的 OPF 里有时带）
     */
    data class Candidate(
        val name: String,
        val author: String? = null,
        val bookUrl: String = "",
        val originName: String = "",
        val isbn: String? = null
    )

    /** 打分后的候选。 */
    data class Scored(val candidate: Candidate, val score: Int)

    /**
     * 书名归一化：剥括号说明 / 文件后缀 / 版本噪声，再去空白标点。
     *
     * 对齐参考实现的 `normalize_book_title`（它对应插件 `book_matcher.lua` 的
     * `strip_search_noise`，另外多处理了「书名（校对版）.epub」这种上传文档的常见形态）。
     */
    fun normalizeBookTitle(text: String): String {
        var result = BRACKET.replace(text, "")
        result = FILE_EXT.replace(result, "")
        result = VERSION_NOISE.replace(result, "")
        return ChapterAligner.normalizeTitle(result)
    }

    /** 抽 ISBN 的数字部分（ISBN 可能带 `-` 或结尾 `X`）。 */
    private fun isbnDigits(text: String?): String =
        if (text.isNullOrEmpty()) "" else NON_ISBN.replace(text, "").uppercase()

    /**
     * 字符**二元组** Dice 系数。
     *
     * 书名很短（2~8 字），用字符集合重叠会严重高估 —— 「宿命之环」与「宿命」共享 2/4 个字，
     * 会被判成很像；二元组能区分「共享词」和「同一个书名」。
     */
    fun titleSimilarity(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.length < 2 || b.length < 2) return 0.0
        val ga = HashSet<String>(a.length)
        for (i in 0 until a.length - 1) ga.add(a.substring(i, i + 2))
        val gb = HashSet<String>(b.length)
        for (i in 0 until b.length - 1) gb.add(b.substring(i, i + 2))
        if (ga.isEmpty() || gb.isEmpty()) return 0.0
        var common = 0
        for (item in ga) if (item in gb) common++
        return 2.0 * common / (ga.size + gb.size)
    }

    /** 给单个候选打分（0~100，100 = 可以自动绑定）。 */
    fun score(
        localTitle: String,
        localAuthor: String?,
        candidate: Candidate,
        localIsbn: String = ""
    ): Int {
        val want = normalizeBookTitle(localTitle)
        val have = normalizeBookTitle(candidate.name)
        if (want.isEmpty() || have.isEmpty()) return 0

        val isbnA = isbnDigits(localIsbn)
        val isbnB = isbnDigits(candidate.isbn)
        if (isbnA.isNotEmpty() && isbnB.isNotEmpty() && isbnA == isbnB) return 100

        var result = when {
            want == have -> 100
            minOf(want.length, have.length) >= 2 && (want in have || have in want) -> 70
            else -> Math.round(titleSimilarity(want, have) * 60).toInt()
        }

        val wantAuthor = normalizeBookTitle(localAuthor.orEmpty())
        val haveAuthor = normalizeBookTitle(candidate.author.orEmpty())
        if (wantAuthor.isNotEmpty() && haveAuthor.isNotEmpty()) {
            if (wantAuthor == haveAuthor || wantAuthor in haveAuthor || haveAuthor in wantAuthor) {
                result += 10
            } else {
                result -= 30
            }
        }
        return result.coerceIn(0, 100)
    }

    /**
     * 给候选列表打分并按分降序返回（低于 [minScore] 的噪声候选丢掉）。
     *
     * @param limit 最多返回几条
     */
    fun rank(
        localTitle: String,
        localAuthor: String?,
        candidates: List<Candidate>,
        localIsbn: String = "",
        limit: Int = 10,
        minScore: Int = CANDIDATE_MIN_SCORE
    ): List<Scored> {
        val scored = ArrayList<Scored>(candidates.size)
        for (candidate in candidates) {
            val value = score(localTitle, localAuthor, candidate, localIsbn)
            if (value <= 0 || value < minScore) continue
            scored.add(Scored(candidate, value))
        }
        // 同分时保持原顺序（stable sort），与参考实现的 sort(key=-score) 一致
        scored.sortWith(compareByDescending { it.score })
        return if (scored.size > limit) scored.subList(0, limit).toList() else scored
    }

    /**
     * 是否可以**自动绑定**。
     *
     * 两个条件都要满足：分数到 [AUTO_BIND_SCORE]，且**章节对齐率**达到
     * [AUTO_BIND_MIN_RATIO]。后者是防止「同名不同版本」被静默绑上。
     */
    fun canAutoBind(topScore: Int, alignRatio: Float): Boolean =
        topScore >= AUTO_BIND_SCORE && alignRatio >= AUTO_BIND_MIN_RATIO
}
