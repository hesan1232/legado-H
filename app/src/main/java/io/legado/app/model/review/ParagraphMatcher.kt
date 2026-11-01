package io.legado.app.model.review

/**
 * 段评热点的**段落定位**（纯算法，无 Android 依赖）。
 *
 * ## 要解决的问题
 *
 * 网文源的段评接口只给「段落序号 + 评论数」，**不给段落文字**。而本地 epub 的段落
 * 结构与网文版完全不同（本地可能删广告段、合并短段、加卷首页），序号直接拿来当本地
 * 段落下标必然错位。
 *
 * 参考实现（`book.koplugin/book/review_locate.lua` + `annotations.lua` 的 `locateBatch`）
 * 的办法是 **用文字搜，不用序号猜**：拿该段的**段尾若干个字**当指纹，在整章文字流里搜。
 *
 * > 🔴 参考实现有一处**只对同源书成立**的假设：它用 `paragraphId` 直接索引本地 `<p>`
 * > （`paras[hotspot.range]`）。本地 epub 不能这么做 —— 必须**先向网文取该段落的文字**
 * > （按 `paragraphId` 切网文正文），再拿段尾字来本地搜。`paragraphId` 只用于「取哪段
 * > 文字」，不参与定位。这也是本类入参是「指纹文字列表」而非「段落序号」的原因。
 *
 * ## 算法
 *
 * 1. 调用方把整章各段纯文字按顺序交给 [buildFlow] → 得到拼好的整章流 + 每段的
 *    rune 区间（段与段之间插 `\n`，避免「上段末字 + 下段首字」拼出假命中）。
 * 2. [locate] 对每个指纹找出**所有**出现位置。
 * 3. 唯一出现 → 直接选定。
 * 4. 多处出现 → 按指纹的段落序号排序后，用**已定位的邻居做上下界**，窗口内**唯一**
 *    候选才采用；仍不确定 → **放弃**。
 *
 * ## 为什么「宁可不显示」是对的
 *
 * 段评气泡一旦标错段，用户点开看到的是**另一段**的评论 —— 比不显示糟得多。
 * 参考实现和本实现都选择「不确定就丢」，只在有把握时给结果。
 *
 * 字符按 UTF-16 `Char` 处理（中文在 BMP 内为单 `Char`；正文里没有 emoji）。
 */
object ParagraphMatcher {

    /**
     * 指纹长度：段尾多少个字。
     *
     * 24 是参考实现的实测值（`review_locate.lua: MARK_RUNES = 24`）：太短则在
     * 长章里重复率过高（「他说道。」这种段尾到处都是），太长则一旦本地做过措辞改动
     * 就整段落空。中文正文 24 字已经接近一句话，唯一性足够。
     */
    const val MARK_RUNES = 24

    /**
     * 整章文字流。
     *
     * @param text 各段纯文字用 `\n` 拼接后的整章文字
     * @param segments 每段在 [text] 里的区间（rune 下标，**半开区间** `[start, end)`）
     */
    class Flow(val text: String, val segments: List<Segment>) {

        /** 用二分找某个 rune 属于第几段；落在换行分隔符上返回 -1。 */
        fun segmentIndexAt(rune: Int): Int {
            var lo = 0
            var hi = segments.size - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val seg = segments[mid]
                when {
                    rune < seg.start -> hi = mid - 1
                    rune >= seg.end -> lo = mid + 1
                    else -> return mid
                }
            }
            return -1
        }
    }

    /** 一段在整章流里的位置。 */
    data class Segment(val start: Int, val end: Int) {
        val length: Int get() = end - start
    }

    /**
     * 一个待定位的指纹。
     *
     * @param text 指纹文字（通常是段尾 [MARK_RUNES] 字）
     * @param paragraphOrder 该段在**网文**里的段落序号。仅用于**排序**（让「已定位的
     *        邻居」在书里也是前后关系，上下界才有意义），不参与坐标计算。
     */
    data class Needle(val text: String, val paragraphOrder: Int)

    /** 命中结果。 */
    data class Hit(
        /** 落在第几段（[Flow.segments] 的下标） */
        val segmentIndex: Int,
        /** 在整章流里的起止 rune 下标（半开区间） */
        val runeStart: Int,
        val runeEnd: Int
    )

    /**
     * 把整章各段纯文字拼成流。
     *
     * 段间插 `\n` 而不是直接相连：指纹不跨段，但**相邻两段的边界**如果不隔开，
     * 「上段末尾几个字 + 下段开头几个字」可能拼出另一个指纹的假命中。
     *
     * 空段会被保留为长度 0 的区间（占住位置，让段下标与调用方的段落列表一一对应）。
     */
    fun buildFlow(paragraphs: List<String>): Flow {
        val sb = StringBuilder()
        val segments = ArrayList<Segment>(paragraphs.size)
        paragraphs.forEachIndexed { index, raw ->
            if (index > 0) sb.append('\n')
            val start = sb.length
            sb.append(raw)
            segments.add(Segment(start, sb.length))
        }
        return Flow(sb.toString(), segments)
    }

    /**
     * 取段尾 [count] 个字（按 rune）。
     *
     * 用于「从网文正文里截指纹」。前缀/后缀的空白会先去掉 —— 正文段尾常有空白，
     * 带上就会让本地搜不到。
     */
    fun tail(text: String, count: Int = MARK_RUNES): String {
        val trimmed = text.trim()
        if (count <= 0) return ""
        if (trimmed.length <= count) return trimmed
        return trimmed.substring(trimmed.length - count)
    }

    /**
     * 批量定位。
     *
     * @return `指纹在 needles 里的下标 → 命中`。**没有把握的指纹不会出现在结果里。**
     */
    fun locate(flow: Flow, needles: List<Needle>): Map<Int, Hit> {
        if (needles.isEmpty() || flow.text.isEmpty()) return emptyMap()

        /* 1) 先各自找出**所有**出现位置。用位置列表而不是单个命中 ——
         *    「段尾 24 字在整章里出现两次」在长章里并不罕见（重复的对白/口头禅）。 */
        val entries = ArrayList<Candidate>(needles.size)
        needles.forEachIndexed { index, needle ->
            val text = needle.text.trim()
            if (text.isEmpty()) return@forEachIndexed
            entries.add(
                Candidate(
                    needleIndex = index,
                    needle = text,
                    heads = findAll(flow.text, text),
                    order = needle.paragraphOrder
                )
            )
        }
        if (entries.isEmpty()) return emptyMap()

        // 2) 唯一的直接定
        for (entry in entries) {
            if (entry.heads.size == 1) entry.chosen = entry.heads[0]
        }

        /* 3) 多处的用「已定位邻居」夹逼：候选必须落在前一个已定位项之后、
         *    后一个已定位项之前，且**窗口内只有一个**候选。循环到没有新变化 ——
         *    确定一个可能让它的邻居也唯一。 */
        entries.sortWith(compareBy({ it.order }, { it.needleIndex }))
        var changed = true
        while (changed) {
            changed = false
            for (i in entries.indices) {
                val entry = entries[i]
                if (entry.chosen != null || entry.heads.size <= 1) continue
                var lower: Int? = null
                var upper: Int? = null
                for (k in i - 1 downTo 0) {
                    val chosen = entries[k].chosen
                    if (chosen != null) {
                        lower = chosen
                        break
                    }
                }
                for (k in i + 1 until entries.size) {
                    val chosen = entries[k].chosen
                    if (chosen != null) {
                        upper = chosen
                        break
                    }
                }
                var candidate: Int? = null
                var ambiguous = false
                for (head in entry.heads) {
                    if (lower != null && head < lower) continue
                    if (upper != null && head > upper) continue
                    if (candidate != null) {
                        ambiguous = true
                        break
                    }
                    candidate = head
                }
                if (candidate != null && !ambiguous) {
                    entry.chosen = candidate
                    changed = true
                }
            }
        }

        // 4) 输出，并要求指纹完整落在一段内（跨段说明是假命中）
        val out = HashMap<Int, Hit>()
        for (entry in entries) {
            val head = entry.chosen ?: continue
            val end = head + entry.needle.length
            val segmentIndex = flow.segmentIndexAt(head)
            if (segmentIndex < 0) continue
            val segment = flow.segments[segmentIndex]
            /* 指纹必须**整段落在同一段落内**。跨段只可能是「段尾 + 换行 + 下段首」
             * 之类的拼接假象，标上去就是错段。 */
            if (end > segment.end) continue
            out[entry.needleIndex] = Hit(segmentIndex, head, end)
        }
        return out
    }

    /** 找出 `needle` 在 `haystack` 里的**所有**出现位置（允许重叠）。 */
    private fun findAll(haystack: String, needle: String): List<Int> {
        if (needle.isEmpty() || needle.length > haystack.length) return emptyList()
        val heads = ArrayList<Int>()
        var from = 0
        while (true) {
            val at = haystack.indexOf(needle, from)
            if (at < 0) break
            heads.add(at)
            // 允许重叠：从下一个字符继续找
            from = at + 1
        }
        return heads
    }

    private class Candidate(
        val needleIndex: Int,
        val needle: String,
        val heads: List<Int>,
        val order: Int
    ) {
        var chosen: Int? = null
    }
}
