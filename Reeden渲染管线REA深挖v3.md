# Reeden 渲染管线 REA 深挖报告（v3）

- 分析工具：REA 6.7.0（`identify_flutter_build` / `inspect_dart_aot` + libapp.so 字符串池 120,938 行系统扫描）
- 目标：`Reeden-android.apk` v1.43.1（sha256 `18cdc26e…`，arm64 libapp.so 53MB，Dart 2.14 FullAOT kind=3）
- 日期：2026-10-28
- 本文是 v2 文档的增补与勘误，聚焦两问：**精排怎么实现**、**怎么兼容多看与其他格式**
- 证据强度：【实证】= 字符串池直接可见（含错误消息/枚举/设置键）；本机 Windows 无原生反编译引擎（Ghidra win32 不支持 ELF/arm64，Hopper/IDA/Kuna 未配置），所有结论止于字符串池层

---

## 〇、引擎底座结论（REA 实证，勘误 v2 一处表述）

| 事实 | 证据 |
| --- | --- |
| 纯官方 Flutter 引擎，无魔改 | `identify_flutter_build`：clang 19.0.1，`+pgo +bolt +lto +mlgo` 为 Flutter 官方发布管线标准优化 |
| Dart 2.14 FullAOT 布局 | snapshot kind=3，四符号（`_kDartVm/IsolateSnapshotInstructions/Data`）经 ELF dynsym 定位 |
| 排版全部走 Flutter 文本 API，自研在 Dart 层 | `Paragraph::computeLineMetrics`、`Paragraph::getLineMetricsAt`、`Paragraph::getPositionForOffset`、`ParagraphBuilder::pushStyle/addPlaceholder/addText/build`、`TextPainter.*` 错误文案全套 |
| **无逐字形手摆**，引擎给行级度量 + 应用层行内微调 | 同上；与 v2 结论一致，此处为直接证据 |

**结论**：精排不是引擎魔法，是 Dart 应用层在 `ParagraphBuilder` 之上重建了一套排版决策系统。复刻不需要碰引擎。

---

## 一、精排实现：分级机制全貌（新增证据）

### 1.1 标点压缩的完整枚举（勘误/细化 v2 §3）

v2 只确认了 halt + 墨迹探测两级。字符串池给出**完整档位表**【实证】：

- `_PunctuationType.` 枚举
- `centeredPunctuation`（居中式压缩）
- `twoEmPunctuation`（双全角＝不压缩的原始态）
- `enablePunctuationCompress` / `reader.typography.punctuationCompress`（总开关）
- 墨迹探测：`probe punctuation ink failed for `（异常路径文案）、`punctuation ink`（探测结果载体）

即压缩是**三态**：不压缩（twoEm）→ 居中式（centered，引擎 halt 特性路径）→ 墨迹探测兜底。v2 的"halt 优先 + 墨迹探测失败"两条描述对应后两档，`inCompressible` 式的宽度猜测档**不存在于 Reeden**——这是它和 Legado ZhLayout 的本质区别。

### 1.2 CJK/Latin 间距

- `reader.typography.cjkLatinSpacing` + 设置说明 "CJK/Latin Spacing"【实证】
- v2 推断 0.25em 的实现独立成设置项，与标点压缩解耦

### 1.3 英文排印（v2 未覆盖，新发现）

- **连字/字距**：`reader.englishKerningLigatures`，设置说明 "Tighten letter pairs such as AV and To as the font specifies, and join fi and fl into ligatures"【实证】→ 即 FontFeature `kern` + `liga/clig`
- **断词**：`reader.englishHyphenation` + `englishHyphenationMode` 枚举 + `EnglishHyphenationMode.`【实证】→ 存在按词连字符的多档策略，不是简单 greedy
- OpenType 特性表扫描：池内可见 `halt kern liga calt clig dlig hlig smcp c2sc onum pnum tnum frac vert init medi fina isol rlig mark` 全集——CSS `font-feature-settings` 的解析输入范围

### 1.4 竖排排版管线（**重大新发现，v2/v2迁移文档均未确认**）

字符串池证据链【实证】：

- `ReaderWritingMode.` / `WritingMode.` / `VerticalGlyphForm.` 三个枚举
- `rootWritingMode` / `hasOrthogonalWritingMode` / `nested writing-mode transition` / `writing-mode mismatch`
- `writing-mode\s*:\s*vertical-(?:rl|lr)` 解析正则；`-epub-writing-mode`、`-webkit-writing-mode` 前缀兼容
- 缓存与降级："Missing vertical layout capability cache" / "Invalid vertical flow boxScopeId " / "Vertical layout fallback: " / "Vertical readable projection: " / `boxScopeId` / `boxScopeDepthLimitExceeded` / "scroll mode is not enabled for vertical flow"
- 设置项：`reader.readingDirection`（"Vertical - Left to Right" / "Vertical - Right to Left"）

**判定**：Reeden 有一套独立的竖排排版子系统（BoxScope 盒模型 + 能力缓存 + 显式降级路径），且支持 CSS `writing-mode: vertical-rl/lr` 从书籍样式触发。这与迁移文档 P2-1 指出的"删 `[style*=display:none]` 使竖排书条件版式失效"互相印证——多看竖排书在 Reeden 是真能竖排的。

### 1.5 CSS 引擎的真实能力边界（修正 v2 §"迷你 CSS"表述）

- 属性白名单是一条**完整 CSS 属性正则**（约 380 项）【实证】，含高级属性：`hanging-punctuation`、`text-combine-upright`、`text-emphasis(-style/-position/-color)`、`text-align-last`、`font-variant-east-asian`、`font-feature-settings`、`line-break`、`text-justify`
- 前缀兼容：`-epub-*` / `-webkit-*` 双前缀系统（text-emphasis、writing-mode、text-combine-upright 等）
- **三态级联显式建模**【实证】：
  - `cssParagraphSpacingMode`：书籍 CSS 优先 / 阅读设置优先 / "Body text follows reading settings; titles, quotes, and other special layouts keep the book's spacing"
  - `cssLineHeightMode`、`enableCssTextAlignIndent`（CSS text-align/indent 是否接管）
- 着重号：`TextEmphasisPosition.` / `TextEmphasisShape.` / `textEmphasisMark` / `textEmphasisUnder` / `text-emphasis-position: under;`——着重号是完整实现，不是解析容错

**勘误 v2**："真正生效的也就二三十个"低估了。生效面至少含：级联三态、text-emphasis、writing-mode、line-break、hanging-punctuation 解析。真正没做的是完整盒模型（flex/grid 只用于 UI，不进排版管线）。

---

## 二、多看兼容机制：完整清单（实证）

### 2.1 CSS 类名识别表（`duokan-*` ↔ `reeden-*` 成对注册）

| 语义 | duokan | reeden 自有 |
| --- | --- | --- |
| 单图 | `duokan-image-single` | `reeden-image-single` |
| 图注 | `duokan-image-subtitle` | `reeden-image-subtitle` |
| 主标题图 | `duokan-image-maintitle` | `reeden-image-main-title` |
| 图集 | `duokan-image-gallery(-cell)` | `reeden-image-gallery(-cell)` |
| 出血图 | `duokan-bleed` | `reeden-bleed` |
| 交互表格 | `duokan-table-interactive` | `reeden-table-interactive` |
| 全屏页 | `duokan-page-fullscreen` | `reeden-page-fullscreen` |
| 音频 | `duokan-audio` | `reeden-audio` |
| 脚注 | `duokan-footnote(-item/-content)` | `reeden-footnote(-item/-content)` |

**关键结论**：每一类多看私有语义，Reeden 都注册了**同名 reeden-* 等价类**——不是"顺带兼容"，是把它当自家标准重命名实现了一套。迁移 Legado 时直接抄 duokan-* 识别即可，不必发明两套。

### 2.2 脚注体系（完整双向机制，实证）

- 标准 EPUB 语义：`epub:type="noteref"`、`epub:type="footnote"`、`class="epub-footnote"`
- id 匹配正则：`^(?:note|footnote|endnote)\d*$`【实证】——**这是弹窗查表的键**，迁移文档 P3-1 的"footnoteId → content 映射"方案与此吻合
- `footnote-backref`（回跳引用）、"Keep footnote text at the end of the chapter; tapping a note marker still shows the popup"（正文↔章尾共存策略）
- 编辑器级支持：插入/删除/编辑脚注，"unsupported package" 错误文案说明只对 EPUB 开放

### 2.3 格式兼容面

`.txt .pdf .epub .mobi .azw .azw3 .fb2 .cbz .cbr .djvu` + `application/epub+zip` / `x-mobipocket-ebook` / zip 容器 + RAR 探测。比 v2 记录多出 **fb2、djvu、cbr**。

---

## 三、TXT 管线的内置清理规则集（实证，迁移文档未覆盖）

书内 Cleanup 工具自带一套排版预处理，全部有直接文案：

| 规则 | 文案 |
| --- | --- |
| 合并断行 | "Merge lines over 20 chars not ending with sentence punctuation, skipping short titles and indented paragraphs" |
| 段落切分 | "Split paragraphs over 100 characters at sentence-ending punctuation" |
| 段落重排 | "Reflow Paragraphs" |
| 标点整理 | "Tidy Punctuation" / `tidyPunctuationSpacing` / "Punctuation spacing tidied" |
| 全半角互换 | `fullWidthPunctuationToHalfWidth` / `halfWidthPunctuationToFullWidth`（`TxtPunctuationTransformAction.`） |
| 空段忽略 | `reader.txtIgnoreBlankParagraph` |
| 章节标题 | `reader.titleSplitPattern`（正则自定义） |

**迁移启示**：Legado 的 TXT 规则替换（BookHelp）覆盖同等功能但无 UI 化的"规则库"。这些阈值（20 字/100 字）可直接作为 Legado TXT 精排预处理器的默认参数。

---

## 四、对迁移项目的影响（勘误与新增）

1. **P2/P3 范围扩大**：v2 迁移文档的施工计划不含竖排。若要对齐 Reeden/多看观感的"完整度"，竖排是 P4+ 的大项（独立盒模型）。建议先只做 `writing-mode` 的**识别与降级提示**（横排渲染 + 提示），不做真竖排
2. **P1 增补一项**：CJK/Latin 间距实现时对齐 `reader.typography.cjkLatinSpacing` 的三态语义（关/0.25em/自定义），不要做成全局常量
3. **脚注 P3-1 方案获得实证支持**：id 正则 `^(?:note|footnote|endnote)\d*$` 直接可抄；"正文锚点 + 章尾文本共存"的展示策略省去一次设计决策
4. **CSS 引擎范围修正**：MVP 白名单至少加 `text-emphasis`（着重号，中文书常用）与 `line-break`；`hanging-punctuation` 可解析但可不实现
5. **标点压缩对齐三态**：Legado 侧实现 `不压 / 居中压 / 墨迹压` 三档，验收时与 Reeden 截图逐档对比
6. **英文排印是免费加分项**：kern+liga 一行 FontFeature 就有；hyphenation 需要断词词典，列 P4

## 五、本机 REA 能力限制（记录在案）

- 原生提供方全部不可用：Ghidra 未配置（且 win32 P0 不支持 ELF/arm64）、Hopper 不支持 win32、IDA/Kuna 未配置 → 无法做函数级反编译
- `inspect_dart_aot` 快照字符串池投影被 2× 上限截断（class tokens 2000/≥4000）
- 因此本文所有结论止于**字符串池层**；符号级验证需在 Linux/macOS 配 Ghidra 或用 IDA，对当前迁移目标（观感对齐）非必需
