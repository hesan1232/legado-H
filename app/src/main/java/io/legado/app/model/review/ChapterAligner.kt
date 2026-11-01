package io.legado.app.model.review

/**
 * 本地书目录 ↔ 网文书目录的**章节对齐**（纯算法，无 Android 依赖）。
 *
 * ## 为什么不能用固定偏移
 *
 * 本地 epub（多为精排版/手工整理）与网文源的目录**不是逐条对应**的：本地版通常多出
 * 「封面」「内容简介」「制作说明」这类前置章节，标题还常带「第N章 」前缀；而网文版
 * 有时又把整章拆成 `重逢(1)` / `重逢(2)` 碎片。增删导致的偏移**不是常数**。
 *
 * 参考实现的实测数据（`kindle-forge/backend/weread/doc_match.py` 头部注释）：
 * 固定偏移 `k=2` 只命中 116/658，动态对齐达到 639/649 ≈ **98.5%**。
 *
 * ## 算法（移植自上述 Python 实现，后者移植自 KOReader 的 `lib/toc_matcher.lua`）
 *
 * 1. [stripPartSuffix]：剥标题末尾的分册标记（`重逢(1)` → `重逢`）。**必须在归一化之前**
 *    —— 归一化会把半角括号当标点删掉（`(1)` → 裸 `1`），那时就分不清「分册序号」和
 *    「标题里本来的数字」了。
 * 2. [normalizeTitle]：去空白 + 去标点（含全角）+ 中文数字转阿拉伯（`第二十一章` → `第21章`）。
 * 3. [scorePair]：**先判「剥掉章号前缀后是否相等」**，相等直接给 `1.0` / `0.97` / `0.92`，
 *    不进模糊打分。
 *    > 🔴 参考实现特意强化了这一条：旧版插件只在模糊打分内部剥前缀，且短标题会被压到
 *    > `0.69`（低于 `0.70` 阈值）⇒ **「本地带前缀、网文不带」的短标题永远匹配不上**，
 *    > 这正是短标题书对齐率崩掉的原因。
 * 4. 单调游标 + [DEFAULT_WINDOW] 窗口：游标只往后不回头。朴素两两比对是 O(n²)
 *    （649×658 实测约 7 秒），窗口化后 < 1 秒。
 * 5. 双阈值：模糊分支要 `>= [FUZZY_THRESHOLD]` **且**领先次优 `>= [FUZZY_MARGIN]`。
 * 6. [fillHoles]：两端锚点之间「空洞数 == 目标跨度」时逐条 `>= [FILL_THRESHOLD]` 才补齐。
 * 7. [buildGroups]：把网文的**碎片章**归并到本地章；主对齐漏掉的本地章也能在
 *    「前后锚点夹出的区间」里认领碎片。
 *    > 实测《何以笙箫默》：本地 19 整章 vs 网文 35 碎片章，纯一对一只能对上
 *    > 3/19 = 15.8%，碎片归并后接近全覆盖。
 *
 * ## 下标口径（🔴 容易错，单独说明）
 *
 * 内部**一律用「剔除空标题后的列表下标」**（[Entry.position]），只在最终输出时映射回
 * 调用方的**原始下标**（[Entry.srcIndex]）。原因是空洞填充与碎片归并都在做
 * 「两锚点之间的距离 == 中间项数」这类区间运算 —— 一旦混用原始下标，
 * 中间夹一个空标题就会让跨度凭空多 1，填充逻辑静默失效。
 *
 * 字符按 UTF-16 `Char` 处理。中文标题都在 BMP 内（单 `Char`），与参考实现的
 * 「按码点迭代」等价；标题里不会出现 emoji。
 */
object ChapterAligner {

    /** 模糊分支的阈值：低于此分视为没匹配上。 */
    const val FUZZY_THRESHOLD = 0.70

    /** 模糊分支的领先量：最佳与次优差距小于此值视为「两个都像」，宁可不选。 */
    const val FUZZY_MARGIN = 0.10

    /** 空洞填充的逐条下限。 */
    const val FILL_THRESHOLD = 0.50

    /** 单调游标向后搜索的最大跨度；超出视为「本章无对应」（跳过但不推进游标）。 */
    const val DEFAULT_WINDOW = 150

    /** 章号标记字。`第<数字><这些字>` 才算章号前缀。 */
    private const val CHAPTER_MARKERS = "章卷部篇"

    /** 标题里要丢掉的标点（含全角空格）。 */
    private const val DROP_CHARS = "《》【】：，、。！？—－·　"

    /** 与参考实现的 `strip_ascii_punctuation` 等价（`-` 落在字符类末尾是字面量）。 */
    private val ASCII_PUNCT = Regex("[.,!?;:_/%\\\\()\\[\\]{}-]")

    /** `第<数字><标记>...`；数字部分不得含标记字。 */
    private val CHAPTER_PREFIX = Regex("^(第)([^$CHAPTER_MARKERS]+)([$CHAPTER_MARKERS].*)$")

    /** 剥掉前缀后的主体判据。 */
    private val SUBJECT = Regex("^第\\d+[$CHAPTER_MARKERS]")

    /** 取章号。 */
    private val NUMBER = Regex("^第(\\d+)[$CHAPTER_MARKERS]")

    /**
     * 标题末尾的分册标记：`重逢(1)` / `（二）` / `(上)` / `(1-2)`。
     *
     * 只匹配「分册形态」的括号内容，避免误剥 `（七周年番外）` 这类有意义的括注。
     */
    private val PART_SUFFIX = Regex(
        "\\s*[（(\\[【]\\s*(?:\\d{1,3}|[一二三四五六七八九十百千]+|[上中下]|" +
            "\\d+\\s*[-–—~～至]\\s*\\d+)\\s*[）)\\]】]\\s*$"
    )

    private val CN_DIGITS = mapOf(
        '零' to 0, '〇' to 0, '一' to 1, '二' to 2, '三' to 3, '四' to 4,
        '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9
    )
    private val CN_UNITS = mapOf('十' to 10, '百' to 100, '千' to 1000)

    /** 打分结果的类别。`related` 绕过 margin，`fuzzy` 要过阈值 + margin。 */
    private enum class Kind { EXACT, RELATED, FUZZY, NONE }

    /**
     * 预计算过的标题，供打分热路径使用。
     *
     * 对齐是 O(章节数 × 窗口)（实测 700×690 有十万次量级的打分调用），
     * 归一化与字符计数表都只算一次。
     */
    private class Entry(val srcIndex: Int, title: String) {
        /** 剔除空标题后的列表下标，由 [prepare] 回填。 */
        var position: Int = -1

        val norm: String = normalizeTitle(stripPartSuffix(title))
        val subject: String = SUBJECT.replaceFirst(norm, "")
        val number: Int? = NUMBER.find(norm)?.groupValues?.get(1)?.toIntOrNull()
        val counter: Map<Char, Int> = subject.groupingBy { it }.eachCount()

        fun isFragmentOf(other: Entry): Boolean = isFragment(subject, other.subject)
    }

    /**
     * 对齐结果。
     *
     * @param mapping 本地章**原始下标** → 网文章**原始下标列表**（网文把整章拆成碎片时
     *        会有多个；只需要单章号的调用方用 [firstOriginOf]）。**没有对应项的本地章
     *        不出现在 map 里。**
     * @param anchors 一对一锚点（两侧都单调递增），调试与展示用
     * @param localTotal 参与对齐的本地章数（标题为空的已剔除）
     * @param originTotal 参与对齐的网文章数
     * @param matched 命中的本地章数
     * @param originCovered 被纳入的网文章数（含碎片）—— 比 [matched] 更能反映覆盖率
     */
    data class AlignResult(
        val mapping: Map<Int, List<Int>>,
        val anchors: List<Pair<Int, Int>>,
        val localTotal: Int,
        val originTotal: Int,
        val matched: Int,
        val originCovered: Int
    ) {
        /** 命中的本地章占全部本地章的比例（0..1）。 */
        val ratio: Float
            get() = if (localTotal <= 0) 0f else matched.toFloat() / localTotal

        /** 被纳入的网文章占全部网文章的比例（0..1）。 */
        val coverRatio: Float
            get() = if (originTotal <= 0) 0f else originCovered.toFloat() / originTotal

        /** 取首个对应章（绝大多数场景只要一个）。 */
        fun firstOriginOf(localIndex: Int): Int? = mapping[localIndex]?.firstOrNull()
    }

    // ── 标题归一化 ────────────────────────────────────────────────────

    /**
     * 剥掉标题末尾的分册标记。
     *
     * `第2章 重逢(1)` → `第2章 重逢`。整体就是分册标记（如标题只有 `(1)`）时不剥，
     * 否则会剥成空串。
     */
    fun stripPartSuffix(title: String): String {
        var text = title
        while (true) {
            val match = PART_SUFFIX.find(text) ?: return text
            if (match.range.first <= 0) return text
            text = text.substring(0, match.range.first).trimEnd()
        }
    }

    /** 标题归一化：去空白、去标点、中文数字转阿拉伯。 */
    fun normalizeTitle(title: String): String {
        var text = title.filterNot { it.isWhitespace() }
        text = text.filterNot { it in DROP_CHARS }
        text = ASCII_PUNCT.replace(text, "")
        return normalizeChapterNumber(text)
    }

    /** 把「第X章」里的中文数字换成阿拉伯数字（`第一章` → `第1章`）。 */
    fun normalizeChapterNumber(text: String): String {
        val match = CHAPTER_PREFIX.find(text) ?: return text
        val prefix = match.groupValues[1]
        val body = match.groupValues[2]
        val suffix = match.groupValues[3]
        if (body.isNotEmpty() && body.all { it.isDigit() }) return prefix + body + suffix
        val number = chineseNumberToDecimal(body) ?: return text
        return "$prefix$number$suffix"
    }

    /** 中文数字转十进制；无法解析返回 null（支持千位以内）。 */
    fun chineseNumberToDecimal(text: String): Int? {
        var total = 0
        var section = 0
        var number = 0
        var saw = false
        for (ch in text) {
            val digit = CN_DIGITS[ch]
            if (digit != null) {
                number = digit
                saw = true
                continue
            }
            val unit = CN_UNITS[ch]
            if (unit != null) {
                saw = true
                if (number == 0) number = 1
                if (unit >= 1000) {
                    section += number * unit
                    total += section
                    section = 0
                } else {
                    section += number * unit
                }
                number = 0
            }
        }
        if (!saw) return null
        return total + section + number
    }

    /**
     * 剥掉「第N章/卷/部/篇」前缀后的标题主体。
     *
     * 这个「主体相等」是**最强证据**：两版对同一章的命名往往只在章节号体系上不同
     * （本地「第一章 重逢」vs 网文「第2章 重逢(1)」），主体是一样的。
     */
    fun subjectOf(normalized: String): String = SUBJECT.replaceFirst(normalized, "")

    // ── 相似度打分 ────────────────────────────────────────────────────

    private fun commonPrefixLen(a: String, b: String): Int {
        val n = minOf(a.length, b.length)
        var i = 0
        while (i < n && a[i] == b[i]) i++
        return i
    }

    private fun commonSuffixLen(a: String, b: String): Int {
        var i = a.length - 1
        var j = b.length - 1
        var count = 0
        while (i >= 0 && j >= 0 && a[i] == b[j]) {
            count++
            i--
            j--
        }
        return count
    }

    /** 字符多重集重叠率（分母取较长者）。 */
    private fun characterOverlap(want: Entry, have: Entry): Double {
        val lenA = want.subject.length
        val lenB = have.subject.length
        if (lenA == 0 || lenB == 0) return 0.0
        // 遍历较小的计数表，减少查表次数（结果与顺序无关）
        val smaller = if (want.counter.size > have.counter.size) have.counter else want.counter
        val larger = if (want.counter.size > have.counter.size) want.counter else have.counter
        var common = 0
        for ((ch, count) in smaller) {
            val other = larger[ch] ?: continue
            common += minOf(count, other)
        }
        return common.toDouble() / maxOf(lenA, lenB)
    }

    /** 旧版插件的模糊打分（在 subject 上做，不含章号前缀）。 */
    private fun fuzzyScore(want: Entry, have: Entry): Double {
        val total = maxOf(want.subject.length, have.subject.length)
        if (total == 0) return 0.0
        var score = characterOverlap(want, have) * 0.55
        score += minOf(0.20, commonPrefixLen(want.subject, have.subject).toDouble() / total * 0.20)
        score += minOf(0.15, commonSuffixLen(want.subject, have.subject).toDouble() / total * 0.15)
        if (want.number != null && want.number == have.number) score += 0.20
        /* 🔴 短标题封顶在阈值之下 —— 这是**旧版插件的行为**。参考实现把它留在模糊分支里，
         * 但另外用「剥前缀后相等」提前拦截，所以短标题不再被误伤；保留封顶是为了：
         * 主体只有 1~3 字且只是「字形相似」时，不该仅凭三个字就判定同章。 */
        if (minOf(want.subject.length, have.subject.length) < 4) {
            score = minOf(score, FUZZY_THRESHOLD - 0.01)
        }
        return minOf(score, 1.0)
    }

    /**
     * 打分，返回 (score, kind)。
     *
     * 强证据到弱证据：
     * - 归一化后完全相同                     → `1.0 exact`
     * - **主体相同**：
     *   - 两边都有章号且不同                 → `0.92 related`（见下）
     *   - 否则                               → `1.0 exact`
     * - 主体一方包含另一方（短者 >= 3 字）：
     *   - 章号相同                           → `0.98 related`
     *   - 短者 >= 4 字                       → `0.90 related`
     *   - 短者 3 字                          → `0.82 fuzzy`（证据弱，交给 margin）
     * - 其余                                 → 模糊分 `fuzzy`
     */
    private fun scorePair(want: Entry, have: Entry): Pair<Double, Kind> {
        if (want.norm.isEmpty() || have.norm.isEmpty()) return 0.0 to Kind.NONE
        if (want.norm == have.norm) return 1.0 to Kind.EXACT

        val ws = want.subject
        val hs = have.subject
        if (ws.isNotEmpty() && hs.isNotEmpty()) {
            if (ws == hs) {
                if (want.number != null && have.number != null && want.number != have.number) {
                    /* 两版**章号体系不同**（网文把整章拆成碎片后全局重编号）：
                     * 实测《何以笙箫默》本地「第一章 重逢」= 网文「第2章 重逢(1)」。
                     * 归为 related（绕过 margin）而不是 fuzzy —— 碎片化后网文侧有多个
                     * 同题候选（重逢(1)/重逢(2)），fuzzy 的 margin 会把它们全部否掉。 */
                    return 0.92 to Kind.RELATED
                }
                return 1.0 to Kind.EXACT
            }
            val shorter = if (ws.length <= hs.length) ws else hs
            val longer = if (ws.length <= hs.length) hs else ws
            if (shorter.length >= 3 && longer.contains(shorter)) {
                if (want.number != null && want.number == have.number) return 0.98 to Kind.RELATED
                if (shorter.length >= 4) return 0.90 to Kind.RELATED
                // 3 字包含（「番外二」vs「番外二 点点滴滴」）：证据弱一档
                return 0.82 to Kind.FUZZY
            }
        }
        return fuzzyScore(want, have) to Kind.FUZZY
    }

    /** 在 `[from, endExclusive)` 里找最佳候选；fuzzy 分支要过阈值 + margin。 */
    private fun findBest(want: Entry, items: List<Entry>, from: Int, endExclusive: Int): Int? {
        var bestScore = -1.0
        var bestKind = Kind.NONE
        var bestPosition = -1
        var secondScore = -1.0
        for (i in from until endExclusive) {
            val (score, kind) = scorePair(want, items[i])
            if (score <= 0.0) continue
            if (score > bestScore) {
                secondScore = bestScore
                bestScore = score
                bestKind = kind
                bestPosition = i
            } else if (score > secondScore) {
                secondScore = score
            }
        }
        if (bestPosition < 0) return null
        if (bestKind == Kind.FUZZY) {
            if (bestScore < FUZZY_THRESHOLD) return null
            if (secondScore >= 0 && bestScore - secondScore < FUZZY_MARGIN) return null
        }
        return bestPosition
    }

    // ── 主流程 ────────────────────────────────────────────────────────

    /**
     * 对齐。
     *
     * @param localTitles 本地书目录标题（顺序即目录顺序）
     * @param originTitles 网文书目录标题
     * @param window 单调游标每次向后看的章数
     */
    fun align(
        localTitles: List<String>,
        originTitles: List<String>,
        window: Int = DEFAULT_WINDOW
    ): AlignResult {
        val source = prepare(localTitles)
        val target = prepare(originTitles)

        // 内部一律用 position（列表下标）；最后再映射回原始下标
        val mapping = HashMap<Int, Int>()
        val anchors = ArrayList<Pair<Int, Int>>()
        var cursor = -1
        for (entry in source) {
            val start = cursor + 1
            if (start >= target.size) break
            val end = minOf(target.size, start + window)
            val found = findBest(entry, target, start, end)
            if (found == null) {
                /* 窗口内无解：本章无对应（如「封面」「内容简介」），**游标不推进**。
                 * 不推进是关键 —— 否则一个前置章节就会把后面整段错开。 */
                continue
            }
            mapping[entry.position] = found
            anchors.add(entry.position to found)
            cursor = found
        }

        fillHoles(mapping, anchors, source, target)
        val groups = buildGroups(source, target, mapping)

        val rawMapping = LinkedHashMap<Int, List<Int>>()
        var covered = 0
        for ((srcPos, tgtPositions) in groups) {
            val rawTargets = tgtPositions.map { target[it].srcIndex }
            rawMapping[source[srcPos].srcIndex] = rawTargets
            covered += rawTargets.size
        }
        /* `anchors` 只在主对齐时记（不含空洞填充的项）。对外如实反映最终结果 ——
         * 否则调用方拿 anchors 做展示会看到「命中数比 anchors 多」，白查半天。 */
        val finalAnchors = mapping.entries
            .sortedBy { it.key }
            .map { source[it.key].srcIndex to target[it.value].srcIndex }
        return AlignResult(
            mapping = rawMapping,
            anchors = finalAnchors,
            localTotal = source.size,
            originTotal = target.size,
            matched = groups.size,
            originCovered = covered
        )
    }

    /** 预计算并剔除标题为空的项，同时回填 [Entry.position]。 */
    private fun prepare(titles: List<String>): List<Entry> {
        val out = ArrayList<Entry>(titles.size)
        titles.forEachIndexed { index, title ->
            val entry = Entry(index, title)
            if (entry.norm.isNotEmpty()) {
                entry.position = out.size
                out.add(entry)
            }
        }
        return out
    }

    /**
     * 两端锚点之间的空洞数 == 目标跨度时，逐条相似度 `>= [FILL_THRESHOLD]` 才补齐。
     *
     * 只处理「锚点之间」—— 首锚之前、末锚之后留空，因为前后置章节（封面/后记）
     * 本来就不保证存在。
     */
    private fun fillHoles(
        mapping: HashMap<Int, Int>,
        anchors: List<Pair<Int, Int>>,
        source: List<Entry>,
        target: List<Entry>
    ) {
        if (anchors.size < 2) return
        for (a in 0 until anchors.size - 1) {
            val leftSrc = anchors[a].first
            val leftTgt = anchors[a].second
            val rightSrc = anchors[a + 1].first
            val rightTgt = anchors[a + 1].second
            val holes = ArrayList<Entry>()
            for (i in leftSrc + 1 until rightSrc) {
                if (mapping[i] == null) holes.add(source[i])
            }
            if (holes.isEmpty()) continue
            // 空洞数必须与目标跨度**完全相等**，否则说明是真实的增删章（不猜）
            if (holes.size != rightTgt - leftTgt - 1) continue

            val proposed = ArrayList<Int>(holes.size)
            var ok = true
            for ((k, hole) in holes.withIndex()) {
                val tgtPosition = leftTgt + k + 1
                if (scorePair(hole, target[tgtPosition]).first < FILL_THRESHOLD) {
                    ok = false
                    break
                }
                proposed.add(tgtPosition)
            }
            if (!ok) continue
            holes.forEachIndexed { k, hole -> mapping[hole.position] = proposed[k] }
        }
    }

    /**
     * 把网文碎片章归并到本地章；主对齐漏掉的本地章也能认领区间内的碎片。
     *
     * 返回 `{本地 position: [网文 position, ...]}`，首元素是锚点自身。
     */
    private fun buildGroups(
        source: List<Entry>,
        target: List<Entry>,
        mapping: Map<Int, Int>
    ): Map<Int, List<Int>> {
        val items = mapping.entries.sortedBy { it.key }.map { it.key to it.value }
        val groups = LinkedHashMap<Int, MutableList<Int>>()

        for (k in items.indices) {
            val srcPosition = items[k].first
            val tgtPosition = items[k].second
            val upper = if (k + 1 < items.size) items[k + 1].second else target.size
            val group = mutableListOf(tgtPosition)
            for (j in tgtPosition + 1 until upper) {
                if (source[srcPosition].isFragmentOf(target[j])) group.add(j)
            }
            groups[srcPosition] = group
        }

        // 未被主对齐命中的本地章：在「前后锚点夹出的区间」里认领未被占用的碎片
        val claimed = HashSet<Int>()
        groups.values.forEach { claimed.addAll(it) }
        for (entry in source) {
            if (groups.containsKey(entry.position)) continue
            var lo = 0
            var hi = target.size
            for ((si, ti) in items) {
                if (si < entry.position) {
                    val group = groups[si]
                    val last = if (group != null) group.max() else ti
                    lo = maxOf(lo, last + 1)
                } else if (si > entry.position) {
                    hi = minOf(hi, ti)
                    break
                }
            }
            if (lo >= hi) continue
            val picked = ArrayList<Int>()
            for (j in lo until hi) {
                if (j in claimed) continue
                if (entry.isFragmentOf(target[j])) picked.add(j)
            }
            if (picked.isNotEmpty()) {
                groups[entry.position] = picked
                claimed.addAll(picked)
            }
        }
        return groups
    }

    /** `part` 是否是 `whole` 的一个碎片章（按 subject 判定，对称）。 */
    private fun isFragment(whole: String, part: String): Boolean {
        if (whole.isEmpty() || part.isEmpty()) return false
        if (whole == part) return true
        val shorter = if (whole.length <= part.length) whole else part
        val longer = if (whole.length <= part.length) part else whole
        if (shorter.length >= 3 && longer.contains(shorter)) return true
        val lcs = lcsLen(whole, part)
        return lcs >= 4 && lcs >= shorter.length * 0.4
    }

    /** 最长公共子串长度（标题很短，O(n*m) 够用）。 */
    private fun lcsLen(a: String, b: String): Int {
        if (a.isEmpty() || b.isEmpty()) return 0
        var prev = IntArray(b.length + 1)
        var best = 0
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            val ai = a[i - 1]
            for (j in 1..b.length) {
                if (ai == b[j - 1]) {
                    cur[j] = prev[j - 1] + 1
                    if (cur[j] > best) best = cur[j]
                }
            }
            prev = cur
        }
        return best
    }
}
