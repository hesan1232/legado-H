package io.legado.app.ui.book.read.page.provider

import kotlin.math.abs

/**
 * 容器盒子「一个盒子只画一次」的分组计算（P4-26 / 未做项清单 #37）。
 *
 * ## 为什么要有这个对象
 *
 * 此前一个盒子**按行绘制**：每一行画自己那一段矩形（背景 + 左右边框），
 * 再靠 [BoxSeam] 的叠缝把相邻行「粘」起来。这条路走到头有三个去不掉的毛病：
 *
 * 1. **叠印**：叠缝意味着相邻两行有一段被画了两遍。不透明色看不出来，
 *    半透明（真书 `.intro-box` rgba(255,255,255,0.8)）就会在每条行界留一道
 *    更深/更亮的带 —— 用户真机反馈的就是这个。
 * 2. **右边框逐行断开**：右边框是每行矩形的一部分，行的左右边界只要差一点
 *    （首行缩进、末行短、float 绕排 `[io.legado.app.ui.book.read.page.provider.LineBreaker.widthAt]`），
 *    边框就错开成一段一段。
 * 3. **行距空隙**：只能靠 `boxGapBefore/After` 把背景往上下各撑半个行距去补。
 *
 * 现在改成：**一个盒子只画一次**。由组内第一行（owner）算出整盒的矩形，
 * 一次性画完背景 + 四边边框 + 四个圆角 + 阴影；组内其余行不再画盒子。
 *
 * 🔴 **绘制顺序是对的**：`TextLine.draw` 是按行依次调用的，owner 是组内第一行，
 * 它画的整块背景会先落盘，后续行再画自己的文字 ⇒ 文字压在背景之上，
 * 与「先底后字」的既有顺序一致。`canvasRecorder` 的录制也是**每行独立**的，
 * 重放仍按行顺序，不受影响。
 *
 * ## 分组判据：为什么用 `firstLine`/`lastLine` 而不是「实例同一性」
 *
 * 三种候选判据，只有 `firstLine`/`lastLine` 同时满足下面两条：
 *
 * - **实例同一性（`===`）**：容器盒子横跨多段时，排版层给每段各造一个
 *   `EpubBoxFrame`（`firstLine`/`lastLine` 由 `containerFirst`/`containerLast` 给出），
 *   实例不同 ⇒ 会把一个盒子拆成几块，段距空隙又露出来。
 * - **背景签名**（`adjacentGap` 那套）：两个相邻、同 CSS 类的独立卡片
 *   （`<div class="box">A</div><div class="box">B</div>`）签名相同 ⇒ 会被并成一块，
 *   中间本该有的分隔边框消失。
 * - **`firstLine` 开组 / `lastLine` 闭组**：上面两个例子都能分对 —— 卡片 A 的
 *   末行 `lastLine=true` 闭组，卡片 B 的首行 `firstLine=true` 开新组；
 *   容器多段则中间段两端都是 false，自然并在一组。
 *
 * 这也是 `TextPage` 里挑 `box-shadow` owner 此前用 `===` 的判据的问题所在，
 * 所以阴影 owner 一并改成用这里的分组结果（见 `TextPage.prepareBoxGroups`）。
 *
 * ## 什么时候退回逐行
 *
 * 组内任意一行的左右边界与 owner 相差超过 [EDGE_TOLERANCE] —— 说明这个盒子
 * 不是矩形（float 绕排让每行宽度不同，见 `LineBreaker.widthAt`），整块画会盖错。
 * 这种情况退回 [Role.PER_LINE]，行为与改动前完全一致。
 */
object BoxGroup {

    /** 这一行在盒子绘制里的角色。 */
    enum class Role {
        /** 没有盒子，什么都不画 */
        NONE,

        /** 本行是这个盒子的 owner：一次画完整个盒子（背景 + 四边 + 四角 + 阴影） */
        WHOLE,

        /** 退回逐行画（盒子不是矩形） */
        PER_LINE,

        /**
         * 本行在容器组**内部**，但手里是**自己的**盒子（不是容器的）。
         *
         * 真书样本：《道诡异仙》制作说明
         * ```html
         * <div class="zzsm">            <!-- 容器：底色 + 1px 边 + 28px 圆角 -->
         *   <p class="fg"></p>          <!-- 自带 border-top:1px，一条分隔线 -->
         *   <p class="zzsm3">版权声明…</p>
         * ```
         * `p.fg` 有自己的可见盒子 ⇒ 按 P4-9 不被容器认领（它的边框比容器底更具体）。
         * 但它**仍然在容器矩形内部**：容器背景要越过它，它自己那条线要画在容器上面。
         *
         * 老实现把这种行当成「矩形被破坏」的证据 ⇒ 整张卡片退回 [PER_LINE]，
         * 真机表现是卡片变成一条条横带（半透明底色逐行叠印 + 段距露白）。
         */
        SELF
    }

    /**
     * 一行参与分组所需的全部几何。刻意只放 `Float`/`Boolean` ——
     * 绘制层在 JVM 单测里起不来，能钉住行为的只有这种纯数据。
     *
     * @param top/bottom 页坐标（即 `TextLine.lineTop/lineBottom`）
     * @param gapBefore/gapAfter 与上下相邻行的净空，[BoxSeam.NO_NEIGHBOR] 表示没有同背景邻居
     * @param seam [BoxSeam.overlapPx] 的结果
     * @param boxKey 本行 `boxFrame.box` 的**身份**（`===` 比较）。同一容器组里混进来的
     *   子盒子行（[Role.SELF]）靠它区分 —— 不能用 `equals`：两张 CSS 相同的独立卡片
     *   值相等，会被误判成同一个盒子。
     */
    data class LineGeom(
        val left: Float,
        val right: Float,
        val top: Float,
        val bottom: Float,
        val extendTop: Float,
        val extendBottom: Float,
        val gapBefore: Float,
        val gapAfter: Float,
        val seam: Float,
        val firstLine: Boolean,
        val lastLine: Boolean,
        val boxKey: Any? = null
    )

    /**
     * 一个盒子在本页的完整矩形。
     *
     * @param ownerIndex 组内第一行的下标（页内）
     * @param top/bottom **页坐标**，已含 `extend`/半行距外扩
     */
    data class Span(
        val ownerIndex: Int,
        val left: Float,
        val right: Float,
        val top: Float,
        val bottom: Float,
        /** 画不画上边框与上圆角；跨页时本页只是盒子的中段 ⇒ false */
        val firstLine: Boolean,
        /** 画不画下边框与下圆角 */
        val lastLine: Boolean
    )

    /** 每行的绘制决策。[span] 只在 [role] 非 [Role.NONE] 时有值（PER_LINE 也要，阴影用得到）。 */
    data class Plan(val role: Role, val span: Span? = null)

    /** 左右边界容差（px）：超过就说明盒子不是矩形，退回逐行画。 */
    const val EDGE_TOLERANCE = 0.5f

    /**
     * 找出**必须强制闭口**的行（P4-47）。
     *
     * ## 为什么需要「强制」
     *
     * 盒子画不画下边框/下圆角，只看行上的 `lastLine` 标记。这个标记此前有三个来源
     * （`lineIndex == specs.lastIndex`、[stampContainerEdges]、章尾收口），
     * 但它们**全都在猜「哪一行是最后一行」**：断行结果的下标、段落的端点标记、
     * 章末页的最后一行。任何一处猜错（段尾多一个空 spec、块原子性提前 return、
     * 逐段兜底吞掉异常、端点标记没落到实际产出的行上），卡片就在最后一个字下面
     * 直角硬切 —— 《道诡异仙》制作说明页连查了四轮都是这个症状。
     *
     * 这里换一条**不猜**的判据：只看「盒子在本页出现到哪一行结束」和
     * 「下一页还有没有这个盒子」。
     *
     * - 本页某一段连续的行属于同一个盒子（`boxKeys` 相同），这段的**最后一行**
     *   就是它在本页的终点；
     * - 下一页若还有同一个盒子 ⇒ 它是跨页盒子，本页不闭口（闭了中间会多一条横线）；
     * - 下一页没有 ⇒ 这个盒子到本页为止，**必须闭口**。
     *
     * 判据只依赖「盒子对象身份 + 下一页的行」，不依赖任何下标/标记的正确性，
     * 所以它是兜底，而不是又一个可能猜错的地方。标记本来就对时它什么都不改
     * （调用方按「已闭口且延伸量够」跳过）。
     *
     * @param boxKeys 与行一一对应；`null` = 这一行没有盒子。**按身份比较**，
     *   不能用 `equals`：两张相邻的独立卡片 CSS 一样、值相等，靠值比较会被并成一块。
     * @param continues 下一页是否还有这个盒子（参数是上面的非空 key）
     * @return 需要闭口的行下标（升序）
     */
    fun closingRows(boxKeys: List<Any?>, continues: (Any) -> Boolean): List<Int> {
        val out = ArrayList<Int>()
        var i = 0
        while (i < boxKeys.size) {
            val key = boxKeys[i]
            if (key == null) {
                i++
                continue
            }
            var end = i
            while (end + 1 < boxKeys.size && boxKeys[end + 1] === key) end++
            if (!continues(key)) out.add(end)
            i = end + 1
        }
        return out
    }

    /**
     * 盒子在章内的端点标记。
     *
     * @param isFirst 这一行是它所属盒子在**整章**的第一行
     * @param isLast 这一行是它所属盒子在整章的**最后一行**
     */
    data class Edge(val isFirst: Boolean, val isLast: Boolean)

    /**
     * 章级账本（P4-51）：按**盒子实例**算它在整章的首行/末行。
     *
     * ## 为什么还要这一步
     *
     * 画不画下边框/下圆角，只看行上的 `lastLine`。这个标记此前有四条来源
     * （断行下标 `lineIndex == specs.lastIndex`、`stampContainerEdges` 按段补标、
     * [closingRows] 按页收口、`containerLast` 直接透传），四条**都在猜**
     * 「哪一行是这个盒子的最后一行」，《道诡异仙》制作说明页连查五轮，
     * 每一轮都能找到一个让某条来源失效的边界情况：
     *
     * - 断行下标：段落里只要有一行没落地（段尾空白 spec、块原子性提前 return、
     *   逐段兜底吞异常），末行就永远等不到；
     * - `stampContainerEdges`：认的是「本段实际产出的最后一行」，可它相信
     *   `para.containerLast` 这块解析层的标记；标记本身错了就一起错；
     * - [closingRows]：只按**页内连续段**收口，还要求「下一页有没有同一个盒子」
     *   能给答案；
     * - `containerLast`：解析层认领时用的是「区间端点」，空段被丢弃、首末段自带
     *   可见盒子都会让端点偏移。
     *
     * 这一条换掉全部前提：把整章所有行按顺序摊平，**同一个盒子实例第一次出现的行
     * 就是首行、最后一次出现的就是末行** —— 这是可观测事实，不依赖任何标记，
     * 也不需要「下一页」这种额外输入。
     *
     * 跨页天然正确：盒子跨两页时，第二页那些行既不是首行也不是末行，
     * 中间不会多出横线。容器中间夹着「自带小盒子」的段（`p.fg` 的 `border-top`）
     * 也不影响 —— 它的盒子是另一个实例，不会更新容器的「最后一次出现」。
     *
     * @param boxKeys 与行一一对应（**跨页摊平成一个列表**）；`null` = 这一行不参与
     *   （没有盒子，或盒子不可见）。按身份比较，理由同 [closingRows]。
     */
    fun chapterEdges(boxKeys: List<Any?>): List<Edge> {
        val firstSeen = java.util.IdentityHashMap<Any, Int>()
        val lastSeen = java.util.IdentityHashMap<Any, Int>()
        for (i in boxKeys.indices) {
            val key = boxKeys[i] ?: continue
            firstSeen.putIfAbsent(key, i)
            lastSeen[key] = i
        }
        return boxKeys.mapIndexed { i, key ->
            if (key == null) {
                Edge(false, false)
            } else {
                Edge(firstSeen[key] == i, lastSeen[key] == i)
            }
        }
    }

    /**
     * 对本页所有行做分组。
     *
     * @param geoms 与页内行列表等长，`null` = 这一行没有盒子
     * @return 与输入等长的决策列表
     */
    fun plan(geoms: List<LineGeom?>): List<Plan> = planRange(normalizeEdges(geoms))

    /**
     * 分组本体（P4-53：递归，允许「容器内部夹着别的盒子」）。
     *
     * ## 判据从「首行/末行」换成「盒子身份 + 包含关系」
     *
     * 老实现靠 `firstLine` 开组、`lastLine` 闭组，并把**任何**一个 `firstLine`
     * 都当成「上一组到此结束」。这在 `div.zzsm` 这种容器里会致命：
     *
     * ```html
     * <div class="zzsm">          <!-- 卡片 -->
     *   <p class="fg"></p>        <!-- 分隔线：自带 border-top，firstLine=true -->
     *   <p class="zzsm3">版权声明…</p>
     * ```
     *
     * 分隔线那一行是**另一个**盒子实例，而且它自己是单行盒 ⇒ `firstLine=true`。
     * 于是老规则在它前面就把卡片切开：卡片被切成「上半张 / 版权声明 / 注」几段，
     * 每段各画一块背景、都不带上下边框和圆角，段与段之间露出底图 ——
     * 真机表现就是「卡片变成一条条横带」。
     *
     * 新判据：一组 = 同一个盒子实例在本页的**全部行**（从第一次出现到最后一次出现），
     * 中间夹着的**别的**盒子只要「完全落在 owner 还在延续的区间里」就吞进来，
     * 单独画它自己（[Role.SELF] 或递归）；只有**逃出** owner 区间的外来行才真的
     * 结束本组（那才是「下一个块开始了」）。
     *
     * 「是否逃出去」用可观测事实判断：owner 在那段外来行**之后**还有没有行。
     */
    private fun planRange(rows: List<LineGeom?>): List<Plan> {
        val n = rows.size
        val out = MutableList(n) { Plan(Role.NONE, null) }
        var i = 0
        while (i < n) {
            val owner = rows[i]
            if (owner == null) {
                i++
                continue
            }
            val ownerKey = owner.boxKey

            /* ① 找出 owner 在本页的行区间 [i, end]，顺带记下夹在中间的「外来盒子区间」 */
            var end = i
            var closed = owner.lastLine
            val nested = ArrayList<IntArray>(2)
            var j = i + 1
            while (!closed && j < n) {
                val cur = rows[j]
                if (cur != null && sameKey(ownerKey, cur.boxKey)) {
                    /* 同一个盒子却又自报首行 ⇒ 无身份信息（`boxKey=null`）时的退化路径：
                     * 只能按标记开组，否则两张相邻卡片会被并成一块。 */
                    if (j > i && cur.firstLine) break
                    end = j
                    if (cur.lastLine) {
                        closed = true
                        break
                    }
                    j++
                    continue
                }
                /* 不是 owner 的行：把它连同「同一外来盒子」的连续行看成一个整体 */
                val foreignKey = cur?.boxKey
                var k = j
                if (foreignKey != null) {
                    while (k + 1 < n && rows[k + 1]?.boxKey === foreignKey) k++
                }
                /* owner 之后还有行 ⇒ 这段外来盒子是**嵌在卡片内部**的，吞进来；
                 * 没有 ⇒ 它逃出了卡片区间，本组到此为止。 */
                if (!resumesAfter(rows, k, ownerKey)) break
                if (foreignKey != null) nested.add(intArrayOf(j, k))
                j = k + 1
            }

            val tail = rows[end] ?: owner

            /* ② 矩形性检查：只看**同盒子**的行（外来行有自己的矩形） */
            var uniform = true
            for (k in i..end) {
                val gk = rows[k] ?: continue
                if (!sameKey(ownerKey, gk.boxKey)) continue
                if (abs(gk.left - owner.left) > EDGE_TOLERANCE ||
                    abs(gk.right - owner.right) > EDGE_TOLERANCE
                ) {
                    uniform = false
                    break
                }
            }

            val span = Span(
                ownerIndex = i,
                left = owner.left,
                right = owner.right,
                top = owner.top -
                    BoxSeam.extendPx(owner.extendTop, owner.gapBefore, owner.seam),
                bottom = tail.bottom +
                    BoxSeam.extendPx(tail.extendBottom, tail.gapAfter, tail.seam),
                firstLine = owner.firstLine,
                lastLine = tail.lastLine
            )

            if (uniform) {
                out[i] = Plan(Role.WHOLE, span)
                for (k in i + 1..end) {
                    val gk = rows[k] ?: continue
                    if (sameKey(ownerKey, gk.boxKey)) {
                        /* 同一容器：盒子由 owner 一次画完，本行不再落笔 */
                        out[k] = Plan(Role.NONE, null)
                    }
                }
                /* 夹在中间的外来盒子：单行盒自己画自己，多行盒递归分组
                 *（它自己也可能是个容器，里面还夹着东西） */
                for (r in nested) {
                    val from = r[0]
                    val to = r[1]
                    if (to == from) {
                        val g = rows[from] ?: continue
                        out[from] = Plan(Role.SELF, selfSpan(g, from))
                    } else {
                        val sub = planRange(rows.subList(from, to + 1))
                        for (m in sub.indices) out[from + m] = sub[m]
                    }
                }
            } else {
                /* 退回逐行：每一行照旧画自己那一段，span 只用来挑阴影 owner */
                for (k in i..end) out[k] = Plan(Role.PER_LINE, span)
            }
            i = end + 1
        }
        return out
    }

    /** `from` 之后还有没有属于 `key` 的行（判断一段外来盒子是不是嵌在 owner 内部） */
    private fun resumesAfter(rows: List<LineGeom?>, from: Int, key: Any?): Boolean {
        for (m in from + 1 until rows.size) {
            val r = rows[m] ?: continue
            if (sameKey(key, r.boxKey)) return true
        }
        return false
    }

    /**
     * 同一个盒子实例**只能有一个首行、一个末行**（P4-50）。
     *
     * ## 为什么需要这一步
     *
     * `firstLine` / `lastLine` 是排版层按「段首/段末 + 容器首末段」三个来源钉的
     * （`EpubBoxFrame` 构造、[stampContainerEdges] 补标、章尾收口）。任何一处把标记
     * 落到了错误的行上，[plan] 就会把**一个盒子切成几块**：每块各自画一次整盒，
     * 真机表现是卡片变成「一条条横带」（《道诡异仙》制作说明页，每段一条）。
     *
     * 而「同一个盒子对象在页内出现两次首行」是**自相矛盾**的 —— 这是可观测事实，
     * 不需要猜哪一处标记对：**只有第一次出现的那行能开组**，后续重复的首行一律降级；
     * 同理，如果同一个盒子后面还有行，前面那些「末行」就不可能真结束（末行只保留
     * 最后一次）。
     *
     * 跨页不受影响：本页第一行若属于上一页开始的盒子，它的 `firstLine` 本来就是 false。
     */
    private fun normalizeEdges(geoms: List<LineGeom?>): List<LineGeom?> {
        if (geoms.isEmpty()) return geoms
        val firstSeen = java.util.IdentityHashMap<Any, Boolean>()
        val lastSeen = java.util.IdentityHashMap<Any, Int>()
        for (i in geoms.indices) {
            val key = geoms[i]?.boxKey ?: continue
            lastSeen[key] = i
        }
        var changed = false
        val out = ArrayList<LineGeom?>(geoms.size)
        for (i in geoms.indices) {
            val g = geoms[i]
            if (g == null || g.boxKey == null) {
                out.add(g)
                continue
            }
            var cur = g
            if (cur.firstLine) {
                if (firstSeen.containsKey(g.boxKey)) {
                    cur = cur.copy(firstLine = false)
                    changed = true
                } else {
                    firstSeen[g.boxKey] = true
                }
            }
            if (cur.lastLine && lastSeen[g.boxKey] != i) {
                cur = cur.copy(lastLine = false)
                changed = true
            }
            out.add(cur)
        }
        return if (changed) out else geoms
    }

    /** 盒子身份比较：必须是 `===`，值相等只说明 CSS 相同（见 [LineGeom.boxKey]） */
    private fun sameKey(a: Any?, b: Any?): Boolean = a === b

    /** 单行自成一盒时的矩形（[Role.SELF]）：本行上下沿各自吃自己的延伸量 */
    private fun selfSpan(g: LineGeom, index: Int): Span {
        return Span(
            ownerIndex = index,
            left = g.left,
            right = g.right,
            top = g.top - BoxSeam.extendPx(g.extendTop, g.gapBefore, g.seam),
            bottom = g.bottom + BoxSeam.extendPx(g.extendBottom, g.gapAfter, g.seam),
            firstLine = g.firstLine,
            lastLine = g.lastLine
        )
    }
}
