# legado-E-main 补丁台账

> 本仓库基于上游 legado-E 快照自编译。**所有对上游源码的修改必须记录在本文件**，
> 每个补丁一条：commit、改动文件、目的、验证方式、书源侧联动点。
> 大刀阔斧重构前先通读本文件 + `git log`，避免把已有补丁冲掉。
> 书源侧（番茄/微信读书书源）配合改动记录在 `../.workbuddy/memory/MEMORY-legado-source.md`。

## 基线与分支

- 基线：`6254f14` — legado-E upstream snapshot（首次搭编译环境时的完整快照，无 .git 历史可溯）
- 上游：legado-E 3.26.1027xx 线（版本号由 `app/build.gradle` 的 gitCommits 自增，无 .git 时容错为 0）
- 每个补丁独立 commit，message 以 `patch:` / `feat:` 前缀，方便 `git log --grep` 检索

## 补丁列表

### 1. `fd8edc4` — fqJumpChapter 改通用名 jumpChapter

- **文件**：`app/src/main/java/io/legado/app/ui/rss/read/RssJsExtensions.kt`
- **改动**：`fqJumpChapter(index, message)` → `jumpChapter(index, message)`，只留 2 参
- **目的**：去掉番茄专有名，任何书源都能用「读进度跳章」
- **🔴 关键约束**：
  - Kotlin 默认参数不生成重载，Rhino 反射按签名精确匹配 → **只许 2 参** `(ILjava/lang/String;)Z`，加可选参数会让书源 2 参调用 NoSuchMethod
  - proguard `-keep class * extends JsExtensions{*;}` 保证方法名不被 R8 混淆
- **验证**：dexdump 断言 `'jumpChapter'` 存在且签名 `(ILjava/lang/String;)Z`
- **书源联动**：`fq_web.js` tap jump 分支三级降级 `j.jumpChapter → j.fqJumpChapter → 复制章名`

### 2. `df867fb` — WebView 透明底补丁

- **文件**：
  - `app/src/main/java/io/legado/app/ui/widget/dialog/BottomWebViewDialog.kt` — `Config` 加字段 `transparentBackground: Boolean?`；`setConfig` 里 `config.transparentBackground?.let { currentWebView.setBackgroundColor(Color.TRANSPARENT) }`
  - `app/src/main/java/io/legado/app/help/webView/WebViewPool.kt` — `release()` 复位不透明白底，防 WebView 池复用污染正文渲染
- **目的**：showBrowser 弹窗（番茄工具卡等）真透明，HTML 圆角卡直接浮在书页上
- **🔴 关键约束**：
  - 书源 config 键名必须逐字写 `"transparentBackground"` —— GSON 静默丢弃未知字段，写 `"transparent"` 不报错但不生效（已踩过：大白块事故）
  - 引擎全仓原先**没有任何** `setBackgroundColor` 调用，WebView 默认不透明白底
- **验证**：dexdump 断言 `transparentBackground` 字段存在
- **书源联动**：`fq_web.js` fqTapMenu cfg 传 `"transparentBackground":true` + `expandedCornersRadius:0`（走源码取消圆角分支，sheet 全透明）

### 3. `70b8e42` — jumpChapter 加 @JavascriptInterface + setConfig 时序修正

- **文件**：
  - `RssJsExtensions.kt` — `jumpChapter` 加 `@android.webkit.JavascriptInterface`
  - `BottomWebViewDialog.kt` — `setConfig` 里 sheet 宽高写入块提到 `behavior.state = EXPANDED` **之前**
- **目的**：
  - 正文点击端走 Rhino 反射不需要注解，但 **WebView 桥（WebJsExtensions 继承链）只暴露带注解的方法** —— 不加注解则弹窗里 `java.jumpChapter` undefined，拉取进度只能降级复制章名
  - state=EXPANDED 早于写宽高时，展开偏移按旧尺寸算 → 偶发不居中
- **关键约束**：material 1.13.0 `design_bottom_sheet` 自带 `layout_gravity=center_horizontal|top`，水平居中本来就对，**不要**再设 gravity
- **验证**：dexdump 断言 `jumpChapter` 带 `VISIBILITY_RUNTIME Landroid/webkit/JavascriptInterface;`
- **书源联动**：`fq_web.js` fqPull 先探 `typeof java.jumpChapter` → 确认跳章 + `window.fqClose()`；旧包自动降级

### 4. `39b870c` — P0-1 letterSpacing 度量一致性（精排迁移 A1）

- **文件**：
  - `utils/PaintExtensions.kt` — `getTextWidthsCompat` 补齐 API<35 的首尾 letterSpacing 补偿（原只 35+ 有）；新增 `TextPaint.letterSpacingPx` 统一换算
  - `ZhLayout.kt` — `getDesiredWidth` 重复的 spacing 换算收编到 `letterSpacingPx`（不留第二份真值来源）
- **目的**：drawText 在所有 API 都插 letterSpacing，此前 API<35 测量不含 → 行宽低估 n×spacing → justify 超排 → exceed 全行等缩（老设备"有的行莫名其妙偏紧"）。35+ 路径逐字节不变
- **关键约束**：API<35 + lastReview 分支仍走 `widths[last]=reviewCharWidth`（不改为 35+ 的 `+=spacing` 语义，两分支行为不同是历史约定）
- **验证**：assembleAppDebug 通过；A0 基建就位后老设备（API<35）截图对比（35+ 设备应零差异）
- **书源联动**：无

### 5. `5b6cb1b` — P0-2 簇切分提为顶层 + P0-4 守恒自检（精排迁移 A1）

- **文件**：`ui/book/read/page/provider/TextChapterLayout.kt`
- **改动**：
  - `measureTextSplit` / `isZeroWidthChar` 从类私有成员提为**文件级 internal 顶层函数**（调用点语法不变）
  - 新增 `checkChapterConservation`（debug-only）：页内 pagePosition tiling + 跨页 chapterPosition 连续性；gap==1 允许（纯图行尾占位空格既有行为）；重叠（gap<0）记 AppLog
- **🔴 硬约束（写给 A3）**：新断行器**必须复用顶层 `measureTextSplit`**，禁止自写按码点切分的 tokenizer——簇语义分叉会让 emoji ZWJ/旗标/组合字符拆开，选择/搜索高亮/chapterPosition 全部静默错位
- **关键约束**：`stringBuilder` 分页时 clear()（pagePosition 页内局部）；跨页只看 chapterPosition；图行 calc 后追加 1 空格（既有 quirk，断言放行）
- **验证**：assembleAppDebug 通过（6m55s EXIT=0）；真机开书 debug 包 AppLog 无"守恒自检"记录；A2+ 每步保持零记录
- **书源联动**：无

### A1-P0-3 占位符（评估结论，无补丁）

- 现状已自带保护：`TextChapterLayout.kt:344` 全量 `content.replace('袮','祢')` 先于 img 哨兵替换 ⇒ 正文真实"袮"显示为"祢"（文字，非图片），A1 验收达成
- **原子化（IMAGE/REVIEW_PLACEHOLDER 跳过精排规则）落点在 A3 新断行器**；U+E000 私有区换哨兵推迟（要动旧缓存兼容与复制/TTS 消费面，收益不成比例），除非 A3 验收时暴露冲突

### 6. `972e580`+`109f0f7` — B2 singleFlight/lock/tick（自 legadoT 移植）

- **文件**：
  - `help/SourceLock.kt`（新增，legadoT 原样）— 进程内并发原语：singleFlight（代次并发合并）/lock（互斥串行）/tick（原子轮询计数）
  - `help/JsExtensions.kt` — 挂 `java.singleFlight(name, fn[, timeoutMs=15000])` / `java.lock(name, fn[, timeoutMs])` / `java.tick(name)`
- **目的**：书源侧段评去重、read-modify-write、多账号轮询，替代书源自拼 AtomicInteger
- **🔴 关键约束**：
  - legadoT 用 htmlunit-core-js（`org.htmlunit.corejs.javascript`），legado-E 是标准 Rhino —— Function/Scriptable/Undefined 全部换成 `org.mozilla.javascript.*`；this 取 `ScriptableObject.getTopLevelScope(parentScope)`（legadoT 是 `.globalThis` 属性）
  - jsLib 里的函数 parentScope 是 jsLib 作用域，**取不到 java/source/book** —— js 侧须 `fn.bind(this)` 或 `function(){return fn.call(this)}` 绑定（内联函数无此问题）
- **验证**：assembleAppDebug EXIT=0；dex 字节断言 `singleFlight`/`SourceLock` 在位
- **书源联动**：番茄/微读书源可直接 `java.singleFlight("key", fn.bind(this))`

### 7. `d755847` — B1 HTTP 请求日志

- **文件**：
  - `model/HttpRecord.kt` + `model/HttpLogger.kt`（新增，legadoT 原样）— 环形 50 条 + summary/fullDetail
  - `help/http/HttpLogInterceptor.kt`（新增）— `AppConfig.recordHttpLog` 开启时摘录请求/响应（peek 不消费，4 KB 封顶），挂在 DecompressInterceptor 之前
  - `constant/PreferKey.kt` + `help/config/AppConfig.kt` — `recordHttpLog` 开关（含变更监听回填）
  - `api/controller/HttpLogController.kt`（新增）+ `web/HttpServer.kt` — `/getHttpLogs` `/getHttpLog` `/setHttpLogRecording`（Web 端可远程开/查）
  - `res/menu/app_log.xml` + `ui/about/AppLogDialog.kt` — 日志面板加「HTTP 日志」查看 + 「记录 HTTP 请求」开关
- **目的**：调试刚需——请求/响应详情面板
- **🔴 关键约束**：legado-E 的 AppLog 仍是上游 Triple 结构（legadoT 重写为 Entry 带 httpId/category）——**只落 summary**，完整详情走 HttpLogger.getById / Web 端点 / 面板；不要把 legadoT 的 AppLog 重写搬进来（牵动 SourceCallBack 等全部 put 调用点，属大改）
- **验证**：assembleAppDebug EXIT=0；dex 字节断言 `HttpLogger`/`HttpLogInterceptor`/`recordHttpLog`/`getHttpLogs`/`setHttpLogRecording` 在位
- **书源联动**：无（书源 java.log 与此独立）

### 8. `109f0f7` — B5 书源书架同步 API（分组内 CRUD + 进度同步）

- **文件**：
  - `help/BookshelfSync.kt`（新增）— sync/remove 全部数据面逻辑
  - `help/JsExtensions.kt` — `java.syncBookshelf(booksJson, groupName) -> diffJson` / `java.removeBooksFromShelf(booksJson, groupName) -> summaryJson`（固定 2 参，无默认参数）
- **语义（2026-10-28 用户定稿，webdav 问询制）**：
  - 分组名 = 信任单元（「番茄书架」「微信读书」find-or-create，同名复用）；host 校验拦书源域名外的书
  - 云端有本地无 → **带进度入架**（durChapterIndex/Pos 直落，解决「书城 100 章点进去从第 1 章开始」）
  - 本地落后 → 进 `behind` 数组**不静默跳转**（书源报告面板逐本问询，跳转走 Intent 契约 fqTapPull 同款）；本地领先 → 保护不动；云端移除 → 进 `removed` **不静默删除**（确认后调 removeBooksFromShelf）
  - 删除双重限定：只删组内 + host 同源；跨组书仅移出本组（`group and groupId.inv()`），独占组书整本下架（与 BookshelfManageViewModel.deleteBook 同路径，含 DEL_BOOK_SHELF 回调）
- **🔴 关键约束**：
  - 主线程调用抛错（Rhino 回调都在 IO 线程，合法）
  - `ShelfBookItem`/`ProgressDiff` 不在 data.entities 包（无 keep 规则），**逐字段 @SerializedName** 防 R8 混淆丢键（GSON 静默事故判据同补丁 2）
  - WebView 桥路径首版不支持（无 @JavascriptInterface），需要时按补丁 3 同款加注解
- **验证**：assembleAppDebug EXIT=0（6m15s）；dex 字节断言 `syncBookshelf`/`removeBooksFromShelf` 在位；真机验收（番茄 141 本一键同步+带进度+二次零重复）待装机
- **书源联动**：番茄 fq_syncShelf 升级走 `java.syncBookshelf`（先探方法存在，旧包走原剪贴板降级链），diffJson 渲染 showBrowser 报告卡；分组名沿用「番茄书架」。微读书源同款（分组「微信读书」），排 C 线后

### 9. `A2` — 标点 bearing 度量层 + 行尾收进真压缩（精排迁移 A2）

- **文件**：
  - `ui/book/read/page/provider/PunctMetrics.kt`（新增）— 标点墨迹度量：`tailReclaim`（行尾收进，≤0.25em）/`headReclaim`（行首，A4 用）/`tailHang`（悬挂量，A6 用）/`gapBetween`（相邻标点间隙，折叠用）；缓存键 `(typeface, textSize, fakeBold, fontFeatureSettings)`
  - `ui/book/read/page/provider/ZhLayout.kt` — `lineCompress` 按行算压缩量（`getLineCompress` / `getLineCompressSum`），`lineWidth` 记**有效宽度**；回扫下限从 `getLineStart(line)`（字符偏移）改为行首**簇**下标（§8.1.1 真 bug）
  - `ui/book/read/page/provider/TextChapterLayout.kt` — `addCharsToLineFirst/Middle/Natural` 消费压缩量（`cw = width - compress[i]`，后继簇起点左移）；justify 余量按有效宽度算；`exceed()` 降级为兜底路径 + DEBUG 探针
- **语义（Reeden §4.2 同构，三档吸收，都只改"声明宽度"，不搬墨迹位置）**：
  1. **相邻标点折叠**：行尾连续禁首标点两两之间折掉一半间隙（每对 ≤0.5em，全行 ≤1.5em）——**只在真的溢出时启用**，全量折叠是 A4
  2. **行尾收进**：行尾 `PUNCT_CLOSE` 的右侧空白压掉（≤0.25em − gap）→ 墨迹贴齐版心右缘（每一行都生效，这就是 A2 的观感改动）
  3. **余量**：还差一点时再让 ≤0.25em（声明性出血）
- **🔴 关键约束**：
  - 断行决策**一行没动**：CPS_1/2/3 仍把标点硬塞进本行。改成"退回到安全断点"会让下一行以标点开头（禁首），属净回退 —— 真解要么 A4 全量折叠、要么 A6 悬挂 clamp
  - 出血上限 0.25em 是硬约束：`ContentTextView.onDraw` 按 `ChapterProvider.visibleRect` 裁剪，而 visibleRect 只比版心宽 **10px**（"留余，让溢出时也显示"）。超过就被切成半个字
  - 单簇压缩量护栏 = 该簇 advance 的 3/4（半角 `,` `.` 的 advance 只有十几 px，否则算出负列宽）
  - 压缩量数组**只在簇数与绘制层一致时消费**（`takeIf { it.size == words.size }`，不一致时 DEBUG 打 `A2 压缩量簇数不符`），错位宁可不用
  - 🔴 **行中折叠必须让 fastDraw 让路**：`TextLine.hasCompress` 置位时 `checkFastDraw()` 返回 false。原因：fastDraw 是"整行一次性 drawText + 等距 letterSpacing"，而折叠让列距不再等距（差值 = 累计折叠量，最大 0.5em），硬画会把标点画到比声明列更右的位置。只压行尾一簇（收进）不动字形原点，故不置位 —— 保住绝大多数行的快绘制
  - `getTextBounds` 量墨迹、与 letterSpacing 无关 ⇒ 压缩层与 P0-1 的度量修复解耦（§8.2 判据）
- **验证**：assembleAppDebug EXIT=0；DEBUG 包 `A2 exceed:` / `A2 行尾悬挂超 0.5em` 两条探针应接近 0 条（剩余几条来自 3 个以上连续标点，A4 折叠归零）；A0 截图待真机（预期：行尾标点墨迹贴齐右缘、CPS 行的"整行均缩"消失、页码分布变化）
- **书源联动**：无（纯排版层）

### 10. `A3` — 新断行器骨架 LineBox / LineBreaker（精排迁移 A3）

- **文件**：
  - `provider/LineBox.kt`（新增）— 一行断行结果：簇区间 + 字符区间 + 自然宽度 + 按簇压缩数组；`hasInnerCompress` 供 fastDraw 让路；`LineBoxInvariants` 四条不变式自检
  - `provider/LineBreaker.kt`（新增）— 纯 Kotlin 断行器：三档决策 + 每 256 簇 `tick`（G-4 长段落取消检查）
  - `provider/LineMetrics.kt` / `provider/PaintLineMetrics.kt`（新增）— 度量接口（零 android 依赖）+ 生产适配（转发 PunctMetrics/PunctSets）
  - `provider/PunctSets.kt`（新增）— 标点分类表从 `ZhLayout` 提出，断行/压缩/绘制共用唯一真值（A4 换全表只改这里）
  - `provider/LineCompressor.kt`（新增）— A2 的压缩三档原样搬出，`ZhLayout` 与 `LineBreaker` 共用同一份数学
  - `provider/LineBreakProbe.kt`（新增，DEBUG）— 同一份度量上跑一遍新断行器，逐行比字符偏移，章节末汇总一条
  - `provider/ZhLayout.kt` — `computeCompress` 改为委托；标点判定转发 PunctSets（**行为逐字节等价**）
  - `provider/TextChapterLayout.kt` — `setTypeText` 里 DEBUG 调探针；`getTextChapter` 首尾 reset/report
  - `app/src/test/.../LineBreakerTest.kt`（新增）— 13 条用例，含随机中文 + 随机行宽 **1000 次**模糊测试
- **语义**：`LineBox` 用**簇下标**（不是字符偏移）表达区间，压缩数组与簇数在构造时绑定 —— 修掉 A2 只能靠 `takeIf { size == words.size }` 运行时兜的老问题；断行决策与上游三档一一对应（NORMAL / 退一字 / CPS 硬塞）
- **🔴 关键约束**：
  - **不移植 `BREAK_MORE_CHAR`**：上游那条链连退多字找安全断点，一是 §8.1.1 单位混用（回扫下限拿字符偏移当簇下标，多行段落里一次都不执行），二是回扫本身会造出新的禁首行。禁则真解是 A4 全量折叠 + A6 悬挂 clamp，不是退字
  - **段落缩进不特殊处理**：`ContentProcessor` 已把 `paragraphIndent` 拼进正文，缩进就是头两个簇，宽度天然计入（上游 `indentSize` 只做回扫下限，不参与累加，正是这个原因）
  - **进度保证**：只有 `i > lineStart` 才允许断 ⇒ 比版心还宽的簇（图片占位、超大 emoji）最多独占一行，不会死循环
  - **超宽只允许两种**：单簇本身宽过版心；行尾禁首标点被 CPS 硬塞且残余 ≤ 1em（`？` `！` `）` 墨迹贴右缘，`tailReclaim` ≈ 0，硬塞一个整字必然剩 0.5em 以上 —— 物理极限，A4 中西间距解决）。其余超宽一律判违规
  - 🔴 **半角标点的 3/4 护栏是硬的**：`,` `.` 的 advance 只有 0.28~0.45em，压缩量算过 3/4 会得到负列宽（选择高亮/点击命中全跟着错）
  - 探针只在 DEBUG 生效（`BuildConfig.DEBUG` 常量折叠），release 包零开销
- **验证**：`:app:testAppDebugUnitTest --tests *LineBreakerTest` **13/13 绿**（含 1000 次模糊：无越界、行宽有界、压缩合法、字符区间守恒）；`assembleAppDebug` EXIT=0；dex 断言 8 个新符号全在；真机待看 DEBUG 探针 `A3 断行差异 n/m 段`（n>0 时首例会带行号与文本，差异来源见上一条"不移植 BREAK_MORE_CHAR"）
- **已知偏离**：连续 3 个以上标点仍会产生禁首行（上游同样，`longPunctuationRun_documentedLimitation` 用特性断言锁住"不级联"），A4/A6 归零
- **书源联动**：无（纯排版层）

### 11. `A4` — 禁则全表 + 相邻标点折叠 + 中西文间距（精排迁移 A4）

- **文件**：
  - `provider/PunctSets.kt` — 按 W3C CLREQ 重写为**码点表**：闭标点 35 个（补 `…` `‥` `％` `‰` `℃` `々` `・`）、开标点 18 个（补 `『 〈 〔 ｛ ［ ﹃`）；簇判定改为"簇内任一码点命中"（多码点簇不再漏判）
  - `provider/CharClass.kt`（新增）— 码点分类（汉字/假名/拉丁/数字/空白）+ `CjkSpacing`：把 0.25em 间距**并进前一个字符的 advance**
  - `provider/LineCompressor.kt` — 新增 `foldAlways`（行中相邻标点一律折叠，与行尾无关）与 `hangLimitEm`（双页传 0）；行尾收进/余量按"行尾是否禁首标点"门禁
  - `provider/LineBreaker.kt` — 禁尾修正：行末是开标点时**退到第一个非开标点**（上游只退一簇，`。「『` 这种连开标点仍会留禁尾）
  - `app/src/test/.../PunctRuleTest.kt`（新增，11 条）+ `CjkSpacingTest.kt`（新增，7 条）
- **语义（CLREQ §3.1.7 / Reeden §4.2-4.3）**：
  1. **折叠**：相邻两标点且左侧是闭标点（`。」`、`。」「`）⇒ 折掉间隙的一半，每对 ≤0.5em、全行 ≤1.5em；`「，` 不折（开标点右侧朝正文）
  2. **中西间距**：汉字/假名 ↔ 拉丁/数字 0.25em；拉丁↔拉丁、拉丁↔数字、全角字母/数字都不加
  3. **收进/余量**：仍只作用于行尾禁首标点（普通字的右侧空白属于字距，压了会让声明宽度小于墨迹）
- **🔴 关键约束**：
  - 🔴 **间距必须记在前一个字符的 advance 上**：记在后一个字符上会让行首簇带左侧间距（行首缩进多 0.25em）；并进 advance 后断行/压缩/绘制/对齐读的是同一份 `widths`，且**不产生额外列** ⇒ `chapterPosition`/选择/搜索/TTS 的字符偏移一字不变（P0-4）
  - 占位符（`srcReplaceStr` / `reviewStr`）跳过间距：图片占位与段评气泡的列宽由 `reviewCharWidth` 单独定
  - `foldAlways` 只由精排传 true；旧 `ZhLayout` 仍走"仅溢出时折"，A2 观感逐像素不变
  - 折叠在**断行之后**做（断行仍按未折宽度决策）⇒ 行会比 Reeden 略短、由两端对齐吸收；这是保守取舍，换来"断行决策与上游一致、可随时切回"
- **验证**：`:app:testAppDebugUnitTest --tests *provider.*` **31/31 绿**（PunctRule 11 + CjkSpacing 7 + LineBreaker 13）；50 条边界字符串 × 5 种前缀长度 = 250 组禁则断言
- **书源联动**：无（纯排版层）

### 12. `A5` — 精排接线 + 对齐改造 + 按段绘制（删 exceed）

- **文件**：
  - `provider/Justify.kt`（新增）— 对齐规划：只改列坐标不插字符；压缩过的间隙不可拉伸；单间隙 >0.5em 该行改左对齐
  - `provider/TextChapterLayout.kt` — `LineSpec` + `buildLineSpecs`（精排/`ZhLayout`/`StaticLayout` 三态统一形状）+ `preciseSpecs`（接 `LineBreaker`，`tick` 抛 `CancellationException` 做 G-4 取消）；`addCharsToLine*` 重写消费按簇压缩量；`applyRuns` 产分段边界；`checkLineWidth` 取代 `exceed()`
  - `page/entities/TextLine.kt` — 删 `exceed`/`hasCompress`，加 `runStarts`/`fastDrawSafe`；快绘制改**按段 drawText**（段内等距、段间换起点）；`charLengthOf` 处理多码点簇
  - `provider/LineBreakProbe.kt` — 新增 `overflow()` 探针（`A5 行超宽 n 行`）
- **语义**：
  - 三态共用一个装配循环（列坐标、段距、进度记账），差别只在断行器 ⇒ 切引擎不改其他行为
  - 快绘制判据从"`!exceed`"改为"**能否按段表达列间距**"（`runStarts` 非空则按段画；压缩与词间距混用才退回逐列）
  - 行尾收进（只压最后一簇）不产生分段，仍然一次 `drawText`
- **🔴 关键约束**：
  - 🔴 **P1-4 判据**：`checkFastDraw` 必须跟着 `exceed` 一起改，漏改 = 静默错位（压缩行的列距不再等距，整行等距 drawText 会把字画到声明列之外）
  - 对齐**不插字符**：`chapterPosition`/选择/搜索/TTS 全靠字符偏移不变；余量只加在列坐标上
  - 压缩过的间隙不可拉伸，但它的压缩量仍计入余量（否则整行凑不满版心）；均摊后每间隙 ≤0.5em，超过就整行左对齐（§4.4）
  - 快绘制里每个 run 的起点取该段首列的 `start`（列坐标是真值），不用累加，避免 letterSpacing 末端误差累积
- **验证**：编译 EXIT=0；单测 31/31；`A5 断行不变式` / `A5 行超宽` 两条 DEBUG 探针待真机看（预期 0 或个位数）
- **书源联动**：无（纯排版层）

### 13. `A6` — 排版引擎三态 + 双页禁用悬挂 + 升级说明

- **文件**：
  - `help/config/LayoutMode.kt`（新增）— `PRECISE`（默认）/ `ZH` / `STATIC`
  - `constant/PreferKey.kt` / `help/config/ReadBookConfig.kt` / `help/config/AppConfig.kt` — `layoutMode` 偏好；**删除 `useZhLayout` 布尔开关**（常量、回调分支、兼容 getter 一并删）
  - `res/xml/pref_config_read.xml` — `SwitchPreference(useZhLayout)` → `NameListPreference(layoutMode)`；`res/values{,-zh}/arrays.xml`、`strings.xml` 配套
  - `provider/TextChapterLayout.kt` — `hangLimitEm = if (doublePage) 0f else HANG_EM`
  - `assets/updateLog.md` — 升级说明（页码分布变化 + 如何切回旧分页）
- **语义**：默认精排（上游 `useZhLayout` 默认 false ⇒ 绝大多数人跑的是 `StaticLayout`，精排若挂旧开关后面等于没人用得到）；但精排会改页码分布（G-5），所以必须留"退回旧引擎"的路
- **🔴 关键约束**：
  - 双页模式悬挂余量**必须归零**：右列右缘就是屏幕中线，`visibleRect` 的 +10px 余量覆盖不到另一栏，0.25em 出血会把标点画进左栏
  - 旧 `useZhLayout=true` 的用户升级后统一落到精排（不做兼容映射）—— 已在升级说明写明，并给出切回路径
  - 三态共用同一套 `TextLine`/`TextColumn` 列模型，切引擎只需重排（`EventBus.UP_CONFIG [5]`）
- **验证**：`assembleAppDebug` EXIT=0；dex 断言 `LayoutMode`/`preciseSpecs`/`buildLineSpecs`/`Justify`/`CjkSpacing`/`CharClass` 在位；书源全量回归 90/90
- **待真机**：墨水屏 / TTS / 搜索 / 选择命中 / 双页悬挂 五项回归（本机无设备）
- **书源联动**：无（纯排版层）

### 14. `A4-fix` — 连续禁首标点不许拆开（真机首轮暴露）+ 排版心跳日志

- **背景**：首轮真机（MatePad / Android 16 / 2080~2160px 版心）日志里**一条探针都没有**，
  用户反馈"区别不大"。量化诊断（`LayoutDiffDiagnostic`）查出两件事：
  - 探针 `report()` 只在出错时打印 ⇒ **全绿与"压根没跑"在日志上无法区分**（可观测性缺陷）
  - 精排仍有 **3.3% 的行首闭标点违规**，成因全部是 `」。` 这类**连续两个闭标点**
- **文件**：
  - `provider/LineBreaker.kt` — `isPostPanc(i)` 拆成两档：后面不跟禁首标点 → 硬塞（上游 CPS 原样）；
    后面还跟禁首标点 → **回避**（`k` 退到第一个非禁首簇，再 `retreatPastPre` 保证行尾不是开标点；退不动才回落硬塞）
  - `provider/LineBreakProbe.kt` — 新增 `beatSpecs` / `beatCompress` / `report(mode)`：
    **每章无条件打一条** `排版[引擎] n段 m行 压缩k行(xx px/行) 行首违规b 超宽o 对账差异d`
  - `provider/TextChapterLayout.kt` — `setTypeText` 每段 `beatSpecs`（三态通用）；`preciseSpecs` 里 `beatCompress`；`report(layoutMode.value)`
  - `app/src/test/.../LayoutDiffDiagnostic.kt`（新增，诊断工具非断言测试）— 同度量下跑「贪心断行（≈系统断行）」与「精排」，
    统计行数差 / 行首违规 / 压缩量级，输出 `build/tmp/layout_diff.txt` 与 `layout_stats.txt`
- **🔴 关键约束**：
  - **硬塞是有代价的**：`」。` 硬塞会让第二个标点成为下一行行首，实测溢出 ≈0.55em 也吸收不掉
    （压缩三档最多吸 0.45em，出血上限 0.25em = 11px 而 `visibleRect` 只多 10px）⇒ 只能回避，不能加宽出血
  - 回避会让该行少 1~2 字（右端留白），这是中文排版的标准"回避"处理；**实测总行数不变**（243 行，回避后下一行变长抵消）
  - 诊断里的"贪心断行"用 `withPunct=false` 把标点判据全关掉模拟 `StaticLayout` ——
    🔴 统计行首违规时必须用**真实标点分类**的另一份度量，否则恒 0（自己踩过一次，已修正）
- **效果（5 段文字 × 18 种版心宽 / 250 行）**：
  | 指标 | 贪心(≈系统断行) | 精排(修复前) | 精排(修复后) |
  |---|---|---|---|
  | 行首闭标点 | 33 行 (13.2%) | 8 行 (3.3%) | **0 行** |
  | 总行数 | 250 | 243 | 243 |
  | 行尾收进生效 | — | 65.8% | 62.6% |
  | 压缩量 | 0 | 24px/行 (0.56em) | 24px/行 |
- **验证**：`:app:testAppDebugUnitTest --tests *provider.*` 全绿（31 断言 + 2 诊断）；`assembleAppDebug` EXIT=0
- **书源联动**：无（纯排版层）

### 15. `A5-fix` — 行宽 tripwire 改墨迹判据（消除稳定误报）

- **背景**：真机第二轮心跳 `排版[precise] 19段 111行 压缩49行(33px/行) 行首违规0 超宽1`，
  唯一那条是 `　　「S4」他用了 3 天读完 120 万字，` 溢出 22px。
  复核：末簇 `，` 的 advance 是整字宽，墨迹只占列左约 0.55em ⇒ **声明宽度超 22px，墨迹仅越界 2.2px**，
  而 `ContentTextView` 的 `visibleRect` 比版心宽 10px ⇒ 视觉上根本没出血。**判据本身错，不是排版错**。
- **文件**：
  - `provider/PunctMetrics.kt` — 新增 `inkRight(paint, cluster)`：簇的墨迹右界（**不含** `tailReclaim` 的 GAP 保险余量）。
    🔴 与 `tailReclaim` 方向相反：那个算"能压多少"必须保守留 GAP，这个算"墨迹到哪"必须精确，不复用同一返回值
  - `provider/TextChapterLayout.kt` — `checkLineWidth` 加 `tailGap` 参数；新 `tailInkGap()` 用**压缩后**列宽减墨迹右界
    （用原始 advance 会把行尾收进的部分重复扣掉，反而低估墨迹位置）；`addCharsToLineNatural` 增加 `textPaint` 形参（4 个调用点同步）
  - `provider/LineBreakProbe.kt` — `overflow()` 文案 `溢出` → `墨迹越界`，注释写明判据已换算
- **关键约束**：
  - **只改探针，不改排版**：`checkLineWidth` 只做 DEBUG 统计，删掉它对绘制零影响（A5 删 `exceed()` 时已确立）
  - 出血上限仍是 `visibleRect` 的 10px 硬约束（≈0.25em），墨迹判据不放宽这个上限，只是不再把"看不见的声明宽度"算成超标
- **验证**：`compileAppDebugKotlin` EXIT=0；单测回归见本轮；真机复测该项应归 0（若有真墨迹越界，数字会明显大于个位数 px）
- **书源联动**：无（纯排版层）

### 16. `A6-fix` — 真机三项：行尾墨迹贴齐 / 拉丁词边界 / emoji 原子簇

- **背景**：真机第三轮反馈三条，全部复现并定位：
  - **S1**「精排右侧全是句号、右缘参差、句号后有空隙」——不是"对齐没生效"，是**收进量只压了上限的一半**；
  - **S7**「长单词仍被拆」——断行器按簇贪心，没有词边界概念；
  - **S13**「女孩头像压住『和』字」——emoji ZWJ 序列被切成多个簇，其中 3 个宽度 0。
- **文件与改动**：
  - `provider/LineMetrics.kt` — 新增 `tailFlush(cluster)`：行尾**墨迹贴齐**收进量（默认回落到 `tailReclaim`，
    单测桩不实现时语义不变）
  - `provider/PaintLineMetrics.kt` — `tailFlush` = `PunctMetrics.tailHang`（末簇右侧**整份**空白，≤0.5em）
  - `provider/LineCompressor.kt` — 收进档在 `foldAlways`（精排）时改用 `tailFlush`
  - `provider/LineBreaker.kt` — 加词边界回避：待放簇与前簇同属拉丁/数字词时不拆词，退到词首整词下移；
    整词比一行还宽才允许硬拆（否则死循环）
  - `provider/TextChapterLayout.kt` — `mergeContinuations` 重写为 `joinsWithPrevious`：
    ①前簇以 ZWJ/VS/肤色结尾 ⇒ 本簇是后半 ②本簇以组合符开头 ⇒ 并回 ③区域指示符成对 ⇒ 国旗一簇
- **关键判据（三条都是踩过才写下来的）**：
  - 🔴 **收进量必须 = 末簇右侧空白（≈0.45em）**，压 0.25em 只解决一半：墨迹仍比版心右缘短 0.2em，
    这就是 S1 的"句号后有空隙"。压满后 `advance == 墨迹宽` ⇒ 墨迹正好落在版心右缘，**不出血**
  - 🔴 贴齐**只在两端对齐时生效**（要靠 residual 把间隙摊开）。`natural > 版心` 的硬塞行 residual < 0
    ⇒ 退左对齐 ⇒ 墨迹仍会越界 `natural − 版心 − 末簇空白`（实测 12px，0.27em）。这是禁则的代价，不是 bug
  - 🔴 **续接标记落在前簇尾部**：`getTextWidths` 把 ZWJ 的 0 宽并进了前一簇，所以 `👨‍` 是前簇、
    `👩‍` 是后簇；只判"本簇首部是不是 ZWJ"一条也合不上（上一版就是这么写的，真机叠字照旧）
  - 词边界只在"整词放得进一行"时整词下移；放不进必须硬拆，且必须保证 `lineEnd > lineStart`（否则空行/死循环）
- **验证**：
  - 单测 **40 项全绿**（LineBreaker 15 / PunctRule 11 / CjkSpacing 7 / EmojiCluster 3 / 诊断 4）
  - `assembleAppDebug` EXIT=0 → `legado_app_3.26.103001.apk`（39.2MB）
  - dex 断言：`tailFlush` `joinsWithPrevious` `isRegionalIndicator` `isWordChar` `beatSpecs` `preciseSpecs` 全在；`useZhLayout` = 0
  - 实测（版心 2080px / em 44px，`RealSampleDiagnostic`）：S1 三行行尾都是 `。`，修复后 **2/3 行墨迹距右缘 0px**
    （此前 3/3 行短 20px）；第 1 行是硬塞标点（natural 超版心 32px），墨迹出血 12px；
    S13 家族 emoji 与国旗各并为 **1 簇**（7 簇，簇内文本完整）；S7 整词不再拆
- **书源联动**：无（纯排版层）

### 17. `A6-fix2` — 词比整行还宽：不许为了"整词"白扔本行空间（真机 S7 第二轮）

- **背景**：S7 第二轮真机反馈「整词换到新一行了，但一整行还是装不下，又换的行」。
  上一版退字规则只判"待放簇在词中间"，没判"这个词换到一整行装不装得下"——
  词比版心还宽时，退字的代价是**上一行只剩前缀、词照样被拆**，白切一行 + 一片空白。
- **文件**：`provider/LineBreaker.kt`
  - 新增 `wordFitsWholeLine(i, lineStart, end)`：从 `i` 回溯词首、前探词尾，累加整词宽度
  - 退字分支的条件加一条 `&& wordFitsWholeLine(...)`：放得进一整行才退字
  - 放不进 ⇒ 落到 `else`（`lineEnd = i`）**就地填满本行**，与 `StaticLayout` 一致
- **判据**：退字的价值 = "整词不拆"；若下移后仍必然被拆，价值为 0，只剩"白扔半行"的成本。
- **验证**：新增单测 `latinWordWiderThanLine_fillsCurrentLine`（3 汉字 + 30 字母 / 版心 10em）：
  第一行必须填到 15 簇（3 + 12 字母），共 2 行 —— 退字方案是 3 行（前缀 1 行 + 词拆 2 行）。
  单测 **41 项全绿**；`assembleAppDebug` EXIT=0；dex 含 `wordFitsWholeLine`。
- **书源联动**：无（纯排版层）

### 18. `P2-1` — 书籍 CSS 层移植（结构化 EPUB 第 1 步，纯新增）

- **来源**：`legado-Archive-main`（Lyc fork 自研 EPUB 引擎）的 `epubcore/style/` 四文件 + `archive/EpubPath.kt`，
  共 1302 行；两边同为 GPL-3.0，逐文件注明出处。落地路径 `app/src/main/java/io/legado/app/model/localBook/epubcss/`
  （**与任务清单的 `provider/css/` 不同**：CSS 解析属内容层，由 `EpubFile`/P2-2 消费，provider 是绘制层，
  依赖方向必须是 provider → model）。
- **文件**（5 个，纯新增，零改动既有代码）：
  - `EpubPath.kt`(72) — zip 内相对路径规范化/解析
  - `EpubStyleValue.kt`(38) — 四段优先级 `sourceRank > specificity > ruleOrder > declarationOrder`
  - `EpubComputedStyle.kt`(244) — 计算样式数据模型 + 枚举，另加 `isBlockLevel`/`isHidden`/`fontFamilyList`
  - `EpubCss.kt`(632) — 规则/声明解析、8 种简写展开、`@media` 内联、特异度
  - `EpubStyleComputer.kt`(686) — 继承 + 标签默认 + 规则 + inline 四级合成，含 EpubColor 纯 Kotlin ARGB
- **相对原版 7 处改动**（每处都在源码注释里标了 §移植差异）：
  ① 多看私有属性走别名表（`duokan-text-indent`/`duokan-text-decoration-color`/`reeden-page-break-after`）
  ② **伪类不再一律剥掉**：伪元素整条作废、jsoup 支持的结构伪类保留 —— 原版把 `p:first-child{text-indent:0}`
     剥成 `p`，会让**全段不缩进**（可见排版错）；`p::before` 剥成 `p` 则把装饰规则套到正文
  ③ 去 `android.graphics.Color`（`EpubColor` 纯 Kotlin 实现）—— 否则这套代码在 JVM 单测里直接抛
     `Method rgb not mocked`，等于**无法用单测钉住**
  ④ 特异度 tag 计数排除 `[attr]` 片段（原版 `[class]` 算 11，正确 10）
  ⑤ ⑥ ⑦ 三个**原版真 bug**，全部由本轮单测抓出（见下）
- **🔴 三个原版 bug（移植时被单测抓出，非我们引入）**：
  1. `toLengthPx` 里 `endsWith("em")` 写在 `endsWith("rem")` 之前 —— `"1rem".endsWith("em")` 恒真，
     **`rem` 分支永远走不到**，切出 `"1r"` 解析失败 ⇒ 所有 `rem` 长度静默变 0
  2. `extractCssColor` 用 `startsWith("#")` 直接返回整串 ⇒ `background:#fff url(x) no-repeat` 的
     `background-color` 变整串
  3. `EpubPath.decodePath` 用 `URI(null,null,path,null).path` —— 多参构造把已有 `%` 当字面量再转义
     （`%20`→`%2520`），解回来仍是 `%20`，**等于没解码**；改 `URLDecoder` 并把 `+` 先换成 `%2B`
- **白名单按《多看兼容机制规格与迁移映射.md》§5.2/§6.1 扩充**：`writing-mode`/`text-emphasis*`/
  `break-*`/`orphans`/`widows`/`hanging-punctuation`/`text-align-last`/`ruby-font-*` 等 26 项。
  理由：多看制书模板里的惯例类（`duokan-note`/`duokan-float-left`/`duokan-olist`…）**没有私有属性**，
  全靠标准 CSS 生效 —— 白名单漏一个，那批书就塌一块。`duokan-drop-caps-style` 与
  `vertical-align:duokan-middle-line` 按文档明确**丢弃**。
- **验证**：单测 81 项（`EpubCssTest` 42 / `EpubStyleComputerTest` 26 / `EpubPathTest` 13）覆盖
  特异度 12 例、`!important` 4 例、简写展开 9 例、多看别名 4 例、伪类 3 例、路径 13 例；
  **全量单测 130 项全绿**（既有精排 41 项无回归）。
- **未做（后续批次）**：`@font-face` 解析与 IDPF/Adobe 字体解混淆（§6.2）、Block 划分（P2-2）、
  `EpubFile.getContent` 分叉（P2-3）、排版接线（P2-4）
- **书源联动**：无

### 19. `P2-2..P2-9` — 结构化 EPUB 全链路（分块 / 落盘 / 接线 / 守恒 / 三态 / 性能）

- **文件**（新增 6 + 改 7）：
  - 新增 `model/localBook/epubcss/`：`EpubParagraph.kt`（117）、`EpubParagraphBuilder.kt`（422）、
    `EpubStructuredContent.kt`（219）、`EpubConservation.kt`（218）、`EpubLayoutSource.kt`（74）
  - 新增 `help/book/StructuredContentLoader.kt`（63）
  - 改 `EpubFile.kt`（+215：`getStructuredContent` 分叉 + `buildParagraphs`）、
    `TextChapterLayout.kt`（+330：`setTypeStructured` / `setTypeText` 三新参 / `dropDuplicatedTitle`）、
    `BookContent.kt`（+`structured` 字段）、`BookHelp.kt`（+结构化缓存三方法）、
    `ReadBookConfig.kt`（+`useStructuredEpub`/`epubLayoutSource`）、`PreferKey.kt`、`EpubStyleComputer.kt`（+`inlineTags` 默认层）
  - 单测 6 类：`EpubParagraphBuilderTest`(37) / `EpubStructuredContentTest`(17) / `EpubConservationTest`(15) /
    `EpubLayoutSourceTest`(13) / `EpubPerformanceTest`(4) + P2-1 的三类(81)
- **🔴 依赖方向**：CSS 解析属**内容层**，落 `model/localBook/epubcss/`；任务清单原写的
  `provider/css/` 会让内容层反向依赖绘制层（`EpubFile` 在 model 层，不能 import 绘制层）
- **🔴 分块的三条硬约束**：
  1. `toDisplay()` 兜底是 `Block`，`compute()` 只在作者写了 `display` 时才入 merged ⇒
     未声明 display 的 `<span>/<a>/<b>` 全被当块级，正文会被切成「一行一段」。
     修法**不是**改兜底（改兜底会伤 `div` 之外的隐式块），而是在**标签默认层**（sourceRank=-1）
     给 `inlineTags` 补 `display:inline` —— 任何作者规则都能覆盖它
  2. 伪类**不能一律剥**：`p:first-child{text-indent:0}` 剥成 `p` ⇒ 全段不缩进；
     `p::before` 剥成 `p` ⇒ 装饰规则污染正文。新规：**伪元素整条作废**、
     jsoup 支持的结构伪类保留、动态伪类（`:hover` 等）丢弃
  3. 空白折叠必须与 `ContentProcessor` 对齐：裸换行=空白（不是 `<br>`），
     run 下标落在**折叠后**的 text 上，否则行内样式整体错位
- **🔴 落盘格式的版本闸**：`EpubStructuredContent.HEADER = "#EPUBP1"`。
  段落语义（缩进/对齐/run 含义）改一次就必须升 `HEADER`，否则老缓存被按新语义解读，
  表现为「改了代码但真机没变」—— 这是同类改动最常见的假阴性
- **🔴 缓存 key 是四维**（`cacheSuffix`）：字号 + 三态 + 缩进 + 对齐。
  少一维就会出现「切了三态开关但排版不变」「改了缩进设置点了没反应」（读的是别的桶的旧缓存）
- **🔴 同名字段落重复的问题**：`Book.getDelTag(Book.hTag)` 默认 false ⇒ 正文 `<h1>` 不会被删；
  压平路径靠 `ContentProcessor.removeSameTitle` 裁掉，结构化路径不经过它 ⇒
  不补 `dropDuplicatedTitle` 就**标题画两遍**。判据刻意收紧到「完全相同」或
  「差异部分全是标点/空白」，宁可留一个重复标题，也不能吃掉正常首段
- **🔴 居中段零缩进**：`withIndent` 若给居中段也拼全角空格，`desiredWidth` 会大 2 字 ⇒
  整段右移一个字。居中段一律不缩进（真机一眼可见）
- **守恒断言（P2-5）**：`EpubConservation.compare` 删空白后逐码点对账。
  `blockDelta < 0`（两段被吞成一段）单列 `suspicious` —— 删空白后字符一个不差，
  硬判据查不出来，只能靠段数对账
- **三态（P2-6）**：`EpubLayoutSource.BOOK/SETTINGS/MIXED`，派生出
  `useBookFlow`（段内换行/对齐是否跟书）、`useBookSpacing`（段距/缩进是否跟书）、`cacheTag`。
  默认 `BOOK`
- **性能（P2-9）**：10 万字 build+encode+decode 全部可用；文本翻倍 build 耗时 1.66x（近线性）；
  200 条规则下 4 万字比 2 万字只多 18%（`EpubPerformanceTest` 用「规模翻倍耗时比」抓 O(n²)）
- **验证**：单测 **167 项全绿**（`app/build/test-results/testAppDebugUnitTest`），
  其中 P2-1 的 81 项零回归；全量书源回归 `_run_all_regress.py` = `OK_ALL_GREEN`（90/90）
- **灰度**：`ReadBookConfig.useStructuredEpub` 默认 **false**。关掉时
  `resolveStructuredParagraphs` 在第一个判据就返回 null，压平路径逐行保持原样
  （diff 里刻意不重排缩进，`setTypeText` 三个新参默认值 = 旧行为），行为与改造前逐字节相同
- **未做**：P2-7 多看类名映射（`duokan-image-*` 等，需真机图注/插图验证）、
  P2-8 图片内联 style 对齐、真·表格 / 浮动绕排 / 竖排
- **书源联动**：无

### 20. `P2-7 + P2-8` — 多看类名映射 + 图片样式对齐

- **文件**（新增 2 + 改 2）：
  - 新增 `epubcss/EpubDuokanCompat.kt`：合成样式表 + `duokan-bleed` 边掩码解析 + 类名 → 图片块语义/段落角色
  - 新增单测 `EpubDuokanCompatTest.kt`（15 项）
  - `EpubParagraph.kt`：加 `imageKind`/`bleedEdges`/`widthPercent`/`role` 四个字段 + 两个枚举
    （`EpubImageKind`/`EpubParaRole`）与派生判据 `isBleed`/`needsOwnPage`/`isCaption`
  - `EpubParagraphBuilder.kt`：`BlockCtx` 带 role/bleed（出血声明在容器上，需沿块栈向上找）；
    `addImage` 落块语义、宽度比例；图题/图注贴图留白
  - `EpubStyleComputer.kt`：`collectRules` 头部前置合成规则
  - `EpubStructuredContent.kt`：P 行 12 → 16 字段，`HEADER` `#EPUBP1` → `#EPUBP2`
  - `TextChapterLayout.kt`：新增 `setTypeStructuredImage`（结构化专用，老 `setTypeImage` 一字节不动）
- **🔴 为什么用「合成样式表」而不是 builder 里 if 类名**：图注/图题要的不只是居中，还得
  **压过书里 `p{text-indent:2em}`**、又**输给书里 `.duokan-image-subtitle{font-size:14px}`** ——
  这正是特异度（10 压 1、11 压 10）能表达的关系。写成最小 CSS 交给现成的级联机器，
  比手写分支更接近多看/Reeden 的真实行为；合成规则**必须前置**（同特异度时作者赢）
- **🔴 `duokan-bleed` 的取值是方向词拼接**（`lefttopright`），**不是空格分隔列表**。
  按 `split` 解析会把它当未知词 ⇒ 整张出血图退化成普通图（正是「卷首图不出边」的症状）。
  改为前缀扫描：命中 `left/top/right/bottom` 就前进对应长度，其余字符当分隔符跳过
- **🔴 出血声明在容器上**（`.intro-pic{duokan-bleed:…}` + `.intro-pic img{width:100%}`），
  而画的是容器里的 `<img>` —— 只看 img 自身永远查不到。必须沿块栈（`BlockCtx.bleedEdges`
  继承）或祖先 class 链（`classChainOf`，最多 6 层）向上找
- **🔴 `EpubSizeValue.Percent` 内部存 0..1 的比例**（`60%` ⇒ `0.6`），对外换算要 ×100；
  误当百分数会让 `img{width:60%}` 变成 0.6%（图缩成一个点）
- **图片尺寸决策顺序**（先具体后笼统）：出血 → 独占页语义（single/gallery-cell/fullscreen）
  或阅读器「单图」→ 作者宽度百分比 → 自然尺寸（**只缩不放**，放大等于用算法糊图）
- **🔴 章末最后一张独占页图不能触发换页**：`prepareNextPageIfNeed()` 无条件开新页，
  不加 `hasMore` 判断会在章末多出一张空白页（翻页时看得见）
- **图标级小图**（宽高都 < 80px）不再整块丢弃：按自然尺寸单独占一行、**不加段距**
  （否则一段里三个图标拉开一屏）。真正的行内图（往正文塞占位字符）归 P3
- **验证**：单测 **189 项全绿**（新增 22：`EpubDuokanCompatTest` 15 + builder 5 + 落盘 2，
  另 `EpubStyleComputerTest` 27 含新增的合成规则顺序用例）：
  出血解析 5 例、块语义 3 例、角色 1 例、宽度 1 例、级联位置 3 例（标签输/同类作者赢/前置顺序）、
  图集真实样例 1 例、出血继承 1 例、图注留白 1 例、落盘版本闸 2 例
- **未做**：行内图（`imgStyleText` 的正文内图标仍是单独一行）、跨页 spread 双页拼合、
  `hr` 真绘制（无列类型）、脚注体系（P3-1）
- **书源联动**：无

### 21. `P2-UI` — 结构化 EPUB 设置入口 + 书源 `<style>` 文本污染修复

- **文件**（改 6 + 新增 1 测试）：
  - `res/xml/pref_config_read.xml`：`layoutMode` 之后新增 `useStructuredEpub`（Switch）与
    `epubLayoutSource`（NameList，BOOK/MIXED/SETTINGS）
  - `res/values{,-zh}/strings.xml` + `res/values{,-zh}/arrays.xml`：标题/说明/三态数组
  - `ReadBookConfig.kt`：`epubLayoutSource` 改用 `getPrefString` + 新增的 `EpubLayoutSource.fromPref`
  - `epubcss/EpubLayoutSource.kt`：新增 `fromPref(String?)`（认枚举名，兼容旧序号，垃圾值落 BOOK）
  - `MoreConfigDialog.kt`：两个 key 并入 `layoutMode` 那一支 ⇒ `UP_CONFIG[5]` 立即重排
  - `constant/AppPattern.kt`：新增 `styleScriptRegex`
  - `utils/HtmlFormatter.kt`：`formatKeepImg` 压平前**整块**删 `<style>`/`<script>`
  - 新增单测 `utils/HtmlFlatStripTest.kt`（6 项）
- **🔴 为什么 `epubLayoutSource` 必须用 `getPrefString`**：`NameListPreference` 只能存字符串，
  而原来的读法 `getPrefInt(key, 0)` 遇到字符串会抛 `ClassCastException`。这个值是在
  **排版协程**里读的（`resolveStructuredParagraphs` → `ReadBookConfig.epubLayoutSource`），
  一旦崩就是整章白屏，不是设置页报错 —— 用户完全看不出原因。三态枚举新增 `fromPref`
  同时兼容「枚举名」与「早期序号」两种历史写法，认不出来一律落 BOOK（理由同 `of(Int)`）
- **🔴 书源 CSS 变成正文乱码（本次修的真 bug）**：`HtmlFormatter.format` 的
  `notImgHtmlRegex` 只匹配 `<...>`，**只剥标签、不剥文本**。所以书源用 `@html:` 取整段
  HTML、或站点把样式写在正文容器里时，`<style>p{text-indent:2em}</style>` 会压平成
  正文里的一行 `p{text-indent:2em}`。修在 `formatKeepImg` 入口（正文压平的唯一出口，
  书源 / EPUB / MOBI / JS 桥四处共用），而不是各调用点各写一遍
- **`styleScriptRegex` 用反向引用 `\1`**：保证开闭标签同名，`<style>…</script>` 这种畸形串
  不会从 `<style>` 一路删到后面。⚠️ **未闭合的 `<style>` 仍会漏**（找不到 `</style>` 就不匹配），
  这种书源产出本身已经坏了，不做「删到结尾」的猜测（会吃掉正文）
- **已缓存章节不受益**：脏数据是压平后存盘的（`book_cache/<folder>/<file>`），修复只作用于
  新抓取的章节。用户需「重新获取正文」或等缓存清理 —— 这是**内容**层的修复，不是渲染层
- **验证**：单测 **197 项全绿**（`tests=197 failures=0 errors=0`）；新增 6 项钉住：
  CSS 块整块删除 / 多行带属性 / script 块 / 大小写标签 / 畸形配对不吞正文 / 无样式不改写
- **未做（书源结构化，见任务清单 §11.3）**：书源正文的结构化排版（需要 raw HTML 旁路存盘）
- **书源联动**：书源作者若想让正文排版生效，目前仍只能用 `<usehtml>` + `[newpage]`；
  `ContentRule.css` 字段与 raw HTML 通道待 P3

### 22. `P2-10` — 缓存治理 + 断行开关 + 解析缓存 + 日志分级 + 分隔线/竖排

- **文件**（新增 2 + 改 8）：
  - `epubcss/EpubParagraphCache.kt`（新）：进程内 LRU（章为粒度，默认 4，`LinkedHashMap(accessOrder)`）
  - `BookHelp.kt`：`saveStructuredCache` 写完后 `pruneStructuredBuckets`（同章只留最近 2 个桶）
  - `epubcss/EpubStructuredContent.kt`：`cacheSuffix` 增加 `delRuby` 维（默认 false 不改老桶名）
  - `StructuredContentLoader.kt`：LRU 命中最前，落盘命中/现算后回填 LRU；传 `delRuby`
  - `epubcss/EpubStyleComputer.kt`：新增可选 `loadParsedCss`，`parsedCssOf` 优先走它
  - `EpubFile.kt`：`cssRulesCache`（按 zip 路径缓存**解析后**规则）；守恒 OK 改 `putDebug`；
    竖排检测 + 每本书一次提示
  - `epubcss/EpubParagraphBuilder.kt`：`verticalWriting`（扫描规则表里的 `writing-mode: vertical*`）
  - `TextChapterLayout.kt`：`setTypeStructuredRule`（`<hr>` 真画线）；`preciseSpecs` 传 `preShrink`
  - `PreferKey` / `ReadBookConfig` / `pref_config_read.xml` / `strings{,-zh}` / `MoreConfigDialog`：
    「预收紧断行」设置项
  - 单测：`EpubParagraphCacheTest`（新，7 项）+ builder 竖排 3 项 + StyleComputer 解析缓存 1 项
    + StructuredContent 注音桶 1 项
- **🔴 桶回收只删同章兄弟**：前缀 `00012-<md5>.st`。放宽一个字符就是把用户的**正文**缓存
  （`<md5>.nb`）删掉 —— 缓存治理的注释里必须写死这条，否则后来人「顺手」就能改坏
- **🔴 保留 2 个而不是 1 个**：来回切字号/三态是常见操作（对比两种排版），只留一个等于每次
  切换都全章重算；按 `lastModified` 排序，「最近两个」正好覆盖 A/B
- **🔴 内存 LRU 不用 `android.util.LruCache`**：本地单测里它是 not mocked 的空壳，一调就抛。
  自写 `LinkedHashMap(accessOrder = true)` + `@Synchronized`，内容是纯 JVM 可测的
- **🔴 键必须含 bookUrl**：EPUB 模板的 zip 内路径高度重复（`OEBPS/Text/ch1.xhtml`），
  少一维就是**串书显示**——比性能问题严重得多
- **`delRuby` 进桶但不改老桶名**：删注音改的是 builder 输入（文本不同），必须分桶；
  而 `false` 分支保持 `s20bi2J` 原样 ⇒ 老缓存继续命中，不必全量重算
- **解析缓存放实例上而不是全局**：`getEFile` 换书时整个实例重建，天然避免「A 书 style.css
  命中 B 书」。缓存的是 `order` 未重排的原始规则，`collectRules` 末尾 `copy(order = index)`
  生成新表，不会污染层叠顺序
- **守恒 OK 改 `putDebug`**：`AppLog.put` 进日志列表（上限 100），每章一条会把真正的
  `BROKEN` 挤出去 —— 而 `BROKEN` 是这层唯一需要人看的信号。`putDebug` 还受
  `AppConfig.recordLog` 控制，默认不写
- **`<hr>` 复用既有绘制分支**：`TextHtmlColumn(charData = HR_PLACE_STR)` 在
  `drawText` 里就是 `drawRect(0..3px)`。造一行、一个列即可，不必新增列类型；
  行里仍保留一个 `HR_PLACE_CHAR`，否则 `chapterPosition` 会从这行起全体少 1
  （进度条与跳转偏移、选中复制取不到该行）
- **竖排只提示不排版**：`writing-mode` 不在可继承属性表里，逐元素查会漏掉写在 `html`/`body`
  选择器上的情况 ⇒ 直接扫规则表。提示走 `AppLog.put(toast = true)`，每本书一次
- **`preShrink` 默认仍为 false**：它会改变断行决策 ⇒ 页码分布变化。只提供开关，
  并把 key 挂进 `MoreConfigDialog` 的「整章重排」分支（只重绘不会生效）
- **验证**：单测 **203 项全绿**（`tests=203 failures=0 errors=0`，新增 12 项：
  `EpubParagraphCacheTest` 7 + builder 竖排 3 + StyleComputer 解析缓存 1 + 注音桶 1）；
  书源全量回归 90/90 `OK_ALL_GREEN`；出包 `legado_app_3.26.103014.apk`（37.13 MiB，
  debug 签名已验，dex 断言 9 个符号全在）
- **未做**：行内图（正文内图标仍单独占一行）、脚注点击、首字下沉 —— 见任务清单 §12.3

### 23. `P3-0a` — 书源原始 HTML 采集（`.rh` 旁路，未接排版）

书源 CSS 的第一片。**只采集，不消费**：压平文本一个字符都不改，产品行为零变化。
目的是把「书源 CSS 值不值得吃」的判断放到真实数据上（见任务清单 §13.5 的侦察表）。

- **新增** `help/book/RawContentStore.kt`（191 行）：`looksLikeHtml` gate + `normalize` + `join`
  - gate 只认**含块级标签**的正文。实测 2940 个有正文规则的书源：`@html` 占 56%、
    `@text/@textNodes` 占 20%、其余 24% 是 `$.data.content` 这类 JSON API（纯文本）。
    纯文本灌进 `Jsoup.parseBodyFragment` 会被 builder 折叠空白 ⇒ 整章塌成一段
  - 净化三件事：`img` 相对路径绝对化（`data-src`/`data-original`/`data-lazy-src`… 优先于 `src`，
    与 `HtmlFormatter.formatImagePattern` 的优先级对齐）；`a[href]` 绝对化且保留 `#fn1` 页内锚点；
    删 `script`/`noscript`。**`<style>` 与 `class` 必须留** —— 那是整个 P3-0 的输入
- **新增** `BookContent.ParsedPage`：原来的 `Pair<String, List<String>>` 加不下第三个返回值
- **改** `BookContent` 私有 `analyzeContent`：在 `formatKeepImg` **之前**旁路采集（CSS 只在这个时刻还在）；
  `restoreUseHtml` 把 `{usehtml_N}` 占位符换回原文并**剥掉 `<usehtml>` 壳**
  （不剥壳 ⇒ Jsoup 造个未知元素 ⇒ `isBlockElement` 判成块 ⇒ 白多一层段）
- **成对约束**：每页都采到才写整章（`rawList.size == contentList.size`）。
  半份 raw 会让上半章有样式、下半章没有，比整体降级更难看
- **改** `BookHelp`：`saveRawContent`/`getRawContent`/`delRawContent`/`clearStructuredCache`。
  落盘 `00012-<md5>.rh`，与 `.nb`、`.st<四维>` 同目录并列
- 🔴 **失效链修复**：`delContent` 原来是「只删 `.nb`」，而「重新获取正文」正是走它
  ⇒ `.rh` 与 `.st` 全是旧的 ⇒ **结构化路径显示旧章节，用户以为修好了**。
  现在三件套一起删，并 `EpubParagraphCache.removeChapter`（内存 LRU 也要清）
- **改** 三个手改正文的出口（`ContentEditDialog` / `ReadBookViewModel.saveContent` / `reverseContent`）：
  删 raw 让精排降级。重写成 `<p>` 会丢掉用户没看到的 class/style，反而制造半样式章节
- **开关**：复用 `useStructuredEpub`，不新加项。用户打开它的意图就是「我要精排」，
  而 raw 是精排的唯一原料，两者必须同生同灭
- **体积闸**：单页 2 MB、整章 8 MB。防的是「翻页书拼出几十兆」，不是防恶意
- **侦察**：Debug 版每章一条 `原始HTML <书名>/<章节> <字节>B style=N class=M`；
  Release 版被 `BuildConfig.DEBUG` 挡住（dex 里已确认不含该串，证明零成本）
- **验证**：单测 **270 项全绿**（`tests=270 failures=0 errors=0`，新增 12 项；
  其中 `epubcss` 包 204 项 —— 上一批记的「203 项」是当时只统计了这个包，全量口径一直是 258+）；
  ⚠️ 本批出的是**首个 release 包**（前几批都是 debug 包）：
  `legado_app_3.26.103015.apk` **19.43 MiB**（R8 + 资源压缩后的正常体积，debug 包 37 MiB 不可比）；
  签名 V1/V2/V3 通过；dex 断言 `保存原始正文失败` 在、`原始HTML` 不在
- **R8 说明**：`clearStructuredCache` 在 release dex 里被删掉了 —— 它当前**没有调用者**，
  R8 连字符串一起消除，属预期。P3-0d 接 UI 后会自动回来，别按「符号缺失」去查

### 24. `P3-0b` — 书源正文接入精排 + 多级目录 + 两处真 bug

P3-0 的第二片：让书源（不是 EPUB）也能吃 CSS。原料来自 #23 的 `.rh` 旁路。

- **新增** `help/book/SourceStructuredLoader.kt`：`buildFromHtml`（纯函数，单测入口）
  + `build`（取盘）。raw → `Jsoup.parseBodyFragment` → 复用 `EpubStyleComputer` +
  `EpubParagraphBuilder`。**`prettyPrint(false)` 必须关** —— 它往 `<pre>` 和行内元素之间
  补换行/缩进，直接改坏正文
- **`ContentRule.css`**：书源级样式表字段。走 Gson 存 `ruleContent` 列，**不需要 Room 迁移**
- **层叠位置**：书源 css 拼成 `<style>` 追加在 raw **末尾**（多看合成 → 站点 `<style>` → 书源 css），
  同特异度书源赢。`loadCss` 回调返回空串 —— 刻意不抓远程 `<link rel=stylesheet>`：
  多一次网络请求 + 防盗链 + 404 会让排版随机变化，还会和书源净化规则打架
- **门禁放宽**：`StructuredContentLoader.load` 与 `TextChapterLayout.resolveStructuredParagraphs`
  从「必须 `book.isEpub`」改成「有结构化数据源」（EPUB 或 `.rh` 存在）
- **缓存桶指纹含书源 css**：改 css 立刻重算，否则表现为「改了没反应」
- **修复：阅读器「图片样式」无条件覆盖书籍语义**。用户设过一次「单图」后，
  `setTypeStructuredImage` 里 `ownPage = kind.needsOwnPage || bleed != 0 || singleStyle`
  —— `singleStyle` 无条件是 true ⇒ **书里每张插图都被判独占页 ⇒ 正文被切成两半**。
  改为 `kindOwnsLayout`（书声明了 imageKind）时听书的，`PLAIN` 才用阅读器设置兜底
- **放开「编辑正文贴 HTML」**：`ContentEditDialog` / `saveContent` / `reverseContent` 三个出口，
  内容过 `looksLikeHtml` 就写 `.rh`（而不是一律删），否则保持删除让精排降级
- **EPUB 多级目录**：`parseMenu` 收到 `level` 却只往递归传、**从不使用** ⇒ 层级在解析时就丢了。
  改为存 `variable[tocLevel]`（零 DB 迁移），`ChapterListAdapter` 按层级缩进 14dp/级。
  解析层靠 `EpubFile.TOC_LEVEL_KEY`，UI 侧只读这个键，两边解耦
- **采集摘要日志去掉 `BuildConfig.DEBUG` 闸**：release 包上此前一条都看不到，
  等于「给了方法也看不到任何东西」。`AppLog.putDebug` 本身已受 `recordLog` 控制
- **验证**：单测 **282 项全绿**（新增 `SourceStructuredLoaderTest` 12 项，含层叠顺序两条关键判据）

### 25. `P4` — 盒子层（背景/边框/圆角/内边距）+ 标题归属反转

用户反馈「背景图片不生效」「多看出血图没生效」，根因不是 CSS 解析 ——
`EpubComputedStyle` 早就算出 41 个字段（含 `background` / `border` / `borderRadius` / `padding`），
但下游 `TextLine` 是「一串字符 + 行高」，**没有任何盒子字段，全项目也没有一行代码读
`EpubBackground.Image`**。这一片补的就是这层（Reeden 的自研 `BoxScope` 做的也是这件事）。

**P4-1 模型**
- 新增 `epubcss/EpubBox.kt`：`backgroundColor` / `background`（href·repeat·size·position）/
  `border` / `borderRadius` / `padding` / `margin` / `opacity`，外加 `EpubBoxFrame`
  （盒子在某一行上的形态：left/right/firstLine/lastLine）
- `EpubParagraph.box` 挂载；`EpubBox.of(style)` 从计算样式提取，**无可见效果且无几何影响时返回 null**
  （绘制与落盘都靠「null 就是没有」短路，不造空对象）
- 🔴 **border 无颜色时回落文字色**：CSS 的 `border-color` 初始值是 `currentColor`，
  不补这条 `border:1px solid` 会画成黑色或看不见
- 🔴 **垂直 padding 进段距，不进 `hasGeometry`**：builder 里 `margin.topPx` 早就在算
  `spaceBeforeEm`，padding 垂直部分加在同一处。盒子再算一遍就是**双重计入，段间距翻倍**
- 落盘新增**可选** `B|` 行（紧跟在 `R` 行之后），`HEADER` `#EPUBP2` → `#EPUBP3`。
  独立成行而不是塞进 `P` 行：绝大多数段落没有盒子，塞进去每段要多 20 个空字段

**P4-2 绘制**
- `TextLine.boxFrame` + `drawParagraphBox`：**先画底再画字**，且绘在 `canvasRecorder` 录制范围内
  （放外面会让滚动时每帧重画背景图）
- 背景用 `Path.addRoundRect` 的**分角半径**重载：首行给上两角、末行给下两角、中间行全 0
  ⇒ 跨行拼起来视觉连续，单行盒子等价于普通 `drawRoundRect`
- 边框**逐边画线**（左右每行、上下仅首末行）+ 首末行两端 90° 圆弧。
  不能用 `Style.STROKE` 画整框 —— 那样每行都描一遍上下边，行间会出现横线
- 背景图走 `ImageProvider.getImage`（与正文插图同一 LRU、同一套 epub/书源寻址），
  排版前 `warmBackgroundImages` 预取最多 8 张。**不预热就永远是占位图**：
  `getImage` 是同步只读的，未命中会返回错误图并写进 LRU，看起来像「设置没生效」

**排版配合**
- `setTypeText` 增 `box` 参数：行宽扣 `margin+padding+border` 两侧、文字起点内缩、
  每行挂 frame；`buildLineSpecs`/`preciseSpecs`/`ZhLayout`/`StaticLayout` 与三个
  `addCharsToLine*` 统一到 `lineWidth` 一个口径（传了窄宽度却按版心摆放，文字会溢出盒子）
- 图片段也挂 frame（图集底色），但**纵向不吃 padding** —— 图片可用高度是排版时按图片尺寸
  算出来的，这里再吃会挤出页面（要做得回到尺寸决策里重算，属另一片）

**标题归属反转**（用户反馈：导入 EPUB 后章节开头被强插标题）
- 原行为：`dropDuplicatedTitle` 删掉书里的 `<h1>`、保留阅读器画的纯文本标题。
  对网络小说没问题，对 EPUB 是错的 —— 书里的标题带着作者的字号/居中/字重，换成阅读器标题等于退化成 txt
- 改为：书里正文自带与章节名一致的标题时**保留书里的**、跳过阅读器标题。
  判据仍用 `isSameTitle` 收紧（完全相同，或差异只有标点/空白），不确定时保持老行为，
  免得出现「第一章」+「第一章 xxx」两条标题。卷标题/空章节书里没有正文 ⇒ 必然走老路径

**单据边界（明确不做）**：`box-shadow` / `outline` / `background-clip` 不进白名单；
`float` 绕排属 P4-3（这里是整行宽盒子，不做文字绕排）；表格无列模型

- **验证**：单测 **294 项全绿**（新增 `EpubBoxTest` 12 项：盒子提取 / 几何判据 /
  落盘往返 / `B|` 行位置）；出包 `legado_app_3.26.103020.apk`（19.44 MiB，
  release 签名 V1/V2/V3 通过）。dex 断言：`EpubBoxFrame` / `drawParagraphBox` /
  `tocLevel` / `.rh` / `<style>` 全在 —— `SourceStructuredLoader` 与
  `warmBackgroundImages` 这类**方法名找不到是正常的**（R8 内联进调用点），
  要拿稳定锚点验，别按类名查

### 26. `P4-3` — `float` 绕排（图文混排 + 首字下沉）

`float` 从 P2-1 起就在 CSS 白名单里，但**没有任何一行代码读它** ——
`toComputedStyle` 只把值塞进 `rawDeclarations`，`EpubComputedStyle` 连字段都没有。
后果与 P4-1 同型：书里写了绕排，阅读器当没写。Reeden 文档也明确「不支持这批书排版会塌」。

**模型**（新增 `epubcss/EpubFloat.kt`）
- `EpubFloat`：`side` / `imageSrc` / `letter` / `letterSizePx` / `letterRows` / `widthPx·heightPx·widthPercent`
- `EpubFloatFrame`：排版期解出的几何（`left·width·height·rows·letterSizePx`）
- `EpubParagraph.floats`；`fullText = leadingLetter + text`

**CSS 层**
- `EpubComputedStyle.floatValue`（**不继承**，缺省 None）；`EpubStyleComputer.toFloatSide()`
  额外认 `inline-start/end`（多看导出常见）
- `EpubCss.Rule.firstLetter`：`::first-letter` / `:first-letter` 不再整条作废，
  剥成宿主选择器 + 打标记。`matchRules` 显式跳过它 ——
  不跳会把「首字 3em」套到整段上，整段正文变成 3 倍字号

**构建层**
- 浮动 `<img>` **不打断段落**（CSS 里 float 不产生段界），挂到正在累积的那一段；
  段里没文字时退化成普通图片段（不能丢图）
- `duokan-drop-caps-style: duokan-two/three-line-caps` → 首字下沉（只给行数，字号由行高反推）
- `::first-letter{float:left;font-size:3em}` → 首字下沉（只给字号，行数由字号反推）
- 🔴 首字**从 `text` 里摘掉**（不摘会与左侧大字重叠成双字），
  偏移同步左移 `runs`；守恒与字数统计改用 `fullText`
- 首字下沉段在书没显式声明 `text-indent` 时强制零缩进

**排版层**
- `LineBreaker(widthAt: (lineIndex) -> Float)`：逐行可用宽度。
  **不能**用「拆两段各自断行」近似 —— 那样绕排区最后一行的剩余空间会被整段丢弃
- `TextChapterLayout.ParagraphFlow`：`insetAt(line)` / `widthAt(line)`
- `resolveFloatFrames`：宽度依次取 作者 px → 百分比 → 量图；高度同理；
  `rows = ceil(h / 行高)`（上限 8）；高度按整行对齐
- 绕排只走精排：ZH/STATIC 的宽度是构造期常量，有 `float` 时直接切 PRECISE
- `addCharsToLineFirst` 的缩进列从 `insetX` 起画（否则两个全角空格压在大字底下）

**绘制层**（`TextLine.drawParagraphFloat`）
- 浮动图走 `ImageProvider.getImage`（与正文插图共用 LRU）；
  首字用 `TextPaint(contentPaint)` 复制后设 `frame.letterSizePx`，
  基线 `frame.height - descent`（字符底缘贴障碍底部）
- 障碍挂在**首行**（跨 N 行只画一次）

**落盘**：`#EPUBP3` → `#EPUBP4`，新增可选 `F|side|img|letter|size|rows|w|h|wpct` 行

**验证**：单测 `EpubFloatTest` 11 项（CSS 标记 / 不污染整段 / 浮动图不打断段落 /
首字摘取 / 单字段落不摘 / 落盘往返 / 坏 F 行只丢绕排 / 逐行宽度 / 无绕排零影响），
全量 **305 全绿**

**明确不做**：多障碍轮廓求交（矩形模型够用）、`clear`、行内图（要往正文塞占位字符，
破坏守恒前提）、`box-shadow`

**施工后补（同批落地，都是「真机一跑就露馅」的那类）**

1. **`float` 声明在容器上**（多看模板主力写法：`<div class="duokan-float-left"><img></div>`）
   —— 只判 `<img>` 会全部漏掉，表现「class 在、css 在、就是不绕排」。
   `walk()` 增加分支：块级元素且 `isFloating` 且**子树里只有一张 img、没有文字** ⇒
   整棵子树吃成障碍；带图注的容器（`div > img + p`）不算，退化成普通块（宁可少绕排，不能吞文字）。
2. 🔴 **源码缩进会吞掉浮动图**。`flush()` 的空白分支原先是无条件
   `flushFloatsAsImage()`，而 `</div>\n<p>` 之间那个 `\n` 会先在 `walk(<p>)` 开头触发一次
   flush（`chars = "\n"` 不为空、normalize 后为空）⇒ 图被当场落成独立 IMAGE 段，
   后面的正文再也绕不到它。**只在多行 HTML 里复现**，单行写法反而测不出来 ——
   这就是第一版单测「看着对、真机不对」的原因。改法：空白 flush 只 `return`，
   退化点挪到 `build()` 收尾（那时还剩障碍 ⇒ 本章之后确实再没有正文了）。
3. 🔴 `EpubSizeValue.Percent` 内部就是 **0..1**（`45%` ⇒ 0.45），`floatOfImage` 里再 `/100f`
   会得到 0.0045 —— 排版层按版心一乘就成了「一条竖线」。同类坑已在
   `EpubDuokanCompat.widthPercentOf` 里有注释，新代码照样踩了一遍。
4. **百分比宽度必须先定宽再量高**。`resolveFloatFrames` 原先先量图（宽取 55% 上限）
   再被 `widthPercent` 覆盖宽度，高度却留着按旧宽度算的值 ⇒ 图被压扁成横条。
5. `TextLine.floatFrame` → `floatFrames: List`（+ `floatContentStartX`）。
   一段里可以同时有左浮动图与 `::first-letter` 大字：排版层按两个障碍扣了行宽，
   绘制只画一个的话正文会莫名缩成半栏。
6. 🔴 **绕排图必须无条件量一次尺寸**。`ImageProvider.getImageSize` 内部第一步是
   `cacheImage`（EPUB 解压 / 网络下载落盘）。原来只在「作者漏写宽或高」时才调用，
   作者同时写了 `width`+`height` 就跳过了 —— 绘制期 `getImage` 发现缓存文件不存在，
   直接返回错误占位图 ⇒ 绕排的图每次都是裂图。正文插图没这个问题是因为它算尺寸必然
   走到这里（与 `MEMORY-lessons` 里「背景图必须预取」是同一个坑）。

**验证（补齐后）**：`EpubFloatTest` 13 项（新增「浮动容器也能绕排」「带图注的浮动容器不吞文字」
「源码缩进不吞掉浮动图」「章末孤立浮动图退化成图片段」），全量 **312 全绿**

### 27. `P4-4` — 全屏渲染层（出血/全屏图覆盖状态栏）+ 书源 css `url()` 绝对化

用户问「页眉页脚是否在渲染引擎里」「出血图/全屏背景能覆盖全屏吗，不能状态栏空白」。

**核对结论（改造前）**
- 页眉页脚**不在**渲染引擎里：`ll_header` / `ll_footer` 是两个 ConstraintLayout + `BatteryView`，
  渲染层 `ContentTextView` 被约束在它们之间
- 因此出血图上限 = 渲染视图边界；再叠加 `canvas.clipRect(visibleRect)`（内含 -10px 余量），
  连渲染视图边界都到不了 ⇒ 状态栏那条**必然**是背景色

**改法：渲染层铺满整页，页眉页脚叠在上层**
- `view_book_page.xml`：`content_text_view` 改为 `top/bottom → parent`，并**移到最前**
  （XML 顺序即 z 序，后声明的画在上面）
- `PageView.contentTopOffset` = 状态栏 + 页眉；`contentBottomOffset` = 页脚 + 导航栏。
  🔴 触摸换算改用它们而**不是** `headerHeight` —— 后者多含 `vwRoot.paddingTop`，
  多减一次会让点击整体上移一个刘海高度
- `ChapterProvider.upViewSize(w, h, topInset, bottomInset)`：`viewHeight` 取 `h - top - bottom`，
  **逻辑高度与改造前逐像素一致** ⇒ 分页结果不变
- `ContentTextView.onDraw`：`clipRect(0,0,w,h)` + `translate(0, topInset)`。
  正文坐标原点仍是正文区域左上角，所以正文不移位；出血元素用负 y / 超出逻辑高度画进页眉页脚带
- `setTypeStructuredImage`：`bleedTop` 时 `lineTop = -contentTopInset`；
  `maxHeight` 的上下出血余量加上 `contentTopInset` / `contentBottomInset`

**书源 css `url()` 绝对化**（`SourceStructuredLoader.absolutizeCssUrls`）
- 书源 css 只存在于数据库，没有「样式表所在目录」可作基准 ⇒
  `background:url(bg.jpg)` 会被 `ImageProvider` 当成不存在的相对路径
- 四种情况：`data:` 原样 / `http(s)` 原样 / `//host` 补 `https:` / 其余按**章节 URL** 解析
- 解析失败原样返回（一条背景图不能把整章 css 丢掉）

**单测**：`SourceStructuredLoaderTest` 新增 3 项（四类 url / 坏 baseHref 不丢 css /
url 真的落到 `EpubParagraph.box.background.imageHref`）

**施工后补：布局时序**。`content_text_view` 排到最前后，它自己的 `onSizeChanged`
**早于** `ll_header` / `ll_footer` 的 layout —— 那一刻读页眉高度拿到 0，
`upViewSize` 就按「没有页眉」算，正文整块排到页眉底下（第一版就是这个症状）。
改法：`onSizeChanged` 里 `post { applyLayoutInsets() }`（推到下一帧，布局已完成），
再加 `PageView.onLayout` 兜一次；`applyLayoutInsets` 内部对
`(topInset, bottomInset)` 做幂等判断 —— 不判会一直重置
`ChapterProvider.upViewSize` 的 300ms 防抖计时器，排版永远不落地。

### 28. `P4-5` — 行内图（`<img>` 夹在文字中间）

`§12.3` 剩余缺口之一。改动前 `setTypeStructuredImage` 里留着一句
「结构化路径还没有行内图通路（要往正文塞占位字符，会破坏守恒前提），归 P3 补行内图后彻底对齐」，
P4-5 就是把这条补上。

**为什么必须用占位字符**：排版层的一行是**等距列模型**，图片要参与断行就必须有宽度。
压平路径早就是这么干的（`imgPattern` → `srcReplaceStr`「袮」→ `addCharToLine` 换成
`ImageColumn`），结构化路径只是把同一套机制接在结构化数据上。

**判定（`EpubParagraphBuilder.isInlineImage`）**

| 输入 | 判定 | 理由 |
|---|---|---|
| `<p>文字<img>文字</p>` | 行内 | 本段已有正文 |
| `<p><img>文字</p>` | 行内 | 同父节点后面还有正文 |
| `<p><img></p>` / `<div><img></div>` | 独立 `IMAGE` 段 | 没有相邻文字 |
| `<figure><img><figcaption>x</figcaption></figure>` | 独立 + 图注 | figcaption 是块级，`hasTextAfter` 遇块级即停 |
| `<img style="display:block">` | 独立 | 作者显式要求另起一块 |

**改动**

- `EpubParagraph.imageSrcs`：与 `text` 里占位符**等长同序**的 src 列表；
  常量 `INLINE_IMAGE_PLACEHOLDER = "\u88AE"`（单测锁定它与
  `ChapterProvider.srcReplaceStr` 相等 —— 两边谁改了一边都不会报错，只会「图片变成一个汉字」）
- `EpubParagraphBuilder`：`img` 分支先判 `float`（P4-3）再判行内，两个都不满足才 `flush()`
- `TextChapterLayout.setTypeStyledText`：`srcList = LinkedList(para.imageSrcs)`，
  由 `addCharToLine` 的现成分支换成 `ImageColumn`（顺带 `cacheImage` 落盘，不缺文件）
- `EpubConservation`：`nonSpaceCodePoints` 跳过占位符 —— 压平侧 `<img>` 标签已被
  `stripImgTags` 剥掉，不跳就是每张行内图都报「多一个字」
- `EpubStructuredContent`：新增 `I|src1|src2|...` 行，版本 `#EPUBP4` → `#EPUBP5`
  （不升版本会命中没有 `I` 行的老缓存 ⇒ 升级后行内图静默消失）

**没做的**：`imgStyleText`（阅读器「图片样式=文字嵌入」）在结构化路径**不参与**判定。
结构化按 DOM 判行内/独立，比全局设置更准；用户真想要「全部嵌入」时，行内图已经是嵌入的，
独立图没有相邻文字、嵌入后只会变成一个占位符独占一行（比原样更难看）。

**单测**：`EpubInlineImageTest` 13 项（四类判定 + 占位符与 src 等长同序 + 常量接线 +
守恒不吃占位符 + 首字下沉不吃占位符 + 落盘往返 + 无 src 不留孤儿占位符），
`EpubParagraphBuilderTest.img_becomesOwnParagraph` 按新语义改写，全量 **325 全绿**

### 29. `P4-6` — 脚注点击（`duokan-footnote`）

**书里的形态**（`多看兼容机制规格与迁移映射.md` §2.3 原文，双向锚点实锤）：

```html
<a class="duokan-footnote" href="#ref_bookmark_end_1" id="ref_bookmark_start_1">
  <img src="../Images/note.png"/></a>
<ol class="duokan-footnote-content">
  <li class="duokan-footnote-item" id="ref_bookmark_end_1"><p>注释文字</p></li>
</ol>
```

**改动前**：小喇叭是一个普通行内图，`ImageColumn.click = null`，点下去什么都不会发生；
注释文字躺在章尾，读者得自己翻过去找。全仓 `duokan-footnote` **零消费点**。

**`EpubFootnote`（新）**
- 采集：`epub:type=footnote` / `.duokan-footnote-item` / 父容器是 `footnote-content` 的直接子条目。
  🔴 **不收**任意带 id 的元素 —— 多数书每个 `<p>` 都可能有 id（锚点目标），无差别收进来
  会把整章正文复制进 Map，配对还可能命中错的东西。
- 配对：精确 id → `_start_N`/`_end_N` 互换（多看成对命名）。跨文件 `notes.xhtml#x` 放弃。
- 文字**直接编进 click**（`footnote:注释文字`）而不是存 id 去查表：锚点是纯片段 `#id`，
  目标只能在同一章，配对时文字已经在手上 ⇒ 弹窗零 IO、零跨文件扫描。
  代价是 click 随 `TextLine` 驻留内存并落盘，脚注量级（一章几个到几十个、每个几十字）可接受。

**`EpubParagraphBuilder`**
- 脚注锚点**强制**走行内图。段尾的 `<p>正文<a><img note.png></a></p>` 会被
  `isInlineImage` 判成独立块 —— 一个 16px 的小喇叭独占一行并带 0.3em 上下留白。
- `imageClicks: List<String>`：与 `imageSrcs` 等长同序，空串 = 无动作。
  **用空串不用 null**：保持下标对位（`getOrNull(i)` 直接能用），插 null 会传染成 `List<String?>`。

**`EpubStructuredContent`**：新增 `C|click1|click2` 行，`#EPUBP5` → `#EPUBP6`。
🔴 解码必须 `map { it.dec().orEmpty() }`，**不能**照抄 `I|` 行的 `mapNotNull`：
空位被过滤掉会让后面所有 click 下标前移 ⇒「点第 2 个脚注弹出第 3 个的内容」，
而且整条链路没有任何报错。

**`ContentTextView`**：脚注判断放在 `clickImgWay` **之前**。脚注图标在语义上是链接而不是插图，
走「预览图片」会让用户点一个 16px 小喇叭却弹出一张满屏的喇叭位图。

**`addCharToLine`**：`clickList` 改 `isNullOrEmpty()` 判空再 `removeFirst()` ——
坏缓存把 `C|` 行截断时，`removeFirst()` 会抛 `NoSuchElementException`，整章排版崩掉。

**`FootnoteDialog`** + `dialog_footnote.xml`：0.6 屏高（固定比例而非 wrap_content ——
后者会先按内容量出全高再被窗口裁掉，长注释变成「弹窗超出屏幕但滚不动」），可滚动、可选中。

**明确不做**
- 跨文件脚注（`href="notes.xhtml#x"`）：退化成「看得见、点不动」，与改造前一致
- 文字形态锚点（`<sup><a>[1]</a></sup>`）：结构化路径不产生 `TextHtmlColumn`，
  这段文字目前**不可点**。要做需要给字符区间挂点击区，是独立一片
- 压平路径：`useStructuredEpub = false` 时完全没有本功能（P4 全线如此）

**单测**：`EpubFootnoteTest` 17 项（内容采集三类 + 回跳引用剔除 + 配对四种 +
click 往返 + builder 接缝四种 + 落盘往返三种），全量 **342 全绿**

### 30. `P4-7` — 真机三本书暴露的五个结构性缺口

**触发**：用户上机测《道诡异仙》《诡秘之主》后报的六条症状。逐条回代码核对，
没有一条是「玄学」——全部是「CSS 算出了样式，但没有任何一层消费它」。

| 症状 | 根因 | 修法 |
|---|---|---|
| 章首出血图之后直接分页（图才占五分之一屏） | `ownPage = kind.needsOwnPage \|\| bleed != 0 \|\| singleStyle` —— 把「出血」当成了「独占页」 | `duokan-bleed` 退出 `ownPage`，改为「不换页、正文紧跟」；只有**上出血**因 y 钉在屏幕顶端，仍要求从新页开始 |
| 每章都插入阅读器章节名，和书里的标题重复 | `isSameTitle` 只认「相同 / 一方以另一方开头」。目录「第二章 番外：赵霜点」vs 书里 `<h2>番外：赵霜点</h2>` 判 false | 加**后缀**匹配（`f.length>=4 && t.endsWith(f)`）；且首段本身是 `h1..h6` 时直接判「书的标题作数」，不再比名字 |
| 封面页一片空白 | 封面是 `<svg><image xlink:href>`，`walk` 只认 `<img>`，整页一个段落都没有 | 新增 `svg`/`image` 分支：扫属性名以 `href` 结尾者（兼容 `xlink:href`），产出 `FULLSCREEN` 图片段 |
| 制作说明/简介/卷首的背景图全不显示 | `body.zzsm{background-image:…}` —— `EpubBox` 只挂段落，`body` 不是段落 | 新增 **`EpubPageBackground`**：从 `rootStyle` 提取，挂首段随列表落盘（`PGB\|`），绘制层铺满整个渲染视图 |
| 制作说明的圆角卡片/底色没了 | `div.zzsm` 包 8 个 `<p>`，容器背景无色可落 | 新增 **容器盒子**：块级容器只要有可见盒子，就把盒下放到它覆盖的段落（`K\|` 行带 `first/last`），绘制按「容器首段首行 / 末段末行」画上下边框与圆角 |
| 正文/标题字体不对（全是系统宋体） | `@font-face` 在 `parseRules` 里被当非法选择器丢弃，内嵌 ttf 从未加载 | 新增 `EpubCss.parseFontFaces` + `collectFontFaces` + `EpubFontStore`（解压到 cache，`Typeface` LRU）+ `fontPath` 落盘（`FN\|`），**排版与绘制都用同一字体** |

**顺手抓到的一个真 bug**：`backgroundColor` 曾经写成 `?: parent.backgroundColor`。
CSS 里 `background-color` **不继承** —— 这个错误被 P4-1 的盒子层放大：
`body.volume-bg{#030706}` 会让**每一段**都长出一个深色盒子。

**四个「不改就静默出错」的点**

| 点 | 不做的后果 |
|---|---|
| `body` 排除在容器盒之外 | body 背景被下放到每段，`cover` 按段宽高重复缩放 ⇒ 正文每段下面糊一张底图 |
| `K\|` 行的解析位置与 encode 顺序严格一致 | K 插在 B 与 F 之间时，若 decode 把 K 放到 F 之后，`F\|` 行整段读不到（绕排静默消失） |
| 字体必须在**排版阶段**装到 paint 上 | 只在绘制时换字体：断行按系统字体量宽、用艺术字体画 ⇒ 标题溢出/压字 |
| 页面背景也要预热（`warmBackgroundImages`） | `ImageProvider.getImage` 只读本地缓存，不预热就永远画内置占位图，且错误图会进 LRU |

**落盘**：`#EPUBP6` → `#EPUBP8`（`K|` / `PGB|` / `FN|` 三种新行）

**单测**：`EpubPageBackgroundTest` 15 项（页面背景 4 + 容器盒 3 + SVG 2 + 字体 4 + 落盘 2），
全量见 §验证

**已知取舍**
- 容器盒与段落盒同时存在时只画容器（画两层要改绘制层，EPUB 里这种嵌套极少）
- 容器区间内有任何一段被内层容器认领时，外层整块放弃（逐段认领会把外框画在半腰上）
- `line-height` / `letter-spacing` / `word-spacing` 仍未消费（P4-2 起就是已知缺口）
- 卷首「出血大图 + 标题叠加」做不到（图片与文字叠放需要图层，属另一片）

### 31. `P4-7c` — 页面背景提到章节级 + 画廊容器盒 + 老书补目录层级

**触发**：用户上机后的三条反馈。三条的共同点是「上一步做完单测全绿，但真机还是不对」——
因为**单测的 HTML 是手写的，真实书的写法从来没被跑过**。这一批先补了探针
（拿真实 EPUB 跑解析链，把结果打到 `app/build/probe.txt` / `toc-probe.txt`），
再按证据改。

**探针给的三条硬证据**（`ZRealBookProbeTest` / `ZTocProbeTest`，跑完即删）

| 观察 | 证据 | 结论 |
|---|---|---|
| `道诡异仙` 简介页/第壹卷 `paragraphs=0`，`pageBackground=null` | 那两页只有 `<h1 style="display:none">` + `<p>&nbsp;</p>` | **段落数为 0 是书本身的形态**（整页就一张底图），不是 bug；真正的 bug 是背景丢了 |
| 三本书 NCX 都是**两层**：道诡异仙 25+1027、诡秘之主 12+1462、凡人修仙传 28+3855 | `ZTocProbeTest` 用 `javax.xml` 复刻 epublib 的遍历口径打印树 | 目录数据没问题，解析层也没问题 ⇒ 问题在「老书没按新口径重解析过」 |
| 画廊页 `paragraphs=70`，23 个 cell = 图(`GALLERY_CELL`) + 图题 + 图注 | 段类型/顺序全对 | 解析没错，是**绘制层**没画容器盒 |

**四条改动**

| 症状 | 根因 | 修法 |
|---|---|---|
| 简介/第壹卷/制作说明的背景图不显示 | 页面背景挂在**首段**上；而这类页段落数**恰好为 0**，无段可挂 | 页面背景提到**章节级**：新增 `StructuredChapter(paragraphs, pageBackground)`，落盘的 `PGB\|` 行从「首段组尾」移到「章节头部」 |
| 空章被判成「没解析出来」而降级 | `if (built.isEmpty()) return null` | 改成「既没段落又没背景才降级」；缓存命中、LRU 入缓存、背景图预热三处同步放宽 |
| 画廊：图没框、下面的图题有左右+下边框 | `setTypeStructuredImage` 只认 `para.box`，不认 `para.containerBox` —— 而 cell 的第一项就是 `<img>` | 改成 `containerBox ?: box`，并按 `containerFirst/Last` 决定上下边框，与图题/图注的框接起来 |
| 老书目录一直是平的 | `variable[tocLevel]` 只在**解析目录时**写入；功能上线前导入的书永远没有这个键，而界面上看不出「该刷新」 | `TocViewModel.upgradeTocLevelIfNeeded`：打开目录时，本地书 + 从没查过 ⇒ 自动重解析一次并打标记 |

**`StructuredChapter` 为什么实现 `List<EpubParagraph>`**

落盘通道对外签名原来是 `List<EpubParagraph>`，几十处调用与测试都按列表用。
让 `StructuredChapter : List<EpubParagraph> by paragraphs` 之后，`.single()` /
`[0]` / `isEmpty()` / `forEach` 全部照旧，只有真正需要背景的地方才点 `.pageBackground`。

🔴 `equals`/`hashCode` **必须手写委托给段落列表**，不能用 data class 生成：
`assertEquals(listOf(...), decoded)` 按 `List` 语义逐元素比较，data class 会把
`pageBackground` 也算进去，于是「内容一样但一个有背景」被判成不相等。

🔴 `encode` 不能与 `encodeChapter` 同名：`StructuredChapter` 本身就是 `List`，
两个同名 `encode` 会 `Overload resolution ambiguity`，连明确类型的调用都编不过。

**落盘**：`#EPUBP8` → `#EPUBP9`（`PGB|` 行位置变了）。不升版的后果是老缓存
`PGB|` 在段落组尾部，会被新代码当未知行跳过 ⇒ **背景静默消失且不重算**。

**单测**：`EpubPageBackgroundTest` 新增 3 项（空章带背景 / 空章背景往返 /
背景是章节级），`EpubParagraphCacheTest` 的空章分支改成「空段+背景必须入缓存」。

**已知取舍**
- 老书自动补层级只在「打开目录」时触发一次，且不联网（限本地书）
- 画廊单元的 `box-shadow` 仍不画（绘制层没有阴影支持）
- 图集单元的 8em 上边距（在 `.duokan-image-gallery` 容器上，容器本身不产段）仍然丢失

### 32. `P4-8` — 空页崩溃 + 书籍行距 + 容器面板连续化 + 封面 cover + 目录补层级失效修复

**触发**：用户真机回归《诡秘之主》插图版，六条反馈（附 15 张对比截图）：
① `NoSuchElementException: List is empty` 崩在 `TextPage.upRenderHeight`；
② 「制作说明行距丢失」（用户澄清：截图里的重影是翻页动画截图假象，忽略）；
③ 简介页背景色没加上；④ 序列途径列表行间白条；⑤ 封面不全屏；⑥ 二级目录还是不支持。

**探针**：`GuimiDiagnostic`（保留在 `src/test`，非 `@Test`，产物 `app/build/tmp/guimi_probe.txt`）
拿真实 EPUB 跑解析链，逐页 dump `PAGE_BG` / 段落 / runs / box / containerBox / img / RAW HTML。
关键证据：

| 观察 | 证据 | 结论 |
|---|---|---|
| 简介页背景丢失 | `introduction.xhtml` 的 `<body bgcolor="#CC9966">` 是 **HTML 属性**，不进 CSS 计算样式 | `EpubPageBackground.of` 只读 style 必漏，属性要兜底 |
| 序列途径白条 | 11 段全挂同一个 `.intro-box` 容器盒（白底+1px 边框），`containerFirst/Last` 正确 | 背景**按行拼贴**，段距不在任何一行的覆盖范围 |
| 行距丢失 | `style.css` 里 `body{line-height:1.5em}`、`.box-note{line-height:1.35em}` 等 | `EpubComputedStyle.lineHeightPx` 一直在算但**从未被消费** |
| 封面不全屏 | `cover.xhtml` 是 `<svg viewBox="0 0 1000 1333" width="100%" height="100%">` → `FULLSCREEN` | FULLSCREEN 按 contain 缩放，3:4 图在 9:19.5 屏上下留大条 |
| 章节标题无样式 | `chapter1_1.xhtml` 标题 `size=1.6 color=-14211287` + bold run，**数据完整** | 非解析层过滤；等行距/标题归属修复后真机再验 |

**六条改动**

| 症状 | 根因 | 修法 |
|---|---|---|
| ① 崩溃 | P4-7c 之后「0 段落 + 有页面背景」的章（简介/卷首）走结构化路径不产行，`onPageCompleted` 拿空页走到 `lines.last()` | `TextPage.upRenderHeight` 空行守卫：`textLines.isEmpty()` ⇒ `renderHeight = height` |
| ② 行距 | `lineHeightPx` 解析了没人用，行进距恒为 `textHeight × 阅读器行距` | `EpubParagraph.lineHeightEm`（em，落盘解耦字号）→ `setTypeText` 的 `lineBox = bookLineHeight × paint.textSize`（≥ 字形高），字形在行盒内垂直居中；书没写行距回退阅读器设置 |
| ③ 背景色 | HTML 表现属性不进 CSS | `EpubPageBackground.of` 增加 `root: Element?`：CSS 优先，`bgcolor` / `background` 属性兜底（`EpubColor.parse` + `EpubPath.resolve`） |
| ④ 白条 | 容器盒背景逐行拼贴，段与段的空隙没人画 | `EpubBoxFrame.extendTop/Bottom`：排版层把「本行上/下方到相邻段落的空隙」记在帧上（`boxExtendPx` = 段距 − margin，margin 在盒子外面不能涂），绘制层背景与左右边框延伸进空隙；HR 也挂容器帧 |
| ⑤ 封面 | FULLSCREEN 按 contain | 改 cover（`maxOf(w比, h比)` 越界裁切），且 `lineTop = -contentTopInset` 顶到屏幕物理顶端 |
| ⑥ 二级目录 | **`RuleDataInterface.getVariable(key)` 缺键返回 `""` 永不返回 null**，`alreadyTagged = any { getVariable(...) != null }` 恒真 ⇒ P4-7c 的重解析一次都没触发过 | 判定改 `isNotEmpty()`；且旧 bug 版本已把 `tocLevelChecked` 打上，标记键换代为 `tocLevelCheckedV2` 让它必再补一次 |

**④ 的口径细节**：段距 = `(自身 margin + padding) / 字号`（builder 折的）。
延伸量 = 整段距 **减掉 margin 那部分**（CSS 里 margin 在盒子外面，涂上去面板会撑大一圈，
`.intro-box` 的 18px margin 会把卡片顶到紧贴上一块），下限 0（段距被 `maxSpaceEm`
截断而 margin 更大时宁可不延伸）。容器优先于自身盒（与 `box = containerBox ?: box` 同口径）。

**落盘**：`#EPUBP9` → `#EPUBP10`（`P|` 行尾部追加 `lineHeightEm`，追加在尾部不动老字段下标，
decode 按 `fields.size > 16` 容错）。老缓存 decode 成功但缺字段 ⇒ 行距静默消失。

**单测**：4 个测试文件的 `#EPUBP9` 断言同步 P10；全量 `testAppDebugUnitTest` **360 项全绿**
（debug + release 双变体）。

**已知取舍 / 待真机**
- 书写了行距的 EPUB（多看系几乎都写）行距以书为准，阅读器「行间距」设置对它们失效 ——
  与段距同一条政策（BOOK/MIXED = 书的设计优先）；`.coerceAtLeast(textHeight)` 防压叠
- 章节标题样式（#51）：探针证明解析数据完整，待真机复验
- 画廊（GALLERY_CELL）：解析层 70 段/23 cell 结构正确，边框已随容器帧绘制；网格布局不在本批
- 修复 ⑥ 之后首次打开目录会重解析一次（1474 章，秒级）

### 33. `P4-9` — 空页崩溃收尾 + 图片宽度继承 + 容器盒口径修正 + 目录折叠

**触发**：用户装 P4-8 包后真机回归四条 + 一条补充：
① 道诡异仙翻到「第壹卷」之前仍崩（`containPos`）；② 凡人/全职的**制作说明页封面图大小不对**；
③ 二级目录有了但**不能折叠**，且凡人「第一卷」单独开了一页不对；
④ 诡秘「序列途径 / 小丑」页文字竖排 + 序列途径分条 + 白底；⑤ 版权信息/制作说明**样式怪**。

**探针**：新增 `MultiBookDiagnostic`（四本书跑解析链，产物 `build/tmp/multi_probe.txt`）。
关键证据：

| 观察 | 证据 | 结论 |
|---|---|---|
| 制作说明页封面图 `widthPct=100` | 凡人 `div.intor{width:35%}` 包 `img.intor{width:100%}` | 图片宽度只看自身，父容器收口被忽略 |
| 诡秘制作说明页只有 `<hr>` 那段有容器盒 | `div.box`（深灰圆角卡片）里的 `h1.box-title`/`p.box-txt`/`p.box-note` 各自只有 padding，`EpubBox.of` 为排版保留了它们 | `applyContainerBox` 规则 2 用 `box != null` 跳过 ⇒ 卡片背景只画了一条 |
| 凡人 `p.cr` 的 `border-left:5px` 完全丢失 | 探针 `border=null/0.0 visible=false` | 单边边框不支持（本批未做，记入已知取舍） |

**改动**

| 症状 | 根因 | 修法 |
|---|---|---|
| ① 崩溃 | `TextPage.containPos` 的 `lines.first()`；同款风险点还有 `chapterPosition` / `paragraphsInternal` / `getLine` / `ScrollPageDelegate` | 统一改 `firstOrNull`/`lastOrNull`（空页 = 不含任何位置、0 号位） |
| ② 图片尺寸 | `widthPercentOf` 只看图片自身 `width` | `BlockCtx` 增加 `widthPercent`，`addImage` 按**祖先链累乘**（`imageWidthPercent`）；0 仍保留「作者没指定」语义 |
| ⑤ 样式怪 | 容器盒被段落的「不可见盒子」挤掉 | 规则 2 判据改 `para.box?.isVisible == true`；排版层新增 `extraInsetLeft/RightPx`，容器接管绘制后段落自己的 padding 仍吃行宽 |
| ③ 折叠 | 层级只是缩进，没有折叠交互 | `ChapterListAdapter`：`allItems` + `childFlags` + `collapsed`（按 `index` 记，不用下标），父节点点击 = 展开/收起，标题带 ▸/▾；搜索模式不过滤 |

**折叠的实现口径**：列表本身是扁平的（正文要顺序翻页），折叠 = 从显示列表里
滤掉「层级比已折叠父节点更深」的连续项，不是真的树。状态只在内存（adapter 字段）——
为它加列 + Room 迁移不值当。

**单测**：361 全绿（新增 `MultiBookDiagnostic`）。

**已知取舍 / 待办**
- 单边边框（`border-left`）仍不画，凡人 `p.cr` 的引用竖线缺失
- `duokan-footnote-content` 的正文仍渲染在页面上（多看是隐藏、点小喇叭才弹）；
  跳过它会破坏 P4-5 的守恒对账（压平路径没跳），需要先定压平侧口径
- 竖排（`writing-mode: vertical-*`）仍未实现，只 toast 一次；诡秘那两页的 HTML
  **没有** writing-mode，用户说的「竖着」待确认具体表现
- 卷节点（凡人「第一卷」）单独成一页：书里它就是一个独立 xhtml（logo 图 + 卷名 div），
  与多看一致；是否要在目录里隐藏卷节点待用户定

### 34. `P4-10` — 窄盒宽度（一字一行）+ 表格列模型 + 单边边框 + 卷首重复标题 + 脚注隐藏

**触发**：用户对 P4-9 包的四条反馈：
①「诡秘序列途径/小丑那两页文字不应该竖着吗」→ 澄清为**一个字一行**（要看原始样式）；
②「序列途径还是分条渲染」→ 要求上**表格列模型**；
③ 凡人「第一卷」：在看多里，**图片和下面的文字之前**不会多一个「第一卷」标题；
④ 单边边框 `border-left` 要画出来；`duokan-footnote-content` 的脚注也要处理。

**探针证据**（`GuimiDiagnostic` / `MultiBookDiagnostic` 输出加了 `w=/wPct=/borderSides=/cells=`）：

| 观察 | 证据 | 结论 |
|---|---|---|
| 卷首「小丑」横排铺满版心 | `h1.volume-title{width:35px; padding:10px 5px; border:3px solid; border-radius:10px}`，探针 `w=0`（宽度从未被读） | CSS `width` 没进盒子模型 ⇒ 内容宽 35px 的窄盒失效，「一个字一行」排不出来 |
| 序列途径被压成「一行一段 + 全角空格」 | `table.role` 的每行是 `<td class="role">序列9：</td><td>占卜家</td>`，旧实现拼成 `序列9：　占卜家`（8 字符） | 空格进了 `text` ⇒ 字数/搜索/TTS 偏移全错；列位置是坐标问题，不该用字符表达 |
| 凡人 `p.cr` 竖线不画 | `borderSides=[L 5.0 T 0.0 R 0.0 B 0.0]`（新探针）—— 旧模型只有统一四边 | `EpubBorderValue` 缺 per-side；`border-left:5px solid #a9b5c1` 被当成「四边 0」 |
| 凡人卷首多一行「第一卷 七玄门风云」 | `Section0002.xhtml` = `<img>` + `<div class="vol-title">作品相关</div>`，该段 `size=1.4 align=CENTER`；目录名来自 ncx 父节点 | `structuredOwnsTitle` 只认 `type == HEADING`，`div` 卷名是 BODY ⇒ 判成「书里没标题」⇒ 阅读器插一行 |

**改动**

| 症状 | 根因 | 修法 |
|---|---|---|
| ① 一个字一行 | CSS `width` 从未进 `EpubBox` | `EpubBox.widthPx` / `widthPercent`；`setTypeText` 按 content-box 口径算内容宽（`width` + padding + 边框，超出可用宽则夹住），盒子在可用区间按 `align` 定位（`margin:auto` 用居中近似）；`hasGeometry` 认宽度 |
| ② 表格分条 | 补全角空格对齐 | `EpubParagraph.cells: List<EpubTableCell>` + `EpubTableCell(text, runs, align, widthPx, sizeScale, padEndPx)`；builder 逐格渲染（重入累积缓冲并回滚）、整表按列取最大宽；排版层 `setTypeStructuredTableRow` 逐格给绝对 x 起点与格内对齐，**不插任何填充字符** |
| ③ 卷首重复标题 | 判据只认 HEADING | 新增 `looksLikeTitle`：首段「居中 + 字号 ≥ 正文 + 短句（≤30 字、不以句号类结尾）」就算书自带标题，阅读器不再插 |
| ④ 单边边框 | 边框只有统一四边 | `EpubBorderValue` 增加 `left/top/right/bottom: EpubBorderSide?`（null = 跟随统一值）+ `leftWidthPx` 等取用器；`borderValue()` 读 `border-*-width/color`；`TextLine.drawParagraphBox` 逐边画（零宽边不画，圆角只在两条邻边都存在时补）；`horizontalInsetPx` / HR 行宽同步 |
| ④ 脚注正文 | 章尾 `ol.duokan-footnote-content` 直接渲染 | `EpubFootnote.stripContent`：容器整块删 + 散落条目按特征删；**先 `collectTexts` 再 strip**（反了点击弹空白）；压平路径（`EpubFile.getContent`）与对账克隆同口径删 |

**表格列模型的口径**：列宽 = `max(作者指定 width, 内容估宽)`，整表共享（逐行各算会让列边界参差）；
总宽超可用宽度时**整表等比缩小**（不丢列）；单元格内不折行（与浏览器 `nowrap` 同口径）；
估宽无 Paint，CJK 1em / 西文 0.55em（只求量级，列间距另给 `0.6em`，书里写了 `td{padding-right}` 则用它）。
`TB|` 行存每格 6 字段（`start|widthPx|padEndPx|align|sizeScale|len`），`TR|` 行存格内 run（偏移相对本格）。

**落盘**：`#EPUBP10` → `#EPUBP11`（`B|`/`K|` 尾部追加 `widthPx|widthPercent` 与四边 8 个字段；
新增 `TB|`/`TR|` 行）。老字段下标一个不动，decode 用 `getOrNull` 宽容读。

**单测**：`testAppDebugUnitTest` **369 项全绿**（361 + 8：`EpubBoxTest` 3 条宽度/单边边框，
`EpubTableCellsTest` 5 条列模型/往返/格内 run）；debug + release 双变体。

**已知取舍 / 待办**
- 🔴 **`EpubRun` 至今没有被绘制层消费**（全仓 grep 只在解析/落盘出现）—— 加粗/斜体/字号/颜色/
  链接当前**都不上屏**（只有 block 级 `sizeScale` 生效）。「章节开头的文字效果」很可能就是它，
  下一批要接：`TextColumn` 带运行样式 + 关闭行内样式不一致行的 fastDraw
- 竖排（`writing-mode`）仍未实现；诡秘那两页 HTML 里**没有**竖排声明，用户说的「竖着」
  实际是 `width:35px` 造成的「一字一行」，本批已按窄盒实现
- 表格行整行排版（不跨页、不折行）：超长单元格会溢出到列外
- 脚注正文隐藏后，章尾那几段文字不再显示（与多看一致）；压平路径同步删过，守恒对账不受影响

### 35. `P4-11` — 图集（一帧一屏 + 横向翻帧 + 圆点 + 全屏看图）+ 音视频块

**触发**：用户把《多看兼容迁移施工任务表.md》《迁移问题清单与深挖.md》一起丢过来：
「还有画廊交互，音频、视频、等问题需要优化，优化完再打包」。
对应任务表里的 `D-06`（画廊块渲染器）、`D-07`（全屏查看器接线）、`D-09`（音视频居中块）。

**探针证据**（`MultiBookDiagnostic` 加 `gallery frames=` / `media kind=` 与一段合成样张）：

| 观察 | 证据 | 结论 |
|---|---|---|
| 诡秘「画廊图」页 = 23 帧 | `OEBPS/Text/gallery.xhtml` → `div.duokan-image-gallery` 下 23 个 `div.duokan-image-gallery-cell`（每格 `img` + `p.duokan-image-maintitle` + 可选 `p.duokan-image-subtitle`） | 逐格成段 ⇒ 23 屏长卷（每格都有独占页语义），必须整块收成一段 |
| 旧判据会把 cell 当容器 | `"duokan-image-gallery-cell".contains("duokan-image-gallery") == true` | 容器判据必须用「class 分词后整 token 相等」，否则每格自成一帧图集 |
| 四本样书里**没有**音视频 | `duokan-audio` / `<audio>` / `<video>` / `.mp3` / `.mp4` 命中数全 0，zip 内也无媒体文件 | 音视频只能靠**合成样张**验解析（已加进探针），不能拿真书当证据 |
| 合成样张解析结果 | `[MEDIA] media kind=AUDIO src=OEBPS/Media/bgm.mp3 label=背景音乐`；video 带 `poster=OEBPS/Images/poster.jpg`；`span.duokan-audio` 的 `▶` 链接 ⇒ `label=note1.mp3`（符号文字丢弃，回落文件名） | 相对路径按章节资源解析正确，块语义正确 |

**改动**

| 目标 | 做法 |
|---|---|
| 图集解析（`D-06` 前半） | 新增 `EpubGalleryParser`：容器 = class token **等于** `duokan-image-gallery`/`reeden-image-gallery`；cell 取直接子元素（退化到后代，再退化到「容器内所有 img 的父元素」）；`<2` 帧时返回 null（单图仍走普通图片段，保住独占页/出血语义）。图题/图注进 `EpubGalleryFrame` |
| 图集落盘 | `EpubParaType.GALLERY` + `gallery: EpubGallery?`；`GAL|src|title|subtitle` **一帧一行**（坏数据只丢一帧）。`#EPUBP11` → `#EPUBP12` |
| 图集排版 | `setTypeGallery`：本页有内容先换页 → 图片区（`contain`）+ 图注带（标题 1 行 + 图注 2 行）+ 圆点带全部在**排版期**算好写进 `GalleryPage` → 段落画完即换页 |
| 图集绘制 | `GalleryPage.draw`：只画当前帧与左右邻帧、按帧宽平移、图注按字符硬折行、帧数 ≤12 画圆点否则画「3 / 23」。**图集页跳过 `canvasRecorder`**（帧号/位移每帧都变，录制等于每拖一像素重录一页） |
| 图集交互（`D-06` 后半） | `ReadView` 在 `ACTION_DOWN` 认领：本页是图集就整段手势归图集（横拖改位移、松手过 1/4 帧宽换帧、首尾帧不给位移），不再交给翻页代理；单击走 `ContentTextView.galleryTap`：圆点跳帧 / 点图进全屏 / 其余吞掉（避免掉进九宫格点击动作把页翻走） |
| 全屏看图（`D-07`） | 复用现成 `PhotoDialog`（`PhotoView` 自带双指缩放 + 双击放大 + 平移），点当前帧即进全屏；退出仍停在本帧（帧号存在页对象里，不重置） |
| 音视频解析（`D-09`） | 新增 `EpubMediaParser`：`<audio>`/`<video>`（含 `<source src>`、`poster`）+ 多看 `class~=duokan-audio` 容器里的 `<a href>`；相对路径按章节资源解析。`EpubParaType.MEDIA` + `media: EpubMedia?`，落盘 `MED|kind|src|poster|label` |
| 音视频排版 | `setTypeMediaBlock`：居中一行（高度 `max(2.4 行, 46dp)`），列类型 `MediaColumn` |
| 音视频绘制 | `MediaColumn`：圆角条 + 描边 + 播放三角 + 标签，有 `poster` 就 centerCrop + 半透明黑蒙版（白字反白），无 poster 用主题色淡底 |
| 音视频播放 | `MediaDialog`：音频 `MediaPlayer`（播放/暂停 + SeekBar + 时间），视频 `VideoView` + `MediaController`；`EpubMediaFile` 把 zip 内 entry 解到 `cacheDir/epub_media/<书>/<md5>.<后缀>`（**IO 线程**解压，几十 MB 视频不会 ANR）；`onDestroy` 必 `release()/stopPlayback()` |
| 守恒对账 | 图集/媒体的图题、链接文字在结构化侧搬进了块对象，压平侧仍算正文 ⇒ `EpubGalleryParser.strip` / `EpubMediaParser.strip` 在对账克隆里同步摘掉，避免「结构化丢字」误报 |

**为什么图集页要带一行空行**：`TextPage` 的页码/进度/`renderHeight` 全按「行」算，凭空少一行会让上下几页的
`chapterPosition` 塌掉。图集页保留一行 `isImage = true` 的满页行，图和圆点由 `gallery` 自己画（不进列模型）。

**单测**：`EpubGalleryMediaTest` 10 条（整块收帧 / cell 不是容器 / 单帧退化 / 往返 / audio / video+poster /
duokan-audio 链接 / 符号文字回落文件名 / 媒体往返 / strip 不误删正文）；全量 `testAppDebugUnitTest`
**379 项全绿**（369 + 10）。既有 `EpubParagraphBuilderTest.gallery_sampleFromSpec_*` 由「2 图段 + 3 图题段」
改成断言「1 段 2 帧」—— 那是**刻意的行为变更**，旧断言描述的正是要修的长卷。

**已知取舍 / 待办**
- 图集**只支持单页块的页内翻帧**；滚动翻页模式下同一页只显示当前帧（圆点仍可点），没有做「逐帧独立成页」的退化路径（`D-06b`）
- 帧图**字节**在排版阶段就 `cacheImage` 落盘（否则 `getImage` 未命中会返回错误占位图**并写进 LRU**，
  翻到第 2 帧就是「加载失败」且不自愈）；但 Bitmap **解码**仍在 `draw` 时发生（与 `ImageColumn` 同口径），
  首次翻到新帧可能有一次解码抖动，没做后台预解码
- 视频没有做 `poster` 之外的时长/尺寸探测；`media3` 只在依赖里，本批用的是平台 `MediaPlayer`/`VideoView`
- `D-08`（脚注弹窗跨文件 `_start_/_end_` 配对）、`D-10`（块原子性）、`D-04/D-05`（出血/spread 细化）不在本批

### 36. `P4-12` — 行内样式上屏（#51）+ 块原子性 + 图集逐帧退化 + 字体解混淆 + 跨页图 + 跨文件脚注

**触发**：用户把剩余任务一并派下来：「D-06b 逐帧成页 / D-02 字体解混淆 / D-05 跨页 spread 拼合 /
D-08 跨文件脚注表 / D-10 块原子性 / EpubRun 全仓无 UI 消费点——解析出来了但一个字都没上屏，
这是下一批 #51 的正题 / 再看看有没有其他优化项」。

**探针证据**（`MultiBookDiagnostic` 的 `runs=` 与 `img ... spread=` 两处扩展）：

| 观察 | 证据 | 结论 |
|---|---|---|
| 行内样式**解析出来了但没上屏** | 四本样书 14 段带 `runs=`：`b=true`、`sz=0.85 u=true`、`sz=0.9`、`sz=1.2`（诡秘版式页、凡人卷首、全职制作说明页） | `EpubRun` 全仓只有序列化消费者，没有绘制消费者 ⇒ 加粗/字号/下划线**一个字都没画出来**，本批补齐 |
| 跨页图在样书里**零命中** | `spread=0`（4 本 × 全部图片段），`page-fullscreen-spread-left/right` 一个都没有 | D-05 只能靠合成样张与单测验，真机无从对比 |
| `<sup>/<sub>` 零命中 | `sc=0`（所有 run） | 上下标按浏览器 UA 语义补默认样式，样本只有合成 |
| 脚注全是**章内**锚点 | 四本样书 `href` 均为纯 `#id`，跨文件命中 0 | D-08 跨文件路径只有合成证据（loader 在单测里就是 `Map<String,String>`） |

**改动**

| 目标 | 做法 |
|---|---|
| `#51` 行内样式上屏（解析→排版） | `setTypeText` 新增 `runs` 参数：**断行前**把 `sizeScale` 乘进 `widthsArray`（不缩就是「按原宽占位、按放大尺寸绘制」，相邻两字叠在一起）；每行装配完 `applyRunStyle` 把样式挂到 `TextColumn.runStyle`（`RunStyle`：bold/italic/sizeScale/color/underline/link/script） |
| `#51` 绘制 | `TextColumn.drawStyled`：临时 paint（不许就地改全局 `contentPaint`），加粗用 `isFakeBoldText`、斜体 `textSkewX=-0.25`、字号 `textSize*sizeScale`、`isUnderlineText`；朗读/搜索高亮**压过**书籍颜色。有可见样式的行退出快绘制（`TextLine.hasRunStyle`） |
| `#51` 表格单元格 | `buildCellRuns`：格内 runs 平移成整行偏移，并把**格级 `sizeScale`** 合进每段 —— 此前格字号只用于量宽、绘制仍用基准字号（字间空一截） |
| 上下标（顺带） | `EpubRun.script`（`R|` 行第 10 字段，老缓存按 0 读，**不升 HEADER**）+ `EpubStyleComputer` 给 `sup/sub` 的 UA 默认（`vertical-align` + `font-size:0.75em`）+ 绘制时基线抬 0.35em / 降 0.18em |
| `D-10` 块原子性 | `setTypeText`：带**可见盒子**的段落，若整段放不进本页剩余高度且整段 ≤ 0.95 页，则先换页再排（`spaceBeforePx` 参与口径，换页后补回段前距） |
| `D-06b` 图集逐帧成页 | 滚动模式（`pageAnim == scroll`）下 `setTypeGallery` 退化成「一帧一页」：每页 `GalleryPage` 只装一帧（`drawDots` 在 `count<=1` 时天然不画圆点），点击仍进全屏 |
| `D-02` 字体解混淆 | 新增 `EpubFontObfuscation`（纯 JVM）：IDPF = `SHA-1(UID)` 异或前 1040 字节；Adobe = UUID 的 16 字节作 AES-128-CBC 密钥、IV 全 0、只解前 1024 字节。`EpubFile.fontEncryption` 读 `META-INF/encryption.xml`，`readFontBytes` 按需解密；**密钥对不对用「解出来的头像不像字体」判**（错密钥必是噪声） |
| `D-05` 跨页图拼合 | `EpubDuokanCompat.spreadSideOf`（整 token 相等）+ 双页模式下 `spread-left` 紧跟 `spread-right` 时，`setTypeStructuredSpread` 把两半画成**同一行的两个 `ImageColumn`**、按整幅比例统一缩放、占满整屏；`closeFullWidthPage` 负责在双页模式下一次跨两栏关页 |
| `D-08` 跨文件脚注 | `EpubFootnoteResolver`：本章 `#id` → 目标文件 `notes.xhtml#id`（按需读、按文件缓存、只对「像脚注」的目标开文件）；文字锚点（`<sup><a href="#fn1">[1]</a></sup>`）把注释文字编进 `link`（`footnote:` 前缀），`TextColumn` 点击弹同一个 `FootnoteDialog` |
| `D-08` 纯脚注章 | `EpubFootnote.isPureFootnoteFile`（脚注文字 ≥ 全章 75%）⇒ `stripContent` 跳过：独立 `notes.xhtml` 不再被摘成白页 |

**这一批踩到的坑（都已写成注释）**

1. **链接不是样式**：`<a href="#fn1">` 与正文同色同粗细。若把 `link != null` 算进「有样式」，全书每处脚注锚点所在的**整行**都退出快绘制 —— `RunStyle.needsOwnPaint` 与 `isStyled` 因此分开。
2. **块原子性不能对「比一页还高」的段落生效**：那种段落永远放不进一页，先换页就是无限翻页。判据必须带 `total <= 0.95 页`。
3. **双页模式的整屏元素要自己关页**：`prepareNextPageIfNeed` 看到 `absStartX < viewWidth/2` 会以为「该排右栏了」，跨页图后面会剩半页空白 —— 先把 `leftLineSize` 记满、`absStartX` 推到右栏再调它。
4. **字体缓存必须换名**：`cacheDir/epub_fonts` 里 D-02 之前落盘的 ttf 是**混淆态**，永远加载失败；文件名加 `d02` 版本前缀才不会被旧文件顶掉。
5. **encryption.xml 不能用 `select("EncryptedData")`**：真书带命名空间前缀（`<enc:EncryptedData>`），选择器按完整标签名匹配 ⇒ 一条都选不中，表现为「明明加密了却没解」。要按**本地名**过滤。
6. **Adobe 不能用 PKCS5Padding**：padding 在整个文件末尾，只解前 1024 字节时根本不在这一块里，会直接抛 `BadPaddingException`。
7. **跨文件脚注不能让「普通内链」开文件**：一章几十个 `ch3.xhtml#top`，每个都解压解析一整章 XHTML 会让翻章卡 200ms 以上。只认文件名含 `note/foot/fn/comment/注释/注解` 或片段以 `fn/note/ref_` 开头。
8. **纯脚注章不能摘内容**：`stripContent`（P4-10 的「章尾注释不显示」）会把独立 `notes.xhtml` 摘成白页。判据是「脚注文字占全章 ≥75%」。

**单测**：新增 `EpubFontObfuscationTest`（11）、`EpubFootnoteCrossFileTest`（12）、`EpubInlineStyleAndSpreadTest`（10）；
全量 `testAppDebugUnitTest` **415 项全绿**（379 + 36），release 变体同数。

**已知取舍 / 待办**
- `D-05` 只在**双页模式**生效（单页模式两半各自独占一页本就是多看的样子）；样书无跨页图，真机未验
- `D-08` 不做「全书扫描建表」：按需读目标文件（一本书通常 1~2 个脚注文件），代价是首次点开有一帧 IO
- `D-10` 只覆盖**文本段**的盒子；图片/图集/媒体本来就不参与断行。相邻的「图 + 图题」仍可能被页边界分开
- `EpubRun` 的 `color` 目前仍只来自 `style.color`；`::first-line`、`text-shadow`、`letter-spacing` 逐段差异未做
- 滚动模式下图集退化成「一帧一页」，没有做「竖向拖拽内部翻帧」的原生手感

### 37. `P4-13` — 打开书籍时按文件名回 WebDAV 找 + 书单导入锁源 + 书源 CSS 出参规范

**触发**：用户四个追问：「书源怎么同步书籍列表到书架」「书源的 css 规则应该怎么出参，
才能保证章节正文带 css，且兼容老版本软件和之前的交互」「本地导入的书籍能不能自动分组到
本地分组」「同步找不到的话，打开书籍的时候有没有去 webdav 里面去找」。

**取证结论**

| 问题 | 代码事实 | 结论 |
|---|---|---|
| 书源→书架 | 书源侧只能「拉列表 + 拼 `[{name,author}]` + `java.copyText`」；书架侧 `BookshelfViewModel.importBookshelfByJson` 走 `WebBook.preciseSearch`（name+author 全等） | 通道存在且是**唯一可行**的一条（ClassShutter 封了 appDb 直写） |
| 同上·精度 | `preciseSearch` 遍历**所有启用书源**、取 `first` | 🔴 同名书会被别的聚合源抢先命中 ⇒ 本批加锁源 |
| 本地书分组 | `book_groups` 里内置 `IdLocal = -2`「本地」（`AppDatabase.onOpen` 每次插入，`show` 查询按 `type & BookType.local > 0` 判定），`importFile` 里 `type = text or local` | **已经自动归组**，不需要改。用户看不到只是分组标签被滚动条藏了 |
| 打开时找 WebDAV | `LocalBook.getBookInputStream` 原本只对 `origin` 以 `webDav::` 开头的书走 `downloadRemoteBook`；普通本地书（`origin == loc_book`）直接抛「文件不存在」 | 🔴 真实缺口，本批补 |

**改动**

| 目标 | 做法 |
|---|---|
| 本地文件丢失 → 云端同名文件自愈 | 新增 `LocalBook.downloadRemoteBookByName`：拿 `originName` 去 `AppWebDav.defaultBookWebDav` 根目录（`books/`）**逐字匹配**文件名，命中就下载回本地并改写 `bookUrl`；压缩包走解压导入 |
| 同上·四个边界 | 只在读文件失败后调；同一本书 60s 内只找一次（`webDavFindTime`）；**主线程直接返回**（老书封面阶段会读一次文件，那里绝不能发网络）；文件名必须完全相等，不做模糊匹配（`第1章` / `第10章` 猜错就是串书） |
| 书单导入锁源 | `importBookshelfByJson` 支持可选的 `origin` 键：带了就只在 `bookSourceUrl == origin` 的那一个源里精确匹配；**源被删/键缺失时退回全源搜索**，老书单照常能用 |
| 书源侧首次带 origin | `build_source.py` 的 `fq_exportShelf` 给每本书加 `origin: source.getBookSourceUrl()`（老版本 App 忽略未知键，JSON 数组格式不变 ⇒ 兼容） |
| CSS 出参 | 新增 `书源正文CSS出参规范.md`：三条通路 + 门禁 + 出参形态 + 老版本兼容矩阵 + 番茄/微信读书现状与差距 |

**追加（同日第二轮，用户四个追问之后的三项决定）**

| 目标 | 做法 |
|---|---|
| `usehtml` 能吃的样式更多 | `TextHtmlColumn` 新增 `bold/italic/underline`；`setTypeHtml` 用 `extractHtmlStyleBits` 逐字取 `StyleSpan`/`UnderlineSpan`。**整行先探一次**有没有样式 span，没有就整行短路 ⇒ 普通正文行零新增开销。斜体用 `textSkewX=-0.25`（中文字体多数没有真斜体字形，`Typeface.ITALIC` 会退化成没效果） |
| `ruleContent.css` 支持动态 | `SourceStructuredLoader.resolveCss(book, chapter)`：`@js:` / `<js>` 开头按规则求值（作用域 `book/chapter/java/cache/cookie`），否则原样使用。**求值失败返回 null**（不是 `@js:` 原文）；`StructuredContentLoader` **只求值一次**，结果同时进桶指纹与 builder |
| 书源一键同步书架 | App 侧 `BookshelfSync`（`java.syncBookshelf` / `java.removeBooksFromShelf`）此前**已实现但书源从没调用**；番茄书源新增 `fqSyncShelf()`：拉书架 → `syncBookshelf(json,"番茄书架")` → `removed` 非空则 `removeBooksFromShelf` 彻底删除 → toast 报增/删/落后/领先。老版本 App 捕获异常后**自动降级**成复制书单 |


**这一批的坑**

1. **`getBookInputStream` 的兜底顺序不能乱**：压缩包（`getArchiveUri`）→ `webDav::` 精确地址 → 按名回找。
   按名回找必须排最后，否则一个「origin 是 webDav 但地址已失效」的书会走慢路径绕一圈。
2. **按名回找绝不能在主线程跑**：老书在封面/目录阶段会被主线程读一次文件，
   那里发网络请求直接 `NetworkOnMainThreadException`（`Looper` 判据必须前置）。
3. **节流键用 `bookUrl` 而不是 `name`**：同名不同格式（`.txt` / `.epub`）是两本书，用 name 会互相压制。
4. **书单加字段要「只增不改」**：`[{name,author}]` 是已发布格式，老版本 App 的
   `GSON.fromJsonArray<Map<String,String?>>` 按 key 取，多余键无害；改动数组形态才会炸。

**已知取舍**
- 按名回找只找 `books/` 根目录，不进子目录（云端书库目录结构用户自定义，递归列目录成本不可控）
- 只在「读文件失败」时触发，第一次打开会多一次 `PROPFIND`（约 200~500ms），失败后再打开 60s 内不再重试
- 微信读书书源仍**没有**「复制书单」按钮，只能发现页逐本入架（规范 §4.2 给了补法）

### 38. `P4-14` — 真机八项反馈：叠字 / 全屏出血 / 画廊手势 / 目录折叠空白 / 别名去 reeden 化

**触发**：用户卸载重装后在真书上逐条报障（诡秘之主 12 张 + 多看对照、龙族 6 张），八条反馈 + 一条驳回。

**截图证据**（`截图/` 目录，文件名带 `duokan` 的是对照）

| # | 反馈 | 截图 | 定论 |
|---|---|---|---|
| 1 | 别名去 reeden 化 | — | 纯改名；用户明说「我直接卸载重装了，保留没用」⇒ **不保留旧名** |
| 2 | 封面不全屏 | legado `004228` vs duokan `004056` | 走 `img FULLSCREEN` 通路（`PAGE_BG=null`）不是页面背景 |
| 3 | 画廊三连问题 | `004327`/`004406` | 手势吃到全屏 + 末帧卡死 + 提示文字叠字 |
| 4 | 目录折叠空白 | `004233`/`004337` | `applyCollapse` 哨兵 bug |
| 5/6 | 卷级/版权页排版 | `004236`/`004248` | 叠字（同 #8 根因）+ 行间白块 |
| 7 | 全屏图底部露背景色 | `004409` | **用户驳回了我的第一版结论** |
| 8 | 龙族大面积叠字 | `004636`/`004638` | `sizeScale` 的行高未跟着变 |

**#7 的两次诊断（值得记）**

我第一版说「`background-size` 百分比没换算」——**用户直接驳回**：「图片已经全屏了，包括背景色下面也是图片啊」。
这才是关键观察：底部那条**盖在图片上面**，说明是**层级/高度**问题，不是缩放。真因是
`bottomBleedExtra` 只在写了 `duokan-bleed` 时才加「下 padding + 导航栏 inset」，而**封面这种
FULLSCREEN 图的 `bleed` 是 0** ⇒ `maxHeight` 只有版心高度，图顶到屏幕上沿却停在版心下沿，
底下正好留一条 `paddingBottom + 导航栏`，颜色就是 `vwRoot` 上的用户阅读背景色。
（被驳回的那条修的是**另一本**的真实缺陷：`100% 100%` 是 `EpubSizeValue.Percent` 不是 Px，
只认 px 会退化成 `scale=1`。这条没有白修。）

**改动**

| 文件 | 改动 |
|---|---|
| `TextChapterLayout.setTypeText` | 🔴 **行高按行内最大字号**：一行里 `runStyle.sizeScale` 最大值决定该行的 `lineHeight`，基线随之重算。此前「字画大了、格子没大」⇒ 必然叠字（#8/5/6/3 同源） |
| `TextChapterLayout` | `bottomBleedExtra`/`topBleedExtra` 不再要求写了 `bleed`：全屏图一律吃满安全区（#2/#7） |
| `ReadView.onTouchEvent` | 手势归属：竖向为主、或这一侧已无帧 ⇒ **同一次手势内**把事件流交给 `pageDelegate`（补 ACTION_DOWN + 复刻 `pressDown/isMove` 状态），不再「松手再滑一次」 |
| `ContentTextView/PageView/GalleryPage` | 新增 `galleryCanStep(dx)`；`step(delta)` 本来就有越界返回 false，直接复用作「这一侧还有没有帧」的判据 |
| `TocCollapse`（新） | 折叠过滤算法抽出为纯函数，带单测 |
| `ChapterListAdapter.applyCollapse` | 🔴 修哨兵：层级**从 0 开始**（缺 `tocLevel` 也返回 0），`-1` 当「无折叠」⇒ `0 > -1` 恒真，第一项就被跳过且不更新哨兵 ⇒ 整份目录变空白。改用 `Int?` |
| `EpubComputedStyle` | 新增 `EpubBackgroundSize.scaleOf(w,h,boxW,boxH)`：百分比按容器换算、x/y 倍率独立、一边 auto 跟另一边比例 |
| `ContentTextView` / `TextLine` | 两处背景绘制改调 `scaleOf`（原先手写版本只认 Px） |
| `EpubCss`/`EpubDuokanCompat`/`EpubGalleryParser`/`EpubMediaParser` 等 20 个文件 | `reeden-*` → `legado-*`，注释里的 `Reeden 阅读` 一律改「参考实现」。**不保留旧名**（用户卸载重装） |

**踩到的坑**

1. 🔴 **`background-size:100% 100%` 是 `Percent` 不是 `Px`** —— 按 `as? Px` 取会得到 null，退化成原尺寸。
2. 🔴 **叠字的根因是「绘制字号变了、行盒没变」**，不是「没上屏」。上一次判定 `#51` 完成得太乐观。
3. 🔴 **目录层级从 0 起** —— 凡是拿 `-1`/`Int.MIN` 当「无」的哨兵都要拿「第一项的 level 是 0」验一遍。
4. 🔴 把 `scaleOf` 插到 `sealed interface EpubBackgroundSize` **声明之前**会编译不过（扩展函数的 receiver 类型还没声明，且把声明体冲掉只剩尾巴 `Explicit`）⇒ 辅助函数必须放在被扩展类型之后。这一击让连续两次构建 78 处红。
5. 🔎 用户看截图给出的现象（「背景色底下还是图片」）往往比我的代码推理更准 —— 碰到「站位不对」先想**层级/裁剪**，别急着认定「尺寸没算」。

**已知取舍**（本批未做，等下一轮真机复核）

- 容器盒子背景**按行绘制**，行与行之间的行距段没覆盖 ⇒ 愚者途径那种卡片看着是「一条条白块」（`004248`）。→ **P4-15 已用「半行距外扩」修掉**，见 #39。
- `TextColumn` 通路以外的九个绘制点（页码/页眉/注释小字）还没有统一的样式出口。

### 39. `P4-15` — 剩下的三项 CSS + 画廊手势收窄 + 容器背景连块

**触发**：用户逐条点名「`:first-line` / `text-shadow` / 逐段 `letter-spacing` / 画廊竖向拖拽手感」
都要做，并追加一条硬约束：**「画廊应该是在画廊图拖拽生效，或者是下面的小圆点去点控制，
而不能接管整页的点击事件」**；另要求把未做项全部列出来（→ `未做项清单.md`）。

**改动**

| 文件 | 改动 |
|---|---|
| `ReadView` | 🔴 DOWN 判据从「这一页是不是图集页」改成 **「手指落在画廊图上」**（`galleryHitTest`）。原先图集页任意位置按下都被图集吞掉 —— 用户点页面是想开菜单/翻页，结果变成切下一张图 |
| `PageView` / `ContentTextView` | 新增 `galleryHitTest`，坐标换算与 `onClick` 严格一致（减 `imgBgPaddingStart` / `contentTopOffset`）；只认图片矩形，**不认圆点带**，单帧也不认 |
| `TextLine` / `TextPage` | 容器背景**逐行矩形 + 半行距外扩**：`TextPage.drawPage` 绘制前按相邻行算 `boxGapBefore/After`（实测行距，不是配置的 `lineSpacingExtra`），`drawParagraphBox` 上下各扩 `gap/2 + 0.5px` 叠缝。判定用**背景签名**（底色+不透明度+背景图）而不是对象同一性 |
| `EpubParagraph` / builder / 缓存 | 新增 `letterSpacingPx`（`P|` 第 19 字段）、`textShadow`（第 20）、`firstLineStyle`（第 21）；全部**追加在行尾**，老缓存按 `fields.size` 宽容读 |
| `EpubComputedStyle` | 新增 `EpubTextShadow`（单层：`dx dy blur color`，颜色可前可后）与 `EpubFirstLineStyle`（sizeScale/粗斜体/下划线/色/字距），各带 `encode`/`decode` |
| `EpubCss` | `text-shadow` 进白名单；`::first-line` 从「整条选择器作废」改为**保留并打标记**（与 `::first-letter` 同套路），`toSupportedSelector` 返回 `Triple` |
| `EpubStyleComputer` | `matchRules` 一并跳过 `::first-line`（否则「首行小字号」会套到整段） |
| `TextChapterLayout` | ① 逐段字间距折进 `widthsArray`（断行前）；② 首行字号变化 ⇒ **两趟断行**（先量一次拿首行字数，改宽再断）；③ `applyFirstLineStyle` 铺首行样式，**排在 `runs` 之前** |
| `TextColumn` / `TextLine` | 阴影走 `setShaderLayer`，共享 paint 用 `try/finally` 清；`checkFastDraw` 对「有阴影」返回 false |

**这三条 CSS 的共同陷阱**

1. 🔴 **凡是改变字宽的，都必须在断行之前折进 `widthsArray`** —— letter-spacing、行内 `sizeScale`、
   首行 `font-size` 是同一个坑的三种形态。晚一步就是「按原宽断行、按新尺寸绘制」，表现分别是
   挤成一团（`004636`）和首行字数不对。
2. 🔴 **`::first-line` 的字数断行前无从得知** ⇒ 只能两趟。第二趟的首行可能比第一趟少几个字，
   但差别落在行尾，继续迭代不划算。
3. 🔴 **背景缝宽必须用实测行距**：首行、段首缩进、行内大字号都会让「配置的行距」与「实际缝隙」对不上。
4. 🔎 半行距外扩比「重组成段区间」便宜得多（约 20 行 vs 改绘制组织），且接缝落在行距正中的空白里，
   视觉上就是一整块 —— 这是 `includeLineSpacingMiddle` 的语义。

**单测**：新增 `EpubFirstLineAndShadowTest`（13 条：首行往返 / 不泄漏到整段 / 单冒号老写法 /
空规则 / 字距 / 阴影三种写法 / 无颜色忽略 / 逐段字距往返）。

### 40. `P4-15b` — `box-shadow`（只画外阴影）

**触发**：用户从「未做项清单」点名 #1（`box-shadow`）+ #5（网格图集）——「都是『图集/卡片看着不像』
的直接来源，且绘制层改动可控」。本条是 #1。

**真书写法（决定了必须认哪些）**

```
.duokan-image-gallery-cell { border:1px solid; box-shadow:5px 5px 5px #888888 }  // 诡秘之主
box-shadow: 4px 4px 5px #a49d9d;                                                // 凡人
box-shadow: 0 0 1em #E659E7;                                                    // 凡人（无单位+em）
box-shadow: 2% 2% 5% rgba(33,33,33,0.6);                                        // 凡人（% 是笔误）
box-shadow: 0px 0px 2px rgba(25,25,112,0.1);                                    // 道诡异仙
```

**改动**

| 文件 | 改动 |
|---|---|
| `EpubCss` | `box-shadow` 进白名单；新增 `splitCommaList`（按**顶层逗号**切，尊重括号）供多重阴影/带空格的 `rgba()` 使用 |
| `EpubBox` | 新增 `EpubBoxShadow`（dx/dy/blur/spread/color + `encode`/`decode`/`parse`）；`of()` 多一个 `baseTextSizePx` 入参（`em`/`rem` 折算），返回判据加 `shadow != null`（**只有阴影的卡片也必须留盒子**） |
| `EpubStyleComputer` | 🔴 修 `parseRgbFunction` **丢 alpha** —— 此前 `rgba()` 只取前三通道（那时只用在正文色上），但阴影靠它压淡，丢掉就是一块黑 |
| `EpubStructuredContent` | `B|`/`K|` 行尾追加第 34 格（阴影），`parseBox` 用 `getOrNull(34+offset)` 宽容读 |
| `TextPage` | 新增 `prepareBoxShadow()`：绘制前扫一遍，给每个盒子挑**唯一一行**当 owner 并量出 `boxShadowSpan` |
| `TextLine` | 新增 `drawBoxShadow`：`setShadowLayer` 画「外扩 spread 的圆角矩形」+ `clipOutPath` **挖掉盒子本体** |

**三个坑（都是静默失效，真机上极难排查）**

1. 🔴 **`5px`.toFloatOrNull() 是 null** —— 剥单位之前转 float，所有带单位的长度都会被误判成
   「不是长度」→ 当颜色试 → 再失败丢掉 ⇒ 整条 `box-shadow` 静默失效。单测里 8 条全红才暴露。
2. 🔴 **追加落盘字段的下标要重数一遍**：我第一版写 `f[33]`，而 33 是 `bottom.border.color`
   （一个 Int 串），`decode` 因 split 不出 5 段返回 null ⇒ 又是静默失效。正确是 **34**。
3. 🔴 **一个盒子只能有一行画阴影**：阴影半透明，逐行各画一次会在相邻行的模糊重叠区叠加 ⇒
   卡片边上出现一道道横向深带。所以由 `TextPage`（唯一能看见 `lines` 全貌的地方）选 owner。
   「同一个盒子」用**实例同一性**（`===`），不用 `adjacentGap` 那套背景签名 —— 签名相同只说明
   观感一样，两个相邻的同底色段落各自都该有自己的影子。

**画法上的取舍**

- **只画外阴影**：`inset` 书里没见过，且要 `clip` + 反向绘制，性价比低 ⇒ 直接返回 null。
- **必须挖洞**：`setShadowLayer` 会「先画影子、再画形状本体」，本体用不透明色画。不挖洞的话
  `background` 为空的盒子（书里很常见，很多卡片只有 `border` + `box-shadow`）会被填成一整块黑。
  `clipOutPath` 要 API 26；更低的版本只在「盒子确实有不透明底色/底图」时才画（靠后续背景盖住），
  否则**整条不画** —— 少一个影子只是观感差一点，多一块黑矩形是明显的错误。
- **`%` 当 px 用**：CSS 的 `box-shadow` 偏移不接受百分比，作者写 `%` 是笔误；按 px 解释比整条丢弃更接近意图。

**单测**：新增 `EpubBoxShadowTest`（14 条：5 种真书写法 / 多重阴影取第一条 / spread /
`inset` 忽略 / 无颜色忽略 / 只有阴影也留盒子 / em 按段字号 / 落盘往返 / **老缓存缺第 34 格仍能读出盒子**）。
双变体 **463 / 0 / 0**。

### 41. `P4-16` — 逐段 `word-spacing`（并补上字距/词距的 paint 侧）

**触发**：用户从「未做项清单」先点 #1（已完成，见 #40），#5 核查后无样书实例、
改成做 #2 `word-spacing`。

**样书核查（先说结论）**：5 本 epub 的 `.css` 与内嵌 `<style>` 里
`word-spacing` **命中 0 次**；`letter-spacing` 只有《龙族》`.enc_tit{letter-spacing:0.15em}`
一处。所以这一条是「按规范补齐」，真机验证得等一本真写了它的书。

**改动**

| 文件 | 改动 |
|---|---|
| `EpubParagraph` | 新增 `wordSpacingPx`（0 = 没写） |
| `EpubStructuredContent` | `P|` 行尾追加第 **21** 格；读侧 `getOrNull(21)` 宽容读 |
| `EpubParagraphBuilder` | 传 `style.wordSpacingPx`（继承属性，body 上写了也会下来） |
| `ParagraphSpacing`（新） | 字距/词距折进字符级 `widthsArray` 的纯函数，带单测 |
| `TextChapterLayout.setTypeText` | 新入参 `wordSpacingPx`；断行**之前**折宽；每行挂 `cssLetterSpacingPx`/`cssWordSpacingPx` |
| `TextLine` | 两个新字段；`fastDrawTextLine` 把它们补进 paint（`letterSpacing / textSize`、`wordSpacing +=`）；`checkFastDraw` 对「CSS 词距 + 无 `wordSpacing` 支持的系统」返回 false |

**顺带修掉的一个真 bug（比 `word-spacing` 本身更值）**

`letter-spacing` 从 P4-14 起就只折进 `widthsArray`，**paint 侧没补**。而快绘制是
「一次 `drawText` 画整行」，字形推进完全由 paint 决定 ⇒ 列坐标比画出来的宽一截。
可见后果有两个：

1. 两端对齐的中间行**右边不到版心右缘**（差 `n × letterSpacingPx`）；
2. 居中的标题（《龙族》`.enc_tit` 就是 `letter-spacing:0.15em` + `text-align:center`）
   **整体偏左**半行字宽。

P4-16 把两份都补进 paint 后，几何与绘制同源。这条同样是「改变字宽的东西必须在
断行前折进 `widthsArray`」那个坑的延伸 —— 折了，但只折了一半。

**🔴 一个仍未修的同类点（已记进 `未做项清单` #25）**

`CjkSpacing`（A4 中西文间距，0.25em）也只折 `widthsArray`、paint 侧没有对应，
症状与上面 `letter-spacing` 一模一样。之所以这次不动它：中西间距只作用于
「中西文相邻」的那一对字，量比字距小，且 `CjkSpacingTest` 已经把判据钉死，
贸然改绘制口径会牵动 A4 的全部现有观感 —— 应当单独一批 + 真机并排截图再动。

**取舍**

- 词距**只作用于 U+0020**，不碰全角空格（U+3000）与不断行空格（U+00A0）：
  Android `Paint.wordSpacing` 就是按空格字形加宽的，多折一个就「断行按宽算、
  绘制按原宽画」，整行右边缘一路偏出去。
- 首行缩进的占位字符一律不加（字距词距都不加），否则首行起点像「多缩进了一点」。
- 与两端对齐的「词距拉伸」（`TextLine.wordSpacing`）分开存：那个是排版算出来的
  余量、每行都不同且是**赋值**语义，混在一起会被赋值点抹掉。绘制时两者相加。

**单测**：新增 `EpubWordSpacingTest`（8 条：em→px / px / `normal` / 继承 /
与字距分开记 / 缓存往返 / 老缓存缺第 21 格仍读得出段落 / 没写保持 0）
与 `ParagraphSpacingTest`（9 条：字距逐字加、缩进跳过、负值不为负；
词距只认 U+0020、缩进跳过、纯中文不受影响、与字距叠加、缩进越界不崩）。
双变体 **480 / 0 / 0**。

**收尾时清掉的一处「假动作」**

`EpubParagraphBuilder.flush()` 里原本写着

```kotlin
letterSpacingPx = if (style.letterSpacingPx > 0f || style.letterSpacingPx < 0f) style.letterSpacingPx else 0f
wordSpacingPx   = style.wordSpacingPx.takeIf { it != 0f } ?: 0f     // 我第一版自己加的
```

两个**都是恒等式**（结果永远等于原值），注释却宣称「保留『有没有写』的区分」。
`Float` 字段表达不了三态，「写了 0」与「没写」在这里本来就同值同处理 ——
属于典型的「注释承诺了、代码没做」，留着只会让后来人以为这里有什么机关。
改成直接赋值，注释改成说明「两者同值、要区分得换 `Float?`」。**行为零变化。**

**一个留给真机的疑点（已记 `未做项清单` #26，未改）**

`TextLine.fastDrawTextLine` 的 `offsetX` 在 API 35+ 取 `letterSpacingHalf`，而
`letterSpacing` 是在补 `cssLetterSpacingPx` **之前**算的（311 行 vs 319 行）。
两端对齐的 `extraLetterSpacing` 也是「先算 offsetX、后补 paint」的既有口径，
说明这不是本次漏的 —— 但 CSS 字距要不要同样补一半，只有 API 35 真机能定，
量级 ≤1.5px，先记不改。


### 42. `P4-16b` — 三项「真机复核」：D-05 跨页 / 容器背景外扩 / 首行样式

**触发**：用户要求「真机复核 D-05 / 容器背景外扩 / 首行样式（#10、本批两项）」。

🔎 **先说一个前提**：本机 **没有挂载设备**（`adb devices` 空列表，SDK 在
`D://AI//rea//tools//android_sdk`）。所以这一轮做的是**真机前置复核** ——
用仓库里 5 本真书的 CSS/HTML 当证据，对着代码逐条追，找出「只有真机才会暴露」的缺口。
下面三条都是这么找出来的，不是靠读代码猜的。

**取证结论（决定了哪些能验、哪些不能）**

| 项 | 样书命中 | 能不能真机验 |
|---|---|---|
| `rendition:spread` / `page-spread-*` / `spread=` | **0 / 5** | ❌ 一本都没有 |
| `::first-line` / `:first-line` | **0 / 5** | ❌ 一本都没有 |
| 半透明容器背景（可验「外扩叠印」） | 诡秘 `.box` rgba(92,92,73,**0.57**)、道诡异仙 `div.zzsm` rgba(247,250,249,**0.8**)、全职 `div.v2` rgba | ✅ 有实例 |

---

#### 42.1 D-05 跨页图：拼合失败会**整张图消失**（真 bug，已修）

调用点原来是

```kotlin
if (right != null) { setTypeStructuredSpread(book, src, right); skipSpreadRight = true }
```

而 `setTypeStructuredSpread` 内部有一串提前 `return`（右半没 src / 图缺失导致
`getImageSize` 为 0 / 算不出缩放）。**任意一条走到**：左半没画，右半又因为
`skipSpreadRight` 被跳过 ⇒ 整幅跨页图**凭空消失**，且没有任何回退。

改成「画成了才算拼合成功」：函数返回 `Boolean`，失败则按普通图片段画左半，
右半照常走它自己的一次迭代。

#### 42.2 容器背景外扩：半透明底色被**叠印**成一条条深带（真 bug，已修）

`TextLine.drawParagraphBox` 里两条延伸机制并存，且**覆盖同一段空隙**：

- P4-8 `extendTop/extendBottom`（从 padding 算）
- P4-14 `boxGapBefore/After`（从实测行距算，各分一半）

原来是 `extend + gap*0.5 + 0.5叠缝` **相加**，于是相邻两行在交界处叠了一层；
叠缝本身又是上下各 0.5px ⇒ **每条行界都被画两遍**。

- 底色不透明：画两遍看不出来（这就是为什么之前没人报）；
- **底色半透明**：`1-(1-α)²`，诡秘 `.box`（α=0.57）叠印后等效 **0.82** ⇒
  每条行间一道明显更深 1px 的横带。

修法（抽成纯函数 `BoxSeam`，可单测）：

1. **叠缝只给不透明底色**：`(alpha==255 && opacity>=1)` 才加 0.5px。
   半透明宁可留一条发丝缝（几乎看不见），也不要一道深色带（很明显）。
2. **延伸与半行距外扩取 `maxOf` 而不是相加**：语义是「够长即可」，谁覆盖得多用谁。

#### 42.3 首行样式：单行段**不重断行**（真 bug，已修）

两趟断行的判据里写了 `specs.size > 1`：

```kotlin
if (firstLine != null && isFirstLine && specs.size > 1 && abs(scale-1) > 0.001f)
```

单行段（`specs.size == 1`）直接跳过 ⇒ 首行样式按放大后的字号**画**，
列坐标却仍是基准字号算出来的 ⇒ **整行右溢出**。而 `::first-line` 覆盖的正是
「整个第一行」，单行段里它就是整段 —— 放大后应当允许折成两行。

改成不再要求 `specs.size > 1`，且 `n` 在单行时取整段长度（而不是「第一行的字数」）。

---

**🔴 复核留下的两条判据**

1. **「两套机制覆盖同一区间」要主动查**：P4-8 与 P4-14 各自都正确，合起来才出错，
   而且**只在半透明时显形**（不透明是天然幂等）。这类 bug 读代码看不出来，
   必须落到「这块的底色是不透明还是半透明」这一层。
2. **「提前 return + 外面已经置位」是丢内容的经典形状**：D-05 这个
   （`skipSpreadRight = true` 先置、函数里再 return）与「defer/close 先注册、
   中间抛异常」是同一类。凡是「消费游标」与「实际产出」分离的地方都要盯。

**单测**：新增 `BoxSeamTest`（8 条：不透明给叠缝 / 半透明 0.57 与 0.8 都不给 /
`opacity<1` 不给 / 无底色按不透明 / 无邻居用 padding / 有邻居取大 /
**半透明时叠印高度 = 0** / 不透明时叠印 = 1px）。双变体 **488 / 0 / 0**。

### 43. `P4-17` — 半透明底色被画成实心（`paint.alpha` 是赋值语义）

**触发**：用户报「诡秘之主制作说明的背景色没有生效」。

**取证**（不是猜的）

1. 真书 CSS：`OEBPS/Styles/style.css`
   ```css
   .box-bg { background-color: #fff; }                       /* 页面白底 */
   .box { margin: 0em 50% 0em 0em; padding: 3px; border: 2px solid #20F2f0;
          border-radius: 10px; background-color: rgba(92,92,73,0.57); }
   ```
2. 用仓库里的真书探针（`GuimiDiagnostic`）跑这一页：`containerBox` **在**，
   `bgC=-1856218039` = `ARGB(145, 92,92,73)`，`first=true` —— 解析侧没问题。
3. 再补一个「落盘 → 读回」探针：`K|` 行往返后 `containerBox` 依旧是它，
   `first/last` 也保住了 —— **缓存侧也没问题**。
4. 对着真机截图量色：卡片是不透明的 **#5C5C49**（92,92,73），而 0.57 的 alpha
   叠在 `#fff` 上应该是 **#A2A29A**（162,162,154）。差值正好是 alpha 被抹平。
5. 多看同页截图（`截图/screenshot_20261101_004116_com.duokan.readesxiaolan.jpg`）
   确认为**浅暖灰卡片 + 青色描边 + 10px 圆角**，只占左半页 —— 与 0.57 叠白底一致。

**根因**

```kotlin
paint.color = box.backgroundColor!!          // 自带 alpha = 145
paint.alpha = (box.opacity * 255).toInt()    // 🔴 145 被**换成了** 255
```

`Paint.setAlpha()` 是**赋值**语义（文档原文：「only assigns the alpha component」），
不是相乘。所有 `rgba()` 底色因此一律变成实心色。真书里这类写法很常见：

| 书 | 选择器 | 声明 |
|---|---|---|
| 诡秘之主 | `div.box` | `rgba(92,92,73,0.57)` |
| 道诡异仙 | `div.zzsm` | `rgba(247,250,249,0.8)` |
| 全职高手 | `div.v2` | `rgba(...)` |

顺带让 P4-16b 那条「半透明叠印」修复**此前根本没机会生效** —— 画出来是全不透明的，
`1-(1-α)²` 的深带自始至终不存在。两处修复是配套的。

**改动**

| 文件 | 改动 |
|---|---|
| `BoxAlpha`（新，`page/provider`） | 纯函数：`of(color, opacity)` = 颜色 alpha × opacity；`ofOpaque(opacity)` 给 `BitmapShader` 用。纯位运算，不碰 `android.graphics.Color`（JVM 单测里是空壳） |
| `TextLine.drawParagraphBox` | 底色 / 背景图 / **边框**三处 alpha 全部改走 `BoxAlpha`；`BoxSeam` 判据里的 `Color.alpha` 也换成 `BoxAlpha.of(it, 1f)` |

**取舍**

- 边框也一起改：`border:1px solid rgba(0,0,0,.2)` 这种写法书里不少，只修底色会剩下
  「边框深、底色浅」的怪组合。
- `opacity` 仍然只折进 alpha，不做真图层混合（与此前的取舍一致）—— 差别在
  「折进去之后不能把颜色自己的 alpha 丢掉」。

**单测**：新增 `BoxAlphaTest`（7 条：不透明仍是 255 / 0.57 与 0.8 不被抹平 /
**叠白底合成后是浅灰 162 而不是实心 92** / 与 opacity 相乘 / transparent 恒 0 /
越界夹住 / 背景图只乘 opacity）。双变体 **495 / 0 / 0**。

**🔴 留下的一条判据**：凡是「先 `paint.color = X` 再 `paint.alpha = Y`」的地方，
Y 必须是**合成后的结果**，否则 X 的 alpha 就被静默丢掉。全仓按这个口径扫过一遍：
`TextLine` 之外没有第二处（`GalleryPage` 的 `paint.alpha = 170` 是刻意常量，无颜色携带 alpha）。

**出包校验（`3.26.110114` / versionCode 10053）**

- `apksigner verify --print-certs`：签名通过（`CN=legado local build`，SHA-256 `0e80dd0c…`）
- 🔴 **dex 里 grep 类名会误判**：`BoxAlpha` / `BoxSeam` / `ofOpaque` / `overlapPx`
  在 `classes*.dex` 里**一个都搜不到** —— R8 把这些「小对象 + 纯函数」**内联进了
  `drawParagraphBox`**。这不是没编进去，而是名字没了。
  正确做法是查 `app/build/outputs/mapping/appRelease/mapping.txt`：
  `int io.legado.app.ui.book.read.page.provider.BoxAlpha.of(int,float):42 -> drawParagraphBox`
  一行就是证据。**「出包后 dex 断言」这一条要按 mapping 查，不能按符号名 grep。**

### 44. `R1-A` — 本地书段评匹配：纯算法层（章节对齐 / 段落定位 / 候选打分）

**触发**：用户提出「本地书匹配含段评能力的书源 → 目录对齐 → 评论定位到正文 → 点击查看」，
并指路两份参考实现（`book.koplugin` 的匹配算法、`kindle-forge` 的候选选择）。
方案与诊断见 **`本地书段评匹配-技术方案.md`**（新）。

**先做的诊断：这个「口子」断在五处**

| 层 | 现状 | 证据 |
|---|---|---|
| 书源 JSON 解析 `reviewUrl` | ✅ 通的 | `GsonExtensions.kt:49` 已注册 `ReviewRule.jsonDeserializer` |
| 书源落库 | ❌ **恒丢** | `BookSource.Converters`：`stringToReviewRule` 恒 `null`、`reviewRuleToString` 恒 `"null"` |
| 段评数据表 | ❌ 空壳 | `BookChapterReview` 只有 3 字段，**未进** `AppDatabase.entities`（v89），无 DAO |
| 渲染 | 🟡 死代码 | `ReviewColumn` 画法完整但**从未被实例化**；`reviewPaint` 初始化被注释 |
| 开关 | ❌ | `enableReview` 带 `BuildConfig.DEBUG &&` ⇒ release 包永远 false |

> 附注：`reviewStr`（`꧁`）**不是**段评占位符 —— 它在「`<img style="TEXT">`」分支里当特殊字符
> （`TextChapterLayout.kt:503/656`、`PaintExtensions.getTextWidthsCompat` 给它单独定宽）。
> 做段评时不要动这条链，否则影响图片渲染。

**本批只做零风险部分：三个纯算法模块**（不碰 DB / 网络 / UI，现有行为零变化）

| 模块 | 移植自 | 要点 |
|---|---|---|
| `ChapterAligner` | `kindle-forge/backend/weread/doc_match.py`（711 行） | 归一化（中文数字/标点/空白）+ 剥分册尾缀 + 主体相等优先 + 单调游标 + 窗口 + 双阈值 + 空洞填充 + 碎片归并 |
| `ParagraphMatcher` | `book.koplugin/book/annotations.lua:396 locateBatch` | 整章文字流 + 段尾 24 字指纹 + 多处出现用**已定位邻居**夹逼 + 不确定就放弃 |
| `BookCandidateRanker` | 同上 `doc_match.py:533/571` | ISBN 100 / 书名相同 100（作者冲突 -30）/ 子串 70 / 二元组 Dice 0~60 / 作者一致 +10 |

**三处「静默失效」的判断（都在单测里钉住）**

1. 🔴 **前置多余章节必须「不推进游标」**：本地 epub 常多出「封面/内容简介/制作说明」。
   若找不到对应就推进游标，后面**整段错开** —— 这是这类算法最常见的 bug。
   正确做法是：找不到 ≠ 跳过一格，而是**原地不动**，让下一章继续在窗口内找。
2. 🔴 **短标题必须靠「剥前缀后主体相等」提前拦截**：旧版插件只在模糊打分内剥前缀，
   且主体 < 4 字会被封顶到 `0.69`（低于 `0.70` 阈值）⇒ 「重逢」这类两字标题
   **永远匹配不上**。参考实现把「主体相等」提到最前面给 `0.92` 并归为 `related`
   （绕过 margin），才修好短标题书。单测 `align_shortTitleWithChapterNumberMismatchStillMatches` 钉住。
3. 🔴 **网文碎片章不能丢**：网文把整章拆成 `重逢(1)/(2)` 时，纯一对一只能对上
   3/19（实测《何以笙箫默》）⇒ `mapping` 的 value 必须是**章号列表**，
   把 subject 相同/互为包含的相邻碎片归并进来。

**关于「用文字搜，不用序号猜」（对参考实现的一处修正）**

`book/review_locate.lua` 用 `paragraphId` 直接索引本地 `<p>`（`paras[hotspot.range]`）——
**这只对同源书成立**。本地 epub 段落结构与网文版不同（删广告段、合并短段、加卷首页），
序号必然错位。所以 `ParagraphMatcher` 的入参是「指纹文字」而不是「段落序号」：
上层必须**先向网文取该段正文**、截段尾 24 字，再在本地搜。`paragraphId` 只用于
「取哪段文字」，不参与定位。

**下标口径（自己踩过的一个坑）**

`prepare` 会剔除空标题，所以「原始下标」与「列表下标」不是一回事。
内部**一律用列表下标**（`Entry.position`），只在输出时映射回原始下标 ——
空洞填充与碎片归并都在做「两锚点之间距离 == 中间项数」这类区间运算，
混用会让中间夹一个空标题就凭空多 1，填充逻辑**静默失效**。

**单测**：`ChapterAlignerTest` 14 条 / `ParagraphMatcherTest` 11 条 /
`BookCandidateRankerTest` 12 条，共 **37** 条，含 700 章规模性能上限（< 3 秒）。
双变体 **532 / 0 / 0**。

**没做的部分（等你确认）**：DB 迁移（v89→v90 两张新表）、`BookSource.Converters` 修复、
网络接线、`ReviewColumn` 上屏与点击。风险见方案 §8（R1 迁移不可逆 / R2 修 TypeConverter
会让老书源的 `reviewUrl` 突然生效 / R3 起点段评要登录 cookie / R5 正文用完即弃）。

### 45. `P4-18` — 短版权页不再被当成「纯脚注章」（`#EPUBP13`）

**触发**：用户报「`duokan-footnote-content` 正文仍渲染在页面上」。
清单 #17 一直挂着这条，但 P4-10 早就三处都调了 `EpubFootnote.stripContent`
（压平 `EpubFile.getContent`、结构化 `EpubParagraphBuilder.build`、守恒对账克隆）。
所以问题不在「没摘」，而在**判据把这一页判成了「纯脚注章」而跳过**。

**真书取证（不靠猜）**

扫 5 本样书里所有含 `footnote` 的 xhtml：

| 书 / 文件 | 全章字数 | 脚注块字数 | 占比 | 判定 |
|---|---|---|---|---|
| 龙族 `chapter_01/02/04/06` | 3 万~4 万 | 59~551 | 0~1% | 普通章节，正常摘 |
| 诡秘 `OEBPS/Text/copyright.xhtml` | **179** | **157** | **88%** | 被误判成纯脚注章 ⇒ **不摘** |

`copyright.xhtml` 是「制作说明/版权页」：书名 + 作者 + 制作 + 官网链接（共 22 字）
加一个 `ol.duokan-footnote-content` 装着 157 字的制作说明。
`isPureFootnoteFile` 的 75% 判据在**极短页面**上必然误伤 —— 22 字压不过 157 字。

**改法：加第三层判据（「这页自己有没有内容」）**

```
total ≥ 40 字  &&  脚注 ≥ 75%  &&  ( 标题命中注释词表 || 除脚注外 < 20 字 )
```

- 标题命中「注释/注解/注记/脚注/尾注/注釈/note(s)/footnote/endnote」⇒ 纯脚注章（D-08 的
  跨文件 `notes.xhtml` 靠这条保住，那种页的 `<title>`/`<h2>` 就是「注释」）；
- 标题不是，但除脚注外一句话都没有（< 20 字）⇒ 也是纯脚注章；
- 其余都当普通章节 ⇒ 诡秘版权页按 P4-10 摘掉那段制作说明。

🔴 `OWN_TEXT_MIN = 20` 不能调大：注释放进目录的「注释」页有时只有两三条 + 一行前言，
除注释外也就十几字，调大就会把带前言的真注释页判成普通章节（那一页翻过去只剩前言）。

**为什么要升 `#EPUBP12` → `#EPUBP13`**

格式一个字节没变，但**解析结果变了**：老缓存里那段制作说明已经当正文编进段落，
不升版就永远留着（「格式没变也必须升版」的又一例）。三处测试断言同步改成
`startsWith(EpubStructuredContent.HEADER)`，以后升版不用再改测试。

**取舍（回答「做了会影响什么」）**

| 影响面 | 结论 |
|---|---|
| 守恒对账（P2-5） | 已同步：对账克隆本来就调 `stripContent`，判据收紧后两侧一起变，不会假报 |
| 跨文件脚注章（D-08） | 靠标题词表保住；`EpubFootnoteResolver` 读的是**原始 xhtml**，即使被摘也不影响点击弹内容 |
| 极短的真注释页 | 若标题里没有「注释」字样且除注释外 < 20 字 ⇒ 仍判纯脚注章，不会白页 |
| 首开成本 | `titleLooksLikeNotes` 只在「脚注 ≥ 75%」之后才跑，普通章节零额外开销 |
| 全量重解析 | 升版后每本书第一次打开要重解析一次（与 P4 各批次同款代价） |

**单测**：`EpubFootnoteCrossFileTest` 新增 `copyrightPageWithLongNote_isNotPureFootnoteFile`
（真书 179/157 结构，断言不判纯脚注章 + `stripContent` 后不含「网文现象级作品」）、
`notesPageWithPreface_stillPureFootnoteFile`（标题「注释」+ 6 条注释 + 前言，断言仍保留）。
双变体全量见本节末尾。

### 46. `B5` 书架删除语义改「真删」+ 微信读书书源加「复制书单」

**一、`BookshelfSync.remove` 不再保留「仅移出分组」**（用户 2026-11-01 定稿）

旧实现：书若同时挂在本分组之外的任何分组 ⇒ 只 `group and groupId.inv()` 移出，不删。
动机是「别删掉用户手动放进别的分组的书」。用户否掉：**云端没有了就是不想读了，直接删书+删进度**；
只移出会让书残留在别处、下次同步又被算成 `exists`，越积越多。

现在准入条件只有两条（本分组内 + `bookUrl` 与书源同域），成立就整本下架
（`bookDao.delete` + 本地文件删除 / `DEL_BOOK_SHELF` 回调），不再看别的分组。

🔴 返回值里的 `detached` **保留且恒 0**：书源脚本按这个键拼提示文案，
删掉会让老书源读到 `undefined`（`parseInt` = NaN，提示里出现「NaN 本」）。
番茄书源 `fqSyncShelf` 的「（N 本同时在其他分组，仅移出）」文案同步删除。

**二、微信读书书源加「📤 复制微信读书书单」**

清单 #20。只做复制、**不做一键同步**：`syncBookshelf` 要求 `bookUrl` 就是可读书地址，
而微信读书书架只有 `bookId`（正文要靠三通道解包），拼出来的 `/web/book/<id>` 落库后
开书路径与番茄完全不同 —— 先让用户走系统「导入书单」（`WebBook.preciseSearch` 正规入架，
带封面/目录）更稳。

- 生成器：`.workbuddy/tools/wrlegado/src/wr_login.js` 新增 `wr_exportShelf()`，
  `build_source.py` 的 `loginUi` 加一整行按钮；产物 `书源交付/微信读书-开源阅读书源.json` 已重新生成。
- 数据源：`GET /web/shelf/sync?userVid=&synckey=0`（与发现页「我的书架」同一个接口，
  `books[].bookId/title/author`）。
- 书单格式 `[{name, author, origin}]`：`origin` 让「导入书单」只在本源里精确匹配，
  老版本 App 会忽略这个键（仍是合法 JSON 数组）。
- 边界：`MP_WXS_` 开头是公众号（有 bookId 没正文）⇒ 跳过并回报条数；未登录时接口返回非 JSON
  ⇒ 明确提示先做「🩺 登录自检」，不复制空书单。
- 验证：`node --check`（剥掉 `<js>` 标签后）+ JSON 里 `wr_exportShelf` 与按钮均存在。

### 47. `P4-20` — 百分比 `margin`/`padding` 按包含块宽度折算（`#EPUBP14`）

**触发**：清单 #27（「百分比 margin 按字号折算，没按容器宽」）。用户 2026-11-01 定：继续做。

**真书取证（5 本样书，55 处 `%` margin，另有 8 处 `%` padding）**

| 书 | 声明 | 旧行为（按字号 22px 折） | 正确（按版心 340px 折） |
|---|---|---|---|
| 诡秘 | `.box{margin:0 50% 0 0}` | 缩进 11px | 缩进 **170px**（只占左半页） |
| 诡秘 | `.book-title{margin:45% auto}` | 下移 10px | 下移 **153px**（版面中部） |
| 凡人 | `.volume-title{margin:125% auto 0}` | 下移 27px | 下移 **425px** |
| 道诡异仙 | `p{margin:2em 3% 2em auto}` | 右侧 0.66px | **10px** |
| 道诡异仙 | `padding:3% 10% 5%` | 上下 0.66px | **上下 10px / 左右 34px** |

CSS 规定百分比 `margin`/`padding` 相对**包含块宽度**，四个方向都按宽度算（上下也是）。
按字号折在「窄版心 + 大字号」和「宽版心 + 小字号」下能差 6~7 倍。

**改法：解析层只存比例，排版层按当前宽度折**

1. `EpubStyleComputer.edgeValue` 遇到 `%` 返回 **0**（不再按字号换算）；
   新增 `edgeRatio(prefix)` 把 `50%` 读成 `0.5`，存进 `EpubComputedStyle.marginRatio/paddingRatio`。
   新类型 `EpubEdgeRatio`（left/top/right/bottom，可负）—— 不复用 `EpubEdgeValue`，
   后者的字段叫 `leftPx`，混用就是「50 当 50px」的静默错。
2. `EpubBox` 带同样的两个比例字段，新增 `resolvedFor(width)`：把比例折进
   `margin`/`padding` 的 px 字段并清零比例。
3. 排版层 `TextChapterLayout.resolvePercentBox(para)` 在 `setTypeStructured` 的
   段落循环**入口**统一调一次 —— 下游六处 `box.margin.leftPx`（行宽收窄、盒子左右边、
   段距延伸、叠缝……）一行都不用改，也不会出现「有的地方按百分比、有的地方按 0」。
4. 垂直方向单独补段距：`spaceBeforeEm += (marginRatio.top + paddingRatio.top) × 版心宽 / 行高`。
   **不套 `maxSpaceEm` 上限** —— 上限是给「书里写了 3em 段距」防呆的，
   而 `.volume-title{margin:125%}` 这种「把标题推到下半页」是作者的显式版式意图。
   用户把版式设置成「完全跟随设置」时（`useBookSpacing=false`）不补垂直，水平照折。

**落盘**：`B|`/`K|` 尾部追加 8 格（margin 4 + padding 4，比例）。读侧 `getOrNull` 宽容，
老缓存 8 格全空 = 0 = 与 P4-20 之前行为一致。

**为什么必须 `#EPUBP13` → `#EPUBP14`**：老缓存里百分比已经被折成 px 落盘（25% 存成 5.5），
新代码看到 `marginRatio` 全是 0，**不会**去猜「这个 5.5 本来是 25%」。

**单测**：`EpubPercentMarginTest` 13 条（解析不换算 / 四边简写 / em 与 % 混合 / 负百分比 /
`resolvedFor` 乘宽度与幂等与同实例返回 / 只有百分比也产盒子 / 落盘往返 / 老缓存容忍）。

### 48. `P4-21` — 夜间纯数学反色（书里写死的颜色）

**触发**：用户实测纠正 ——「制作说明这种只写了一套白天样式的书，切夜间**不是**读主题色，
而是把颜色按通道取反（`255 - 原值`），alpha 不变」。并给出逐条实测：

| CSS 位置 | 白天 | 夜间 |
|---|---|---|
| `.box-bg` 背景 | `#FFFFFF` | `#000000` |
| `.box` 边框 | `#20F2f0` | `#DF0D0F` |
| `.box` 背景 | `rgba(92,92,73,.57)` | `rgba(163,163,182,.57)` |
| `.box-title` | `#C1B0CC` | `#3E4F33` |
| `.box-txt` | `#92EBA8` | `#6D1457` |
| `.box-line` | `#A2906A` | `#5D6F95` |
| `.box-note` | `#E2DA9A` | `#1D2565` |

**先补的前置洞：段落颜色此前根本没上屏**

`EpubParagraph.color` 解析、落盘（`P|` 第 8 格）都有，但**没有绘制消费方** ——
`TextColumn` 只用 `ReadBookConfig.textColor` 或行内 `span` 的 `RunStyle.color`。
所以「制作说明的浅绿字」在真机上一直是主题色，反色也就无从谈起。

改法：`setTypeText` 新增 `bookColor` 入参，排版层从 `para.color` 传下来
→ `TextLine.bookColor`（存**白天原色**，因为夜间开关是运行时状态，写进排版结果就得整章重排）
→ 绘制前统一算 `TextLine.lineTextColor = EpubNightTint.apply(bookColor, isNightTheme)`。

**绘制层四处消费**（一行色值决定，逐字读字段不重复算）：

| 位置 | 处理 |
|---|---|
| 快绘制 `fastDrawTextLine` | 1 次 `drawText` 也要换色，否则「书里写黑字 + 夜间」画出来仍是黑 |
| 慢绘制 `TextColumn.draw` | 优先级：朗读/搜索高亮 > `lineTextColor` > 主题色 |
| 行内样式 `drawStyled` | `style.color`（比段落更具体）> `lineTextColor`；两者都反色 |
| 首字下沉 `drawOneFloat` | 跟随 `lineTextColor` |

盒子侧：底色、四边边框（含单边）、`box-shadow` 颜色同样反色；**alpha 一律不动**
（`rgba(92,92,73,.57)` 反成 `rgba(163,163,182,.57)`，半透明卡片夜间仍是半透明）。

**不反色的东西（明确边界）**

- 图片、CSS 背景图：照片取反是负片，多看也只反 CSS 颜色；
- 页眉页脚/页码/进度：阅读器自己的 UI，用主题色；
- 主题色（`ReadBookConfig.textColor`）：它本来就有白天/夜间两套，反色会画成反的。

**顺带删掉的东西**：上一版按「方案 A：卡片内文字一律用主题色」写的 `CardTextColor`
（含对比度兜底）整块删除 —— 反色方案下它会**再覆盖一次**反色结果，等于把多看的观感抹掉。

**单测**：`EpubNightTintTest` 11 条，直接对着上表七行实测数据断言
（含 alpha 保持、白天零改动、反两次回原色），外加一条
`paragraphColor_reachesParagraphModel` 钉住「段落 color 确实进了语法树」。

**出包校验（`3.26.110117` / versionCode 10055，包 19.5 MB）**

- `apksigner verify --print-certs`：通过（`CN=legado local build`，
  SHA-256 `0e80dd0c8c5647bb…`，与上一包同一把钥匙 ⇒ 可直接覆盖安装）
- 🔴 **`EpubNightTint` 在 `classes*.dex` 与 `mapping.txt` 里都搜不到，这是正常的**：
  它只有两个 3 行纯函数，R8 把 `apply` / `invert` **全量内联进绘制方法后连类一起删了**
  （`usage.txt` 里 `io.legado...provider.EpubNightTint` 单独一行 = 类被移除，与
  `BoxAlpha`/`BoxSeam` 同一形态）。**判据不是「符号在不在」，而是「类被内联消除」**——
  上一包 `BoxAlpha` 同样查不到，真机上底色渲染是对的。
- 真正该盯的**版本标记**在包里：`#EPUBP14` 命中 2 次、`#EPUBP13` 命中 **0** 次
  （旧版本号彻底消失 ⇒ 老缓存一定会重解析，脚注判据与百分比 margin 都会生效）。
- 顺带确认：`EpubEdgeRatio` 有 1 处类名留在 dex（`Box` 里的比例字段活下来了），
  被 `usage.txt` 移除的只有数据类的 `component7/8/13/14`、`copy` 等未使用生成方法。
- `ChapterAligner` / `ParagraphMatcher` 被**整体移除**——预期：R1-A 是纯算法层，
  B/C/D 期还没接线，当下就是死代码，R8 删掉是对的（接线后自动回来）。

## 构建与签名

```bash
cd /d/webProgram/project/legado-E-main
export GRADLE_USER_HOME="D:\\webProgram\\project\\.gradle-home"   # KSP 跨盘符坑：缓存必须在 D 盘
export JAVA_HOME="C:\\Program Files\\Java\\jdk-17"                # 默认指 jdk1.8，必须显式覆盖

# debug（包名 io.legado.app.debug，可与官方共存）
./gradlew assembleAppDebug

# 签名 release（keystore 参数见 gradle.properties 或命令行 -P 传入）
./gradlew assembleAppRelease -PRELEASE_STORE_FILE="D:\\webProgram\\project\\legado-E-main\\keystore\\legado-local.jks" \
  -PRELEASE_STORE_PASSWORD=legado2026 -PRELEASE_KEY_ALIAS=legado -PRELEASE_KEY_PASSWORD=legado2026
```

- 产物：`app/build/outputs/apk/app/{debug,release}/legado_app_<version>.apk`，版本号随 git commit 数自增
- keystore：本机自签 RSA2048/100 年，`keystore/legado-local.jks` 已 gitignore
- 验证三件套：`apksigner verify`（V3 通过）+ dexdump 断言补丁符号 + 全量书源回归 `_run_all_regress.py`

### 49. `P4-22` — 半透明卡片「逐行亮线 / 右边框断开」（真机：诡秘「愚者途径」）

**现场**（用户截图 `screenshot_20261101_173924_io.legado.app.release.jpg` vs 多看
`screenshot_20261101_174207_com.duokan.readesxiaolan.jpg`）：
多看是一整块连续浅色卡片 + 淡青边框；legado 是**每行一条白线、右边框逐行断开**。

**根因是两个叠在一起，缺一不可：**

1. `BoxSeam.overlapPx` 对**半透明底色一律不给叠缝**（怕画两遍成深带）。但
   `.intro-box` 是 `rgba(255,255,255,0.8)` + `border:1px solid aqua`，缝里透出的是
   **深色页面背景图** ⇒ 一道亮线，比深带更扎眼。
   → 新增 `hasBorder` 入参：**有边框的盒子一律吃 `OVERLAP_PX`**。边框本身就是
   「这是一整块」的视觉承诺，重叠 1px（0.8→0.96）几乎看不见，缝是每行一条横向贯穿。
2. 🔴 **更要命的一条**：`TextPage.adjacentGap` 用 `0f` **同时表示两种语义**——
   「这一侧没有同背景的邻居」和「有邻居但行紧挨着（`delta == 0`）」。
   而 `BoxSeam.extendPx` 写的是 `if (gap <= 0f) return extend` ⇒ **把 seam 整个丢掉**。
   偏偏「行矩形精确相接」正是抗锯齿发丝缝最明显的场景：**最该叠缝的地方拿不到叠缝**。
   → 新增 `BoxSeam.NO_NEIGHBOR = -1f`，只有「真没邻居」才走不吃 seam 的分支；
   `adjacentGap` 全部无邻居分支改返回它，`delta <= 0f` 保留返回 `0f`。

单测：`BoxSeamTest` 新增 `translucentColor_withBorder_getsSeam`、
`tightNeighbor_stillGetsSeam`；`noNeighbor_usesPlainExtend` 改用 `NO_NEIGHBOR`。

### 50. `P4-23` — 图片宽度读 HTML 属性 + 竖排标题窄盒 + 封面按物理屏满幅

真书取证（《诡秘之主》插图版 epub 解包）：

- **龙族正文图片样式**：`OEBPS/Text/writer.xhtml` 是
  `<img width="85%">`（作者简介照片）与 `<img width="25%">`（签名）。
  CSS 里**没有**宽度声明，只读 CSS ⇒ 前者撑满版心、后者变成巨型签名。
  → `EpubParagraphBuilder.imageWidthPercent(style, element)` 加第二个入参，
  新增 `attrWidthPercent(element)`：只认 `%` 后缀，`width="600"`（SVG 坐标）忽略；
  CSS 与属性**取大**（`maxOf`），因为 HTML 属性与 CSS 同权、后者常被作者漏写。
- **竖排书名变横排**：`h1.volume-title{width:35px}` 被
  `lineWidth.coerceAtLeast(textSize * 2f)` 抬到 80px ⇒「小丑」两字横排溢出。
  🔴 `width` 是 **content-box 内容宽**，窄盒是作者的显式版式意图，行宽就该跟着盒子走。
  → 下限改成 `textSize * 0.6f`（只为避免 0/负数让断行器判据退化）。
- **封面还是不全屏**：`EpubImageKind.FULLSCREEN` 的 cover 缩放基准用了
  `contentWidth`（**版心**，已扣左右页边距）⇒ 9:19.5 屏上的 3:4 封面只铺到约 78% 宽。
  → 改用 **物理屏幕宽** `contentWidth + paddingLeft + paddingRight`，高取 `maxHeight`。

单测：`EpubImageAttrWidthTest`（新，4 条）。

### 51. `P4-23b` — `font-size` 继承相对值时**指数级放大**（`#EPUBP14` → `#EPUBP15`）

`EpubStyleComputer` 继承 `font-size` 时把 **`rawDeclarations` 的原始文本**（`1.2em`）
原样带下去，`toComputedStyle` 解析 `em` 时又乘一次父级已解析字号 ⇒ 每嵌套一层乘一次。

真机取证（诡秘制作说明页）：
- `<p class="book-author"><span style="font-size:1.2em">爱潜水的乌贼</span> 著</p>`
  排成 `1.44em`，比多看大一整圈；
- `<sup><a><img note.png></a></sup>` 脚注徽标成了 `0.75² = 0.5625em`，
  直径只剩半个字 —— 用户反馈「版权信息的注样式有点问题」。

→ 新增 `inheritFontSize()`：继承时把相对值**折成父级已解析的 px** 再写回。
继承的语义本来就是「父亲算完的那一个值」。子元素自己声明 `font-size` 时
②③④ 优先级更高会覆盖，那次相对解析对着的仍是父级已解析字号，只乘一次。

🔴 **动了结构化出参 ⇒ 缓存版本标记 `#EPUBP14` → `#EPUBP15`**（`P|` 的 `widthPct`
/`R|` 的 `sizeScale` 值会变，老缓存不重解析就看不到修复）。

### 52. `P4-24` — 画廊翻页不流畅

真机反馈「画廊翻页不是很流畅」，三个原因叠在一起：

1. **UI 线程同步解码**：`draw` 里对邻帧无差别调 `ImageProvider.getImage`，
   那是一条同步 `BitmapFactory.decodeFile`。滑到新帧时邻帧必定未缓存 ⇒
   每换一帧在主线程解一张上千像素的图（30~80ms，掉 2~5 帧）。
   → `ImageProvider` 新增 `getCached`（只在 LRU 命中时取，不解码）；
   当前帧仍走 `getImage`（必须画出来），**邻帧只走 `getCached`**。
2. **每帧重算几何**：`scale`/`RectF` 每帧算 3 遍、`Paint`/`TextPaint` 每帧新建、
   图注每帧跑一次 `breakText`。→ 结果只跟「帧 + 图片区尺寸」有关，缓存起来
   （`baseCache` / 常驻 `dotsPaint`/`captionPaint` / `subtitleCache`）。
3. **松手瞬移**：`settle` 原先直接把位移归零并跳帧 ⇒ 拖到一半松手「啪」地跳一格。
   → 先换帧、**保留反向位移**，再由 View 层补间到 0。

**可测性**：拖动决策抽成纯对象 `GallerySwipe`（`previewFrame`/`settle`/`offsetAt`/`window`），
绘制层只做接线与动画驱动（`ContentTextView.gallerySettle` 起 `ValueAnimator`）。
单测 `GallerySwipeTest`（新，21 条）钉住「松手不瞬移」——补间起点必须是
切帧后的**视觉连续位移**，不是 0。

### 53. `P4-25` — 制作说明页崩溃 `NoSuchElementException`（兜底 + 两处真根因）

用户栈（release，`r8-map-id-bff3a85f…` 与本机 `mapping.txt` 完全一致 ⇒ 栈可信）：
`rn.l0` = `TextChapterLayout`，`rn.i0`/`rn.j0` = `TextChapterLayout$setTypeText$1/$2`。
🔴 栈是 OCR 抄的，`rn.10` 实为 `rn.l0`（小写 L 被识别成 1）、`rn.J0` 实为 `rn.j0`。

做了两件事：

1. **兜底**：`setTypeStructured` 外包 try/catch —— 保留已排出的行（半页可读远好过整章
   白屏），完整栈进 `AppLog`；🔴 `CancellationException` 必须原样抛（它是用户翻页取消，
   不是错误）。
2. **两处未守卫的 `last()`**（都会抛 `NoSuchElementException`，不是 `IndexOutOfBounds`）：
   - `TextChapterLayout` 标题路径与「每个内容块之后」的
     `pendingTextPage.lines.last().isParagraphEnd = true` → 改 `lastOrNull()?.`。
     空标题 / 空段（`<hr>`、`<div>&#160;</div>` 在 `ContentProcessor` 里留下空串）
     不产生任何行，`lines` 仍为空 ⇒ 必抛。
   - `TextParagraph.chapterIndices` = `firstLine.…..lastLine.…+`，而
     `firstLine/lastLine` 就是 `textLines.first()/last()`。`TextPage.paragraphsInternal`
     会先 `add(TextParagraph(0))` 占位，极短章节（版权页）可能留下没接到行的段落。
     → `TextChapter.getParagraphNum` 跳过空段落，`getLastParagraphPosition` 用
     `lastOrNull { textLines.isNotEmpty() }`。

**仍未定位到精确行号**（R8 内联让 `I`/`J`/`H` 这些帧无法 retrace，字段与方法在
类内可重名，`rn.I0`/`rn.J0` 在 mapping 里根本不存在）。但上面两处是排版路径上
**全部**未守卫的 `first()/last()` —— 已逐条排除其余（`justifyHtmlLine` 有
`isEmpty()` 守卫、`looksLikeTitle` 有 `isEmpty()` 守卫、`upRenderHeight` 有空页守卫、
`addCharsToLineFirst` 的 `removeFirst()` 已守卫）。

### 54. `P4-26` — 容器盒子「一个盒子只画一次」（未做项清单 #37）

**动机**：P4-22/P4-22b 只是把相邻行的矩形**叠起来**（叠缝 0.5px），叠印这件事本身还在；
且行的 `left/right` 只要差一点（首行缩进、末行短、float 绕排 `LineBreaker.widthAt`），
右边框就错开成一段一段。根治办法是不按行画：**一个盒子只画一次**。

**分组判据：为什么用 `firstLine`/`lastLine`**（三种候选里只有它两个例子都能分对）：

| 判据 | 两个相邻同底色卡片 | 容器盒子横跨多段 |
|---|---|---|
| 实例同一性 `===` | ✅ 分开 | ❌ 每段一个 `EpubBoxFrame` ⇒ 拆成几块，段距空隙又露出来 |
| 背景签名（`adjacentGap` 那套） | ❌ 并成一块，中间本该有的分隔边框消失 | ✅ 合并 |
| **`firstLine` 开组 / `lastLine` 闭组** | ✅ 卡片 A 末行 `lastLine` 闭组，卡片 B 首行 `firstLine` 开新组 | ✅ 中间段两端都是 false，自然并在一组 |

**实现**：
- 新增纯对象 `BoxGroup`（`plan(): List<Plan>`），输入是 `Float`/`Boolean` 组成的
  `LineGeom` —— 绘制层在 JVM 起不来，能钉住行为的只有这种纯数据。单测 12 条。
- `TextLine.drawParagraphBox` 拆成「分派 + `drawOneBox(矩形, 端点标记)`」：
  `Role.WHOLE` 用 `boxSpan` 一次画完；`Role.NONE` 直接返回；
  `Role.PER_LINE`（非矩形盒子）走原来的逐行逻辑，**行为与 P4-26 之前完全一致**。
- 🔴 **绘制顺序是对的**：`TextLine.draw` 按行依次调用，owner 是组内第一行，
  它画的整块背景先落盘，后续行再画文字 ⇒ 文字压在背景上，与既有「先底后字」一致。
  `canvasRecorder` 是**每行独立**录制（`recordIfNeededThenDraw(canvas, w, 行高)`），
  重放仍按行顺序，不受影响。
- **顺带修掉 P4-15 的一处不一致**：阴影 owner 此前用 `===` 挑，与背景分组是两套判据
  ⇒ 可能出现「影子归 A 行、背景归 B 行」。现在统一用 `BoxGroup` 的分组结果。
- 删掉 `boxShadowSpan`（只到末行 `lineBottom`、没算延伸 ⇒ 影子比背景矮一截），
  影子与背景共用同一个矩形。
- `backgroundShader` 改为按**这次真正画的矩形高度**取样（此前写死成
  「本行高 + 本行 extend」，整块模式下是错的）。

单测：`BoxGroupTest`（新，12 条）。双变体 **599 / 0 / 0**。

### 出包校验（`3.26.110123` / versionCode 10058）

| 项 | 结果 |
|---|---|
| 产物 | `app/build/outputs/apk/app/release/legado_app_3.26.110123.apk`（20,448,386 B ≈ 19.5 MiB） |
| 签名 | `apksigner verify` 通过，`CN=legado local build`，SHA-256 `0e80dd0c8c5647bb…` —— 与上包同钥匙，可覆盖安装 |
| 版本 | `versionCode=10058`、`versionName=3.26.110123`、`minSdk 21` / `targetSdk 36` |
| 缓存标记 | dex 断言 **`#EPUBP14` = 0** / **`#EPUBP15` = 2** ✓ |
| 新符号 | `GallerySwipe -> rn.d`，`usage.txt` 保留 `INSTANCE`（**不是**整类移除）✓ |
| 单测 | 双变体 **588 / 0 / 0** |

🔴 **dex 里搜不到 `GallerySwipe` 是正常的**：dex 存的是**混淆名**，字符串常量
（`#EPUBP15`）才不受混淆影响。判据顺序：先查 `mapping.txt` 的 `-> <混淆名>`，
再查 `usage.txt` 有没有「只有类名、没有成员」的记录（那才是整类被移除）。

**下一个包的 map-id**：`df5d5a188e04636955e4f3cae0c34bb007faed679c6ab82bd8c8a7ec51a6e48b`
（反查崩溃栈时先比对它 —— 不一致说明 mapping 不是这个包的，栈不可信）。
⚠️ 上一个包是 `bff3a85f…`，**不要混用**。

### 出包校验（`3.26.110200` / versionCode 10060）—— 含 P4-26

| 项 | 结果 |
|---|---|
| 产物 | `app/build/outputs/apk/app/release/legado_app_3.26.110200.apk`（20,449,540 B ≈ 19.5 MiB） |
| 签名 | `CN=legado local build`，SHA-256 `0e80dd0c…` —— 与上包同钥匙，可覆盖安装 |
| 版本 | `versionCode=10060`、`versionName=3.26.110200` |
| 缓存标记 | `#EPUBP14` = 0 / **`#EPUBP15` = 2** ✓ |
| 新符号 | `BoxGroup -> R8$$REMOVED$$CLASS`（壳被内联消除）；`BoxGroup$Role -> rn.c`、
  `$Span -> rn.d`、`$LineGeom -> rn.a` **都在** ✓ |
| 单测 | 双变体 **599 / 0 / 0** |

🔴 **`BoxGroup` 壳被 R8 标成 `REMOVED$$CLASS` 是正常的**，不是「没编进去」：
它是一个 `object`，静态方法全被内联到唯一的调用处（`TextPage.prepareBoxGroups`）。
要盯的是**类型**在不在 —— `TextLine.boxRole` 的字段类型就是 `BoxGroup.Role`，
它被移除的话运行时会 `NoClassDefFoundError`；这里 `Role/Span/LineGeom` 都保留了。
判据顺序同上一节：先查 `-> <混淆名>`，再看是不是 `REMOVED$$CLASS`，
最后**必须确认被引用的嵌套类型没被一起移除**。

**下一个包的 map-id**：`82907a33fa11d8983c2b235cdf03409b0c1ab65e46e39be4caaf5759ffeb9c1b`
（前两个包是 `bff3a85f…` 与 `df5d5a18…`，别混用）。

### 55. `P4-26b` — 段级字号缩放传导到绘制层 + HTML 属性 px 图宽 + 逐段排版兜底

真机第二轮反馈（3 本样书 × 多看对照 18 张）拆出三个确定性根因 + 一个待真机定位项。

**55-1 叠字（龙族 CIP 版权页/内容简介、道诡异仙制作说明 —— 黑体段叠字、衬线段正常）**

根因：**段级 `sizeScale` 从未传导到绘制层**。`setTypeStyledText` 断行时
`paint.textSize = contentPaint.textSize * scale`（CSS `font-size:70%` → 0.7）量宽排列坐标，
但 `TextColumn.draw` 快路径画的是共享 `contentPaint`（1.0 字号）—— 列坐标按 0.7 排、
字形按 1.0 画，正好叠字 30%。重叠段的共性是「@font-face 自定义字体 + 非默认字号」
（`cp` 70%、`zzsm2` 75%、`deg1/2` 0.9em）；100% 字号段（`pretxt`）不触发 —— 与截图逐段吻合。
`drawStyled` 的 `style.sizeScale` 是**相对段落**的倍数，同样没乘段级缩放。

修法：`TextLine.lineTextScale`（= `para.sizeScale`，断行时挂上）；
- `fastDrawTextLine`：临时 paint `textSize *= lineTextScale`（必须**先于** letterSpacing 补偿与
  CSS 字距折算 —— 它们都按 `paint.textSize` 成比例）；
- `TextColumn.draw`：共享 paint 改 `textSize` 后 finally 恢复（与 typeface 同一规矩）；
- `TextColumn.drawStyled`：`paint.textSize = base.textSize * lineTextScale * style.sizeScale`。
行高/基线**不需要**动：`textHeight`/`fontMetrics` 在断行时已经按段级缩放算过。

**55-2 插图过大（龙族序幕 logo 顶满整屏）**

根因：`<img src="logo.png" width="120"/>`（logo 自然尺寸 **1500×1500**）—— HTML 无单位
`width` 属性是 **CSS px 展示宽**（presentational hint），P4-22 的「只认 `%`」判据把它当
「作者没指定」→ 走自然尺寸 → 缩到版心宽 → 满屏方块图顶走章节标题。多看按 120px 显示小 logo。

修法：`EpubParagraph.attrWidthPx`（builder 侧只认普通 `<img>` 的无单位数字；SVG `<image>` 的
viewBox 坐标不下字段 —— `kindOverride != null` 即跳过）→ `M|` 行尾部追加字段（老缓存
`getOrNull` 容忍）→ **`HEADER` 升 `#EPUBP16`** → 排版层 `width` 决策插一档
`para.attrWidthPx.dpToPx()`（EPUB CSS px 是设备无关像素，按 dp 折算才与多看观感一致；
`coerceAtMost(contentWidth)` 防溢出），优先级压在百分比之下。
`EpubImageAttrWidthTest` +3（含落盘往返），`EpubStructuredContentTest.headerIsVersioned` 改 `#EPUBP16`。

**55-3 排版中断吞噬整章（诡秘之主制作说明「截断」，#53 的升级）**

诡秘制作说明页（`illustration.xhtml`：`div.box` 容器 + h1 + p + `<hr>` + p×2）真机只显示
标题+边框，后面全没。解析复现单测 `EpubIllustrationPageTest`（5 条，真实 HTML/CSS 同款）
**全绿** —— 解析层不丢段、容器盒子覆盖完整、`sizeScale` 正确、50% margin 比例正确。
⇒ 异常发生在**排版层**，但精确栈只有真机 AppLog 能给（#38 仍开放）。

升级 #53 的整章兜底为**逐段兜底**：单段 try/catch，AppLog 记段级上下文
（`#下标 type class src text前24字`），失败段跳过、后续继续；连续失败 5 次判定排版状态
已坏才升级整章中断。🔴 跳过段必须维持字符守恒：文本段补 `\n`、HR 段补 `HR_PLACE_CHAR`，
不补的话后面所有行 `chapterPosition` 集体前移。

**待真机定位**：#80 精确异常栈（下一包装上后看 AppLog 的段级上下文）。
（原列的「#78 封面不全屏」已由 P4-31 收口 —— `getBody` 的封面兜底把真实 `<svg>` 顶掉了，
删掉兜底后 `imageKind` 才是 `FULLSCREEN`，见本文件 #60。）

单测：双变体 **607 / 0 / 0**（+8：`EpubIllustrationPageTest` 5、`EpubImageAttrWidthTest` +3）。

### 56. `P0-P2 Web 端正文图与段评` — 选项串出参归一化 + `/getTap` + 前端重写渲染

现场：番茄书源正文里的段评角标在 App 正常，Web 端**整条 `<img>` 变成一段 base64 明文**
（用户贴出来的 `data:image/svg+xml;base64,PHN2Zy…PC9zdmc+` 就是它），行内插图也被压成 1 字高。

**根因是三层，逐层拆掉：**

1. **前端把标签替换成了 URL**（`ChapterContent.vue` 老 `replaceImage`）：
   ```js
   const z = k.match(/data:image[^;]+;base64,[^,]{39,}/)
   if (z) return z[0]        // ← k 是 src，A 才是整条 <img>；这里返回裸 URI
   ```
   `replace` 回调返回什么就替换什么 ⇒ 标签没了，`innerHTML` 把 base64 当文字铺出来。
2. **`src` 里带 `,{'click':…,'style':…}`**：`data:` URI 的 URL 解析在第一个逗号就停，
   而 `fqTap(…,"para","7600123")` 用的是**裸双引号**，不是合法属性值 —— 只删尾巴会变成「图裂」。
3. **样式把行内图钉死**：`p img{height:1em}` ⇒ 正文夹在字里的图全部 1 字高。

**改法（P0/P1 服务端）**

- 新增 `help/book/ContentImgOptions.kt`：`normalize()` 在 **API 出参**处把
  `src="url,{click,style,width}"` 拆成**干净 `src` + `data-img-click/style/width`**
  （属性值走 `&quot;` 转义，浏览器 `getAttribute` 会还原）。
  🔴 **只搬出参，不动缓存** —— 缓存里必须留原样，否则 App 的段评点击就没了
  （App 侧靠 `AppPattern.imgPattern` + `paramPattern` 自己拆，见 `TextChapterLayout:626-640`）。
  正则与 `AppPattern.imgPattern` 同构（多容忍 `src =` 空白），另补单引号 `src` 一条。
- 新增 `help/book/WebTapJs.kt`：`JsExtensions` 的 `java` 绑定壳，把
  `startBrowser(url,title,html)` 三个参数**截下来**（App 上是弹内置浏览器，Web 端没有 Activity）。
  混淆有 `-keep class * extends io.legado.app.help.JsExtensions{*;}` 兜着，成员名不会被 R8 改。

**改法（P2 服务端）**

- `BookController.getTap` + `/getTap` 路由：`tap` 参数是书源生成的一条调用表达式
  （`fqTap(java,cache,source,book,chapter,"para",…)`），用
  `bookSource.evalJS(tap) { this["java"] = shim }` 在**书源作用域**里跑
  （jsLib 里的函数由 `BaseSource.getShareScope` 提供，`book`/`chapter` 由这里补绑）。
  返回 `{url,title,html,toast}` JSON。
  🔴 白名单：只收单条 `func(args)`（不许 `;`/`</`/换行/点号），且函数名必须在书源 jsLib 里
  有 `function 名(` 定义 —— Web 页面是任意浏览器，不能给它「执行任意语句」的入口。
  `jsLib` 是远端 JSON 时无从静态校验，放行（只可能是官方远程库）。
- 段评 HTML 是**完整文档**（自带 `<style>` + 暗色适配 + 展开/图片放大脚本），
  所以前端用 `iframe[srcdoc][sandbox=allow-scripts]` 渲染（opaque origin：脚本能跑，
  碰不到父页面和 `/deleteBook` 这类接口）。里面头像/评论图是番茄 CDN 绝对地址，
  直连 403 ⇒ `ContentImgOptions.proxyImages()` 出参前改写成 `/image?path=&url=&width=`。
  ⚠️ 已知降级：`.more`「加载更多」要在浏览器里跨域请求 fq 接口，CORS 挡死，
  弹层底部写明了「需在 App 内操作」；展开/收起、回复折叠、图片放大都是本地逻辑，正常。

**改法（前端 `modules/web/src`）**

- `ChapterContent.vue`：渲染改成一次遍历的 `blocks` computed（原来
  `getImageSrc`/`replaceImage` 各跑一遍正则），按 `data-img-style` 分三档：
  `FULL` → `img.full`（整块满宽）、有 `click` → `img.chip`（1.05em 行内角标）、其余
  `img.inline`（`max-width:100%;height:auto`，废掉 `height:1em`）。
  点击走 `[data-tap]` 事件委托 → `API.getTap` → 弹层；`stopPropagation` 避免顺带翻转工具栏。
- 图片一律走 `/image` 代理（`data:`/`blob:` 除外）：行内用 `fontSize*2`、整块用 `readWidth`，
  与 App 的 `lineImgWidth` 对齐。原来只有「相对路径或带 `,{`」才代理，`http(s)` 直连番茄图床
  被防盗链挡成裂图。
- 🔴 单独成段的图要先 `trim()` 再判断：`ContentProcessor` 给每段补的是**全角空格**（U+3000），
  JS 正则的 `\s` 不认它，`String.trim()` 认 —— 老代码的 `.full` 分支对书源书其实是死代码。

单测：双变体 **619 / 0 / 0**（+12：`ContentImgOptionsTest` 覆盖内嵌引号拆分、单引号 `src`、
URL 里 `?b={c}` 不误拆、未知键丢弃、两图同段、`/image` 代理改写、data URI 不动）。

### 57. `P4-27 封面 meet` — 全屏图从 cover 改回「不裁剪、完整显示」

用户口径（2026-11-02）：「不裁剪，宽度优先或高度优先，保证封面完整展示」。
书里 `cover.xhtml` 的 SVG 本来写的就是 `preserveAspectRatio="xMidYMid meet"` ——
P4-22 为「铺满」改成 cover，代价是把封面左右的金框裁掉，且与书意背离。

- `TextChapterLayout.setTypeStructuredImage`：`coverScale = max(w比,h比)` → `fitScale = min(...)`；
  基准仍是**物理屏幕**（`screenW = 版心 + 左右页边距`、`screenH = maxHeight`），
  不是版心 —— 这一条 P4-22 的结论保留。
- `lineTop`：FULLSCREEN 不再无条件钉 `-contentTopInset`，改成
  `-contentTopInset + (maxHeight - height)/2`，即屏幕盒内**竖直居中**（meet 之后高度会小于屏幕）。
  上出血（`bleedTop`）语义不变，仍是顶到屏幕物理顶端。
- 横向居中沿用原 `start = slotLeft + (slotWidth - width)/2`（`paddingLeft==paddingRight` 时
  正好落在屏幕中线）。

单测：release 变体 **619 / 0 / 0**（绘制层改动无单测覆盖，#39 的老问题）。

### 58. `P4-28/29` 真机截图取证三修

- **🔴 CSS 绝对 `px` 必须按 `base/16` 缩放**：书里写的是 96dpi 基准的 px，而排版基准字号
  `baseTextSizePx` 通常 18~24px。不缩放 ⇒ 2px 边框画成 2px、`font-size:12px` 直接压死正文。
  系数唯一来源 `EpubCss.cssPxScale`，样式表 / `::first-line` / `::first-letter` 三处同源。
  落盘版本 `#EPUBP16` → `#EPUBP17`。
- **🔴 `applyContainerBox` 规则 3 必须看 `claimed`**：否则元素自己的盒子（已画过）又被当成
  父容器的 padding 来源，段距变成 2×padding。
- **表格行 `align` 由 `margin-left/right == auto` 决定**，居中量在排版层现算（不能只靠样式层）。
- `<hr>` 四条边都要看（不是只读 `border-top`）。

### 59. `P4-30` 合并章只取第一个背景 ⇒ 简介页土黄底色丢失

症状：诡秘「制作说明」章里 `introduction.xhtml` 的 `bgcolor="#CC9966"` 土黄不出，整章纯白。

根因链（四步，每步单独看都对）：
1. spine = `illustration(2) → introduction(3) → volume1(4)`，但目录「制作说明」只指向
   `illustration.xhtml`；`introduction.xhtml` 不归属任何目录项 ⇒ 被**合并**进该章。
2. 两个文件各有一个 `<body>`：`illustration` 是 `body.box-bg{background:#fff}`，
   `introduction` 是 `<body bgcolor="#CC9966">`。
3. `EpubFile.getChapter` 写死「章节级背景取**第一个** resource」（长章被切多文件时的正确做法）。
4. 白底占位，土黄被整个丢弃。`bgcolor` 解析（P4-8 就有）与落盘一直正常，只是被第 3 步覆盖。

改法：
- `StructuredChapter.backgrounds`（起点段落下标 + 该文件自己的背景）。每处理完一个文件比对：
  背景**变了** ⇒ 记区间并给该文件首段打 `page-break-before`（否则土黄从**半页**开始）；
  背景**没变**（长章续排）⇒ 不分页，免得凭空多页空白。
- 绘制按**页首行段号**选区间，页内不切换；**一个区间都没命中时返回 null 而不是兜底**，
  否则首个文件没背景时会把第二个文件的土黄涂到第一页。
- 删重复标题那步顺带区间起点前移一位。
- 落盘新增 `PG2|` 行，`#EPUBP17` → `#EPUBP18`。

### 60. `P4-31 / P4-31b / P4-31c` 封面不全屏 → 感叹号 → 正文图感叹号（三段连环）

**P4-31（封面兜底顶替真实 SVG）**：`EpubFile.getBody` 里老兜底
`if (res.href.contains("titlepage.xhtml") || res.href.contains("cover")) return Jsoup.parseBodyFragment("<img src=\"cover.jpeg\"/>")`
把整个封面正文换成一张**无尺寸声明**的 `<img>`，真实 `<svg preserveAspectRatio>` 从没进过解析，
`imageKind` 只能是 `PLAIN` ⇒ 「封面还是不全屏」。删掉兜底后 `<svg>` 才真的被解析成 `FULLSCREEN`。
`#EPUBP18` → `#EPUBP19`。

**P4-31b（一修就变感叹号）**：`<svg>` 里 `<image xlink:href="../Images/cover.jpg">` 被解析出来了，
但 `imageSrc` 存的是**相对路径**，加载时 `getByHref("../Images/cover.jpg")` 对 zip 条目
（`OEBPS/Images/cover.jpg`）精确匹配不到 ⇒ 感叹号。于是给 `addImage` / `floatOfImage` /
`addInlineImage` / `EpubGalleryParser.frameOf` 四处**无条件**加 `EpubPath.resolve`，`#EPUBP19` → `#EPUBP20`。
（当时误判 `EpubGalleryParser` 里「src 已被 getBody 绝对化过」那句注释是错的，实际那句是对的。）

**P4-31c（正文图全变感叹号 = 上一轮改错）**：`getBody` 是压平/结构化**共用**的，末尾对所有
`<img src>` 做了 `URI(res.href).resolve(src)`。所以结构化路径 `attr("src")` **本来就是**
`OEBPS/Images/x.jpg`；再 `EpubPath.resolve(baseHref, ...)` ⇒ `OEBPS/Text/OEBPS/Images/x.jpg`
**双前缀** ⇒ 全部匹配不到。只有封面例外——`svgImageHref` 读原始 `xlink:href`（仍是相对的），
恰好需要那次解析，所以出现「封面好了、正文全坏」。

修法：`EpubPath.resolveIfRelative`（幂等：仅当路径含 `.`/`..` 段才解析，已是绝对路径原样返回），
四处调用同步替换；`#EPUBP20` → `#EPUBP21`。

🔴 **教训**：诊断单测直接调 `EpubParagraphBuilder.build()` 会**绕过 `getBody`**，
于是「解析侧产出已是绝对路径」这个事实在单测里根本复现不出来 —— 探针必须走真实入口。
另：`EpubPath.resolve` 对已是绝对的 href **不是幂等**的（会拼双前缀），因为 `epub` 内的
`<img src>` 按规范只写相对路径；谁要在别处再用它，先确认输入形态。

单测：618 → **629 × 2** 全绿（新增 `resolveIfRelative` 幂等两条 + 已绝对化 src 不得二次拼前缀一条，
以及 `bgcolor` 属性生效 / CSS 优先于属性 / 区间落盘往返 / 按段号选中 / 首个文件无背景不借用 等）。

### 61. `P4-32` 出血图顶部被页眉遮挡 / 被切掉一块

真机反馈：「出血图不正常了，顶部明显图片显示有问题，有一部分被页眉直接遮挡了，或者是被切割了，
顶部有一部分不显示。」

**根因有两条，各自独立：**

1. **整页录制区从 `y = 0` 起算**（`TextPage.render`）。上出血图（`duokan-bleed:…top…`）与全屏图的
   `lineTop` 是 `-ChapterProvider.contentTopInset`（正文坐标里是负值，画进状态栏/页眉那一带，
   见 `TextChapterLayout` 2472/2500 行）。`canvasRecorder.recordIfNeeded(w, renderHeight + 10dp)`
   只录 `[0, renderHeight]` ⇒ **负的那一截落在录制区外**，真机上出血图顶部被削掉，
   缺口高度正好是「状态栏 + 页眉」。只在 `AppConfig.optimizeRender`（默认 false，但真机常开）时出现。
2. **页眉是叠在渲染层之上的 View**（P4-4 的层级设计）。出血图铺到屏幕顶端后，
   `ll_header` 的页眉文字 / `vw_top_divider` 分割线正好压在图的上沿 —— 看上去就是「被页眉切了一刀」。
   出血本来就是「越过页边距铺到物理边缘」的语义，这一带不该再叠阅读器信息。

改法：
- `TextPage.renderTop`（px）= `ceil(-min(lineTop))`，在 `upRenderHeight()` 里算（空页置 0）。
  正常页恒为 0，行为与改造前**逐字节一致**。
- `render()`：录制高度改成 `renderTop + renderHeight + 10dp`，录制画布先 `withTranslation(0f, -renderTop)`
  —— 负坐标落进 `[0, renderTop)`。
- `draw()`：贴图位移由 `relativeOffset` 改成 `relativeOffset - renderTop`（录制图顶对应正文 `y = -renderTop`，
  不改就整页凭空下沉一截）。
- `TextPage.renderBottomOverflow`（= `renderHeight - (paddingTop + height)`，正常页 ≤ 0）+
  `PageView.applyBleedOverlay()`：本页上出血时把 `llHeader` / `vwTopDivider` 的 `alpha` 置 0，
  下出血时置 `llFooter` / `vwBottomDivider`。

🔴 **必须用 `alpha` 不能用 `isGone`**：`llHeader.height` 是排版输入
（`contentTopOffset` → `contentTopInset` → 逻辑高度 → 分页），改可见性会触发**整章重排**，
翻到出血页页码就会跳。`alpha` 只影响绘制，几何一个像素都不动。
另：`vwTopDivider` 自己还有 `gone(llHeader.isGone || !showHeaderLine)` 的独立判据，
置 `alpha = 1f` 不会把本该隐藏的分割线显示出来（gone 的 View 根本不绘制）。

单测：**635 × 2** 全绿（几何判据在 `TextLine`/`TextPage` 上，属 Android 依赖类，
现无 Robolectric，未新增用例；本次只跑回归验证无破坏）。

### 62. `P4-33` 页面背景夜间没反色 + 图集容器 margin-top 丢失 + 两条过期文档

**（a）页面背景色夜间不反色**（用户 2026-11-08 报，自查代码确认）

`ContentTextView.drawPageBackground` 里 `canvas.drawColor(bg.color)` 直接把**书里写的白天原色**
涂上去，没过 `EpubNightTint` —— 而盒子底色 / 边框 / 文字 / 阴影全都过了
（`TextLine` 757/770/786/915、`TextColumn` 171）。落盘注释（`TextChapterLayout` 1696）写得很清楚：
「只存白天原色，夜间反色在绘制层做」，这条是唯一的漏点。

后果：《诡秘之主》简介页 `bgcolor="#CC9966"` 土黄底夜间仍是土黄，而压在它上面的正文已被反成
浅色 ⇒ 对比度塌掉。改法一行：
`canvas.drawColor(EpubNightTint.apply(it, AppConfig.isNightTheme))`。
`apply` 白天原样返回，对非夜间零影响。

**（b）图集容器 `margin:8em 0 .5em` 无处安放**（未做项 #4）

`.duokan-image-gallery{gallery-pic; margin:8em 0 .5em}` 的边距写在**容器**上，而图集整块在
`walk` 里被提前收成一个段落（`EpubParaType.GALLERY`，不递归子节点）⇒ 容器自己的样式从未参与
段距计算。图集又强制新页开始，`imageTop` 只有固定的 `0.2 行`，真机上就是「图贴住页眉」
（视觉上像与上一页末行贴死）。

改法三条：
1. `EpubParagraphBuilder` 给图集段写 `spaceBeforeEm = style.margin.topPx / baseTextSizePx`
   —— 折成 **em** 而不是 px：解析期的 px 按当时字号算，读者改字号后要等比缩放。
   图集段不走 `flush()` 的 `maxSpaceEm` 夹持，所以 8em 不会被压成 1em。
2. `TextChapterLayout.setTypeGallery/Page` 收 `spaceBeforeEm`，加进 `imageTop`。
3. 🔴 **必须有上界**：先把「图的下沿」（`pageBottom - captionBand - dotsBand`）定死，
   顶距最多吃掉「剩余 - 3 行」。否则 8em 在窄屏上是版心高度的 1/4，会把图压成一条；
   而原来的 `coerceAtLeast(imageTop + 3 行)` 更糟 —— 图会溢出页面、盖住图注与圆点。
   滚动模式（一帧一页）只给**第一帧**加，否则帧与帧之间凭空多出一大块空白。

`spaceBeforeEm` 早在落盘格式里（`P|` 第 6 格），但老缓存图集段该值全是 0 ⇒ 升版
`#EPUBP21` → `#EPUBP22` 才会重算。

**（c）清掉两条过期文档**

- `未做项清单.md` **#40「画廊：全屏看图 / 双击放大」**：`ContentTextView.galleryTap` 早就在
  `isOnImage` 分支里 `PhotoDialog(frame.src, isBook = true)`（P4-11 就已接线，#35 有记录），
  描述停在 P4-24 之前的状态。
- `未做项清单.md` **#38b「封面不全屏（待真机信息）」**：停在 P4-22 的「FULLSCREEN 用物理屏宽」
  时期；真因是 P4-31 的 `getBody` 封面兜底（见本文件 #60），已收口。
  顺带把本文件 #56 里「待真机定位 #78 封面不全屏」那句改成已解决，免得下次又被当成待办。

### 63. `P4-34` 出血图仍被裁：P4-32 的录制平移符号写反了

真机复验：「原来的 legado-E 的出血图有问题，实测顶部会被裁剪掉一部分」。复核后确认
**P4-32 的第一版不但没修好，还把剔除量翻了一倍**。

`contentY` 是正文坐标，`S` 是录制画布平移，`P` 是贴图平移，`r = renderTop`：

| | 约束 | 解 |
|---|---|---|
| 录制侧 | 正文 `y = -r`（出血图顶）要落进图片 `0` | `S = +r` |
| 贴图侧 | 正文 `y = 0` 要落在页面 `relativeOffset` | `P = relativeOffset - r` |

两式等价于 `S + P = relativeOffset`（整体不漂）。P4-32 写成 `S = -r`：

```
页面坐标 = contentY + S + P = contentY + (-r) + (relativeOffset - r) = contentY + relativeOffset - 2r
```

⇒ 出血图顶从 `-r` 变成 `-2r`（**剔除两倍页眉高**），整页还被上推 `2r`（正文贴着页眉）。
这就是「改完看着更不对」的原因。

改法（`PageRenderShift.kt`，新增纯函数对象，两端的量只有一个来源）：

- `recordDy(r) = +r`、`drawDy(r, off) = off - r`、`pictureHeight(r, h, pad) = r + h + pad`、
  `contentToPage(y, r, off) = y + off`（恒等式，用来在测试里锁住 `S + P`）
- `TextPage.render()` / `draw()` 全部改成调它，不再手写符号
- 新增 `PageRenderShiftTest`（6 条）：出血顶必须映射到图片 `0`；`recordDy` 必须为正
  （专拦「手滑改符号」）；`contentToPage` 与 `r` 无关；`r = 0` 退化回老行为；
  图高装得下出血带 + 正文；普通页图高不变（不白占内存）

其余链路已复核无第二处裁剪：`ContentTextView.onDraw` 裁的是整页渲染视图（P4-4 起铺满），
`ImageColumn` 按 `[0, lineHeight]` 满高画，`TextLine` 的录制高度就是行高。

### 64. `P4-35` 书源精排下「点图跑脚本」整类失效（段评气泡点不动）

真机反馈：「更新完，阅读界面的图片没办法点击了，之前的段评啥的」，配的是一张段评气泡：

```html
<img src="data:image/svg+xml;base64,PHN2Zy…,{'click':'fqTap(java,cache,source,book,
     chapter,"para","7471635971717480984","25","26")','style':'text'}">
```

**根因：`src` 里挂的选项串，结构化路径从来没人读。**

`src="url,{options}"` 是**压平路径**的历史约定：`AppPattern.imgPattern` 用**宽容正则**
把它整段抓下来（`[^"]*(?:"[^>]+\})?` 允许属性值里出现 `"`），再用 `paramPattern` 按 `,{`
切开，`click` 直接进 `ImageColumn.click`。

精排打开后（`useStructuredEpub` 默认 true + `LayoutMode.PRECISE` + 书源有 `.rh`），
书源正文改走 `SourceStructuredLoader` → `EpubParagraphBuilder` —— 那套是 EPUB 语义，
只认纯 `src` + `<a href>`，`imageClicks` 只有脚注一条来源。于是：

1. `click` 丢失 ⇒ 气泡**看得见、点不动**（图能显示是因为 `AnalyzeUrl` 也用同一规则
   把 `,{…}` 切掉了，地址本身没坏）；
2. 更隐蔽的第二层：按 HTML 规范 `src="…"para"…"` 在第一个 `"` 就结束，**jsoup 会把
   后半截当成别的属性** ⇒ 结构化拿到的地址已经被砍成
   `…,{'click':'fqTap(java,cache,source,book,chapter,`。压平路径不受影响正是因为它扫原文。

**改法（两步，都必须有）**

- `SourceStructuredLoader.buildFromHtml`：解析**之前**先跑 `ContentImgOptions.normalize(raw)`
  —— 这是现成的字符串级搬家（Web 端已用很久），把选项串变成 `data-img-click` /
  `data-img-width` / `data-img-style`，属性值里的 `"` 走 `&quot;`。jsoup 于是拿到合规 HTML，
  地址不再被砍。
- `EpubParagraphBuilder`：新增 `imgClickOf(element)` 读 `data-img-click`，
  行内图与独立图两条路都接进 `imageClicks`（**脚本优先于脚注**：脚本是这本书的交互，
  脚注是出版惯例，同时存在时脚本更具体）；`attrWidthPxOf` 也认 `data-img-width`。
- 属性名常量提到 `EpubParagraph`，`ContentImgOptions` 引用同一份 —— 两处各写一个字面量
  迟早有一处忘改，表现就是「Web 端测好的点击，App 里没有」。

落盘 `#EPUBP22` → `#EPUBP23`：老缓存里书源正文的 `imageClicks` 全是空，不升版则
「气泡点不动」永不重算自愈。

单测 `SourceStructuredImgClickTest`（5 条）：
- 行内图 `click` 选项 → `imageClicks`，且 `src` 只剩地址；
- **`data:` URI 的真机形态**（base64 自带一个逗号）必须只在 `,{` 处切，不能被砍断；
- 独立图带 `click`+`width` → `IMAGE` 段、`attrWidthPx=120`、`imageClicks` 有值；
- 无选项的普通图不许凭空造出点击；
- 坏 JSON **保守不动**该 `img`（现状「能显示、不能点」优于「地址被砍半截、图没了」）。

🔴 这条也解释了一个更早的疑点：书源精排下「图片样式 / 宽度」选项同样不生效 ——
`style:"FULL"`（整屏图）在结构化里只会按原图尺寸居中。本次只补 `click`/`width`，
`style` 的语义（行内 vs 独立成段）**结构化层由 DOM 位置决定，不按选项走**，保持现状。

### §64b 为什么「之前能点、更新后点不动」——P4-31c 默认值翻转是触发点

用户实测质疑成立一半：「之前版本和其他分支可以点击」。复盘因果链：

1. **之前能点**：`useStructuredEpub` 默认 false（P4-31c 之前），书源书全走**压平路径**
   —— `AppPattern.imgPattern` 宽容正则扫原文，`click` 选项串完整进 `ImageColumn.click`。
2. **`22651a3`（P4-31c，11-07）把默认值翻成 true**（灰度结束，见该 commit 对
   `ReadBookConfig` 的注释改写）。没显式写过这个开关的书源书从此默认进结构化
   （PRECISE 早已默认 + 有 `.rh` 的章节）。
3. **结构化路径自 P3-0b 起就没有 click 支持**：`imageClicks` 唯一来源是脚注
   （P4-6 的 `clickOf`）。气泡不是「被修坏了」，而是**换到了一条从未支持点击的路径**。
4. 「其他分支可以点」：原版 legado / Archive 都没有书源结构化，永远压平，自然能点。

所以修复方向不是回滚默认值（那会让精排体验整体退场），而是 P4-35 给结构化补上
click/width —— 单测用书源真实 js 产物（`fqSvgSrc`/`fqChipSrc` 的 base64+引号形态）验证。
装上含 `#EPUBP23` 的包后，结构化缓存桶自动 miss 重算，无需手动清缓存。

### 65. `P4-36` P4-35 装了还是点不动：坏在采集层，`.rh` 在落盘前就已经不可逆

用户装 `10073` 实测「点击段评还是不行」，并给了整章原文。把那段 HTML 过一遍采集层，
真相立刻出来：

```
进（规则输出）  <img src="data:image/svg+xml;base64,PHN2…,{'click':'fqTap(java,cache,
                source,book,chapter,"para","7443794004249936408","1","72")','style':'text'}">
出（.rh 落盘）  <img src="data:image/svg+xml;base64,PHN2…,{'click':'fqTap(java,cache,
                source,book,chapter," para,7443794004249936408,1,72),style:text}">
```

`"para"` 的引号被吞、`","` 退化成 `,`、`,'style':'text'` 退化成 `,style:text}`。

**根因：`RawContentStore.normalize` 先 `Jsoup.parse` 再回写。**
HTML 规范里属性值在第一个 `"` 处结束，`jsoup` 把 `para","7443…` 当成后续属性，
序列化后就是上面那行。到这一步 JSON **永久不合法**，P4-35 在读侧再怎么
`ContentImgOptions.normalize` 也拆不出来 —— 它看到的是一个没有收尾引号的 `<img>`，
连正则都匹配不上。P4-35 的修法本身没错，只是**生效位置晚了一层**。

**修法（两处，缺一不行）**

1. `RawContentStore.normalize`：`Jsoup.parse` **之前**先跑 `ContentImgOptions.normalize`
   —— 选项串在字符串阶段就搬成 `data-img-click` / `data-img-width`，jsoup 拿到的是
   合规 HTML，地址不再被砍。这条管**以后**的章节。
2. `ContentImgOptions.repairMangledFqTap`：抢救**已经坏了**的 `.rh`。用户书架上 200 多章
   缓存不会重新下载，只修采集层等于没用。损坏只丢了引号、插入了空格，参数顺序与内容
   都还在 ⇒ 按 `fqTap(java, cache, source, book, chapter, …)` 的参数表重建：
   前 5 个裸参原样，第 6 个起全部补引号。只命中「含 `,{'click':` 且没有
   `data-img-click`」的 `<img>`，正常 `.rh` 不碰（幂等）。
   `fqTap` 是 App 自有契约（`WebTapJs` / `BookController`），书源侧实测也只产出这一种
   点击函数（`para` / `menu` / 卡片三种参数形态）。

落盘 `#EPUBP23` → `#EPUBP24`：老缓存里 `imageClicks` 还是空，不升版则「点不动」不自愈。

单测 `SourceStructuredClickSalvageTest`（5 条）：
- 采集层：选项串搬成属性、`fqTap` 参数里的 `"` 以 `&quot;` 保住、src 只剩干净 data URI；
- 读侧：**真机落盘的那串损坏文本**仍能产出正确的 `imageClicks`；
- `menu` 短参数形态（6 参）重建正确；
- 已搬家 / 无选项的正常 `<img>` 一律不动（幂等）。

🔴 教训：读侧宽松解析只能救「没被破坏过的输入」。**只要链路上游还有一次
"解析→序列化"，就必须在那个入口之前把非规范写法搬家**，否则下游看到的是已经
不可逆的残骸 —— 表现就是「补丁明明写了、单测也过了，真机还是不行」。

### 出包校验（`3.26.111316` / versionCode 10076）—— 含 P4-36

- commit：`514780f`
- 单测：debug / release **653 / 0 / 0**（套件各 55；较 10073 的 648 多 5 条
  `SourceStructuredClickSalvageTest`）
- 包：`legado_app_3.26.111316.apk`，19.5 MiB（20459328 B），`versionCode 10076`（> 已装 10073）
- 签名：V3，证书 SHA-256 `0e80dd0c…80270`（同历史证书，可覆盖安装）
- dex：`EPUBP24`=2（`EPUBP23` 已被替换，计数 0 属正常）
- 🔴 `versionCode = 10000 + git rev-list --count`：**必须先提交再出包**。
  未提交就编会沿用旧计数，与已装包同号 ⇒ 真机覆盖安装直接失败。

### 出包校验（`3.26.111223` / versionCode 10072）—— 含 P4-34

- 单测：debug / release **643 / 0 / 0**（套件各 53；较 10071 的 637 多 6 条 `PageRenderShiftTest`）
- 包：`legado_app_3.26.111223.apk`，19.5 MiB（20458824 B），`versionCode 10072`
- 签名：V3，SHA-256 `0e80dd0c…80270`（同历史证书，可覆盖安装）
- dex：`#EPUBP22`=**2**、`#EPUBP21`=0、`#EPUBP20`=0
- 🔴 `PageRenderShift` **在 mapping.txt 里查不到是正常的**：R8 把整个 object 内联进了
  `TextPage.render/draw`，类被删（`usage.txt` 里能看到
  `PageRenderShift` + `contentToPage` 被移除的痕迹，反过来证明它确实参与了本次编译）。
  核实「补丁进了包」只能靠 `usage.txt`/`mapping.txt` 的输入痕迹或字符串常量，不能靠符号名。

### 出包校验（`3.26.110719` / versionCode 10068）—— 含 P4-30 / P4-31 / P4-31b / P4-31c

- commit：`e91efc4`（P4-30）、`22651a3`（P4-31 + 31b + 31c）
- 单测：debug / release **635 / 0 / 0**（套件各 52）
- 包：`legado_app_3.26.110719.apk`，19.5 MiB，`versionCode 10068`（> 已装 10067）
- 签名：V3，证书 SHA-256 `0e80dd0c…80270`（与历史包同证书）
- dex：`#EPUBP21`=1、`#EPUBP20`=0（`resolveIfRelative` / `EpubPath` 被 R8 改名，计数 0 属正常）

### 出包校验（`3.26.110816` / versionCode 10071）—— 含 P4-32 / P4-33

- commit：`1170983`（P4-32）、`59e4a09`（P4-33）
- 单测：debug / release **637 / 0 / 0**（套件各 52；较 10068 的 635 多 2 条：图集容器 margin）
- 包：`legado_app_3.26.110816.apk`，19.5 MiB（20458831 B），`versionCode 10071`（> 已装 10068）
- 签名：V3，证书 SHA-256 `0e80dd0c8c5647bbf37055672707432e078e7d19278992c7ee2d863c3ad80270`
  （与历史包同证书，可直接覆盖安装）
- dex：`#EPUBP22`=**2**、`#EPUBP21`=**0**（落盘版本头已换，老缓存强制重算）
  - 🔴 `renderTop` / `renderBottomOverflow` / `applyBleedOverlay` / `EpubNightTint` /
    `gallerySpaceBeforeEm` 计数**全为 0 是正常的**：`minifyEnabled true`，R8 把字段名、
    私有方法名、object 名全部改写了。只有 **字符串常量**（版本头）能用来做 dex 断言。
    以后别再拿符号名当证据，会误判成「补丁没进去」。

### 66. `P4-37` 段评装了 10076 还是点不动：解析层证据已排除，转「命中/派发」取证

**现象**：用户装 `3.26.111316` / versionCode 10076 后实测仍点不动，随包给出 `logs.zip`
（`logcat.txt` + 9 份 `appLog`）。

**日志取证（这是本轮最关键的一步）**：

- `appLog` 头里 `versionName=3.26.111316 / versionCode=10076` ⇒ 新包确实装上了，不是装错包；
- 整段阅读会话（22:47:52 开 `ReadBookActivity`，22:48:17 销毁）里
  **`执行图片链接click键值出错` 一条都没有**（该串来自 `ReadBookActivity.clickImg`
  的 `onError`，只要脚本跑起来且抛错就必留痕）；
- 也没有任何结构化相关报错（`结构化排版失败` / `加载结构化章节失败` 均为 0），
  只有一批无关的 `TocEmptyException`（其它书更新目录失败）。

⇒ **推论**：click 根本没被派发。两种可能，二选一，日志分不出来：
① 手指没命中 `ImageColumn`（几何/装配问题）；② 命中了但 `column.click` 是空
（数据问题，走到 `click.isNullOrBlank()` 那条静默分支）。

**解析层复核（用真机原文，不是构造样本）**：把用户贴的那章原文（含完整 base64、
真实 `fqTap(...)` 参数）端到端过了一遍，四段全部保住 click：

| 环节 | 结果 |
|---|---|
| `RawContentStore.normalize`（新包采集） | 选项串在 `Jsoup.parse` **之前**搬成 `data-img-*`，`data-img-click` 完整 |
| 老包采坏的 `.rh`（`chapter," para,…`） | `repairMangledFqTap` 抢救出 `fqTap(…,"para","7443…","1","72")` |
| `buildFromHtml` → 段落 | `imageSrcs=1 imageClicks=1`，内容与原文逐字一致 |
| `encodeChapter` → `decode` | `C|` 行往返后仍为同一串 |

另外补了**块形态**覆盖（`SourceStructuredShapeClickTest` 6 条）：无包裹纯文本 / `div` 包裹 /
`p` 包裹 / `br` 分隔 / img 独占一行 / img 紧跟段末 —— 六种形态全都保 click。
换句话说：**「书源正文长什么样」这一层已经排除**，解析和落盘都不是断点。

**因此本轮不做「再猜一个修法」**，改为装探针取证（`[FQCLICK]` 前缀，日志里可 grep）：

| 位置 | 日志 | 能回答什么 |
|---|---|---|
| `StructuredContentLoader` 门禁 | `无 .rh 降级压平 <章名>` | 这章到底有没有走精排 |
| `StructuredContentLoader` 缓存命中 | `缓存命中 <章名> 带图段=N 带click=N` | 命中旧缓存？缓存里有没有 click |
| `StructuredContentLoader` 现算 | `结构化 <章名> 段=N 带图段=N 带click=N 首个=…` | 解析出来的数据带不带动作 |
| `TextChapterLayout` 分支 | `精排路径 <章名> 段=N` / `压平路径 <章名>` | 两套引擎哪套在跑 |
| `addCharToLine` | `装列 click=…` | click 有没有真的挂到图片列上 |
| `ContentTextView` 命中 | `命中图片列 click=… way=… debounce=… src=…` / `命中占位符文本列（未装配成图片列）` | 命中没命中、命中时带不带动作 |

判读表（用户下次给日志时按这个走）：

- 只有 `压平路径` ⇒ 精排没生效（`.rh` 缺失或 `useStructuredEpub`/`LayoutMode` 没满足），
  问题在压平链，与结构化无关；
- `结构化 … 带click=0` ⇒ `.rh` 里确实没有可用的 click 残骸，要继续查采集时机；
- `结构化 … 带click=N` 但无 `装列` ⇒ 装配层丢（`srcList`/`clickList` 对齐）；
- 有 `装列 click=…`，点击后无 `命中图片列` ⇒ 几何/命中问题（`ImageColumn.start/end`）；
- 有 `命中图片列 click=…` 但没弹面板 ⇒ 派发之后的 JS（`fqTap` 作用域 / `evalJS`）。

**单测**：`SourceStructuredShapeClickTest` 6 条（新增）→ 双变体见下。

### 出包校验（`3.26.111323` / versionCode 10078，P4-37 取证包）

- commit：`aaad035`
- 单测：debug / release **659 / 0 / 0**（套件各 56；较 10076 的 653 多 6 条：块形态覆盖）
- 包：`legado_app_3.26.111323.apk`，20460661 B，`versionCode 10078`（> 已装 10076）
- 签名：V3，证书 SHA-256 `0e80dd0c8c5647bbf37055672707432e078e7d19278992c7ee2d863c3ad80270`（同历史）
- dex：`#EPUBP24`=2；探针字符串 `FQCLICK` / `装列` 在 **classes3.dex**（多 dex 包，
  只查 classes.dex 会误判成「没进去」）

### 67. `P4-38` 探针在真机日志里一条都没有：探针本身没进 logcat（不是没触发）

用户第三次反馈「还是点不动」，并给了一份 `logcat.txt`。里面**一条 `[FQCLICK]` 都没有**。
先别当成「代码没执行」——查了日志管道才发现是探针自己不可见：

1. `AppLog.put` → `LogUtils.d` → `java.util.logging` **只写文件**
   （`externalCacheDir/logs/appLog-*.txt`），**完全不进 logcat**；
2. 文件写入还受 `AppConfig.recordLog` 开关控制，关掉时 `FileHandler.level = OFF`；
3. `proguard-rules.pro` 里有
   ```
   -assumenosideeffects class android.util.Log { ... public static int e(...); }
   ```
   而 release 变体 `minifyEnabled true` ⇒ **`Log.e/d/i/w/v` 全被 R8 删掉**。

于是「加 `Log.e` 打 logcat」这条路在正式包里根本不存在。前两个取证包（10076/10078）
之所以看起来「毫无痕迹」，一半原因在这里。

**改法**：新增 `help/book/FqProbe.kt` 作为探针唯一出口 ——
`AppLog.put(...)`（文件，开关打开时）+ `Log.println(Log.ERROR, "FQCLICK", msg)`。
`println` **不在** `assumenosideeffects` 的方法列表里，所以能活到正式包、能进 logcat。

同时补了三条以前没有的探针（共 12 处，判读表见下）：

- `ContentTextView.click()` 入口：`click x= y= visible=Rect` ⇒ 证明触摸到达且未被 `visibleRect` 挡掉；
- `click()` 的 `touch` 回调首行：`落点 <列类型> x= y=` ⇒ 命中什么列一目了然（没有这行 = 落空）；
- `setTypeStructuredImage`：`图段 y=[t,b] x=[s,e] h= click=…` ⇒ 命中矩形与图尺寸；
- `ReadBookActivity.clickImg` 入口 / 中止原因 / `evalJS` 返回 ⇒ 派发与执行分层。

**真机反馈的关键新证据**（用户原话：点章节末尾最后一个段评会弹「进度同步」弹窗，
点三个点不弹）：`ReadView.click(action)` 的 `12 -> ReadBook.syncProgress(...)`
是**九宫格点击动作**。能弹出它 ⇒ `ContentTextView.click()` 对这些点返回了 `false`，
点击**穿透到上层九宫格**。所以问题不在 click 数据，而在**图片列没接住触摸**。

**书源侧两种气泡的写法差异**（本轮查清，之前一直混为一谈）：

| 元素 | 生成 | style | DOM 位置 |
|---|---|---|---|
| 段评气泡 `fqChipSrc` | 插在段落文字中间 | `'text'` | 行内图 → `addCharToLine` |
| 章末「三个点」`fqToolDividerSrc` | `content += "\n<img src=…>"` | `'FULL'` | 正文末尾**裸 img**（无 `p`/`div`） |
| 章节分隔线 `fqDividerSrc` | `@@FQDIV@@` 替换 | `'FULL'` | 无 click |

解析层实测（`buildFromHtml`）：末尾裸 img 落成 `type=IMAGE, imageSrc=…,
imageClicks=[fqTap(...,"menu")]`；纯文本 + `\n` + 裸 img 会并进同一段成为行内图。
两种形态 `click` 都保住了 ⇒ 数据层无缺口，继续按「命中/派发」方向查。

**判读表（这次一定能看到）**：logcat 里 `adb logcat -s FQCLICK` 或搜 `FQCLICK`：

- 完全没有 `click x=` ⇒ 触摸没到 `ContentTextView.click`（手势被上层吃掉）；
- 有 `click x=` 但没有 `落点` ⇒ 手指落在行外（行间隙/页边距），命中测试失败；
- `落点 TextColumn` ⇒ 该位置排的是占位符字符列（图没装配成 `ImageColumn`）；
- `落点 ImageColumn click=null` ⇒ 装配丢了动作；
- `落点 ImageColumn click=fqTap…` 但无 `clickImg 进入` ⇒ 派发层被 `clickImgWay` 挡掉；
- `图段 y=[..] x=[..]` 的 x 宽度为 0 或 y 与视觉位置不符 ⇒ 几何错位。

### 出包校验（`3.26.111323` / versionCode 10080，P4-38 取证包）

- commit：`f35ae49`（补丁）
- 单测：debug / release **659 / 0 / 0**（套件各 56，与 10078 同数量——本轮只动探针，无新用例）
- 包：`legado_app_3.26.111323.apk`（versionName 与 10078 相同，**靠 versionCode 区分**），
  `versionCode 10080`
- 🔴 **R8 存活验证（本轮的核心校验）**：`dexdump -d classes3.dex` 里
  `invoke-static {v2, v0, v6}, Landroid/util/Log;.println:(ILjava/lang/String;Ljava/lang/String;)I`
  确实存在（位于 `clickImg` 的「bookSource 为空」分支），且同方法里 `const-string "FQCLICK"`
  与 `"[FQCLICK] "` 并存 ⇒ `FqProbe.log` 被内联但 `println` **没被 assumenosideeffects 删掉**。
  这也是以后验探针是否真的进了正式包的标准做法（不要只 grep 字符串：字符串在、
  调用被删的情况完全可能，必须看 `invoke-*` 指令）。

### 68. `P4-39` 10080 真机日志判读：这本书**根本没走精排**，气泡是行内图、点击没落到任何列

用户第四份日志（含 `logs/appLog-*.txt`，探针终于可见）。判读结论按重要性排序：

1. **章节全部走「压平路径」**：`[FQCLICK] 压平路径 第150/151/152章` × 多轮，
   且 `StructuredContentLoader` 的三条探针（缓存命中 / 现算 / 无 .rh 降级）**一条都没有**
   ⇒ 这台机器上 `useStructuredEpub` 是关的，P4-35 / P4-36 改的结构化点击链路
   **对这本书完全没被调用过**。之前两轮的推断（「P4-31c 默认值翻转把书切到结构化」）
   与真机不符 —— 该用户设置里精排是关的。
2. 行内气泡**装列成功**：60 条 `装列 click=fqTap(…,"para","<paraId>","<idx>","<count>")`，
   分布在 3 章、每章 5~14 个段落 ⇒ `srcList`/`clickList` 对齐正常，click 没丢。
3. 章末三个点（`style=FULL` 的独立图段）**点击成功**：
   `落点 ImageColumn` → `命中图片列 click=…"menu"` → `clickImg 进入` → `evalJS 返回（未抛错）`。
   注意：`menu` 从不经过 `装列` 探针（它走 `setTypeImage` 独立图段），这是两条不同的装配路。
4. **点气泡 8 次全部只有 `click x=`、没有「落点」**：x∈[838,872]、y∈[1157,1190]，
   同高度 x∈[61,88] 的点击全部命中 `TextColumn` ⇒ 触摸到了 `click()`、`visibleRect` 放行、
   同一 y 带内有行，但**那个 x 上没有列**（或该 y 不在任何行带内）。
   `touch()` 在这两条分支上原本都是静默 `return/不回调` ⇒ `click()` 返回 false ⇒
   **穿透到九宫格**（用户看到的「弹进度同步」= `ReadView.click` 的 `12 -> ReadView.syncBookProgress`）。

本轮不猜修法，把两条静默分支改成**带几何诊断**（原来一点痕迹都不留）：

| 新日志 | 含义 |
|---|---|
| `落点 行命中但无列 pos= line= y=[..] 行x=[a,b] 列数= 覆盖x=0 最近列=… 图列=[..]` | 行压住了手指，但 x 落在**列的空档**（行尾空白 / 列区间没覆盖到绘制的图） |
| `落点 无行命中 x= y= pageOffset= 行数= 页高= 行带=[..] 最近行y=[..] 本页图列行=L… y=[..] [start,end]*` | 手指不在任何行带里；同时列出**本页所有图列的真实 y/x 区间**，可直接和肉眼位置对照 |
| `落点 超出可见区` | `visibleRect` 挡掉（页边距/翻页动画中） |

判读要点：把 `本页图列行=L… y=[1157,1225] [823,895]*` 这类区间与用户点击坐标对照，
就能区分「图列在别处（排版与绘制错位）」还是「图列就在那、只是列区间没盖住 x（宽度/占位符口径问题）」。

> 🔴 记一条方法论：**先证明走的是哪条渲染路**，再谈哪条路上的 click 丢没丢。
> 前三个取证包都在结构化链路上找问题，而真机是压平路径 —— 探针第一条 `压平路径/精排路径`
> 就是为了不再犯这个错。

### 出包校验（`3.26.111400` / versionCode 10082，P4-39 诊断包）

- commit：`b7cb2be`（补丁）
- 单测：debug / release **659 / 0 / 0**（套件各 56；本轮只加探针，无新用例）
- 包：`legado_app_3.26.111400.apk`，`versionCode 10082`（> 已装 10080，可覆盖）
- dex 断言：`classes3.dex` 里三条新诊断字符串各 1 次
  （`行命中但无列` / `无行命中` / `图列行数`），其余 dex 为 0 ⇒ 探针确实进了正式包
- 签名：`CN=legado local build`，SHA-256 `0e80dd0c…`, 与历史包一致

### 69. `P4-40` 气泡点不动的**真正形态**：手指落在行带外（不是没装列），改成「放大命中区」+ 章末菜单主线程弹层

10082 的几何诊断（`appLog-26-11-14_15-18-38`，第 152 章）终于把坐标摆出来了：

```
click x=818 y=879  落点 无行命中 行数=14 页高=1823 行带=[12..1785]
      最近行y=[888,975] x=[60,672] 图列行数=1 |L6 y=[745,831] [803,875]*
```

连点 6 次（15:18:49~57）：x = 818 / 836 / 843 / 853 / 858 / 865，y = 879~908。
**x 每次都落在图列区间 [803,875] 里，y 每次都在行带下沿 831 之外 48~77px。**

结论（推翻前几轮的三个假设）：

1. click 数据一直都在（`装列` 每次都打出来了），**派发也没问题** —— 问题是**没命中**；
2. 气泡是行内小图：`fqChipSrc` 的 SVG 是 44×44，按「一个文字宽」缩放成 72×72，
   居中画在 86px 高的行里 ⇒ 视觉上一颗 24dp 的气泡，命中区只有它所在的那一行；
3. `TextLine.isTouch` 只认 `lineTop..lineBottom`，**落在行间的空隙 = 连行都没命中**，
   `touch()` 不回调 ⇒ `click()` 返回 false ⇒ 穿透九宫格 ⇒ 用户看到「弹进度同步」。
   （用户原话「点最后一个段评会弹进度同步、真点三个点又不弹」正是这一支。）

拇指接触面的重心天生偏低（x 准、y 系统性偏 50~80px），这不是用户没点准 —— 是命中区太小。

#### 改动一：气泡/图标命中区放大（`ContentTextView` + 新增纯函数 `ImageTapSlop`）

- `touch()` 改为返回 `Boolean`（是否真的碰到一列），`click()` 据此判断「这一下是空的」；
- 空的时候走 `findNearbyClickableImage(x, y)`：只在**当前页**、只在**带 click 的 ImageColumn**
  里挑「离手指最近」的一颗，容差写在 `provider/ImageTapSlop.kt`（纯函数，可单测）：
  - **向下 = 一整行高**（`max(行高, 48dp − 行高)`）：真机取证 48~77px 全落在这一档里，
    且气泡下面通常是段间距/空白，抢不到别的东西；
  - **向上 = 0.4 行**：上一行的正文就在那儿，再放宽就会把「点上一行文字」变成「点这个气泡」；
  - 水平沿用 `ImageColumn.isTouch` 口径（右 +20dp、左 +8dp）；
  - 最小目标 48dp 是**总高**口径（`48dp − 行高`），不是「再多给 48dp」——
    否则 86px 高的行会向下多吃 144px，把下一行的正文一起吞掉。
- 命中优先级不变：文字/链接/章末菜单卡走原来的精确命中，兜底只在「一个列都没碰到」时介入；
- `is ImageColumn` 那一大段派发逻辑提成 `handleImageColumnClick()`，精确命中与兜底共用
  （脚注优先、`clickImgWay` 1/2/3/4 四档语义逐条保持原样）。

#### 改动二：章末三个点「JS 跑了但什么都不弹」——`showBrowser` 必须在主线程

10082 日志里 `menu` 这条链是**通的**：
`落点 ImageColumn` → `clickImg 进入 click=…"menu"` → `evalJS 返回（未抛错）`，然后什么都没有。

根因在调用线程：`clickImg` 的 evalJS 跑在 `Coroutine.async(lifecycleScope, IO)` 上，
而 `SourceLoginJsExtensions.showBrowser` 直接 `showDialogFragment` → `FragmentTransaction.commit()`
在主线程以外会抛 `IllegalStateException("Must be called from main thread of fragment host")`；
书源那边写的是 `try { j.showBrowser(...); ok = true } catch (eSB) {}` —— **异常被吞掉**，
`ok` 还是 false，接着 fallback 去 `startBrowser`（另一条路，用户也没看到，见下）。

改成：`Looper.myLooper() == mainLooper` 才直接 show，否则 `runOnUiThread`；
两条静默 `?: return`（activity 已回收 / source 为空）与显示失败都补探针
（`showBrowser 请求 / 已提交显示 / 显示失败`），下次真机一眼能看出停在哪一步。

> 记一条：**书源里的 `catch {}` 会把 App 侧的线程违规吞成「点了没反应」。**
> 凡是书源能调到的入口（`showBrowser`/`startBrowser`/`copyText`/`toast`…），
> 线程/生命周期前置条件都要在 App 侧自己摆平，不能指望脚本作者写对。

#### 未做（等真机确认后再决定）

- 若兜底仍点不中（用户可能瞄的是气泡**下方那一行**的什么东西），下一轮把
  `findNearbyClickableImage` 的候选行也打出来（目前只打命中那一颗），一眼就能看出偏差方向。

### 出包校验（`3.26.111415` / versionCode 10084，P4-40）

- commit：`3f2e080`（补丁）
- 单测：debug / release **667 / 0 / 0**（新增 `ImageTapSlopTest` 8 条，含真机那 6 个坐标的回归）
- 包：`legado_app_3.26.111415.apk`（19.5 MB，release/R8），`versionCode 10084`（> 已装 10082，可覆盖）
- dex 断言：`classes3.dex` 里 `兜底命中图列` / `showBrowser 请求` / `showBrowser 已提交显示` /
  `showBrowser 显示失败` / `showBrowser 中止` 各命中，其余 dex 为 0；
  `Log;.println` 引用 24 处 ⇒ `FqProbe` 出口没被 R8 删
- 签名：`CN=legado local build`，SHA-256 `0e80dd0c…`，与历史包一致
- 已知取舍：气泡的兜底热区有 100×86px 大小，落在「中/右」九宫格分界附近（气泡常在段末、x≈865 一带）。
  翻页用的点按若正好落在这块热区里，会优先打开段评 —— 这是本轮刻意用「宁可点到段评」换
  「点气泡有反应」的结果。若真机反馈「翻页会弹段评」，下一步把 DOWN_FACTOR 降到 0.6 并改为
  「仅在行间隙（无任何行命中）时启用」（当前 6 次取证里有 3 次落在下一行的行带内，所以本轮没这么收紧）。

### 70. `P4-41` 气泡还是点不动：P4-40 的兜底被「提前返回」短路了

10084 真机日志（第 152 章）给出决定性坐标：

```
click x=393 y=1699 → 落点 TextColumn   ← 气泡图列在 L12 y=[1558,1645] x=[357,429]
```

连续几次，用户的手指都落在气泡**下一行的正文**上（拇指重心偏低 50~80px），
`touch()` 命中的是 `TextColumn`（`handled=false`）。而 P4-40 写的是：

```kotlin
if (touchedColumn) return handled   // ← 碰到任意一列（含纯文字）就 return
```

`touchedColumn` 只看「有没有碰到列」，不看「碰到的列带不带动作」。于是只要手指碰到
气泡下一行的正文，`touchedColumn=true` ⇒ 直接 return ⇒ 下面的
`findNearbyClickableImage` 兜底**永远轮不到** ⇒ `click()` 返回 false ⇒ 穿透九宫格。

- 🔴 修法：把提前返回的条件从「碰到列」改成「确实点中了动作」——
  `if (handled) return true`。纯文字命中（handled=false）与「没碰到任何列」一视同仁，
  继续走 `findNearbyClickableImage` 找最近的可点图列。
- 🔴 判据（方法论）：兜底/容错的触发条件要看**语义**（「点中了动作吗」），
  不能看**几何**（「碰到了列吗」）。「碰到了列」≠「这个列接得住这次点击」。
- `touch()` 的返回值不再被消费，`click()` 内联调用。
- 单测无新增纯函数（只改控制流），双变体 667/0/0 不变。

### 出包校验（`3.26.111416` / versionCode 10086，P4-41）

- commit：`f4e3acb`
- 单测：debug / release **667 / 0 / 0**（只改控制流，无新纯函数）
- 包：`legado_app_3.26.111416.apk`（20.4 MB，release/R8），`versionCode 10086`（> 已装 10084，可覆盖）
- dex 断言：`classes3.dex` 里 `兜底命中图列` / `命中占位符文本列` / `showBrowser 已提交显示`
  各命中 1 次，其余 dex 为 0；`Log;.println` 引用 24 处 ⇒ `FqProbe` 出口没被 R8 删
- 签名：`CN=legado local build`，SHA-256 `0e80dd0c…`，与历史包一致
- 验证口径：装好后点段评气泡（可点歪到下一行正文），日志应出现
  `落点 TextColumn` 紧接 `兜底命中图列`（旧版只有前者、无后者）；三个点菜单仍应弹「番茄工具」面板。




### §71. `P4-42` — 圆角卡片外侧多出一小截「直角边线」

**触发**：用户报《道诡异仙》「制作说明」卡片 ——「有点边框内部是圆角了，但是外边还有一个直角的边框线」。

**真书取证**（本地样书 `Text/banquan.xhtml` + `Styles/main.css`）：

```css
div.zzsm { margin:-1em 1em 0em 1em; padding:1em; border:1px solid rgba(0,0,0,.8);
           border-radius:28px; background-color:rgba(247,250,249,.8) }
```

解析层没问题：8 段全部被容器盒认领（`containerFirst` = 第 0 段、`containerLast` = 第 7 段），
`radius=35px`（28 × cssPxScale 1.25）、`border=1.25px`、`padding=20px`。

**根因在 `TextLine.drawOneBox` 的边框绘制**：四条边按**整宽/整高**画直线
（上边线 `left → right`、竖线 `top → bottom`），之后才补 90° 圆弧。弧在角落里向内拐，
直线却一路画到角尖 —— 两个端头在弧的**外侧**相交，四个角各留下一个 L 形直角。
半径 35px 时这段直角有 35px 长，肉眼一眼就能看见。

**修法**：

- 直线端点在圆角处收住：上/下边线 `x` 缩到圆心（`left + rTL` / `right - rTR`），
  左右竖线 `y` 同理；相邻边宽度为 0 时**不让位**（没有那条边就没有弧，让了会留缺口）。
- 圆弧按**半线宽内缩**（半径 `r - w/2`），让弧的中线与直线中线在端点重合 ——
  否则圆角处还有半个线宽的错台。
- 无圆角时端点退回「半线宽内缩」的老位置，`radius=0` 的直角卡片与改动前逐像素一致。
- 几何抽成纯函数 `provider/BoxBorderGeometry.kt`（`Segment` + `Corner`），
  绘制层只负责把 `Paint` 摆好然后 `drawLine`/`drawArc`。

**判据（`BoxBorderGeometryTest`，12 条）**：直线端点必须落在对应圆角圆心上；
弧的端点与直线中线的端点数值相等；`radius=0` 时是整宽直线；单边边框不出弧；
中间行（跨行卡片）没有上下边也不会为不存在的角让位。

**取舍**：`radius` 大于盒子半边长时（极小盒子 + 大圆角）CSS 会按比例缩小，这里**没做** ——
两类端点已用 `max(...)` 兜住不会反向，视觉上是个更方的角，不会缺边。

### 出包校验（`3.26.111417` / versionCode 10088，P4-42）

- commit：`7585541`
- 单测：debug **679 / 0 / 0**、release **679 / 0 / 0**（新增 `BoxBorderGeometryTest` 12 条）
- 包：`legado_app_3.26.111417.apk`（20.5 MB，release/R8），`versionCode 10088`（> 已装 10086，可覆盖）
- 签名：`CN=legado local build`，SHA-256 `0e80dd0c…`，与历史包一致
- dex 断言：R8 混淆后类名不保留（`BoxBorderGeometry` 在 dex 里查不到是**预期**，
  旧版按字符串查探针的那套不适用），几何正确性由 12 条单测兜住
- 真机验证：道诡异仙「制作说明」卡片四个角只剩弧线，外侧不再有直角短边；
  `radius=0` 的直角卡片（绝大多数正文盒子）应与上一版逐像素一致

### §72. `P4-43` — 制作说明卡片「下面少一截」+「填充刘海」把背景一起缩小

**触发**（同一轮用户反馈的两件事）：

1. 《道诡异仙》制作说明页「下面少一部分」；
2. 「填充刘海区域」打开后「背景和出血图跟着一起缩」。

#### ① 卡片下边与下内边距没人画

真书 `Text/banquan.xhtml` 的卡片是 `div.zzsm > h2 + p + p…`，其中两段 `<p class="fg">`
自带 `border-top:1px solid`（分隔线）。这类段**自己就是可见盒子**
（`EpubBox.isVisible` 只认背景色/背景图/边框），所以 `applyContainerBox` 的规则 2
会跳过它们、不让它们认领容器 —— 这是对的（P4-9）。

错的是首末标记的写法：

```kotlin
containerFirst = i == start
containerLast  = i == end - 1
```

它把「首/末」钉在**区间端点**上。端点一旦被规则 2 跳过，就**没有任何一段**
带 `containerFirst` / `containerLast` ⇒ 容器盒的上边（或下边）、上下圆角、
上下内边距整块消失。视觉上就是「卡片少了一截 / 下面的字掉到白底上」，
用户看到的就是「制作说明显示不全」。

修法：先收集**真正被认领**的下标，首末标记与规则 3 的段距都落到
`claimedIdx.first()` / `claimedIdx.last()`。认领为空仍整块放弃（P4-29 不变）。

> 🔴 判据：**「盒子从哪开始/到哪结束」要看「谁真的画这个盒子」，不能看「区间端点」**。
> 端点可以因为「自己有更具体的盒子」被让出去，而让出去的那一段不负责画容器。

#### ② 填充刘海把页面背景一起缩小

旧实现给 `vwRoot` 设 padding（左右 = 挖孔宽度）。渲染视图跟着变窄 ⇒ 页面底色、
出血图、全屏背景**一起缩小**，左右两条露出阅读器主题底色。

语义上刘海只约束**正文**：不该被挖孔压住的是字，不是背景。改法是把左右 inset
折进版心（`ChapterProvider.contentLeftInset/RightInset` → `paddingLeft/Right`），
渲染视图仍是整屏：

- `ChapterProvider.setCutoutInsets(l, r)` 返回是否变化；
- `upViewSize` 的重排判据加上 `insetChanged` —— 宽高一个字没动、只有版心变了，
  只比 `width/height` 会漏（这就是「开关拨了没反应」）；
- `ContentTextView.applyLayoutInsets(force = true)` 让开关立即穿透 top/bottom 去重；
- 装完监听补 `ViewCompat.requestApplyInsets(vwRoot)`，不等下一次系统分发；
- 垂直方向**保持** `vwRoot` padding：顶部挖孔在沉浸模式下会压住第一行正文，
  而 `headerHeight = contentTopOffset + vwRoot.paddingTop`，动它会让触摸坐标整体错位（P4-4 踩过）。
- 出血图的额外宽度本来就按 `paddingLeft/Right` 算，折进来之后自动画进挖孔那一条 —— 正是出血该有的样子。

#### ③ 开启「优化渲染」时，整块卡片被裁成一行高

`TextLine.draw` 用 `recordIfNeededThenDraw(canvas, view.width, height)` 把每一行录进
`Picture`/`RenderNode`，而 `beginRecording(w, h)` 出来的画布被**裁到 `(0,0,w,h)`**。

但 `BoxGroup.Role.WHOLE`（P4-26「一个盒子只画一次」）让 owner 行一次画完**整个卡片**，
`boxSpan.bottom` 是「组末行底 − owner 行顶」—— 一张跨 10 段的卡片有几百像素。
于是超过一行高的部分被 Skia 直接剔除：卡片只剩最上面一条背景，下边框、下圆角、
下半截背景全部消失 ⇒ **「制作说明下面少一部分」**。

这条只在「优化渲染」开启时出现（默认关，关着就不进录制器）。

修法：绘制范围越出本行的行（`boxSpan.top < -1 || boxSpan.bottom > height + 1`）
直接画到主画布。不放大录制位图 —— 那会让每张卡片吃掉一页大小的内存，
而这些行每帧重绘的代价远小于此（卡片数量远少于正文行）。

> 🔴 判据：**「按行缓存」只对「一行之内画完的东西」成立**。
> 一旦某层决定「跨多行一次画完」，就必须同时退出按行缓存，否则缓存边界会变成裁剪边界。

#### ④ 取证探针（release 也生效）

`checkChapterConservation` 被 `BuildConfig.DEBUG` 短路，正式包一个字节都不打，所以另加两条
走 `FqProbe`（`Log.println` 存活 + 写 AppLog）：

- `结构化对账 段=N 失败=K 页=P 容器段=C 首=X 末=Y 可用高=H 版心宽=W`
  —— `首>0 而 末=0` 就是卡片只开口不封口（①的症状）；`页=1` 还少内容 = 绘制/裁剪问题；
- `排版对账 页=P 字=W 可用高=H 版心宽=W 末页高=…` —— 两条路径共用，分辨「是不是本来就两页」。

### §73. `P4-44` — 排版尺寸与视图尺寸脱钩：整章按旧高度分页（制作说明「下面不显示」的真凶）

P4-43 判「卡片不闭合/按行裁剪」，真机重测仍然少一截。用户截图给出了新线索：
同一页上正文只排到屏幕**约四成**，卡片正好在「参考：鬼鬼……」之后被拦腰截断，
卡片没有下边框 ⇒ 盒子没闭合 ⇒ **这一页是「排满了」才换页的，不是画漏了**。
而这一章（`banquan.xhtml`）解析出来只有 8 段，怎么都排不满一屏 ⇒ **排版用的高度
远小于视图高度**。两条独立的断链都指向同一个方向：

#### ① `applyLayoutInsets` 的去重判据漏掉「视图尺寸」

```kotlin
if (top == lastTopInset && bottom == lastBottomInset) return   // 旧
```

只比页眉页脚 offset。「视图变高/变矮、但页眉页脚高度没变」这一整类变化
（刘海填充开关改 `vwRoot` padding、窗口从分屏/浮窗还原、折叠屏展开、
沉浸模式切换）全部被挡在门外 —— `ChapterProvider.upViewSize` 一次都不调，
`viewHeight` 停在上一次，整章按旧高度分页。

修法：判据里加 `width/height`。`upViewSize` 内部本来就有自己的去重
（`width/logicHeight/insetChanged`），这里多放行几次不会造成重排风暴
（页眉 padding 变高 10px 时，`height` 少 10、`top` 多 10，`logicHeight` 不变 ⇒
`upViewSize` 依旧不通知）。

#### ② `TextChapterLayout` 把尺寸量**快照**在构造时

```kotlin
private val visibleHeight = ChapterProvider.visibleHeight   // 旧：构造时抓一次
```

`TextChapterLayout` 在「视图还是小尺寸」的那一刻被创建，整章就按那个小高度分页，
后面尺寸变了也不回头。真机表现：页脚写着 `2/x`，屏幕上只排到三分之一，
剩下的段落在**这一页之外**，看起来就是「下面不显示」。

修法：`paddingTop/Bottom/Left/Right`、`visibleWidth/Height`、`viewWidth` 一律改成
`get()` 取用时读。尺寸变化本身会触发 `notifyViewSizeChange` → `UP_CONFIG` →
`ReadBook` 重载本章（旧 job 被取消），所以「中途读到新值」只存在于被取消的那次
排版里，不会产出前后不一致的正式分页。`doublePage`/字体度量等**非尺寸**量
保持快照（同一章内不该前后变化）。

> 🔴 判据：**「布局结果依赖的每个输入」都要么每帧重读，要么有变化通知。**
> 快照 + 无通知 = 静默用过时数据，而且症状长得像绘制 bug（少一块、错位），
> 会把人往渲染层带偏 —— P4-43 就是被带偏的那一次。

#### ③ 顺带：卡片被页边界切开时，D-10 块原子性会「假阳性」提前换页

`setTypeText` 的块原子性（`total > remaining` 就把整段挪到下一页）在 ① 的旧高度下
必然触发（剩余空间按旧高度算，已经"不够"了），于是 `版权声明` 那段整段跳页 ——
这正是截图里「参考」之后戛然而止的位置。① 修好之后它按真实高度重算，
卡片自然整块留在本页；**原子性逻辑本身不改**。

#### ④ `P4-44`：「填充刘海」垂直方向也改成正文内缩

P4-43 只把左右折进版心，垂直仍给 `vwRoot` 设 padding ⇒ 渲染视图整体下移，
顶上留一条主题底色，**背景/出血图看起来被挤下来了**（本次截图即此）。
四条边统一走内缩：

- 左右：`ChapterProvider.setCutoutInsets` → `paddingLeft/Right`（不变）；
- 上下：折进**页眉/页脚自己的 padding**（`PageView.applyCutoutPadding`），
  `contentTopOffset` 自动含上挖孔 ⇒ 正文从挖孔下方起、触摸换算口径一个字不用改，
  而渲染视图仍是整屏 ⇒ 背景/出血图/全屏图铺到物理边缘；
- `vwRoot` padding 恒为 0；
- 基准值取 `ReadBookConfig.headerPadding*/footerPadding*` 而不是「当前 padding」——
  insets 会反复分发，累加式写法每分发一次胀一倍；`upStyle()` 里配置变了也走
  同一个函数补回来（`force = true`）。

#### ⑤ 取证探针（release 也生效）

`结构化对账` 增补 `视图高`（= `viewHeight + contentTopInset + contentBottomInset`）、
`视图宽`、`顶让`、`边距`；小章节（页数 ≤ 3）逐页追加

- `页i/N 行=K 高=H 首=… 末=…` —— `行` 很少而 `高` 远小于 `可用高` ⇒ 这一页被提前截断；
  行数正常而真机只显示一半 ⇒ 才是绘制/裁剪问题。

**判读顺序**（下次真机仍不对时）：
1. `视图高` 是否 ≈ 屏幕高？明显小 ⇒ 尺寸链还有断点（看 `边距`/`顶让` 有没有吃大头）；
2. `可用高` 与 `视图高` 之差是否 ≈ 页眉+页脚+边距？差太多 ⇒ `contentTopInset/BottomInset` 算错；
3. `页i` 行数与高度分布 ⇒ 是「页面真满」还是「画漏」。

### §74. `P4-45` — `runs.maxOf` 对空集合抛异常：卡片里的**多行**段落整段静默消失

用户第二次报「制作说明还是显示不全」，截图关键信息换了两次判据都解释不了：
卡片**上圆角在、下圆角不在**（一条直角硬线），断口下面除插图**一个字都没有**，
而这一页只排到屏幕 36%。P4-43 判「盒子不闭合 / 按行裁剪」、P4-44 判「排版尺寸跟丢」，
两次都修了真 bug，但这个页面依然如故 —— 说明真凶在别处。

#### ① 观察：断口正好落在「参考：…」之后

`banquan.xhtml` 解析出 8 段（h2 标题 + 书名 + 4 行署名 + 版权声明 + 注），
`div.zzsm` 容器盒 `first=true`（第 1 段）/`last=true`（第 8 段）全对，
竖直量也全部正常（`spaceBeforeEm` 最大 1.0、`lineHeightEm` 1.3、容器 padding 1em）。
**8 段总共约 15 行 em，一页 30+ 行怎么都放得下** ⇒ 不可能是「排满了才换页」，
也不可能是「页面太矮」。屏幕上少的是第 7、8 段，而且卡片没收口。

#### ② 真凶：块原子性分支里的 `runs.maxOf`

```kotlin
if ((box != null && box.isVisible || keepTogether) &&
    lineCount > 1 && pendingTextPage.lines.isNotEmpty()
) {
    val paraScale = runs.maxOf { it.sizeScale }.coerceAtLeast(1f)   // 💥 空集合
```

- `runs` 是**行内样式**列表（`<b>`/`<u>`/`color`/行内 `font-size` 才产生），
  绝大多数段落是 `emptyList()`；
- Kotlin 的 `Iterable.maxOf` 对空集合**直接抛 `NoSuchElementException`**；
- 这段代码在 `setTypeStyledText` 里，异常被 P4-26b 加的**逐段 try/catch 吞掉** ⇒
  段落跳过、不报错、只补一个 `\n`。

三条触发条件同时成立才炸，所以平时完全看不出来：
1. 盒子可见（`div.zzsm` 有底色+边框）；
2. 本段**不止一行**（`#2`–`#5` 都是一行，侥幸躲过；`#6` 29 字、`#7` 57 字两行以上，全中）；
3. 本页已经排了别的内容（空页上不成立 —— 所以「卡片第一段」永远没事）。

⇒ 卡片正好在**第一个多行纯文本段落**处断掉。这也解释了 P4-26b 当年
《诡秘之主》「只显示标题+边框卡片，后面全没了」的真因 —— 当时只是把异常
藏起来了，根因一直在。

`cells.maxOf`（表格行）同一个写法、同一个坑，一并改。

#### ③ 改动

1. `runs.maxOf` → `(runs.maxOfOrNull { it.sizeScale } ?: 1f)`；
   `cells.maxOf` → 同款。**空集合的语义是「没有行内缩放」= 1.0**，与原来想要的
   `coerceAtLeast(1f)` 一致，行为等价。
2. **章尾收口保险**：`setTypeStructured` 末尾，若最后一页最后一个带盒子的行
   自己不是末行，就补一条 `lastLine`。任何原因（异常跳过、图片段提前 return、
   状态异常）导致容器末段没进来时，卡片至少不会开口 —— 章尾不存在「下一页接着画」，
   所以这里补末行永远是对的。带 `章尾收口 补末段` 探针。
3. **失败段进 logcat**：逐段兜底的 catch 增 `FqProbe.log("结构化段落排版失败(#i …) 跳过 异常=…")`。
   此前只写 `AppLog`（异步刷盘，杀进程时常丢），而这类「少一段、不报错」的症状
   没有这一行根本定不了位。
4. **源码守卫** `EmptyAggregateGuardTest`：断言 `TextChapterLayout.kt` 里不再出现
   `.maxOf {` / `.minOf {`（集合 + lambda 形态）。双参 `maxOf(a, b)` 不受影响。
   这类重犯成本极高、触发条件又隐蔽，用一条文本断言守住最划算。

#### ④ 教训

- 🔴 **对「可能为空的集合」做聚合，一律用 `maxOfOrNull/minOfOrNull/firstOrNull`**，
  不要赌「这个列表一定有元素」。
- 🔴 **逐段 try/catch 是兜底不是修复**：它把「崩溃」变成「静默少一段」，
  后者更难查（用户只说「显示不全」，日志里什么都没有）。兜底必须配「可见的探针」。
- 🔴 症状像绘制 bug（少一块/断口整齐）时，先问「这一段到底有没有被排版」——
  断口落在**段落边界**上（不是行中、不是页底）就是排版层丢段，不是画漏。

### P4-46 卡片最后一个字下面直角硬切 —— 容器「末行」按实际产出的行补标

真机二次反馈：「好了点 但是还是少了一点点」，截图取证：

- 卡片**上**圆角在（左上半径 ≈1.75 字高，与 `border-radius:28px` 换算值相符）；
- 卡片**下**沿是一条水平直边、左右下角是直角、**没有下边框**（上边框有 1~2px 浅色线）；
- 最后一个字到卡片下沿只有 ~30px，而容器 `padding-bottom:44px + 1.3×行盒` 的
  延伸量应该是约 100px；
- 灰阶探针确认卡片**真的**在那里结束（`x=400,y=1200` 亮度 89，若卡片在会是 ~216）。

⇒ `lastLine` 与 `extendBottom` 都丢了。两者由同一行代码决定：
`lastLine = boxLastLine && lineIndex == specs.lastIndex`。

#### ① 为什么「按断行下标」会丢

`specs` 是断行结果，`forEachIndexed` 是**建行**循环。只要有一行没落地
（段尾空 spec、块原子性分支提前 `return`、异常被逐段兜底吞掉……），
最后一个真正落地的行就永远等不到 `lineIndex == specs.lastIndex`：

- `lastLine = false` ⇒ 下边框与下圆角不画（上边框照画，所以只剩上圆角）；
- `extendBottom = 0` ⇒ 容器 `padding-bottom` 那截不再涂背景（只剩行盒自身的下沿）。

反证：同一套公式在**首行**上是生效的（卡片顶边到标题正好 1em），
所以公式本身没错，错的是「哪一行算最后一行」。

#### ② 改动

1. `setTypeStyledText`：`boxExtendTopPx/boxExtendBottomPx` 提成局部变量（原先是
   内联实参，段落后就拿不到了），新增 `stampContainerEdges(...)` ——
   **按「本段实际产出的行」补标**：
   - 末段（`containerLast`）⇒ `pendingTextPage.lines.lastOrNull()`；
   - 首段（`containerFirst`）⇒ 调用前记下 `lines.size`，取新增的第一行
     （跨页时段首行已不在本页，跳过 —— 那一页另有一份分组）。
   只在「标记丢了」或「延伸量比该有的小」时改写，**幂等**，不会越叠越大。
2. **章尾收口收紧**（P4-45 的保险）：改为从**最后一页往回**找最后一个可见盒子行
   （`pendingTextPage` 可能是章尾多出来的空页，那时它一行盒子都没有，保险等于没装），
   并且**连 `extendBottom` 一起补** —— 只补 `lastLine` 只有边线、卡片还是矮一截。
3. **缓存升版** `#EPUBP24` → `#EPUBP25`：P4-43 把 `K|` 的 `first|last` 从
   「区间端点」改成「真正被认领的段」，**格式没变、语义变了**却没升版 ⇒
   那之前的缓存会让相关章节永远画成开口卡片。断言在 `EpubStructuredContentTest`。
4. 探针：`容器末行补标 行=… 末=false ext=0→102`、`容器首行补标 …`、
   `章尾收口 补末段 行=… 末=… ext=…→…`。

#### ③ 教训

- 🔴 **端点标记不能只认「下标」，要认「实际产出的对象」**。断行结果与建行结果之间
  只要有一个环节可能不落地（过滤、提前 return、异常兜底），下标就不再等价于
  「最后一行」。同理适用于任何「按 plan 列表下标回填实例」的写法。
- 🔴 **解析层语义变了也要升缓存版本**，哪怕字节格式没变。否则「代码改对了、
  真机没变」会被误判成「改错了」，白查一轮。
- 🔴 半透明深色卡片上的「哪里结束」不能靠肉眼：用亮度探针比较卡片内/同一行卡片外
  的采样点（夜间是 80% 黑，卡片内 ≈ 背景×0.2，有无卡片差别是 5 倍以上）。

### 出包校验（`3.26.111423` / versionCode 10096，P4-46）

> 🔴 `versionName` 是 `yy.MMddHH`（只到**小时**），所以同一小时内的两个包**同名**。
> 这次必须看 `versionCode`：10094（P4-45）和 10096（P4-46）都叫 `3.26.111423`。

- commit：`fee9298`
- 单测：debug **682 / 0 / 0**、release **682 / 0 / 0**
- 包：`legado_app_3.26.111423_10096.apk`（19.5 MiB，release/R8），`versionCode 10096`（> 已装 10094，可覆盖）
- 签名：`CN=legado local build`，SHA-256 `0e80dd0c…`，与历史包一致
- dex 断言：`容器末行补标` / `容器首行补标` / `章尾收口` / `结构化对账` 各 1，`EPUBP25` 2
- 首次进入会有一次**全量重解析**（缓存版本从 `#EPUBP24` 升到 `#EPUBP25`）：
  打开书目录翻页时比平时慢一点，属正常。
- 真机验证口径：道诡异仙「制作说明」——卡片下沿应有**下边框 + 下圆角**，且最后一个字
  到卡片下沿的留白明显变宽（≈1em 以上）。若仍不对，logcat 搜
  `容器末行补标` / `章尾收口` / `结构化对账`：前两条说明补标生效；
  `结构化对账 … 首=1 末=0` 说明缓存里的端点标记仍缺。

### P4-47 封面页只剩「封面」两个字；卡片下沿依旧直角硬切 —— 收口判据改成「不猜」

真机反馈两处：「还是不对啊」（制作说明卡片最后一个字下面仍是直边）+「凡人修仙传第一张
为啥是封面两个字」，三张截图：卡片、纯黑空白页（只有一个大标题「封面」）、以及
「感叹号占位图 + 一行带下划线的《关注电报小说频道》」。

#### ① 封面页为什么只剩标题

两本样书（凡人修仙传 / 道诡异仙）的 `cover.xhtml` 都是 SVG 包图：

```html
<svg viewBox="0 0 600 806"><image xlink:href="../Images/cover.jpg"/></svg>
```

而 `EpubFile.getBody` 里两处老代码只对 `<img>` 生效：

1. `bodyElement.select("img")` 补 `src`。🔴 **jsoup 只在 "in body" 上下文把 `image`
   改名成 `img`**，`<svg>` 的子节点走 foreign content 规则，标签名原样是 `image`
   ⇒ 一条都补不到；
2. 后面 `select("image")` 补名 + `attr("src", attr("xlink:href"))`。🔴 jsoup 若把
   `xlink:` 前缀折叠成 `href`，这里取到**空串** ⇒ `src=""` ⇒ 紧接着那条绝对化
   `URI(res.href).resolve("")` 把空串解析成**本节自己的 xhtml 路径** ⇒
   `BitmapFactory` 解不开 ⇒ 真机上就是那个感叹号占位图（截图三）。

即使第 2 条侥幸取到地址，`<image>` 标签在 `HtmlFormatter.formatKeepImg` 里也会被
`"</?(?!img)[a-zA-Z]+..."` 整块剥掉（只放行 `<img>`）—— 压平路径照样白页。

改法：

- `getBody`：`select("img, image")`，遇 `image` 直接**换成 `<img src>`**（属性
  width/height/alt/class/style 一并带过去），让两条路都认；
- 绝对化循环里 **`src` 为空就删掉这个 `<img>`**（留着只会变成上面那个假地址）；
- `EpubParagraphBuilder.svgImageHref` 的 `pick` 增加 `src`：归一成 `<img src>` 之后
  结构化侧若只认 `href`/`xlink:href`，会**反而丢段落**（新增单测
  `svgCover_withSrcOnly_stillProducesFullscreenImage` 钉住，含 `needsOwnPage` 断言）。

#### ② 为什么封面页会插「封面」两个字

`structuredOwnsTitle` 第一条只挡「全章一个字都没有」。真实封面页常在图下挂一行字
（推广链接、制作署名），于是判 false ⇒ 插图上方插一行章节名。

- 结构化侧新增：**首段是整页图**（`imageKind.needsOwnPage` 且 `imageSrc` 非空）⇒
  作者已用 CSS 声明「这页是图」，不插标题；
- 压平侧本来完全没有这类判据，补 `isImageOnlyChapter(contents)`：去标签后无任何
  字母/数字、**且确实带 `<img>`** 才算纯插图章。第二条是刻意的 —— 没图又没字时保持
  老行为，否则封面解析失败的书会变成一整页纯空白，比多两个字更难理解。

#### ③ 卡片下沿：不再猜「哪一行是最后一行」

断行下标、`stampContainerEdges`、章尾收口三条路**都在猜**最后一行，任一环节猜错
（段尾空 spec、块原子性提前 return、异常被逐段兜底吞掉、端点标记没落到实际产出的行）
卡片就直角硬切 —— 连查四轮同一个症状。

换成一条不猜的：`BoxGroup.closingRows(boxKeys, continues)`（纯函数，5 条单测）——
逐页取「盒子连续出现的最后一行」，再看**下一页有没有同一个盒子**（**对象身份**比较，
不能用 `equals`：两张 CSS 相同的独立卡片值相等，会被并成一块）。下一页没有 ⇒ 必须闭口，
并连 `extendBottom`（容器 `padding/margin` 底边之和）一起补。

这条同时覆盖「卡片结束在页面中间」的场景 —— 那是「章尾收口」永远够不到的。

#### ④ 图片寻址兜底

`Resources.getByHref` 在本仓库是**纯 HashMap 精确匹配**（去掉了上游的 normalize），
只要路径写法差一点（`Images/x.jpg` vs `OEBPS/Images/x.jpg`、大小写、重打包多一层目录）
就是占位图。`getImage` 现在：精确（原样 + 解码后）→ **按文件名兜底**（忽略大小写，
只认文件名完全相同）→ 名字带 cover 时退回 `epubBook.coverImage`，
三条都打 `FqProbe`（`图片按名兜底` / `图片封面兜底` / `图片未命中`）。

#### ⑤ 教训

- 🔴 **`<svg>` 内的标签名当真**：HTML5 的 image→img 只发生在 "in body"，SVG 子节点
  保留 `image`。凡是「按标签名挑元素」的代码，都要在两个命名空间下各验一次。
- 🔴 **空字符串不是「没有值」**：`URI(x).resolve("")` = `x` 本身，一个空 `src`
  会被解析成「本节自己」，于是图片缓存里存进一份 xhtml 文本，解码失败 ⇒ 占位图。
- 🔴 只要一个判据是「猜」出来的（下标、端点标记、章节末页），它就会在某个真实坏书上
  失效；能换成「看下一页有没有它」这种**可观测事实**时就换掉。

### §75. `P4-48` — WebDav 填完密码一直「验证失败」

真机反馈：「webdav同步 填完密码后总是校验失败」。对应「备份与恢复 → WebDav 设置」里
改完账号密码立即触发的 `AppWebDav.upConfig()` → `checkAuthorization()` 失败，
提示 `webdav_application_authorization_error`（「webDav应用验证失败」）。

这条提示只能来自**服务端回 401**（老判据 `code != 401`），但客户端从不告诉用户
「是谁判的、判的是什么」，所以五种可能的根因在界面上完全同构。逐条修：

#### ① 账号/密码里带肉眼看不见的字符（最常见的用户侧元凶）

从网页 / 邮件 / 密码管理器复制「应用密码」时，常把这几类不可见字符一起带进来：

| 字符 | 来源 | `String.trim()` 能去掉吗 |
|---|---|---|
| `\u00A0` NBSP | 复制网页文本 | ❌（`Character.isWhitespace(\u00A0)` = false） |
| `\u200B`-`\u200F` 零宽 | 富文本编辑器、复制中文段落 | ❌ |
| `\uFEFF` BOM | Windows 记事本另存 | ❌ |

`trim()` 只砍 `<= ' '` 的字符，上表一个都去不掉。带上它们做 Basic 认证 → Basic 头多出
一段字节 → 服务端 401。而失败分支里 `removePref(webDavPassword)` 会把密码**删掉**，
用户重进设置、再粘一次同样的脏串 —— 就是「怎么填都失败」的死循环观感。

新增 `Authorization.sanitize()`：去 `[\u00A0\u200B-\u200F\u2028\u2029\uFEFF]` 再
`trim()`（`\u3000` 全角空格本来就走 `isWhitespace` 分支）。`AppWebDav.upConfig()`
和 `WebDavConfig` 次级构造都过它。

#### ② Basic 头字符集写死 Latin-1

`Credentials.basic(username, password, ISO_8859_1)`（RFC 7617 的默认）会把编不进去的
字符换成 `?`。当代服务端（坚果云 / Nextcloud / Apache mod_dav / 自建网关）几乎都按
**UTF-8** 解 base64 —— 密码里只要有一个中文或全角标点，认证必然失败，且客户端无提示。

改成：401 且 `hasNonAscii` 时换 **UTF-8** 重试一次，成功则后续全部请求都用 UTF-8 版
`Authorization`。纯 ASCII 密码两种编码字节完全一致，**零回归**（单测
`asciiPassword_sameBytesForBothCharsets` 锁死这一点）。

#### ③ 全角 ASCII：看着一模一样，字节差 0xFEE0

中文输入法在全角状态下打出的 `ｐａｓｓ１２３`（U+FF50…）与 `pass123` 在屏幕上几乎无法
分辨，字节却完全不同 → 服务端必定 401。用户会坚信「我密码填对了」。

- `Authorization.hasFullWidthAscii` / `toHalfWidth()`：全角 `！`-`～` 与 `\u3000` 折半角。
- 校验改成**候选链** `candidates()`：原样 → 折半角 → UTF-8 → 折半角+UTF-8，401 才继续
  下一个，命中即止（403/其它码立刻收，换凭证没用）。纯 ASCII 无全角时链上只有一项，
  不多打请求。
- 输入框层同步收紧：密码/账号 `inputType` 加 `TYPE_TEXT_FLAG_NO_SUGGESTIONS`，
  挡住输入法联想/自动补全往框里塞候选词；密码框显式 `setSingleLine`。

#### ④ 校验打在错误的 URL 上，且 403 被当成成功

- 老 `check()` 请求 `rootWebDavUrl`（= 服务器地址 + `webDavDir`）。用户填的子目录
  **还没建**，而群晖、部分 nginx-dav 网关对不存在路径回 401/403 而不是 404
  → 「密码是对的，但永远验证失败」。
  → 拆出 `baseWebDavUrl`（只补尾部斜杠、不含 dir），校验打服务器根。
- 老判据 `code != 401`：**403 判成成功**，于是「应用未授权」这类真问题反而不报错；
  而唯一会报的失败又不给原因。
  → `checkDetail(): CheckResult(ok, code, authHeader)`，401/403 都判失败，其余
  （404 等）仍放行。提示按状态码分四条：密码错 / 无权限(403) / 地址非法 / 其它 HTTP 码，
  并把 `url + code + www-authenticate + account + 全角/非ASCII 标志` 写进 AppLog（密码不落盘）。
- `makeAsDir()` 只 MKCOL 最末一级 → `webDavDir` 填 `a/b` 时父目录不存在、MKCOL 409、
  之后所有上传全废。改成从服务器根**逐级**建。
- `webDavDir` 去首尾 `/` 与空段（原来直接字符串拼，填 `/legado` 会拼成 `//legado/`）。

#### ⑤ 顺手：`Authorization.toString()` 泄露明文密码

`WebDavFile` 是 data class，`toString()` 会带上 authorization → `user:password` 进日志。
改成 `user:***`。

#### ⑥ 判据

- 🔴 **「能连上」与「凭证够用」是两件事**：`check()` 只看一个状态码，等于把「密码错 /
  应用没授权 / 目录不存在 / 端点写错」四种故障压成同一个布尔值。诊断信息必须带
  **状态码 + `WWW-Authenticate`** 才能分诊。
- 🔴 **`trim()` 不等于「去空白」**：NBSP、零宽、BOM 全都不在它的射程内，凡是用户
  粘贴的凭证都要显式清洗。
- 🔴 **「用户看到的字符」≠「字节」**：全角/半角、Latin-1/UTF-8 这两组差异都会让
  「密码明明是对的」变成 401，而且都不报错。凭证校验必须允许「形态重试」。
- 🔴 失败分支里**删用户数据**（`removePref`）只适合「确定是凭证错」（401），
  不能因为一个笼统的 false 就清。

### §76. `P4-49` / `P4-50` — 制作说明卡片变成「一条条横带」

真机反馈（2026-11-17）：道诡异仙制作说明页，「制作说明」标题那一块正常，从「道诡异仙」
往下**每段各是一条独立的浅色横条**，条与条之间露底图；横条宽度比卡片外框窄一截。

#### ① 真因：容器盒子的「身份」在落盘还原后丢了

`K|` 行（容器盒子）是**每段各写一份**的 —— 一个 `div` 覆盖 N 段就写 N 行。老 decode
对每一行都 `parseBox`，于是**同一个容器**变成 N 个「值相等、身份（`===`）不同」的
`EpubBox`。而 P4-47 的盒尾兜底收口正是按身份分组的：

```kotlin
BoxGroup.closingRows(page.lines.map { it.boxFrame?.box }) { key -> … }
//  ↑ 同一容器每段一个实例 ⇒ 每段都是一段独立的「连续段」⇒ 每段各收一次口
```

每段都带上 `lastLine` ⇒ `BoxGroup.plan` 每段开一组、每段 WHOLE ⇒ **每段各画一次整盒**。
视觉上就是一条条横带，段间露底图。

🔴 这也解释了「为什么 P4-47 之前没有」：那时 `lastLine` 只来自解析层的 `containerLast`，
与身份无关；P4-47 引入身份判据之后才被放大。**任何按 `===` 组织的判据，都必须先保证
身份能跨落盘还原**。

#### ② 修法 A（主）：decode 按端点标记重建身份

`containerFirst` 开新实例 → 中间段复用 → `containerLast` 关闭。字段串只做「标记丢了」
时的兜底比对。

🔴 **不能只按字段串缓存**：`<div class="box">A</div><div class="box">B</div>` 两张独立
卡片的 CSS 完全相同、字段串一样，按串合并会让中间那道边框消失（P4-26 的老结论）。
单测 `twoIndependentCardsWithSameCssStayDistinct` 钉住这条。

#### ③ 修法 B：一个盒子实例只能有一个首行/末行

`BoxGroup.normalizeEdges` 在分组前把「同一个盒子对象重复出现的首行」降级、
把「后面还有该盒子行却标了末行」的末行降级。判据是**自相矛盾**而不是猜哪处标记对：
一个盒子不可能有两个开头，也不可能在中间就结束。

#### ④ 修法 C：容器内自带可见盒子的段，几何要落在容器内容区

`div.zzsm > p.fg{border-top:1px}`：`p.fg` 有自己的可见盒子，按 P4-9 不被容器认领
（绘制归属正确），但老实现连**几何**一起丢了 —— `boxLeft` 回到版心左边缘，
分隔线伸出卡片外；而且它的左右边界与容器行差 1em（≫ 0.5px 容差）⇒ 整卡退回逐行绘制。

- `EpubBox.nestedIn(container)`：把容器的 `margin + border + padding` 折进子盒子的水平
  margin（垂直不动，段距已由 builder 规则 3 折过）。
- `BoxGroup.Role.SELF`：组内「盒子身份与 owner 不同」的行，容器背景由 owner 整块画、
  越过它，它自己那一个盒子单行画。这样它**不再参与**容器矩形一致性检查。
- 缓存版本 `#EPUBP25` → `#EPUBP26`（`B|` 里的左右 margin 变了）。

#### ⑤ 诊断（留在包里，正常页面零日志）

- `盒组拆卡`：两个整块盒子上下相接（gap < 3px）且左右相同 ⇒ 一张卡被切成两截；
- `盒页`：本页有 ≥3 行带盒子时，逐行输出 `role / 盒身份 / 首末 / 左右 / 顶底 / ext / span / 底色`。

真机上 `AppLog` 搜这两条即可判读，不必再靠截图猜。

#### ⑥ 教训

- 🔴 **按 `===` 组织的判据，前提是「身份能跨落盘还原」**。序列化格式里重复写同一份
  数据（`K|` 每段一份）在下游看来就是 N 个对象；要不要还原成同一个对象，必须在
  decode 层显式决定。
- 🔴 「值相等」和「是同一个」在盒子语义里是两件事：值相等说明**观感**一样（该合并的
  背景外扩），不是同一个说明**边界**不同（不能合并的收口/分组）。
- 🔴 一个盒子有两个首行是**自相矛盾**，可以直接降级；这比「猜哪一处标记对」稳。

### §77. `P4-51` / `P4-52` — 卡片底部直角硬切 + 空段落分隔线不显示

用户第五次反馈制作说明页：「又变成这样子了」—— 截图里卡片已经是**一整块**
（P4-49 的身份修复生效，横带没了），但底部在最后一个字下面**直角切断**：
没有下边框、没有下圆角、也没有容器 `padding:1em` 那截留白。
同一张卡片的**上边框、上圆角、左右边框都对**，说明盒子实例、分组、矩形、绘制
全都没问题 —— 唯一错的是「哪一行是这个盒子的最后一行」。

另外用户要求一起修上轮记录的那个遗留：`<p class="fg"></p>`（只有 `border-top`）
被解析层整个丢掉，版权声明上下两条分隔线从来不显示。

#### ① `P4-51`：章级账本 —— 不猜，只数「它出现在哪些行」

`lastLine` 此前有四条来源，全部在**猜**：

| 来源 | 猜法 | 失效方式 |
|---|---|---|
| 建行时 | `lineIndex == specs.lastIndex` | 有一行没落地（段尾空 spec、块原子性提前 return、逐段兜底吞异常）⇒ 末行永远等不到 |
| `stampContainerEdges` | 「本段实际产出的最后一行」 | 信 `para.containerLast`，标记本身错了就一起错 |
| `closingRows` | 「页内连续段的末尾 + 下一页有没有同一盒子」 | 依赖页序与页内连续性 |
| `containerLast` 透传 | 解析层区间端点 | 空段被丢弃、首末段自带可见盒子都会让端点偏移 |

换掉全部前提（`BoxGroup.chapterEdges`）：把整章所有行**按顺序摊平**，同一个盒子
实例**第一次**出现的行就是首行、**最后一次**出现的就是末行。这是可观测事实，
不需要任何上游标记为真，也不需要「下一页」这种额外输入。

- 跨页天然正确：两页的行摊平后，中间页的最后一行既不是首行也不是末行；
- 容器中间夹着「自带小盒子」的段（`p.fg` 的 `border-top`）不影响 —— 它的盒子是
  另一个实例，不会更新容器的「最后一次出现」；
- 两张 CSS 相同的独立卡片各自算自己的首末（按实例，不按值）。

延伸量也一起重钉：端点要画边框/圆角，**还得有画在那里的背景**。容器
`padding-bottom` 那截原本靠解析层折进末段 `spaceAfterEm` → `boxExtendPx` →
`extendBottom`，这条链任何一环失手（末段不是 `containerLast`、用户关掉书籍段落间距、
`maxSpaceEm` 夹持），底部就同时少了边框和留白 —— 正是截图的样子。
现在按盒子自己的 `margin + padding` 用 `maxOf` 兜底（上游给够了就不动）。

取代 P4-47 的「按页 + 看下一页」收口（`closingRows` 保留但不再被这里调用）。

#### ② `P4-52`：空元素也要产段（分隔线）

```html
<p class="fg"></p>   <!-- .fg{border-top:1px solid #000; margin:1em 0 .5em auto} -->
```

这类元素的**全部视觉内容就是它自己的边框**。而 `flush()` 遇到空文本一律丢弃
（必须的：源码缩进 `</div>\n<p>` 之间会冒出无数空白段）⇒ 线从来没画过。

判据收得很紧，只认「**块内一个段落都没产出**」+「本块自己有**可见**盒子」：
有子块时由子块产段（否则 `div.zzsm` 这种卡片会在每段前多出空行）；盒子不可见
（只有 margin/padding）时也不产 —— 那就是普通空段落。

排版侧新增 `setTypeStructuredEmptyBox`：行高 = 元素真实高度（上下边框之和，
至少 1px），文字为空、不加列，绘制时只剩 `drawParagraphBox` 画那一条线。
**不复用 `<hr>` 那条路径** —— 它假设「一行文字高 + 一条线」，而空段落的高度在 CSS
里是 0 + border，按一整行排会在线上方白多出 1em。

间距口径：空盒子段的 `spaceBefore/AfterEm` **不看**「使用书籍段落间距」开关 ——
它不是段落间距，是盒子几何（`margin:1em 0 .5em` 是这条线唯一的高度来源）。

缓存版本 `#EPUBP26` → `#EPUBP27`（段落**集合**变了：老缓存里根本没有这些段，
不升版 = 分隔线永远不出现）。

#### ③ 判据

- 🔴 **「有标记」不等于「标记对」**：同一个事实有四条来源时，四条都能各自失效；
  只有「不可被上游影响的观测」（实例出现在哪些行）才是可靠前提。
- 🔴 画不画端点**和**留不留空间是两件事：只补 `lastLine` 得到「线压在最后一个字下」，
  只补 `extendBottom` 得到「有留白但没边」。两者必须同源（都从盒子 CSS 算）。
- 🔴 「空」不等于「无」：`<p style="border-top">` 是**有**视觉的，判据要看盒子
  而不是文本。
- 🔴 落盘格式没变、**段落条数**变了，同样必须升缓存版本。

## P4-53：卡片被分隔线切成「一条条横带」

### 症状

P4-51/P4-52 装上去之后，制作说明页从「一整块但底部直角」变成**四段横带**：
`制作说明`+`道诡异仙…参考` / 版权声明 / 注，每段各是一块半透明底，段与段之间
（正是两条分隔线的位置）露出底图，中间那几段连边框和圆角都没有。

### 真因：`firstLine` 被用在两种语义上

`p.fg`（`<p class="fg"></p>`，全部视觉内容就是自己的 `border-top`）是**另一个**
`EpubBox` 实例，而且它是单行盒 ⇒ P4-52 让它产段时给了 `firstLine=true` +
`lastLine=true`。

而 [BoxGroup.plan] 的老规则是：

```
遇到 firstLine（且不是自己）⇒ 上一个盒子结束
```

于是卡片在第一条分隔线**之前**就被切开：切出来的第二段以一个 `firstLine=false`
的行开头，画出来既没有上边框也没有上圆角；段与段之间的段落空隙（`margin 1em`）
更没人盖 —— 因为每段都只覆盖自己那几行。

两个事实叠在一起才发病：
1. P4-52 之前空段落被解析层丢掉 ⇒ 这些行根本不存在 ⇒ 上一轮是「一整块」；
2. 一旦它们存在，`firstLine` 同时表示「本盒开始」和「本盒只有一行」，
   plan 无法区分 ⇒ 每遇到一条分隔线就断一次。

### 判据换成「盒子身份 + 包含关系」

一组 = **同一个盒子实例在本页的全部行**（第一次出现到最后一次出现）。
中间夹着的**别的**盒子，只要 owner 在它之后还有行（= 它被包在卡片内部），就吞进来：

- 单行外来盒（`p.fg`）⇒ `Role.SELF`，画它自己那一个盒子（那条线）；
- 多行外来盒（嵌套 `div`）⇒ 递归 `planRange`，它自己按自己的行分组。

只有**逃出** owner 区间的外来行才真的结束本组 —— 判据是
「owner 在它之后还有没有行」，这是可观测事实，不看对方自报了什么标记。
`boxKey == null`（无身份信息）时退回老规则（`firstLine` 开组），保住
「两张相邻同 CSS 卡片不能合并」这条。

容器矩形仍然只由**同盒子行**决定（外来行既不拉左右、也不拉上下沿），
所以 `p.fg` 内缩 1em 的左右边界不会把整卡判成「不是矩形」而退回逐行。

### 判据

- 🔴 **一个标记不能承载两种语义**：`firstLine` 既是「本盒开始」又是「本盒只有一行」，
  用它分组的代码在遇到单行子盒时必然断错。分组要认**身份 + 包含关系**，
  标记只用来兜底。
- 🔴 **新加一类「行」之前，先问它在每个下游判据里会被当成什么**：P4-52 新增了
  空盒子段，它同时改变了 plan 的输入形状 —— 那一轮只验证了「线画出来了」。
- 🔴 画出来的症状（横带）和代码里的动作（分组）之间隔着三层，缩略图看不出层次时
  要做**像素剖面**：本案靠「纵向亮度台阶 + 纯白横线位置」确认了「段间是底图、
  线画在没有底色的地方」，才敢断定是分组而不是绘制。

### §79. `P4-54` — 分隔线被画成两个空心白框

真机（第七轮，同一页）：「多了两个白框」—— 卡片已经是一整块（P4-49 身份修复、
P4-53 分组修复都生效），但「参考」下面和「版权声明」下面各出现一个**空心白框**，
约 117px 高、四边都有线。像素测量：上沿 y=813、下沿 y=926、左右 x=213/1103，
描边 4px（= 1px × cssPxScale × 屏幕密度），内部是卡片底色（`.fg` 没有背景色）。

两个独立的根因，叠在同一个症状上：

#### ① 延伸量把 `margin` 当成了「盒子内部」

`finalizeBoxEdges`（P4-51 加的章级账本兜底）写的是
`box.margin.topPx + box.padding.topPx`。而 `p.fg` 是
`margin:1em 0 .5em auto; border-top:1px` —— 上下 1.5em（≈ 1em 71px + 0.5em 35px）
全被当成「盒子内部」，于是 1px 的线被**向上涂 1em、向下涂 0.5em**，
四边框（当时四边都画）一连就成了 117px 高的空心框。

CSS 语义：margin 在盒子**外面**，背景与边框都不该涂过去。改成只用 `padding`
—— 与 [`boxExtendPx`] 的 `space - margin` 完全同口径（那处的注释早就写明了
「延伸的是段距里属于盒子内部的那一半」）。

#### ② `border-width` 管粗细，`border-style` 才管画不画

`.fg` 只写了 `border-top-style: solid`，其余三边 style 是初始值 `none`，
**计算宽度算作 0** ⇒ 只有上边一条线。老 `borderValue` 只读宽度，四边都拿到
统一值 1px ⇒ 画成矩形。

改法：任一侧显式声明过 style 时，`style:none/hidden` 或「没声明」（= 初始 none）
的一侧**显式落成 `EpubBorderSide(0f)`** —— 返回 `null` 会被统一宽度回退掉，等于没关。

🔴 兼容口径：全书**一个 style 都没写**时保持 P2 起的宽容行为（有宽度就画）。
`border-width:1px` 不写 style 在浏览器里什么都不画，但这么写的作者本意基本都是
要一条线，收紧会让一批线凭空消失。

#### 判据

- 🔴 **`margin` 是「外面」，`padding` 是「里面」** —— 凡是「把背景/边框延伸到
  段距里」的地方，只能取 padding。同一个事实（段距 = margin + border + padding）
  在 `boxExtendPx` 里是对的口径，在 P4-51 的兜底里写错了一格，症状隔了三轮才现形。
- 🔴 **边框有两个属性**：宽度和 style 各管一件事。只读宽度等于把
  「作者明确关掉了三边」当成「四边都有」。
- 🔴 空盒（没有文字、没有背景、只有一条边框）是**最不能容忍几何误差**的形态：
  同样的 1.5em 误差在卡片上只是「底边多涂了一点」，在 1px 的线上就是 100 倍。

#### 修改

- `EpubStyleComputer.borderValue`：style 感知（含 `border-style` 统一值与单侧
  `border-*-style`，`none/hidden` 一律 0 宽）
- `TextChapterLayout.finalizeBoxEdges`：`wantTop/wantBottom` 只取 `padding`
- `EpubStructuredContent.HEADER`：`#EPUBP27` → `#EPUBP28`
  （`B|` 里的边框宽度值变了；不升版 = 老缓存四边仍是 1px，白框永远不消失）
- 单测 +5：`EpubStyleComputerTest` 4 条（style:none 归零 / `border:1px solid`
  四边仍在 / `border-left:none` 只关一边 / 无 style 时保持宽容）+
  `EpubContainerNestedBoxTest` 1 条（真实 `.fg` 样本只有上边）

双变体单测 **734 / 0 / 0**。

### §80. `P4-55` — 本地书只读到书名，作者恒为空

真机：「本地书籍只读取了书名 没有读取作者」。用仓库里 5 本样本 + OPF 探针定位，
是**三条独立缺口**叠在一起，不是解析库不认作者。

#### ① OPF 里根本没有作者字段（《道诡异仙》）

`content.opf` 的 `<metadata>` 全文只有：

```xml
<meta name="duokan-body-font" content="DK-SONGTI"/>
<dc:language>zh-CN</dc:language>
<dc:title>道诡异仙</dc:title>
<meta name="Sigil version" content="1.9.30.X3"/>
```

`metadata.authors` 为空 ⇒ `upBookInfo` 里那个 `if (metadata.authors.isNotEmpty())`
整段跳过 ⇒ `book.author` 保留 `analyzeNameAuthor(文件名)` 的结果。而文件名是
`道诡异仙【完本+番外】 - 27464167`，里面没有作者 ⇒ 空。

作者其实在版权页 `OEBPS/Text/banquan.xhtml`（spine 第 2 项）：

```html
<p class="zzsm2">狐尾的笔·著</p>
```

对比另外 4 本（`dc:creator` 齐全：江南 / 爱潜水的乌贼 / 蝴蝶蓝 / 忘语）——所以
不是所有 epub 都坏，坏的是多看/自制这一类。

#### ② TXT 压根没有元数据通道

`LocalBook.upBookInfo` 的 `when` 里只有 epub / umd / pdf / mobi，**没有 txt**。
TXT 的作者只可能来自文件名，`书名.txt` 这种永远空。

#### ③ 解析出来的作者没有落库

本地书走 `BookInfoViewModel.loadBookInfo` 的本地分支：`LocalBook.upBookInfo(book)`
改的是传进来的实体，**没有 `save()`**。所以即使解析对了，退出详情页后书架还是旧值。

#### 改法

1. 新增 `BookAuthorScan`（纯函数，可单测）：`clean` / `pickAuthor` / `fromLines` /
   `linesFromHtml` / `fromHtml`
2. `EpubFile.resolveAuthor(metadata)`：`dc:creator` → `dc:contributor` →
   `meta name="author"` → `property=*creator*` → **正文前 6 页兜底**
3. `TextFile.upBookInfo`：`author` 为空时读前 64KB，扫 `作者：xxx` / `xxx 著`
4. `LocalBook.upBookInfo` 接 `book.isLocalTxt`
5. `BookInfoViewModel.loadBookInfo` 本地分支：`name/author/intro` 有变化就 `save()`

#### 判据

- 🔴 **Jsoup 的 `Element.select()` 包含元素自身** —— `p.select("p")` 返回 `[p]`。
  「这个块还有没有块级后代」必须写成 `block.select(SEL).any { it !== block }`，
  否则每个块都以为自己有子块、全被跳过 ⇒ 整页塌成一行，
  `lines.first()` 直接是 `div.zzsm` 的全文，作者和「制作排版」糊在一起（实测：第一版
  20 条里 2 条就是这么红的）。
- 🔴 epublib `Author.toString()` = `lastname + ", " + firstname`；中文作者没有
  firstname ⇒ 拿到 `"狐尾的笔, "`，必须剥掉尾部逗号（老代码靠 `^, |, $` 正则，
  现在统一在 `clean()` 里做）。
- 🔴 版权页噪声必须过滤：`制作排版：如若北音` / `文本校对：阳方十月` /
  `版权声明：…` 里都带冒号或「著」的邻居，一旦命中，作者就变成制作人 ——
  比空着更糟。噪声词表 + 「作者名不得等于书名」两道闸。
- 🔴 兜底**只在 OPF 完全没作者时才跑**：多解压 6 页 xhtml 有成本，OPF 才是权威；
  有 `dc:creator` 的书一个字节都不多读。
- 🔴 `clean` 里表示「没有作者」的词只能**整串相等**才算（`无衣` 是合法笔名，
  用 `contains("无")` 会误杀）。

单测 +20：`BookAuthorScanTest`（clean 7 / pickAuthor 4 / fromLines 5 /
linesFromHtml 4）。全量 debug **754 / 0 / 0**。

### 出包校验（`3.26.111815` / versionCode 10111，P4-55）

- commit：`88693be`（主）+ `6911e72`（TXT 兜底跳过 WebDAV 书）
- 单测：debug **754 / 0 / 0**、release **754 / 0 / 0**（+20）
- 签名：`CN=legado local build`，SHA-256 `0e80dd0c…`，与历史包一致
- 包：`legado_app_3.26.111815_10111.apk`（20 480 549 B，release/R8），
  versionCode 10111 > 已装 10108，可覆盖安装
- dex / mapping 断言：`mapping.txt` 有
  `io.legado.app.model.localBook.BookAuthorScan -> jm.a`（R8 重命名但**没被删**），
  `pickAuthor` / `linesFromHtml` / `clean` 都有映射行
  （🔴 类被混淆后 dex 里搜不到 `BookAuthorScan` 字样，别拿「字符串没命中」当没进包）
- 真机验证口径：
  1. 道诡异仙（OPF 无作者）—— 装新包后**进一次书籍详情页**，作者应变「狐尾的笔」，
     退出再进书架仍在（`BookInfoViewModel` 会落库）；不需要重新导入；
  2. 另外 4 本有 `dc:creator` 的不能变：江南 / 爱潜水的乌贼 / 蝴蝶蓝 / 忘语；
  3. TXT：文件名只有书名的，作者应从开头 `作者：xxx` 补出来；WebDAV 书故意跳过。

### 出包校验（`3.26.111813` / versionCode 10108，P4-54）

- commit：`994cb19`
- 单测：debug **734 / 0 / 0**、release **734 / 0 / 0**（+5）
- 签名 SHA-256 `0e80dd0c…`（与历史包一致）
- dex 断言：`#EPUBP28` ✓、`#EPUBP27` = 0、`盒账本` ✓、`盒组拆卡` ✓；
  `mapping.txt` 里 `borderValue$side(..., boolean, ...)` 多了捕获
  `anyStyleDeclared` 的形参（确认新逻辑进包，没被内联掉）
- 包：`legado_app_3.26.111813_10108.apk`（19.5 MB）
- 注意：与上一包**同名同小时**（`3.26.111813`），只能按 versionCode 区分

### 出包校验（`3.26.111813` / versionCode 10106，P4-53）

- commit：`cf2286b`
- 单测：debug **729 / 0 / 0**、release **729 / 0 / 0**
  （+4 `BoxGroupTest`：分隔线自带首行不切卡、分隔线保持自己的几何、
  容器内多行外来盒递归分组、外来盒逃出容器则收手）
- 包：`legado_app_3.26.111813_10106.apk`

### 出包校验（`3.26.111801` / versionCode 10104，P4-51 / P4-52）

- commit：`27606ec`
- 单测：debug **725 / 0 / 0**、release **725 / 0 / 0**
  （+5：`BoxGroupTest` 的 `chapterEdges` 4 条、`EpubStructuredContentTest` 空盒子段往返 1 条；
  `EpubContainerNestedBoxTest` 的分隔线样本改成**真空段落** `<p class="fg"></p>`）
- 签名 SHA-256 `0e80dd0c…`（与历史包一致）
- dex 断言：`盒账本` ✓、`#EPUBP27` ✓、`盒尾收口` = 0（旧收口已移除，确认新码进包）
- 包：`legado_app_3.26.111801_10104.apk`（20.5 MB）

### 出包校验（`3.26.111800` / versionCode 10102，P4-49 / P4-50）

- commit：`3d8c142`
- 单测：debug **720 / 0 / 0**、release **720 / 0 / 0**
  （+18：`BoxGroupTest` 5 条、`EpubContainerNestedBoxTest` 7 条、
  `EpubContainerIdentityTest` 4 条、`EpubStructuredContentTest` 版本断言 1 条）
- 包：`legado_app_3.26.111800_10102.apk`（19.5 MiB，release/R8），
  `versionCode 10102`（> 已装 10100，可覆盖）
- 签名：`CN=legado local build`，SHA-256 `0e80dd0c…`，与历史包一致
- dex 断言：`盒组拆卡` / `盒页` / `#EPUBP26` 各 1
- 真机验证口径：
  1. 道诡异仙「制作说明」—— 卡片应是**一整块**（上下一体、四角圆角、段间不露底图），
     不再是每段一条横带；
  2. 缓存版本升到 `#EPUBP26`，第一次打开会重算这一章（**不需要**清缓存）；
  3. 若仍不对，AppLog 搜 `盒页`：正常应是 `角色={WHOLE=1, NONE=N}`；
     `WHOLE` 有多个且伴随 `盒组拆卡` ⇒ 分组仍被切碎，日志里每行的
     `盒=`（身份）、`首=/末=`、`左右=` 就是判据；一条都没有说明这一页的行没挂盒子。

### 出包校验（`3.26.111501` / versionCode 10100，P4-48）

- commit：`1bbded5`（+ 本条 PATCHES 与全角/输入框补丁的后续 commit）
- 单测：debug **702 / 0 / 0**、release **702 / 0 / 0**（+14 = 新增 `AuthorizationTest`）
- 包：`legado_app_3.26.111501_10100.apk`（19.5 MiB，release/R8），
  `versionCode 10100`（> 已装 10098，可覆盖）
- 签名：`CN=legado local build`，SHA-256 `0e80dd0c…`，与历史包一致
  （🔴 命令行必须带 `-PRELEASE_STORE_FILE/-STORE_PASSWORD/-KEY_ALIAS/-KEY_PASSWORD`）
- dex 断言：`WebDav 校验失败` 1、`www-authenticate` 2、`全角=` 1
- 资源断言：`webdav_auth_failed_password` / `_forbidden` / `_url` / `_code` 四条
  在 `resources.arsc` 里均有英文 + zh 两版
- 真机验证口径：
  1. 重填账号密码 —— 通过则设置页不再弹「验证失败」，随后「备份/恢复」可用；
  2. 仍失败时提示会**直接写明是哪一类**（密码错 / 403 无权限 / 地址非法 / HTTP 码），
     不再只有笼统一句；AppLog 搜 `WebDav 校验失败` 可看到 `code=`、
     `www-authenticate=`、`全角=`、`非ASCII=` 与账号（密码不落盘）；
  3. 坚果云：账号填**完整邮箱**，密码必须在「账户信息 → 安全选项 → 第三方应用管理」
     里生成**应用密码**，登录密码必然 401；URL 形如 `https://dav.jianguoyun.com/dav/`。

### 出包校验（`3.26.111500` / versionCode 10098，P4-47）

- commit：`8dad6d3`
- 单测：debug **688 / 0 / 0**、release **688 / 0 / 0**（+5 `BoxGroup.closingRows`、
  +1 `svgCover_withSrcOnly_stillProducesFullscreenImage`）
- 包：`legado_app_3.26.111500_10098.apk`（19.5 MiB，release/R8），
  `versionCode 10098`（> 已装 10096，可覆盖）；本包 `versionName` 跨了小时，可与前两包区分
- 签名：`CN=legado local build`，SHA-256 `0e80dd0c…`，与历史包一致
- dex 断言：`盒尾收口` 2、`图片未命中` / `图片按名兜底` / `图片封面兜底` /
  `结构化对账` 各 1；`Log;.println` 41 处（FqProbe 出口未被 R8 删）
- 真机验证口径：
  1. 凡人修仙传 / 道诡异仙 封面页 —— 应显示整页封面图，**且不再有「封面」两个字**；
  2. 道诡异仙「制作说明」—— 卡片下沿应有下边框 + 下圆角，且最后一个字到下沿留白
     ≥1em；logcat 搜 `盒尾收口`：改写过就会出现 `盒尾收口 页=N 行=… 末=false ext=0→44`；
  3. 若封面仍是占位图，logcat 必有三条之一：`图片未命中 src=…`（zip 里确实找不到这张图）、
     `图片按名兜底 …`（寻址已修好）、`图片封面兜底`（退到 OPF 封面）。

### 出包校验（`3.26.111423` / versionCode 10094，P4-45）

- commit：`977fa4c`
- 单测：debug **682 / 0 / 0**、release **682 / 0 / 0**（+1 = `EmptyAggregateGuardTest`）
- 包：`legado_app_3.26.111423.apk`（19.5 MiB，release/R8），`versionCode 10094`（> 已装 10092，可覆盖）
- 签名：`CN=legado local build`，SHA-256 `0e80dd0c…`，与历史包一致
- dex 断言：`结构化对账` / `章尾收口` / `跳过 异常` / `视图高=` 各 1；
  `Log;.println` 35 处（FqProbe 出口未被执行 R8 删掉）
- 真机验证口径：
  1. 道诡异仙「制作说明」——「参考：…」下面应出现 `版权声明：…` 与 `注：…` 两段，
     卡片下边框+下圆角闭合；整页仍是 1 页（这一章本来就短，下方是底图，不是漏排）；
  2. 若仍缺段，logcat 里必有 `结构化段落排版失败(#i …) 跳过 异常=…` ——
     直接给异常类名与消息，不用再猜。

### 出包校验（`3.26.111422` / versionCode 10092，P4-44）

- commit：`7d7b7bd`
- 单测：debug **681 / 0 / 0**、release **681 / 0 / 0**
- 包：`legado_app_3.26.111422.apk`（19.5 MiB，release/R8），`versionCode 10092`（> 已装 10090，可覆盖）
- 签名：`CN=legado local build`，SHA-256 `0e80dd0c…`，与历史包一致
  （🔴 出包命令行必须带 `-PRELEASE_STORE_FILE/-STORE_PASSWORD/-KEY_ALIAS/-KEY_PASSWORD`，
  否则 `signingConfigs` 整个不生效 —— 会静默出一个**未签名**的包，`assemble` 照样 SUCCESS）
- dex 断言：`结构化对账` / `视图高=` / `顶让=` / `边距=` / `排版对账` 各 1；
  `Log;.println` 27 处（FqProbe 出口未被执行 R8 删掉）
- 真机验证口径：
  1. 道诡异仙「制作说明」——卡片应整块留在同一页、上下边与圆角完整闭合；
  2. 「填充刘海区域」开关 ON —— 顶部不再出现一条主题底色，页面底色/出血图铺到
     物理顶端；页眉文字仍在挖孔下方；
  3. AppLog 里 `结构化对账` 应满足 `视图高 ≈ 屏幕高`、`页=1`；若仍不对，按 §73⑤ 的顺序判读。

### 出包校验（`3.26.111418` / versionCode 10090，P4-43）

- commit：`43e0388`
- 单测：debug **681 / 0 / 0**、release **681 / 0 / 0**（新增 `EpubBoxSpacingTest` 2 条）
- 包：`legado_app_3.26.111418.apk`（19.5 MiB，release/R8），`versionCode 10090`（> 已装 10088，可覆盖）
- 签名：`CN=legado local build`，SHA-256 `0e80dd0c…`，与历史包一致
- dex 断言：`classes3.dex` 命中 `结构化对账` / `排版对账` / `优化渲染=` / `刘海=` 各 1；
  `Log;.println` 26 处（FqProbe 出口未被执行 R8 删掉）
- 真机验证口径：
  1. 道诡异仙「制作说明」——卡片上下边与背景应完整闭合；若仍缺，看 AppLog 里
     `结构化对账` 那一条：`失败>0` = 排版丢段（另有段级栈）；`页>1` = 本来就分了两页；
     `首>0 末=0` = 盒子仍未闭合；`优化渲染=true` 而内容缺 = 按行裁剪那条仍需再查；
  2. 开关「填充刘海区域」——正文左右让开挖孔，而页面底色/出血图**不再**跟着缩；
     开关立即生效（不必旋转屏幕）；
  3. 关掉再打开开关，日志 `刘海=` 的值应跟着变（0/0 ↔ 实际挖孔宽度）。

## 大改守则（新增补丁时）

1. 改动落 commit 后**立即**在本文件登记，不攒批
2. 书源端有配套改动的，在对应条目写明联动键/函数名，两边一起发
3. 出包后 dex 断言必跑（R8 可能删/改符号）
4. 改 `setConfig`/`Config` 时对照上游原始行为：本文件记录的差异即全部已知 deviating 点，无记录 = 与上游一致

## 评估记录（无补丁）

### 2026-10-28 自动上报进度 —— 结论：引擎零改动

需求「进度自动上传番茄」最终**没有产生引擎补丁**，留档防重复调研：

- 引擎原生 `SourceCallBack`（SAVE_READ/START_READ 等事件 → 书源 `contentRule.callBackJs`，
  需 `eventListener:true`）可用但未采用——书源正文管线自身已具备每章静默推送
  （`build_source.py` 正文 JS 的 fqProgressPush 段：每章一次 + 首推防回退保护），
  引擎回调反而多一套生命周期要管。
- 若未来需要「不取正文也能感知换章」（如听书/纯跳转场景），再启用 SourceCallBack 方案。
- 书源侧新开关 `push_off`（只关推送，保留拉取/书架卡），与 `sync_off`（整体关闭）并存。

### 71. `B5-fix` 番茄一键同步后进书报 UNIQUE 2067 + 空目录

- **commit**：`a28d7ef`

- **文件**：`app/src/main/java/io/legado/app/help/BookshelfSync.kt`（sync() 内 3 处）
  + 书源生成器 `.workbuddy/tools/legado/build_source.py` + 交付 `书源交付/番茄小说-开源阅读书源.json`
- **现象**：番茄一键同步书架提示成功，但点书进阅读器报「初始化数据失败
  `UNIQUE constraint failed: books.name, books.author`（2067）」，目录空白，书架卡片作者/书源信息残缺。
- **根因（三段连锁，全部出自 B5 裸 insert）**：
  1. 番茄 silent 同步路径按设计「0 搜索请求」（`_test_sync_shelf.js:296` 契约），只用 multidetail
     自带 author；缺作者的书以 `author=""` 入架。
  2. B5 insert 时**没设 `tocUrl`** ⇒ `ReadBookViewModel.initBook` 见空走 `loadBookInfo`，
     `BookInfo.analyzeBookInfo` 因 `book.author.isEmpty()` 把作者回填成详情页真实作者。
  3. 若库里已有同 `name+真实作者` 的书（之前正常入架），`loadChapterListAwait` 里的
     `appDb.bookDao.update(book)` 撞 `unique(name,author)` ⇒ 2067，目录加载中断。
- **修复**：
  - 新书入架**必设 `tocUrl = bookUrl`**（番茄目录规则用 bookUrl 提取 book_id，等价且不再触发详情页补全）。
  - 查重三级：`getBook(bookUrl)` → `(name,author)` → **`getBookByOrigin(name, source.getKey())` 兜底**；
    缺作者时不再重复入架。
  - 二次同步自愈：已入架书若 `tocUrl` 空则补 `bookUrl`；若云端这次带了作者而本地空则回填；
    两处都 `runCatching`（防另一本同名书占着唯一键）。
- **书源侧同步补作者（用户要求「缺的同步时就去获取，改书源」）**：
  - `fq_exportShelf` 内 `if (!silent && !it0.author)` → `if (!it0.author)`：silent 也收集缺作者书。
  - 批量接口 `fqBatchAuthors`（multi-detail/v1 签名 GET，1 请求 ≤200 本约 1.5~2s）对两条路径都开；
    **逐本搜索 + all_items 两个慢兜底仍只留剪贴板路径**（`if (!silent)` 门禁），
    所以 silent 保住「0 搜索」速度契约——141 本只多 1 个签名 GET 就带全量作者。
  - 设备凭证 `fqDeviceFor()` 复用正文脚本 source 变量 / fqDevS 30 天缓存，真机可取，无需额外登录。
  - 作者仍写 `fqAuth_<book_id>` 90 天缓存，二次同步零请求。
- **🔴 关键约束**：
  - silent 只走批量接口，**不加逐本搜索**（否则 141 本拖成几十次搜索）；漏网留空由引擎侧进书时补。
  - `ShelfBookItem` 逐字段 `@SerializedName` 保持不变（R8 防丢键）。
- **验证**：`assembleAppDebug` 编译（JDK17）；`node _test_sync_shelf.js` **55 pass / 0 fail**
  （新增场景 13：silent + 设备凭证 → 1 次批量请求补作者、0 搜索、0 all_items、书乙书丙作者来自批量接口；
  原场景 12 silent 无凭证仍 0 搜索）。真机复测：番茄一键同步后进书不报 2067、目录非空、
  作者/书源信息正常（同步即带作者，不等二次）；二次同步零重复。
- **书源联动**：`build_source.py` 已重新生成书源 JSON（480306 bytes），装机需导入新书源。
