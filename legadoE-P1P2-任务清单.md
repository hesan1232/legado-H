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
| **P2-7** | 多看类名映射 | `duokan-image-single/-subtitle/-maintitle/-gallery/-bleed/-page-fullscreen/-footnote/-text-indent` → Block 类型 / ParaStyle（附录 C 的表） | 插图版《诡秘之主》图片不出边、图注居中 |
| **P2-8** | **B4 图片内联 style** | `Book.imgStyleText/Full/Single` 与结构化图片块对齐（原本就要跟 P2 批次排） | 三种图片样式各验一张 |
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
