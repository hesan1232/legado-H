# legado-E：P1 收尾 + P2 任务清单（商量稿）

- 依据：《Reeden渲染管线逆向分析.md》v2、《Reeden渲染管线REA深挖v3.md》、《迁移问题清单与深挖.md》§八
- 新增输入：`D:\webProgram\project\legado-Archive-main`（Lyc fork 延续版，含完整自研 EPUB 引擎）
- 日期：2026-10-30
- 定位：只列**还没做的**，已完成的 A0-A6 不重复

---

## 一、三份文档的条目对账（哪些已落地、哪些空着）

| 条目 | 现状 | 落在哪个批次 |
|---|---|---|
| P0-1 letterSpacing API<35 补偿 | ✅ A1 已修 | — |
| P0-2 簇切分复用 `measureTextSplit` | ✅ A1 已修（并加 ZWJ/RI 归并） | — |
| P0-3 占位符原子化 | 🟡 未原子化，但实测无害（`袮`/`꧁` 非标点，不进禁则、不加间距） | 降级为观察项 |
| P0-4 行文本↔章节偏移守恒 | ✅ A1 写成断言；A5 对齐只改列坐标 | P2 需重新断言 |
| P1-1 `ZhLayout` 替换点 | ✅ A3/A5 完成，三态枚举 | — |
| P1-2 禁则表不全 | ✅ A4 完成（闭 35 / 开 18，码点表） | — |
| P1-3 `BREAK_MORE_CHAR` 边界 bug | ✅ A3 未移植该逻辑 | — |
| P1-4 `exceed()` 移除 | ✅ A5 完成，改 `checkLineWidth` | — |
| P1-5 双页悬挂 | ✅ A6 完成（双页 `hangLimitEm=0`） | — |
| §8.2 bearing 缓存 | ✅ A2 完成（`PunctMetrics` + 缓存） | — |
| G-1 `UP_CONFIG` 数字语义 | ✅ 已核：`layoutMode` 走 `arrayListOf(5)` 全量重排 | — |
| G-2 缓存键 `layoutVersion` | ☐ 未做（Legado 无磁盘排版缓存，P2 才需要） | **P2** |
| G-4 协程取消点 | ✅ A5 完成（`tick` 每 256 簇） | — |
| G-5 页码变化提示 | ✅ A6 完成（updateLog） | — |
| **P2-1 `EpubFile` 静默修改五处** | ☐ 未做 | **P2** |
| **P2-2 迷你 CSS 级联** | ☐ 未做 | **P2** |
| **P2-3 主题/颜色与 `TextColumn` 冲突** | ☐ 未做 | **P2（必须与 P2-4 同批）** |
| P3-1 脚注数据流 | ☐ 未做 | P3 |
| §8.3 `TextMeasure` 拆件回收 | 🟡 骨架未用（测量走 `getTextWidths` 一次成表，够快） | 观察，不动 |

**结论**：三份文档给 P1 的条目已全部落地（A0 除外）。剩下的都是 **P2 的新增面** + P1 的**真机验收**。

---

## 二、P1 收尾：还剩 5 项，其中 2 项是真的

| # | 项 | 为什么不能跳过 | 成本 |
|---|---|---|---|
| **P1-α** | **真机 5 项回归**：长按选择命中 / 双页右缘 / 搜索跳转 / TTS 偏移 / 墨水屏刷新 | 压缩改的是**列坐标**，这五项都消费列坐标。这是 P1 唯一还有真实风险的区域，过了才能冻结引擎 | 20 分钟 |
| **P1-β** | **`setTypeHtml` 没吃精排** | 它走 `StaticLayout` + `justifyHtmlLine`，与正文两套对齐/断行并存。当前只影响 `<usehtml>` 段落（书源富文本），但 **P2 结构化后 HTML 段会成主体** —— 那时这个缺口就是主矛盾 | 半天~1 天 |
| P1-γ | 回归环境补 `lupa` | `_verify_comic.py` 常年报红（`No module named 'lupa'`），真红会被当成噪声忽略 | 10 分钟 |
| P1-δ | A0 截图基线 | TODO 里记的 `_ab_screenshot.py` **实际不存在**，记录不实。真机验收已改用心跳日志+人眼，脚本价值下降；但如果要做 P2 的"书籍 CSS 生效"验收，截图对比仍然最快 | 半天（可选） |
| P1-ε | `gap=0.0785em` 魔数校准 | `PunctMetrics.GAP_EM` 是上游拍脑袋值，从未用截图校准。当前表现正常，校准收益小 | 观察 |

**建议**：`P1-α` 必做（20 分钟）；`P1-β` 建议在 P2 之前做掉，因为它和 P2 的结构化入口是同一块代码，合并做更省；`γ` 顺手；`δ/ε` 先记着。

---

## 三、legado-Archive-main 给了什么（这是本次最大的新增输入）

### 3.1 它做了什么

`EpubFile` 480 → 2625 行，新增 `epubcore/` 一整套（约 8000 行）：

```
epubcore/
├ archive/   EpubArchive / EpubPath / ZipEpubArchive        ← 资源读取（46 行）
├ pkg/       OPF 解析                                          ← 已有等价物
├ style/     EpubCss(465) + EpubStyleComputer(569)
│            + EpubComputedStyle(201) + EpubStyleValue(21)   ← ★ 可直接移植
├ font/      @font-face → Typeface                            ← 可选，价值高
├ layout/    分页产物模型（EpubCorePage/Fragment）
├ web/       WebView 离屏测量（EpubWebLayoutSession 1586 行）
└ selector/  选区块几何（EpubSelectionGeometry 等）
```

### 3.2 关键发现：它的路线和我们**相反**

它把整章**外包**给原生引擎：

```
EpubFile.getContent → 返回占位符 <epub-native data-href=... />
TextChapterLayout.setTypeNativeEpubLayout → 填 TextPage.epubNativeCommands
TextPage.extractNativeText() → 从绘制命令**反推**文本
```

代价直接写在 `TextPage.kt:429-460`：为了给 TTS/搜索用，它得从 `EpubTextRun` 列表**猜**文本 —— 换行靠 `abs(baseline差) > size*0.55`，空格靠 `gap > size*0.18`。这是启发式，会漂。

**这正好反证了我们 P0-4 守恒不变式的价值**：我们保持"文本 → 布局"单向，文本永远是真的；它为了完整 CSS，把文本降级成几何的副产品。

### 3.3 它没有做 CJK 精排

全仓 grep `禁则|kinsoku|panc|挤压|悬挂` = **0 命中**。它是"浏览器迷你版"（CSS 语义），不是"中文排版引擎"。**它的 L5 是空的，我们的 L5（P1）是满的** —— 两者互补，不重叠。

### 3.4 可移植资产清单（关键：依赖极干净）

`style/` 四文件 + `EpubPath` = **1302 行**，外部依赖只有：

```
android.graphics.Color · org.jsoup.nodes.Element · java.util.IdentityHashMap · java.util.Locale
```

能力实测：

- **选择器**：直接交给 jsoup `is()` / `select()`（后代、子、类、id、属性、伪类全部白送，不需要自己写匹配器）
- **特异度**：`selector.cssSpecificity()`，四段比较 `sourceRank > specificity > ruleOrder > declarationOrder`
- **`!important`**：有（`sourceRank + 2`，rule important 压 inline 非 important，符合 CSS 规范）
- **简写展开**：`font` / `margin` / `border` / `border-radius` / `background` / `list-style` / `text-decoration`
- **`@font-face`**：独立解析（`parseFontFaces`）
- **多看专用**：`duokan-text-indent` 已直接归一为 `text-indent`
- **属性白名单**：约 70 项，含我们 P2 需要的全部（`text-indent`/`text-align`/`line-height`/`font-*`/`margin`/`page-break-*`）

---

## 四、P2 路线：三个选项

### 选项 A：照搬 Archive 的全量外包

把 `epubcore` 整体移植，EPUB 走原生命令渲染。

- ✅ 一次拿到：真表格、浮动绕排、背景边框、@font-face、竖排基础
- ❌ **与 P1 精排不兼容**：命令列表渲染里没有禁则/挤压/中西间距，等于把 A3-A6 在另一条管线里重写一遍
- ❌ 文本位置靠几何反推（3.2），TTS/搜索/笔记/进度全部建立在启发式上
- ❌ 移植面 8000 行 + `EpubFile` +2145 行 + 独立 `EpubReadView`（2216 行）
- **判定：不做**

### 选项 B：只借 L2/L3，保留 `TextColumn` 骨架（推荐）

```
jsoup DOM（现有）
  → EpubCss + EpubStyleComputer（移植，1300 行）
  → EpubParagraphBuilder（新写）：Element 树 → List<StyledParagraph>
  → setTypeText 的结构化入口：段落 → LineSpec → 现有精排（A3-A6 原样吃）
```

- ✅ P1 精排成果 100% 复用，不需要重写
- ✅ 文本仍是一等公民（P0-4 守恒可继续断言）
- ✅ 搜索/TTS/选择/进度/笔记**零改动**
- ✅ A5 的 `applyRuns`（按段 drawText）正好接住"结构化后一行多 run"
- ❌ 表格/浮动/整页图仍做不了（留 P3/P4，与 Archive 的差距保留在这几项）
- 移植面：**1302 行 + 新写约 600~900 行**

### 选项 C：自研迷你 CSS（原 TODO 计划）

- ✅ 代码全在自己手里
- ❌ 重复造轮子（Archive 的 `EpubCss` 已处理简写展开、特异度、`!important`、`@font-face`、多看专用属性）
- ❌ P2-2 文档里点出的"级联陷阱"，Archive 已经解过
- **判定：只在 B 的移植出现许可问题时才退回**

---

## 五、P2 任务清单（按选项 B 展开）

| # | 任务 | 交付物 | 验收 |
|---|---|---|---|
| **P2-0** | 路线定稿 + 灰度开关 | `AppConfig.useStructuredEpub`（默认关）；`LayoutMode` 之外的第二维开关 | 开关关闭时行为与当前**逐字节相同** |
| **P2-1** ✅ | 移植 CSS 层 | 已落地 `model/localBook/epubcss/`（5 文件 1672 行，包路径与本文不同，理由见 §八） | 单测 81 项：特异度 12 / `!important` 4 / 简写 9 / 别名 4 / 伪类 3 / 路径 13 |
| **P2-2** | `EpubParagraphBuilder` | Element 树 → `List<StyledParagraph>`：`p/h1-h6/div/blockquote/li/br/hr/img/table` 分类；块级合并、行内样式收成 run | 单测：3 类真实 EPUB 的 DOM 夹具 |
| **P2-3** | 结构化章节内容格式 | `EpubFile.getContent` **在压平之前**分叉（P2-1 文档要求）；输出带 `layoutVersion` 的结构化文本（保留 `<img class>`、`<style>` 不进正文） | 章节缓存里能 grep 到 `duokan-` 与 `class=` |
| **P2-4** | 结构化排版入口 | `TextChapterLayout.setTypeStructured`：段落 → `LineSpec`（**走 `preciseSpecs`**，吃 A3-A6） | 同一本多看书，段落缩进/居中/段距与多看官方一致；心跳日志仍出 `[precise]` |
| **P2-5** | 守恒断言（P0-4 在结构化下） | 段落文本拼接 + `\n` == 原章 `getContent()`；写成 DEBUG 断言 | 逐字节 diff == 0；TTS 朗读全文一致 |
| **P2-6** | 书籍样式优先三态 | 跟随书籍 / 跟随设置 / 混合（对齐&缩进跟书籍，字号跟设置）—— 对标 `ReaderLayoutSource` | 三态各跑一本多看书 |
| **P2-7** ✅ | 多看类名映射 | `EpubDuokanCompat`：合成样式表（居中/零缩进）+ `duokan-bleed` 边掩码 + `imageKind`/`role`；`EpubParagraph` 加 4 字段，落盘升 `#EPUBP2` | 单测 15 项（含 §2.1/§2.2 真实原文夹具）；**真机仍需验** |
| **P2-8** ✅ | **B4 图片内联 style** | 结构化专用 `setTypeStructuredImage`：出血/独占页/百分比宽度/自然尺寸四级决策，图标不再丢弃；老 `setTypeImage` 未改 | 单测覆盖决策分支；行内图（TEXT 正文内图标）留 P3 |
| **P2-9** | 性能与快绘制回归 | 结构化后 Html 列变多 → 快绘制判据（`onlyTextColumn`）会成片失效。用 A5 的 `runStarts` 按段绘制兜底；测 10 万字章节首排 < 800ms | GPU 过载线翻 50 页无掉帧 |

### P2 里明确不做的

- 真·表格布局（`EpubLayoutEngine.layoutTableNode` 那套）→ P3/P4
- 浮动绕排 / 首字下沉（要改行模型，引入"行内可用区间"）→ P4
- 竖排（REA v3 §1.4 确认 Reeden 有独立子系统和降级路径）→ 只做 `writing-mode` **识别 + 降级提示**，不做真竖排
- 完整 CSS 盒模型（flex/grid）→ 永不做

---

## 六、建议顺序

```
第 1 步（20 分钟）  P1-α 真机 5 项回归 → 过了就冻结引擎
第 2 步（半天）     P1-β setTypeHtml 接精排（与 P2-4 同块代码，先做省一次改）
第 3 步（2~3 天）   P2-1 移植 CSS 层 + 单测（这一步零风险，纯新增）
第 4 步（3~5 天）   P2-2/P2-3/P2-4 打通最小闭环：一本多看书能按书籍缩进/居中排版
第 5 步（2 天）     P2-5 守恒断言 + P2-6 三态 + P2-9 性能
第 6 步（2~3 天）   P2-7 多看类名 + P2-8 图片样式
```

**关键判据（贯穿 P2）**：
1. 任何时刻关掉 `useStructuredEpub`，行为必须与当前**逐字节相同**
2. 结构化不得插入/删除任何字符（P0-4）
3. `layoutVersion` 改一次 +1，否则用户升级看不到变化

---

## 七、已拍板（2026-10-30）

| 决策点 | 结论 |
|---|---|
| P2 路线 | **选项 B：只借 L2/L3**（移植 `EpubCss` + `EpubStyleComputer` + `EpubComputedStyle` + `EpubStyleValue` + `EpubPath` = 1302 行），保留 `TextColumn` 骨架，精排原样复用 |
| P1-β（`setTypeHtml` 接精排） | **并进 P2-4**，不单独立项（与结构化入口是同一块代码） |
| 执行顺序 | **先 P1-γ**（回归环境），再 P1-α 真机回归，然后进 P2 |

### P1-γ 实际处理记录

- `lupa` 装进**回归专用解释器** `C:\Users\hesan\.workbuddy\binaries\python\envs\default\Scripts\python.exe`（此前误装到 `versions\3.13.12`，两者 site-packages 不通用 —— 这是"install 成功但仍报缺包"的根因）
- `_verify_comic.py` 在线模式的 D0 依赖 7 张 CDN 图（`byteimg`，URL 带 `x-expires` 签名），实测统一 **403**，与代码无关
- `_run_all_regress.py` 新增 `OFFLINE_ARGS = {"_verify_comic.py": ["--offline"]}`：回归跑离线（结构/替换/解密链路全验），真实 md5 校验仍可手动 `python _verify_comic.py`
- 顺带记录一个判读坑：`python x.py | tail -6; echo $?` 取到的是 **tail** 的退出码，会误判"失败却 exit 0"。用 `PIPESTATUS` 或重定向后单独取

---

## 八、P2-1 施工记录（2026-10-30 完成）

### 8.1 落地清单

| 文件 | 行数 | 职责 |
|---|---|---|
| `model/localBook/epubcss/EpubPath.kt` | 72 | zip 内相对路径规范化/解析（`..` 不越根、`%20` 解码、fragment 分离） |
| `model/localBook/epubcss/EpubStyleValue.kt` | 38 | 四段优先级比较 `sourceRank > specificity > ruleOrder > declarationOrder` |
| `model/localBook/epubcss/EpubComputedStyle.kt` | 244 | 计算样式数据模型 + 枚举；含 `isBlockLevel`/`isHidden`/`fontFamilyList` |
| `model/localBook/epubcss/EpubCss.kt` | 632 | 规则/声明解析、8 种简写展开、`@media` 内联、特异度、伪类规整 |
| `model/localBook/epubcss/EpubStyleComputer.kt` | 686 | 继承 + 标签默认 + 规则 + inline 四级合成；`EpubColor` 纯 Kotlin ARGB |

单测：`app/src/test/java/io/legado/app/model/localBook/epubcss/`（786 行 / 81 项）。

### 8.2 与原清单的两个偏差

1. **包路径** `provider/css/` → `model/localBook/epubcss/`。CSS 解析是**内容层**（由 `EpubFile` 与 P2-2 的
   `ParagraphBuilder` 消费），provider 是绘制层；依赖方向必须 `provider → model`，否则解析层反过来依赖绘制层。
2. **测试规模** 从"12+4+8+1"扩到 81 项。原因是移植过程中单测**抓出了 3 个原版 bug**（§8.4），
   以及文档更新带来白名单扩充，都需要用例钉住。

### 8.3 相对 Archive 原版的 7 处改动（源码里标了 §移植差异 ①~⑦）

| # | 改动 | 为什么必须改 |
|---|---|---|
| ① | 多看私有属性走别名表：`duokan-text-indent` / `duokan-text-decoration-color` / `reeden-page-break-after` | 原版只硬编码了第一条，另两条在真实书里出现 |
| ② | **伪类不再一律剥掉**：伪元素整条作废，jsoup 支持的结构伪类保留 | 原版把 `p:first-child{text-indent:0}` 剥成 `p` ⇒ **全段不缩进**；`p::before` 剥成 `p` ⇒ 装饰规则套正文 |
| ③ | 去 `android.graphics.Color`，自写 `EpubColor` | 不斩断 Android 依赖，这套代码在 JVM 单测里直接 `Method rgb not mocked`，等于**无法被测试钉住** |
| ④ | 特异度 tag 计数排除 `[attr]` | 原版 `[class]` 算 11（正确 10），`p[class]` 与 `p.c` 会平手而随机翻盘 |
| ⑤ | `font-family` **保留整条 fallback 链** | 多看模板写 `DK-SONGTI, 方正宋三, serif`；原版只取第一个 ⇒ 本机没有 `DK-SONGTI` 就静默回退默认字，且极难排查 |
| ⑥ | `extractCssColor` 按值列表判定 | 原版 `startsWith("#")` 返回整串 ⇒ `background:#fff url(x) no-repeat` 的颜色变整串 |
| ⑦ | `rem` 判定提到 `em` 之前 | `"1rem".endsWith("em")` 恒真 ⇒ **rem 分支永远走不到**，所有 `rem` 长度静默变 0 |

### 8.4 三个原版 bug（全部由本轮单测抓出，非我们引入）

上面 ⑥⑦ + `EpubPath.decodePath` 的 `URI(null,null,path,null).path`（把 `%` 当字面量再转义，
`%20`→`%2520`，解回来仍是 `%20`，**等于没解码**；改 `URLDecoder` 并把 `+` 先换 `%2B`）。

> 这三个都是"看着能跑、只在特定书里静默出错"的类型。它们能被抓出来，正是因为 ③ 让这层
> 能在 JVM 里跑单测 —— 移植时先斩依赖、再写用例，顺序不能反。

### 8.5 白名单按新文档扩充（26 项）

依《多看兼容机制规格与迁移映射.md》§5.2/§6.1 补：`writing-mode`(+`-epub-`/`-webkit-`)、`text-orientation`、
`text-combine-upright`、`glyph-orientation-vertical`、`text-emphasis`(±style/position/color)、
`break-before/after/inside`、`orphans`、`widows`、`hanging-punctuation`、`text-align-last`、`text-justify`、
`line-break`、`word-break`、`overflow-wrap`/`word-wrap`、`ruby-font-family`/`ruby-font-size`。

**判据**：多看制书模板里的惯例类（`duokan-note`/`duokan-olist`/`duokan-float-left`/`duokan-center`…）
**没有私有属性**，全靠标准 CSS 生效 —— 白名单漏一个，那批书就塌一块。反之
`duokan-drop-caps-style` 与 `vertical-align: duokan-middle-line` 文档明确"Reeden 也不识别"，
按噪音丢弃（首字下沉照 Reeden 走标准 `float:left`）。

### 8.6 验证

- 单测 **130 项全绿**（新增 81 + 既有精排 41 + 工程 8），零失败
- 书源全量回归 **90/90 OK_ALL_GREEN**（本批纯新增，预期零影响，作为"没碰坏别处"的证明）
- 编译：`:app:compileAppDebugKotlin` 通过（构建命令必须带 `JAVA_HOME=jdk-17` + `GRADLE_USER_HOME` 在 D 盘）

### 8.7 P2-1 明确没做（后续批次）

- `@font-face` 解析 + **IDPF/Adobe 字体解混淆**（新文档 §6.2 点名的"容易被漏的必做项"）→ 归 P2-2 前的 font 层
- Block 划分（`EpubParagraphBuilder`）→ P2-2
- `EpubFile.getContent` 在压平前分叉 → P2-3
- 排版接线（`setTypeStructured`，含 P1-β 的 `setTypeHtml`）→ P2-4

---

## 九、P2-2 / P2-3 / P2-4 / P2-5 / P2-6 / P2-9 施工记录（2026-10-30 完成）

六个批次一起落地（P2-2 分块 → P2-3 落盘 → P2-4 接线 是一条不可切的链，
P2-5/6/9 只是给这条链加断言、加维度、加基准），补丁台账见 `PATCHES.md` #19。

### 9.1 落地清单（新增 6 文件 1133 行 / 改 7 文件 628 行 / 单测 6 类 86 项）

| 批次 | 交付物 | 状态 |
|---|---|---|
| P2-2 | `EpubParagraph`(117) + `EpubParagraphBuilder`(422)：块级分类 p/h1-6/div/blockquote/li/br/hr/img/table，空白折叠，runs 收行内样式 | ✅ |
| P2-3 | `EpubStructuredContent`(219) 行式编解码 + `EpubFile.getStructuredContent` 在**压平之前**分叉 + `BookHelp` 缓存三方法 + `StructuredContentLoader` | ✅ 缓存里能 grep 到 `duokan-` 与 `class=` |
| P2-4 | `TextChapterLayout.setTypeStructured`（走 `preciseSpecs`，吃 A3-A6）+ `setTypeText` 加 `alignMode`/`applyParagraphSpacing`/`indentChars`（P1-β 的 `setTypeHtml` 一并覆盖） | ✅ |
| P2-5 | `EpubConservation`(218)：删空白后逐码点对账 + `blockDelta < 0` 单列 `suspicious` | ✅ 单测 15 项 |
| P2-6 | `EpubLayoutSource`(74)：BOOK / SETTINGS / MIXED，派生 `useBookFlow`/`useBookSpacing`/`cacheTag`；缓存 key 加三态+缩进+对齐 | ✅ 单测 13 项 |
| P2-9 | `EpubPerformanceTest`(4 项)：10 万字 build/encode/decode 基准 + 规模翻倍耗时比 | ✅ 文本翻倍 1.66x |

### 9.2 与原清单的偏差

1. **包路径**：`provider/css/` → `model/localBook/epubcss/`（同 P2-1，理由：内容层不能反向依赖绘制层）
2. **P2-3 不保存「未压平的 HTML」而保存已算好的段落**：压平后重算需要 zip 里的 CSS 资源 +
   当前字号，前者依赖 `EpubFile` 实例存活、后者随心随字号变化。落 `EpubParagraph` 后
   排版侧只剩反序列化，既不依赖 zip 也不反复重解析
3. **P2-4 不新增 `setTypeHtml` 路径**：`setTypeText` 加三个默认参数即覆盖，避免两套几乎相同的循环
4. **P2-5 不写成 `assert`**：DEBUG `assert` 会在用户的 debug 包里崩，改成 `AppLog.put` 记
   `BROKEN`/`suspicious`，真机可捞日志，不影响出书

### 9.3 本轮抓出的 8 个逻辑问题（都是「测试全绿但真机出错」型）

| # | 问题 | 症状 | 修法 |
|---|---|---|---|
| 1 | `toDisplay()` 兜底 Block | 正文被切成一行一段 | 标签默认层给 `inlineTags` 补 `display:inline`（可被作者覆盖） |
| 2 | 伪类一律剥除 | `p:first-child` 剥成 `p` ⇒ 全段不缩进 | 伪元素整条作废、结构伪类保留、动态伪类丢弃 |
| 3 | 章节标题画两遍 | `delTag` 默认 0 ⇒ `<h1>` 不删，结构化路径不过 `removeSameTitle` | `dropDuplicatedTitle`（只认完全相同/差异全标点） |
| 4 | 老书手工全角空格缩进叠成 4 字 | 作者已用 `　　` + CSS 再给 2em | builder 先去前导全角空白 |
| 5 | 居中段整体右移 1 字 | `withIndent` 给居中段也拼全角空格 ⇒ `desiredWidth` 大 2 字 | 居中段零缩进 |
| 6 | 守恒假 BROKEN | 克隆残留 `<style>/<script>/<title>` | `clone.select("style, script, title").remove()` |
| 7 | 切开关/改设置排版不变 | 缓存 key 只有字号 | `cacheSuffix` 四维：字号+三态+缩进+对齐 |
| 8 | `decode` 单条坏数据炸整章 | `EpubParaType.valueOf` 抛异常 | 单条 `runCatching` 跳过（`align` 更宽：无效值退化成默认，不丢段——丢段=丢正文） |

### 9.4 验证

- 单测 **167 项全绿**（`EpubCss`42 / `EpubParagraphBuilder`37 / `EpubStyleComputer`26 /
  `EpubStructuredContent`17 / `EpubConservation`15 / `EpubLayoutSource`13 / `EpubPath`13 /
  `EpubPerformance`4），`failures=0 errors=0`（读的是 `test-results/testAppDebugUnitTest/*.xml`，
  不靠控制台输出猜）
- 书源全量回归 **90/90 `OK_ALL_GREEN`**
- 编译：`:app:compileAppDebugKotlin` + `:app:testAppDebugUnitTest`（flavor 是 `app`，不带会找不到任务）
- 🔴 未做真机验证：`useStructuredEpub` 默认 **false**，关掉时压平路径逐行未动
  （`setTypeText` 三个新参默认值 = 旧行为）；开开关后的真机项目见 §9.5

### 9.5 留给真机的校验项（开关打开后）

1. 多看制书：段落缩进/居中/段距与多看官方一致；心跳日志仍出 `[precise]`
2. 标题只出现一次（不是 `displayTitle` + 正文 h1 两次）
3. 图注/插图（`duokan-image-*`）→ 属 P2-7，本批不保证
4. 改字号/切三态/改缩进后**排版立刻变**（验 §9.3 第 7 条的缓存桶）
5. 10 万字章节首排 < 800ms、连翻 50 页不掉帧（P2-9 单测只证明算法近线性，
   GPU 侧没测）

### 9.6 下一步

- **P2-7 多看类名映射**（附录 C 的表）+ **P2-8 图片内联 style**：这两项必须一起做，
  否则插图版书籍（《诡秘之主》类）图片出边、图注居中都不对
- 之后才是 P3/P4（真表格、浮动绕排、首字下沉、竖排降级提示）

---

## 十、P2-7 多看类名 + P2-8 图片样式（2026-10-30 完成）

### 10.1 落地清单

| 层 | 文件 | 内容 |
|---|---|---|
| 识别 | `epubcss/EpubDuokanCompat.kt`（新） | 合成样式表（`SYNTHETIC_CSS` 14 条）+ `bleedEdgesOf`/`bleedEdgesOfStyles` + `imageKindOf`/`paraRoleOf`/`widthPercentOf` |
| 模型 | `epubcss/EpubParagraph.kt` | `imageKind`/`bleedEdges`/`widthPercent`/`role`；枚举 `EpubImageKind`(5)/`EpubParaRole`(3)；派生 `isBleed`/`needsOwnPage`/`isCaption` |
| 分块 | `epubcss/EpubParagraphBuilder.kt` | `BlockCtx` 带 role/bleed 继承；`classChainOf` 祖先 class 链；图题/图注贴图留白（0.1em） |
| 级联 | `epubcss/EpubStyleComputer.kt` | `collectRules` 前置合成规则（同特异度作者赢） |
| 落盘 | `epubcss/EpubStructuredContent.kt` | P 行 12 → 16 字段；`HEADER` `#EPUBP1` → `#EPUBP2` |
| 排版 | `TextChapterLayout.kt` | `setTypeStructuredImage`：四级宽度决策 + 分页 + 垂直居中 + 出血线定位 |

### 10.2 四条硬约束（都是「测试全绿但真机错」型）

1. **级联位置决定成败**：合成规则必须排在作者规则**前**。反了 → 书里对图注的定制全失效；
   若改用标签层写死 → `p{text-indent:2em}` 反过来压过图注的零缩进，图注整体右移 2 字
2. **`duokan-bleed` 取值是拼接串**（`lefttopright`），`split` 解析必然失败。
   本条由单测直接抓出（第一版就是 split，5 个用例里 2 个红）
3. **出血声明在容器、图片是后代**：只查 `<img>` 自身永远为 0 —— 必须块栈继承或祖先 class 链
4. **章末独占页图不换页**：`prepareNextPageIfNeed()` 会无条件开新页，不加 `hasMore` 判断
   会在章末多一张空白页

### 10.3 与压平路径的分工（P2-8 的关键取舍）

| 场景 | 压平路径（`setTypeImage`） | 结构化路径（`setTypeStructuredImage`） |
|---|---|---|
| 实现 | 一个函数三分支，真机校准过 | **另写一份**，老函数一字节不动 |
| 出血图 | 不支持（会出边） | 按 `bleedEdges` 越过页边距，`EDGE_TOP` 时 `lineTop = 0` |
| 图集单元 | 普通图 | 独占页 + 垂直居中 |
| 宽度百分比 | 只在书源 `<img,{"width":…}>` 选项里支持 | 读 CSS `width:60%`（`Percent` ×100） |
| 图标级小图 | 行内占位字符 + `ImageColumn` | 自然尺寸单独一行、无段距（**真行内图归 P3**） |
| 章末空白页 | 靠 `isSetTypedImage` 标志间接避免 | 显式 `hasMore` |

### 10.4 验证

- 单测 **189 项全绿**（`tests=189 failures=0 errors=0`，读 `test-results/testAppDebugUnitTest/*.xml`）
- 新增用例钉住的真机症状：图集单元被当普通图、图注缩进 2 字、卷首图不出边、
  出血退化成普通图、落盘版本没升导致「改了代码真机没变」
- **未做真机验证**：本批只到单测 + 出包，真机 3 项（见 §10.5）

### 10.5 留给真机的校验项

1. 《诡秘之主》插图版（`D://Download//《诡秘之主》插图版（含番外）.epub`）：
   卷首出血图顶到状态栏、左右到屏幕边、下一页恢复版式
2. 同一本书图集章：每张图独占一页、图题在图上方居中、图注在图下方居中且**不缩进**、
   字比正文小
3. 阅读器「图片样式」三档各验一张：单图（竖直居中独占页）/ 撑满（宽度=版心）/
   文字（正文模式下的图标）
4. 章末以独占页图结尾的章节：**不能多出空白页**
5. 切换本书样式三态后图注/出血仍正确（验落盘 `#EPUBP2` 缓存桶）

### 10.6 怎么在真机上打开这个开关

> **已过时（2026-10-30 起）**：设置入口已做，见 §11.1。下面保留 adb 方式用于「不改 UI 快速对拍」。

**正常路径**：阅读界面 → 设置 → 「按书籍样式排版（EPUB）」打开 → 「书籍样式来源」选
跟书 / 混合 / 跟设置。改完**立即重排**（`MoreConfigDialog` 里走 `UP_CONFIG[5]`）。

**adb 路径**（免点界面，适合脚本化对比）：

```bash
adb shell am force-stop io.legado.app.debug
adb shell run-as io.legado.app.debug sh -c \
  'sed -i "s#</map>#<boolean name=\"useStructuredEpub\" value=\"true\" /><string name=\"epubLayoutSource\">BOOK</string></map>#" \
   shared_prefs/io.legado.app.debug_preferences.xml'
adb shell am start -n io.legado.app.debug/io.legado.app.ui.main.MainActivity
```

- 🔴 `epubLayoutSource` 存的是**枚举名**（`BOOK`/`SETTINGS`/`MIXED`），不是数字 ——
  写数字也能读（`fromPref` 兼容旧序号），但 UI 回显会落到第一项
- 开关只影响 EPUB + 精排（`LayoutMode.PRECISE`）；关着时走压平路径，与改造前逐字节相同
- 改完设置要**重开章节**（结构化结果按章缓存在 `BookHelp`，桶名含字号/三态/缩进/对齐）

---

## 十一、设置入口 + 书源 CSS（2026-10-30）

### 11.1 本轮改动

| 项 | 交付 |
|---|---|
| 灰度开关 UI 入口 | `pref_config_read.xml` 新增「按书籍样式排版（EPUB）」开关与「书籍样式来源」三态，位置紧跟 `layoutMode`；改完立即重排（`UP_CONFIG[5]`） |
| 三态读侧修正 | `EpubLayoutSource.fromPref(String?)`：`NameListPreference` 存字符串，原来的 `getPrefInt` 会 `ClassCastException` 崩在排版协程 |
| 书源 `<style>` 污染 | `HtmlFormatter.formatKeepImg` 压平前整块删 `<style>`/`<script>`（含内容） |
| 单测 | 197 项全绿（新增 6 项 `HtmlFlatStripTest` + 2 项 `fromPref`） |

### 11.2 书源「CSS 变成乱码」的机制

`HtmlFormatter.format` 的正则链：

```kotlin
wrapHtmlRegex  "</?(?:div|p|br|hr|h\d|article|dd|dl)[^>]*>"  -> "
"   // 结构变段界
notImgHtmlRegex "</?(?!img)[a-zA-Z]+(?=[ >])[^<>]*>"          -> ""     // 只剥标签
```

`notImgHtmlRegex` 匹配的是 `<...>` 本身，**标签里的内容一个字符都不动**。于是：

```
<p>甲</p><style>p{text-indent:2em}</style><p>乙</p>
⇒ ＼n　　甲＼n　　p{text-indent:2em}＼n　　乙＼n
```

读者看到正文中间多出一行 `p{text-indent:2em}`。触发条件：书源用 `@html:` 取整段 HTML，
或站点把 `<style>` 写在正文容器里（番茄/晋江类站点常见）。

修法是在 `formatKeepImg` 入口删（书源 / EPUB / MOBI / JS 桥四处共用这一个出口），
而不是各调用点各写一遍。⚠️ 未闭合的 `<style>` 仍会漏 —— 找不到闭合标签时不猜，硬删会吃正文。

**已缓存的章节不受益**：脏数据已压平存盘，需「重新获取正文」。这是内容层修复，不是渲染层。

### 11.3 书源结构化（P3-0）的可行路径与代价

**现状为什么拿不到 CSS**：三层截断，缺一不可

1. `analyzeContent` 里 `HtmlFormatter.formatKeepImg` 把除 `img` 外所有标签剥掉 ⇒ `class`/
   `style=`/`<style>` 全丢（**这是唯一的信息源，丢了就无解**）
2. `BookHelp.saveContent` 只存压平文本，没有原始 HTML
3. 排版层 `resolveStructuredParagraphs` 要求 `book.isEpub`（`isLocal && .epub`）

**要真生效，四处改造**（估计 400~600 行 + 1 个新批次）

| # | 改造 | 说明 |
|---|---|---|
| a | `ContentRule.css: String? = null` | 书源级样式表。`ContentRule` 走 Gson 存 `ruleContent` 列，**加字段不需要 Room 迁移** |
| b | raw HTML 旁路存盘 | `analyzeContent` 里 `formatKeepImg` **之前**的 content 另存一份（`<folder>/<file>.rh`），只在开关打开时写。体积约纯文本 3~5 倍 |
| c | `SourceStructuredLoader` | raw → Jsoup → 复用 `EpubStyleComputer` + `EpubParagraphBuilder`（这两个类**不依赖 zip**，只要 `loadCss` 回调）。CSS 来源：raw 里的 `<style>`、`style=""`、`ContentRule.css` |
| d | 放开 `isEpub` 门禁 | 改成「有结构化数据源」，书源侧走 c |

**三个语义冲突（比工程量更麻烦，必须先定策略）**

1. **替换净化**：现在是对**压平文本**按行跑正则（`ContentProcessor`）。结构化后输入变了。
   折中：把规则逐段应用到 `EpubParagraph.text` 上 —— 单行内正则仍生效，跨行的（含 `\n` 的
   正则、`reSegment`）失效。必须在设置里说清楚
2. **简繁转换**：同 1，可对段落 text 跑
3. **段落边界语义变了**：书源现在是「一行一段」，结构化后是「一个 DOM 块一段」。
   对排版是改善，但用户看到的段落数会变 —— 属于可感知变化，要写进升级说明

**不建议做的事**

- 抓远程 `<link rel=stylesheet>`：多一次网络、防盗链、404 都会让排版随机变化，
  且书源已有净化规则会与站点 CSS 打架
- 给书源做「HTML 级 CSS」而不保留 raw：`class` 已丢，选择器无从谈起

**结论**：书源 CSS 不是「接一条线」，是把「书源正文管道」从**文本流**改成**DOM 流**。
建议单独一批（P3-0），先做 a+b+c（`<style>` + 内联 style，不碰净化），d 跟着开关灰度。

### 11.4 顺带发现（未改）

- `EpubStructuredContent.cacheSuffix` 是四维（字号 + 三态 + 缩进 + 对齐），但**不含
  `book.getDelTag(Book.rubyTag)`** —— 用户改「删除注音」后不会换桶，要等缓存自然失效
- 结构化缓存桶无回收：换字号/三态各留一整套全章缓存，`BookHelp` 只在删书时清目录
- 图表/表格（`<table>`）在结构化路径被当普通块，没有列模型

### 11.5 P3-0 方案评审（2026-10-30，只评审未开工）

§11.3 的三处截断点、四条改造**逐条核对成立**，但方案漏了 6 个硬点，其中 3 个是
「上线即错」型。以下按「先核对、再补漏、最后重排施工片」组织。

#### 11.5.1 逐条核对

| 方案条目 | 核对结果 |
|---|---|
| a `ContentRule.css: String?` | ✅ 零迁移。`ContentRule` 是 `@Parcelize data class`，`ruleContent` 列存 Gson 串；书源编辑器补 2 行（`BookSourceEditActivity.kt:391` 的 `contentEntities`、`:589` 的 `when`）+ 1 条 string |
| b raw 旁路 | ✅ 思路对，**落点要挪** —— 不是「`formatKeepImg` 前一行」那么简单（见 11.5.2 的 1、2） |
| c `SourceStructuredLoader` | ✅ 成立，且**比方案说得更便宜**：`EpubStyleComputer.collectRules`（`EpubStyleComputer.kt:55-75`）已经自动从 `root.ownerDocument().head()` 与 `root` 两处收 `<style>`/`<link>`，"吃 `<style>` 和内联 style" = **零额外代码** |
| d 放开 `isEpub` | ✅ 只有两处门禁：`TextChapterLayout.kt:240`、`StructuredContentLoader.kt:34` |

顺带一个方案没写、但很关键的好消息：`@html` 的语义是 `elements.outerHtml()`
（`AnalyzeByJSoup.kt:263`），**外层容器的 class 也在 raw 里** ⇒ 书源级 `<style>`
写 `.font_max p{…}` 能命中。若换成 innerHTML 就要另想办法。

#### 11.5.2 方案漏掉的 6 个硬点

1. **raw 必须先过"像不像 HTML"的 gate**
   实测本机 3669 个书源、2940 个有正文规则：`@html` 1646（56.0%）、
   `@text`/`@textNodes` 579（19.7%）、其余 694（23.6%，多为 `$.data.content` 这类
   JSON API，返回纯文本）。纯文本灌进 `Jsoup.parseBodyFragment` ⇒ 整章塌成一段
   （builder 会折叠空白）。**判据**：`trimStart().startsWith("<")` 且至少一个块级标签；
   不过就不写 raw，结构化按原有逻辑降级。

2. **raw 的图片相对路径必须绝对化**
   raw 不走 `formatKeepImg` ⇒ `NetworkUtils.getAbsoluteURL` 没跑 ⇒ `<img src="/i/a.jpg">` 全 404。
   落盘前遍历 `img[src]` 绝对化；`a[href]` 一并做（P3 脚注点击要用）。
   同一处还要处理 `<usehtml>`：**去标签保内容**，并且 `{usehtml_N}` 占位符必须在落盘前
   还原成真 DOM —— 否则正文里出现占位串（`BookContent.kt:236-250` 的占位逻辑只服务压平路径）。

3. **缓存失效链是断的（最致命）**
   `BookHelp.delContent`（`:497`）只删 `.nb`。「重新获取正文」走
   `refreshContentAfter` → `delContent` ⇒ `.nb` 删了、`.rh` 与 `.st` 还在
   ⇒ **结构化路径显示的仍是旧章节**。这比"脏数据"更坏：用户以为修好了。
   改为三件套一起删：`getFileName("nb")` + `getFileName("rh")` + 该章所有
   `getFileName("st")` 前缀桶（复用 `pruneStructuredBuckets` 的匹配方式）。

4. **手改正文会让两条路分叉**
   `ContentEditDialog`、`ReadBookViewModel.saveContent` / `reverseContent` 都只写 `.nb`。
   改完压平路径是新内容、结构化路径是旧内容。出口要么同步重写 raw（纯文本包 `<p>`），
   要么直接删 raw（降级，最省，建议先这样）。

5. **书源级 `replaceRegex` 是第 4 个语义冲突（方案里没有）**
   24.6% 的书源有 `replaceRegex`，它在 `BookContent.kt:168-175` **获取时**就对
   `contentStr` 跑了，且**不经过 `ContentProcessor`** ⇒「逐段套用到 `EpubParagraph.text`」
   这个折中根本覆盖不到它，结果是结构化路径把广告原样显示。
   建议落盘前对 raw 跑一次 `analyzeRule.getString(replaceRegex, raw)`，并**明确写进说明**：
   针对压平文本写的 `^…`/`$`/含 `\n` 的正则，对 HTML 命中率会下降。

6. **入口排除**
   `book.isOnLineTxt`（在线 TXT，正文本来就是纯文本）、`isAudio`、`isVideo` 一律不写 raw、
   不进结构化。第 1 条的 gate 能兜住前者，但显式排除省一次解析，也更不容易看错。

#### 11.5.3 一个架构判断：`textList` 与 `structured` 的一致性

EPUB 侧靠 `EpubConservation` 保证「段落拼接 == 压平文本」。**书源侧做不到**：
净化（`ContentProcessor`：去重复标题 / reSegment / 简繁 / 替换规则）只对 `textList` 跑。
后果不是"显示错"，是**进度**：`durChapterPos` 是字符位置，搜索跳转与朗读也都以
`textList` 为准 ⇒ 切开关后当前进度会偏几行。可以接受（改字号也会偏），但必须：
- 写进升级说明；
- 书源侧也挂 `EpubConservation.compare`（`compare()` 是纯函数，Debug 下每本前 N 章），
  差异量出来 —— 这是提前发现"整章塌成一段"的唯一手段。

#### 11.5.4 书源级 CSS 的层叠位置（方案没定）

`collectRules` 现有顺序：多看合成规则（前置，让作者赢）→ 站点 `<style>`。
书源级 `.css` 应注在**最后**（同特异度下书源作者赢）—— 这层就是给书源作者修排版用的。
实现上把 `ContentRule.css` 拼成一条虚拟 `<style>` 塞进 raw 的 `head` 末尾即可，
`collectRules` 自动收，不用给 `loadCss` 回调加分支。

#### 11.5.5 体积与清理

raw 3~5 倍：2000 章、纯文本 10 MB ⇒ 30~50 MB，而 `.st` 桶是另一份。
- 只在开关打开时写；
- 关掉开关不自动清（否则来回切要重新下载），但提供「清理结构化缓存」入口：
  `BookHelp.clearStructuredCache(book)` 删全部 `.rh` + `.st`。

#### 11.5.6 重排后的施工片（每片可独立验收）

| 片 | 内容 | 验收 |
|---|---|---|
| **P3-0a** | 只做采集：gate + 图片/链接绝对化 + usehtml 还原 + 落 `.rh` + 三件套失效 + 入口排除 | Debug 导出 3 个真实书源的 raw，人工看 DOM 完整、`<style>` 在、img 是绝对 URL。**不接排版，产品行为零变化** |
| **P3-0b** | `SourceStructuredLoader`（raw → Jsoup → builder）+ `ContentRule.css` 注入位 | 固定 raw 夹具单测（段数/样式断言）+ 守恒对账跑通 |
| **P3-0c** | 放开两道 `isEpub` 门禁，跟 `useStructuredEpub` 灰度 | 真机：书源书开关打开后样式生效、关掉回压平 |
| **P3-0d** | 书源级 css 编辑入口 + 升级说明 | 编辑器能存能读，书源导出带 css |

⚠️ **先做 P3-0a 并跑一次侦察**：抽 3~5 个 `@html` 真实源，看正文容器里的 `<style>`
是"真影响正文的样式"还是"全局 reset / `@media` / 站点壳样式"。若属后者，
d 片收益撑不起 c 片复杂度 —— 这个判断要在写 loader 之前做，不该做完再看。

---

## 十二、P2-10 缓存治理 / 断行开关 / 解析缓存 / 日志分级 / 分隔线 + 竖排（2026-10-30）

### 12.1 落地清单

| 项 | 交付 | 判据 |
|---|---|---|
| 缓存桶回收 | `BookHelp.pruneStructuredBuckets`：同章只留最近 2 个桶（按 `lastModified`） | 只删前缀 `00012-<md5>.st` 的兄弟文件，正文 `.nb` 与别的章一个都不碰 |
| 内存 LRU | `epubcss/EpubParagraphCache`（新）：章粒度、默认 4 章、`LinkedHashMap(accessOrder)` | 键含 bookUrl+chapterUrl+bucket 三维，纯 JVM 可测（7 项） |
| 注音进桶 | `cacheSuffix(..., delRuby)`；`StructuredContentLoader` 传 `book.getDelTag(Book.rubyTag)` | 删注音后不再读旧桶（原缺陷：改了设置要等缓存自然失效） |
| 断行开关 | 「预收紧断行」`preShrink`：`PreferKey` + `ReadBookConfig` + `pref_config_read.xml` + strings + `MoreConfigDialog` 重排 | 默认 false = 与系统断行等价；开起来每行多 1~2 字、页码变小 |
| CSS 解析缓存 | `EpubFile.cssRulesCache` + `EpubStyleComputer.loadParsedCss` | 同一本书 `style.css` 只 `parseRules` 一次（换书实例重建 ⇒ 不会串书） |
| 日志分级 | 守恒 `Level.OK` 由 `AppLog.put` 改成 `putDebug` | 每章一条 OK 会把 `BROKEN` 挤出 100 条上限的日志列表 |
| 分隔线 | `TextChapterLayout.setTypeStructuredRule`：造一行 `TextHtmlColumn(HR_PLACE_STR)` | 复用压平路径的 3px 横线绘制；行内保留 `HR_PLACE_CHAR` 防位置少 1 |
| 竖排提示 | builder 扫规则表得 `verticalWriting`；`EpubFile.hintVerticalWritingOnce` 每本书一次 toast | `writing-mode` 不在可继承表 ⇒ 逐元素查会漏 `html/body` 选择器 |

### 12.2 本轮的设计取舍

1. **桶保留 2 个而不是 1 个**：读者经常来回切字号/三态对比排版，只留一个等于每次切换都
   全章重算；`lastModified` 排序的「最近两个」正好覆盖 A/B。
2. **LRU 按章计而不是按字节**：一章 3000 段约 0.3~1 MB，4 章 2~4 MB，与一屏 bitmap 同量级；
   阅读器自身的 `TextPage` 也只缓存当前章与前后各一章。
3. **`delRuby=false` 不改老桶名**：语义没变，让老缓存继续命中，避免升级后整本重算。
4. **解析缓存放实例上**：`getEFile` 换书重建实例 ⇒ 生命周期天然正确，不用手写失效逻辑。
5. **`preShrink` 默认仍关**：它会改变断行决策 ⇒ 页码分布变化（同 G-5 的规矩：影响页码的
   开关不替用户默认打开）。

### 12.3 剩余缺口（本表原有三项，现有进度）

| 缺口 | 状态 |
|---|---|
| 行内图（正文内图标） | ✅ **P4-5 已补**（`EpubParagraph.imageSrcs` + 占位字符 + `ImageColumn`），见 §17 |
| 首字下沉（`duokan-drop-caps`） | ✅ **P4-3 已补**（`EpubFloat` 绕排模型 + `LETTER_FILL` 字号反推），见 §16.2 |
| 脚注点击（`duokan-footnote`） | ✅ **P4-6 已补**（`EpubFootnote` 配对 + `imageClicks` + `FootnoteDialog`），见 §18。**仍有两个子形态没做**：跨文件锚点、文字形态锚点（`<a>[1]</a>`） |

后两项当初按「P3 量级」估的理由（原表记录，保留以便对照）：

- 行内图：真行内图要给图片分配一个占位字符（压平路径用 `srcReplaceStr`），
  意味着 `EpubParagraph.text` 里会出现非正文内容 ⇒ 与「text 只含正文」的守恒前提冲突，
  得同时改 builder 的 run 模型、`EpubConservation` 的压平对照与断行器的列装配。
  **实际解法**：占位符照塞，但在守恒的 `nonSpaceCodePoints` 里跳过它 —— 硬判据从
  「文本逐字相等」变成「正文逐字相等 + 排版产物两侧都剔除」，前提没被破坏。
- 脚注：需要把脚注文本带进段落、再在排版层挂点击与弹窗；还要处理「脚注在文末锚点」的第二种形态。

`hr` 与竖排提示本批已补齐（见 §12.1 末两行）。


---

## 十三、P3-0a 书源原始 HTML 采集（2026-10-30）

按 §11.5.6 的分片施工，本批**只做采集**：不接排版、不加 UI、不改压平文本的任何一个字符。
目标是把「书源 CSS 到底值不值得吃」的判断建立在真实数据上，而不是先写 loader 再看。

### 13.1 落地清单

| 项 | 交付 | 判据 |
|---|---|---|
| 新 `RawContentStore`（help/book，191 行） | `looksLikeHtml` gate + `normalize` 净化 + `join` 拼接 | 纯文本/超限不采；img 绝对化；`<style>`/`class` 保留 |
| gate | 只认含**块级**标签的正文（`p/div/br/h1-6/li/table/figure/pre/hr` 等） | 20% 的 `@text` 与 24% 的 JSON API 纯文本不会被灌进 Jsoup 塌成一段 |
| 净化 | `img` 相对路径绝对化（`data-src`/`data-original`/`data-lazy-src`… 优先于 `src`）；`a[href]` 绝对化、页内锚点保留；删 `script`/`noscript`；**`style` 与 `class` 必须留** | 与 `HtmlFormatter.formatImagePattern` 的 `data-*` 优先级一致，避免 raw 与压平指向不同的图 |
| 采集时机 | `BookContent` 私有 `analyzeContent` 里、`formatKeepImg` **之前** | 这是 CSS 还在的唯一时刻 |
| `<usehtml>` 还原 | `restoreUseHtml`：占位符换回原文 + 剥掉 `<usehtml>` 壳 | 不剥壳的话 Jsoup 会造个未知元素，被 `isBlockElement` 判成块，白多一层段 |
| 成对约束 | 每页都采到才写整章（`rawList.size == contentList.size`） | 半份 raw 会让上半章有样式下半章没有，比整体降级更难看 |
| 落盘 | `BookHelp.saveRawContent` → `00012-<md5>.rh` | 与 `.nb`、`.st<四维>` 同目录并列，互不覆盖 |
| 失效链 | `delContent` 改为三件套：`.nb` + `.rh` + 该章全部 `.st*`，并 `EpubParagraphCache.removeChapter` | 「重新获取正文」现在真的会重新算；原来只删 `.nb`，结构化路径读旧桶 ⇒ 点了没反应 |
| 手改出口 | `ContentEditDialog` / `ReadBookViewModel.saveContent` / `reverseContent` 删 raw | 改完文本与 DOM 已不对应，删掉让精排降级，而不是重写成 `<p>` 制造半样式章节 |
| 清理能力 | `BookHelp.clearStructuredCache(book)`：删全部 `.rh` + `.st` | UI 入口留 P3-0d，能力先备好 |
| 侦察日志 | Debug 版每章一条 `原始HTML <书名>/<章节> <字节>B style=N class=M` | 真机打开开关读几章，logcat 就能判断这个源有没有值得吃的 CSS；Release 版被 `BuildConfig.DEBUG` 挡住 |
| 单测 | `RawContentStoreTest` 11 项 + `EpubParagraphCacheTest` 1 项 | 含端到端：raw 带站点 CSS 直达到 `EpubParagraphBuilder`，`text-indent:2em` 生效 |

### 13.2 与 §11.5 计划的偏差

1. **`ContentRule.css` 字段没加**。它属于 P3-0b 的注入位，本批不消费它，加了就是死字段。
   b 片一次加（字段 + 编辑器 + 层叠位）比现在分两次改 `ContentRule` 干净。
2. **`<usehtml>` 做了还原**，而 §11.5 只提到「去标签保内容」。实际必须两步都做：
   占位符不还原 ⇒ raw 里是 `{usehtml_0}` 文本；壳不剥 ⇒ 多一层块。
3. **`script`/`noscript` 删了，`iframe`/`form` 没删**。§11.5 原打算删一批非正文标签，
   但每多删一类就多一处「压平路径保留了、结构化没保留」的守恒差异。本批只删
   `formatKeepImg` 也删的 `script`，其余留给 b 片按真实样本决定。
4. **`clearStructuredCache` 的匹配用 `contains(".st")`** 而不是正则：
   md5 是 16 位 hex、不可能含 `.`，所以不会误伤 `.nb`；写正则反而更难一眼看懂。

### 13.3 三个设计取舍

1. **开关复用 `useStructuredEpub`，没有新加一项**。用户打开它的意图就是「我要精排」，
   而 raw 是精排的唯一原料 —— 两者必须同生同灭，否则会出现「开关开了但没数据、
   要等重新获取」的哑状态。代价是关掉开关不会立刻删已采的 raw（要等 P3-0d 的清理入口）。
2. **体积闸设两道**：单页 2 MB、整章 8 MB。不是防恶意，是防「翻页书拼出几十兆」
   这种真实形态 —— 采集是旁路，宁可放弃也不能卡住正文获取。
3. **`ParsedPage` 取代 `Pair`**。加第三个返回值时位置参数就没法读了；具名类型也让
   「raw 为什么是 null」这件事在类型上自解释。

### 13.4 验证

- 单测 **270 项全绿**（`tests=270 failures=0 errors=0`，新增 12 项；`epubcss` 包 204 项。
  上一批记的「203 项」是当时只统计了 `epubcss` 包，全量口径一直是 258+）
- `assembleAppRelease` 出包 `legado_app_3.26.103015.apk`（19.43 MiB，release 签名 V1/V2/V3 通过；这是首个 release 包，此前几批是 debug 包 37 MiB，体积不可比）

### 13.5 留给真机的侦察（P3-0b 的决策输入）

打开「按书籍样式排版」→ 读 3~5 个 `@html` 书源的章节 → 看 logcat 里
`原始HTML … style=N class=M`：

| 观察结果 | 结论 |
|---|---|
| `style` 普遍为 0，`class` 有值 | 站点 CSS 在外链 `<link>` 里（本方案**刻意不做**远程抓取）⇒ b 片只能靠书源级 `.css` 手写，收益取决于书源作者 |
| `style` 有值但内容是全局 reset / `@media` | 对正文排版无实质影响 ⇒ **c 片（接排版）可以先不做**，只保留 a 片的数据 |
| `style` 里有 `.content p{…}` 这类正文选择器 | 值得做 b/c 片 |

同时可以人工看 `Android/data/io.legado.app(.release)/files/book_cache/<书>/00012-*.rh`：
DOM 是否完整、img 是否为绝对 URL、`<style>` 在不在。

---

## 十四、P3-0b 书源结构化 + 多级目录（2026-10-30）

用户批复：「1 + 2」= 放开编辑正文贴 HTML + 接 b 片。同一批还修了两个真 bug、补了多级目录。

### 14.1 落地清单

| 项 | 交付 | 关键判据 |
|---|---|---|
| `SourceStructuredLoader` | `buildFromHtml`（纯函数）+ `build`（取盘） | 复用 `EpubStyleComputer` + `EpubParagraphBuilder`，零重复实现 |
| `ContentRule.css` | 书源级样式表 | Gson 存 `ruleContent`，**零 Room 迁移** |
| 层叠位置 | 拼 `<style>` 追加在 raw **末尾** | 多看合成 → 站点 `<style>` → 书源 css；同特异度书源赢 |
| 门禁 | `isEpub` → 「有结构化数据源」 | 两处：`StructuredContentLoader.load` / `TextChapterLayout.resolveStructuredParagraphs` |
| 缓存桶 | 指纹含书源 css | 否则改 css 表现为「没反应」 |
| 编辑入口 | `looksLikeHtml` 就写 `.rh`，否则删 | 三个出口：`ContentEditDialog` / `saveContent` / `reverseContent` |
| 多级目录 | `variable[tocLevel]` + 缩进 14dp/级 | 零 DB 迁移；解析层只写不计，UI 只读不解析 |
| 日志 | 采集摘要去掉 `BuildConfig.DEBUG` 闸 | release 包此前一条都看不到 |

### 14.2 两个真 bug（不是新功能）

1. **阅读器「图片样式」无条件覆盖书籍语义**
   `ownPage = kind.needsOwnPage || bleed != 0 || singleStyle` —— `singleStyle` 只判「用户设的是单图」，
   **不看这本书有没有声明自己的图片语义**。用户设过一次「单图」，书里每张插图就都被判独占页，
   正文被切成两半、每张图后跟一张空白。
   改为 `kindOwnsLayout`（书里声明了 `imageKind`）时听书的，`PLAIN` 才用阅读器设置兜底。

2. **`isEpub` 门禁让书源结构化永远不可达**
   这是 P3-0 整个方案的第一步，之前只在文档里写着。

### 14.3 多级目录为什么用 `variable`

`BookChapter` 是 Room 实体，加字段要迁移（`version` 上升 + 全表重建）。
但层级是**纯展示属性**、不参与查询、不需要索引 —— 正好是 `variable`（`Map<String,String>` 的
JSON 列）的用途。代价是每次读要 parse 一次 JSON；目录最多几千章，可忽略。

🔴 解析与消费必须解耦：`EpubFile.TOC_LEVEL_KEY` 是唯一约定，UI 侧 `variable["tocLevel"]`，
不要在 UI 里重新算层级（`nav` 与 `ncx` 的嵌套规则不同）。

### 14.4 验证

- 单测 **282 项全绿**（新增 `SourceStructuredLoaderTest` 12 项）
- 两条层叠判据是核心：书源 css 能压过站点内联 `<style>`；无 css 时站点 `<style>` 仍生效

---

## 十五、P4 盒子层 + 标题归属反转（2026-10-30）

### 15.1 为什么会有这一片

用户连问三种现象：「多看样式没适配」「背景图片不生效」「出血图没生效」，并指出
「还不如 Archive 版（Reeden 路线）」。

核对后的结论：**不是解析层缺东西，是绘制层只兑现了三分之一。**
`EpubComputedStyle` 有 41 个字段，`background` / `border` / `borderRadius` / `padding` 全算出来了；
但 `TextLine` 是「字符串 + 行高 + 缩进」，一个盒子字段都没有，
`EpubBackground.Image` 这个类**全项目零读取**。

所以背景图必然不生效，与 CSS 解析无关。补的是这层，不是逐个打补丁。

### 15.2 分片

| 片 | 内容 | 状态 |
|---|---|---|
| P4-1 | `EpubBox` 模型 + `EpubParagraph.box` + builder 提取 + 落盘 `B` 行（`#EPUBP3`） | ✅ |
| P4-2 | `TextLine.boxFrame` + `drawParagraphBox` + 排版层宽度/起点配合 + 背景图预取 | ✅ |
| P4-3 | `float` 绕排（首字下沉、图文混排） | 待做 |
| P4-4 | `box-shadow` / 表格列模型 / 绝对定位 | 明确不做 |

### 15.3 五个必须写下来的判据

1. **垂直 padding 只能消费一次**。`builder` 的 `spaceBeforeEm` 已经在算 `margin.topPx`，
   padding 垂直部分加在同一处；盒子的 `hasGeometry` 只认水平方向。
   两边都算 ⇒ 段间距翻倍，而且现象是「有些段特别空」，极难归因。
2. **`border-color` 缺省是 `currentColor`**。只写 `border:1px solid` 时不回落文字色，
   边框会画成黑色（或看不见）—— 这是 CSS 语义，不是渲染 bug。
3. **边框不能整框 STROKE**。一个盒子跨 N 行，每行 `drawRoundRect(STROKE)` 会把
   上下边各描一遍 ⇒ 行间叠加出横线（中间行宽度倍数更明显）。必须逐边画。
4. **背景要录制进 `canvasRecorder`**。放在 `TextLine.draw` 外层会让滚动时每帧重画背景图。
5. **背景图必须预取**。`ImageProvider.getImage` 同步且只读本地缓存，未命中返回错误占位图
   **并写进 LRU** ⇒ 之后一直命中错误图，看起来像「设置没生效」。正文插图能用是因为排版时
   为算尺寸调过 `getImageSize`（内部会 `cacheImage`）。背景图不参与尺寸计算，必须显式预热。

### 15.4 标题归属反转

原行为 `dropDuplicatedTitle`：删书里的 `<h1>`，保留阅读器标题。
对网络小说没错（正文没有标题），对 EPUB 是错的 —— 书的标题带作者的字号/居中/字重/行距，
换成阅读器的纯文本标题等于把 EPUB 还原成 txt。

新行为：书里正文自带与章节名一致的标题 ⇒ 保留书里的、跳过阅读器标题。
判据仍用 `isSameTitle`（完全相同，或差异只有标点/空白），**只在能确定是同一个标题时反转**，
不确定时保持老行为 —— 否则会出现「第一章」+「第一章 xxx」两条。

### 15.5 验证与真机待验

- 单测 **294 项全绿**（新增 `EpubBoxTest` 12 项）
- 真机待验（这一片只能眼睛看，单测测不出「画得对不对」）：
  1. 带 `background-image` 的卷首/底图页
  2. 引用块边框（`blockquote{border-left:3px solid #ccc}`）
  3. 圆角卡片（`.card{background:#f5f5f5;border-radius:8px;padding:1em}`）
  4. 图片段底色（`.duokan-image-gallery{background:#f5f5f5}`）
  5. EPUB 章节开头不再出现两条标题

## 十六、P4-3 float 绕排 + P4-4 全屏渲染层（2026-10-30）

### 16.1 为什么这两片必须一起做

`float` 决定「文字怎么绕开图片/首字」，全屏渲染层决定「图片能画到哪儿」。
分开做会得到一个假象：绕排生效了，但出血图仍然被裁在版心附近 ——
用户看到的还是「旁边空一块、上面空一条」。所以这一轮一次改完，一起验。

### 16.2 P4-3 绕排（`EpubFloat`）

| 层 | 改动 | 判据 |
|---|---|---|
| CSS | `EpubComputedStyle.floatValue` + `::first-letter` 保留成带标记规则 | 首字规则不进普通匹配，整段字号不变 |
| 构建 | 浮动 `img` 不打断段落；`duokan-drop-caps-style` / `::first-letter` 生成首字 | 一段仍是 1 段；`text` 少 1 字、`fullText` 不少 |
| 断行 | `LineBreaker.widthAt(lineIndex)` | 前 2 行窄、第 3 行恢复满宽 |
| 摆放 | `ParagraphFlow.insetAt/widthAt`，缩进列从 `insetX` 起 | 绕排区不压图、缩进不叠在大字上 |
| 绘制 | `TextLine.drawParagraphFloat` | 图与大字都在首行画一次 |
| 落盘 | `#EPUBP4` + `F\|` 行 | 往返不丢字段 |

**守恒红线**：首字从 `text` 摘出后，`EpubConservation`、`joinText`、字数统计全部改用
`fullText`。否则「首字下沉」会被判成丢字 —— 而丢字会连带搜索命中、TTS 偏移、进度定位。

### 16.3 P4-4 全屏渲染层

改造前的事实（先核对再动手）：

- 页眉页脚是 `ll_header` / `ll_footer` 两个 **Android View**，不在渲染引擎里
- 渲染层 `ContentTextView` 被约束在它们之间 ⇒ 出血图上限 = 渲染视图边界
- `onDraw` 里 `clipRect(visibleRect)` 又向内收了 10px ⇒ 连边界都到不了
- 结论：状态栏那一条**不可能**有图，必然是背景色（用户看到的就是这个）

改法：渲染层铺满整页 + 页眉页脚叠上层 + 坐标原点保持在正文区域。

**分页结果必须不变**：`ChapterProvider.viewHeight = h - topInset - bottomInset`，
逻辑高度与改造前逐像素相同。这是这次改动唯一的回归红线 ——
如果真机发现分页变了（每页行数不同），先查这两个 inset 有没有算错。

### 16.4 书源正文 CSS：现在到底怎么给

**已经在跑（P3-0b），不是待做项**。链路：

```
书源 ruleContent.css
  → SourceStructuredLoader.buildFromHtml（拼成 <style> 追加到 raw HTML 末尾）
  → Jsoup.parseBodyFragment
  → EpubStyleComputer.collectRules（站点内联 <style> 也在这里收）
  → EpubParagraphBuilder（算成段落）
  → 精排
```

- **填在哪**：书源编辑 → 正文规则 → 「正文样式(CSS)」输入框（`rule_content_css`）
- **怎么生效**：直接塞进 HTML 当 `<style>`，走与 EPUB 完全同一条 CSS 引擎
- **层叠顺序**：多看合成规则 → 站点自己的 `<style>` → 书源 css（同特异度书源赢）
- **改完即时生效**：缓存桶名含 css 散列（`cssCacheTag`），不需要清缓存
- **本轮补强**：`url(...)` 绝对化 —— 书源 css 没有「样式表所在目录」，
  `background:url(bg.jpg)` 现在按章节 URL 解析，`//host/x.png` 补 `https:`
- **能力边界**：不抓外链 `<link rel=stylesheet>`（会让排版随网络/防盗链随机变化）；
  纯文本正文（`@text`，占 76%）没有 DOM 结构，css 只能作用于 `p`/`img` 这类通用标签；
  想要真正的结构化排版，书源必须给 `@html`

### 16.5 真机待验（累计 15 项）

P4 遗留 5 项（背景图卷首 / 引用块左边框 / 圆角卡片 / 图片段底色 / 不再双标题）＋

6. 首字下沉：`::first-letter{float:left;font-size:3em}` 与 `duokan-two-line-caps` 各一本
7. 图文混排：`<img style="float:left;width:40%">` 后接长段，文字应绕在右侧
8. 右浮动：`float:right` 的图应贴右、文字绕左侧
9. 上出血：`duokan-bleed` 图片应顶到状态栏（页眉文字压在图上）
10. 全屏图：`duokan-page-fullscreen` 应铺满整页，页脚区也被覆盖
11. 普通页面回归：页眉页脚位置、点击命中、长按选词、翻页动画都不能变
12. 书源 css：随便找个书源填 `p{text-indent:0;line-height:1.9}`，改完立刻该生效
13. **浮动容器**：`<div class="duokan-float-left"><img …></div>` 后面接正文 ——
    这是多看模板的主力写法（float 声明在容器上，不在 img 上），第一版完全漏掉
14. **百分比宽度不变形**：`width:45%` 的浮动图不能被压成横条
    （`Percent` 已是 0..1 口径，曾多除一次 100）
15. **章末孤立浮动图**：后面没有正文时应退化成普通图片段 —— 不能凭空消失

### 16.6 这一轮踩到的两个「只在真机/多行 HTML 里出现」的坑

留档，避免下次再花一轮：

1. **`flush()` 的空白分支吞浮动图**。`</div>\n<p>` 之间的 `\n` 会先在 `walk(<p>)` 开头
   触发一次 flush；那里无条件 `flushFloatsAsImage()` ⇒ 图当场落成独立 IMAGE 段，
   后面的正文再也绕不到它。单行 HTML 没有那个文本节点，**单测反而测不出来**。
   现在退化只发生在 `build()` 收尾。
2. **布局时序**。`content_text_view` 排到最前（z 序）后，它的 `onSizeChanged` 早于
   页眉页脚的 layout，读到高度 0 ⇒ 正文整块排到页眉底下。改为 `post{}` + `PageView.onLayout` 兜底。

---

## 十七、P4-5 行内图（2026-10-30）

### 17.1 为什么这条排在脚注前面

`§12.3` 只剩两项。行内图有**现成参照实现**（压平路径的 `srcReplaceStr` 占位符机制，
`addCharToLine` 里的 `ImageColumn` 分支一直活着），结构化路径只是把数据接上去；
脚注则是全仓零消费点，还要做弹窗 UI。先做有参照的那个。

### 17.2 落地清单

| 项 | 交付 | 判据 |
|---|---|---|
| 段落模型 | `EpubParagraph.imageSrcs: List<String>` + `INLINE_IMAGE_PLACEHOLDER = "\u88AE"` | 与 `text` 里占位符**等长同序** |
| 判定 | `EpubParagraphBuilder.isInlineImage` + `hasTextAfter` | 四类输入各自的期望见 §17.3 表 |
| 接线 | `setTypeStyledText` 传 `srcList = LinkedList(para.imageSrcs)` | 由 `addCharToLine` 换成 `ImageColumn`，顺带 `cacheImage` 落盘 |
| 守恒 | `EpubConservation.nonSpaceCodePoints` 跳过占位符 | 压平侧 `<img>` 已被 `stripImgTags` 剥掉，不跳就是「每张图多一个字」 |
| 落盘 | `I\|src1\|src2\|...` 行，版本 `#EPUBP4` → `#EPUBP5` | 不升版本会命中没有 `I` 行的老缓存 ⇒ 行内图静默消失 |
| 首字下沉交互 | `flush()` 里占位符不作首字摘出 | 摘出去会变成「一尊巨大的图片」 |
| 单测 | `EpubInlineImageTest` 13 项；`img_becomesOwnParagraph` 按新语义改写 | 全量 **325 全绿** |

### 17.3 判定表（判错任一类都会立刻显形）

| 输入 | 判定 | 理由 |
|---|---|---|
| `<p>文字<img>文字</p>` | 行内 | 本段已有正文 |
| `<p><img>文字</p>` | 行内 | 同父节点后面还有正文 |
| `<p><img></p>`、`<div><img></div>`、裸 `<img>` | 独立 `IMAGE` 段 | 没有相邻文字 |
| `<figure><img><figcaption>x</figcaption></figure>` | 独立 + 图注 | `hasTextAfter` 遇块级元素即停 |
| `<img style="display:block">` | 独立 | 作者显式要求另起一块 |

### 17.4 已知取舍

1. **`imgStyleText`（阅读器「图片样式=文字嵌入」）在结构化路径不参与判定**。
   结构化按 DOM 判行内/独立比全局设置更准。用户真想要「全部嵌入」时行内图已经嵌入了，
   而独立图没有相邻文字、嵌入后只会变成「一个占位符独占一行」，比原样更难看。
2. **占位符选 U+88AE「袮」**（沿用压平路径的 `srcReplaceStr`）。它不在任何常用字表里，
   正文几乎不可能自然出现 —— 「正文本来就有这个字」是本方案唯一的已知假阳性，
   且守恒与绘制两侧用的是同一个跳过规则，不会因此判红。
3. **行内图宽度固定为一个全角字宽**（`measureText("袮")`）。图标级小图（<80px）
   正好合适；作者写 `width:50%` 的行内图不会被放大 —— 真行内图要按 CSS 尺寸排版，
   得改列模型（`ImageColumn` 的 `end-start` 由样式给），归后续。

### 17.5 真机待验（新增 3 项，累计 18 项）

16. **句中图标**：找一本带 `<img>` 夹在文字中间的（多看模板的表情/装饰符/脚注小喇叭），
    图标应在行内、句子不断行，不能变成独立图片段
17. **段首图标**：`<p><img>正文</p>` 同样应行内（图在行首，文字紧跟）
18. **升级不丢图**：装新版后**先打开一本读过的书**（老缓存命中场景）——
    行内图必须还在（`#EPUBP5` 已让老桶读不出来并重算），不能出现「图片变成一个汉字」



---

## 十八、P4-6 脚注（§12.3 最后一项收口）

### 18.1 做了什么

`<a class="duokan-footnote" href="#id"><img note.png></a>` 的小喇叭点了会弹窗显示注释文字。

链路：`EpubFootnote.collectTexts`（本章 id→文字表）→ builder 在读到锚点 img 时
`resolveText(href)` 拿到文字 → 编成 `footnote:注释文字` 塞进 `EpubParagraph.imageClicks`
→ `TextChapterLayout` 传 `clickList` → `ImageColumn.click` → `ContentTextView.click()`
命中前缀 → `FootnoteDialog`。

**为什么不用「全书扫描建 id→内容 表」**：锚点 href 是**纯片段**（`#id`，不带文件名），
目标只可能在同一章 XHTML 内。调研文档里「多数书在 notes.xhtml」指的是**跨文件**写法
（`href="notes.xhtml#id"`），那种形态多看制书里反而不出现。所以配对在本章内完成即可 ——
不需要全书扫描、不需要跨章节持久化，弹窗时也不需要再查一次。

### 18.2 四个「不改就静默出错」的点

| 点 | 不做的后果 |
|---|---|
| 脚注锚点强制走行内图 | 段尾锚点被 `isInlineImage` 判成独立块，16px 小喇叭独占一行 + 0.3em 段距 |
| `C\|` 行解码用 `map{dec().orEmpty()}` | 空位被 `mapNotNull` 过滤 ⇒ 后面 click 下标前移 ⇒ 点第 2 个脚注弹第 3 个的内容，全程无报错 |
| 落盘版本 `#EPUBP5` → `#EPUBP6` | 命中没有 `C\|` 行的老缓存 ⇒ 升级后脚注**静默不可点** |
| 脚注判断在 `clickImgWay` 之前 | 用户设了「预览图片」时，点小喇叭弹出一张满屏的喇叭位图 |

另外 `addCharToLine` 的 `clickList.removeFirst()` 加了 `isNullOrEmpty()` 判空：
坏缓存把 `C|` 行截断时它会抛 `NoSuchElementException`，直接崩在排版协程里。

### 18.3 明确不做的三个子形态

| 形态 | 现状 | 要做的话 |
|---|---|---|
| 跨文件锚点 `notes.xhtml#id` | 图仍在、不可点（= 改造前） | 需全书扫描建表 + 跨章节缓存，还得处理「内容文件不在 spine 里」 |
| 文字锚点 `<sup><a class="duokan-footnote">[1]</a></sup>` | 纯文字、不可点 | 结构化路径不产生 `TextHtmlColumn`（那是压平路径的列）；要给字符区间挂点击区，属独立一片 |
| 压平路径（`useStructuredEpub=false`） | 完全没有本功能 | P4 全线都只在结构化路径生效，不单独为压平路径补 |

### 18.4 真机待验（新增 4 项，累计 22 项）

19. **脚注可点**：找一本多看制书的 EPUB（版权页通常有一条），点小喇叭应弹出注释文字
20. **脚注图标不占整行**：该小喇叭应在正文行内（句末标记），不能变成独立图片段
21. **多脚注不串**：同一段/相邻段有两个以上脚注时，逐个点，弹窗内容必须对得上号
22. **关掉结构化后再看**：`useStructuredEpub=false` 时该书应退回改造前的表现（点了没反应），不能崩
