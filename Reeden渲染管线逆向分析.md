# Reeden 渲染管线逆向分析与 Legado 迁移方案

- 分析对象：`Reeden-android.apk` v1.43.1（`app.reeden`，Flutter / Dart AOT，`lib/arm64-v8a/libapp.so` 51 MB）
- 分析方式：APK 静态逆向（字符串池、枚举名、设置说明文案、原生库符号、资源）+ Legado 源码（`D:\webProgram\project\legado-E-main`）逐文件对照
- 版本：**v2（深入版）**，2026-10-27
- 证据强度约定：**【实证】**= 二进制/源码中直接可见 ｜ **【强推断】**= 多个独立证据指向同一实现 ｜ **【推断】**= 仅符号/命名一致

---

## 0. 本次增补与勘误（先看这一节）

深入一轮之后，v1 文档有三处需要修正，其中两处是把 Legado 说低了：

| # | v1 的说法 | v2 修正 | 依据 |
| --- | --- | --- | --- |
| 1 | "两端对齐只对 HTML 列生效，普通段落是左对齐" | **错。普通段落早就两端对齐**，`addCharsToLineMiddle` + `textFullJustify`（默认 true）在干这件事，靠 `Paint.letterSpacing` 分配余量 | `TextChapterLayout.kt:1099-1162`、`ReadBookConfig.kt:239` |
| 2 | "标点挤压是假压缩，靠允许溢出" | **半对**。`ZhLayout` 的 CPS 模式确实允许溢出（`offset = 0f`），但随后 `exceed()` 会把整行**等量收紧**（每个字距都减去 `overflow/字数`）。问题是"整行均匀缩"而不是"只缩标点"，观感偏紧且不精准 | `ZhLayout.kt:138-155`、`TextChapterLayout.kt:1242-1267` |
| 3 | "Reeden 逐字形定位绘制" | **不准确**。Reeden 用 Flutter `TextPainter` 拿**行级度量**（`computeLineMetrics`），自己决定断在哪、怎么摆；不是每个字形手动摆位。它的精排赢在"行内可微调"，不是"逐字重排" | `Paragraph::computeLineMetrics`、`lineHeightScaleFactorOverride` |

新增挖到的重要机制（v1 完全没有）：

1. **标点压缩靠 OpenType 特性 `halt` + 墨迹探测**，不是纯数学 —— 见 §3.6
2. **"相邻标点间隙折叠，间隙留在朝向汉字的一侧"** —— 这是抖音/多看式挤压的准确规则描述，有原文 —— 见 §4.2
3. **书籍样式优先于阅读器设置**（三态：跟随书籍 / 跟随设置），Legado 完全没有这个能力 —— 见 §3.3
4. **首字下沉 + 图片绕排（float）** —— Legado 缺 —— 见 §3.10
5. **`BatchLayoutCacheManager` + `preLayout` / `flingPreLayout` + `PageAsset*` 失效域** —— 缓存设计可直接照搬 —— 见 §3.11
6. **TXT 内容工程全套**（合并短行 / 按句切长段 / 引号配对修复 / 净化规则体系）—— 书源净化可直接借 —— 见 §3.13

---

## 一、Reeden 渲染管道全景

```
          EPUB / TXT / MOBI / AZW3        PDF / 漫画
                    │                        │
                    ▼                        ▼
   ┌────────────────────────────┐   ┌──────────────────────┐
   │ L1 容器层                   │   │ pdfium + reflow 通道  │
   │ zip/rar/7z · OPF · spine    │   │ （灰度功能）           │
   │ nav/NCX · MOBI 分片         │   └──────────┬───────────┘
   └────────────┬───────────────┘              │
                ▼                               │
   ┌────────────────────────────┐               │
   │ L2 结构层：XHTML → DOM      │               │
   │ selector 匹配 · refines=    │               │
   │ 类名/属性/浮动全部保留        │               │
   └────────────┬───────────────┘               │
                ▼                               │
   ┌────────────────────────────┐               │
   │ L3 样式层：CSS 计算          │               │
   │ 358 属性名表 · @font-face    │               │
   │ 级联 + 用户 CSS + 书籍优先    │               │
   └────────────┬───────────────┘               │
                ▼                               │
   ┌────────────────────────────┐               │
   │ L4 模型层：Block / Paragraph │               │
   │  / TextRun / ImageRun        │               │
   │ TextPainter 逐行测量度        │               │
   └────────────┬───────────────┘               │
                ▼                               │
   ┌────────────────────────────┐               │
   │ L5 精排层                    │               │
   │ 断行·禁则·挤压·中西间距·对齐  │               │
   └────────────┬───────────────┘               │
                ▼                               │
   ┌────────────────────────────┐               │
   │ L6 分页层 reflow sections    │◀──────────────┘
   │ break-* · orphans/widows    │
   └────────────┬───────────────┘
                ▼
   ┌────────────────────────────┐
   │ L7 绘制层 Flutter Canvas     │
   │ PageAsset 缓存 · 预排版       │
   └────────────────────────────┘
```

**一句话概括**：Reeden 是"**自研排版决策 + 引擎级行度量 + 自绘画布**"的组合。它不跟浏览器比 CSS 完整度，也不跟自研引擎比字形控制，而是取中间点——把"决定"握在自己手里，把"测量"交给 Flutter/HarfBuzz。

---

## 二、逐层证据

### 2.1 L1 容器层【实证】

| 字符串 | 含义 |
| --- | --- |
| `pre-paginated` | 区分 EPUB 固定版式（漫画/画册）与可重排 |
| `FPDFLink_GetDest` | pdfium 链接 API |
| `reader.pdfReflowTrialBookIds` | PDF 重排（版式→流式）为灰度功能，按书 ID 放量 |
| `libunrar` / `libflutter_7zip` | rar / 7z 导入 |
| `libmpv` / `libmediakitandroidhelper` | 有声书播放 |
| `libonnxruntime` / `libmlkit_google_ocr_pipeline` | 本地 OCR、AI 推理 |
| `EpubXhtmlSplitPointKind` / `EpubVirtualBookFileKind` | XHTML 切分点策略（按标题层级切章）、虚拟书文件类型 |

### 2.2 L2 结构层（DOM）【实证】

- `dom` 74 次 / `xhtml` 18 次 / `selector` 23 次 → 自研解析 + 选择器
- `(?:^|[\s])(?:[\w.-]+:)?refines\s*=\s*["']([^"']*)["']` → EPUB3 `refines` 解析（注音、脚注关联）
- `isBlockLevelElement` → 自有块级元素判定表
- `EpubContentType` / `XmlNodeType` / `PreparedSelectorKeyKind` → 章节内选择器预编译（性能点）

### 2.3 L3 样式层（CSS）

358 项属性名表（附录 A）。关键增补：

**样式来源是三态，不是单链**【实证】

```
"Use text alignment and first-line indents defined by the book"
"Set alignment to Default in layout settings, or the book's text alignment will not apply"
"Set paragraph indent to Default in layout settings, or the book's first-line indent will not apply"
"Always use the paragraph spacing defined by the book" / "... from reading settings"
"Body text follows reading settings; titles, quotes, and other special layouts keep the book's spacing"
```

这四句说明 Reeden 的优先级模型是**每个属性独立可继承书籍值**，而 Legado 是"阅读器设置永远赢"。这是排版观感差异的一大来源：多看精排书 90% 的版式意图写在书里（`text-indent`、`text-align`、`margin`），Legado 一律覆盖掉，等于把精排书降级成 TXT。

对应枚举【实证】：`ReaderLayoutSource`、`ReaderLayoutScopeKey`、`ReaderTextAlign`、`ReaderWritingMode`、`ReaderTitleStyleLayout`/`ReaderTitleStyleScope`、`CssSpacingMode`、`cssLineHeightMode`、`CssFontFamilyMappingMode`。

**用户 CSS**【实证】：`reader.css`、`reader.cssStyle.scopeTab`（按书籍类型作用域）、`reader.cssFontFamilyMappings`、`AdvancedStyleTemplateCategory`（样式模板分类）。

**字体特性**【实证】：`fontFeatures`（配置键）、`font-feature-settings` / `font-variant-ligatures` / `font-kerning`（CSS）、值 `common-ligatures` / `no-common-ligatures` / `historical-ligatures` / `no-discretionary-ligatures`、标签 `liga` `clig` `dlig` `hlig` `tnum` `pnum` `vert` `halt`。

### 2.4 L4 模型层与测量【实证 + 强推断】

Flutter 引擎侧符号（这些是 `libapp.so` 里带进来的 Flutter C++ 符号，说明确实调用了）：

```
Paragraph::computeLineMetrics      ← 一次拿到整段所有行的度量
Paragraph::getLineMetricsAt        ← 按行取
Paragraph::getLineBoundary          ← 行边界（断点回溯）
Paragraph::getPositionForOffset     ← 坐标 → 字符位置（选择/点击定位）
Paragraph::maxIntrinsicWidth        ← 固有宽度（图片块、表格列宽）
Paragraph::getBoxesForRange         ← 区域盒（高亮绘制）
Paragraph::alphabeticBaseline / ideographicBaseline
```

模型侧标识【实证】：`ParagraphItem`、`PageLine`、`PageInfo`、`PageData`、`PageRegion`、`paragraphRanges`、`paragraphIndex`、`Paragraph style applied`。

**结论**：Reeden 的排版单元是 `ParagraphItem`（段落），每个段落构建一次 Flutter `Paragraph` 拿到**所有行的 `LineMetrics` + 边界**，然后自研断行在"候选断点集合"里做选择，最后按自己算出的 x 偏移绘制。这就是"行级度量 + 自研决策"。

### 2.5 L5 精排层

详见第三、四节。设置项证据：

```
reader.typography.punctuationCompress      标点挤压
reader.typography.cjkLatinSpacing          中西文间距
enablePunctuationCompress                  （运行时字段）
textJustificationMode / TextJustificationMode
justificationAndBottomAlignment            （对齐 + 底部对齐组合模式）
textAlignIndent / enableCssTextAlignIndent （标题居中时缩进补偿）
cssLineHeightMode / lineHeightScaleFactorOverride
reader.englishHyphenation / EnglishHyphenationMode / noHyphen / softHyphen
reader.englishKerningLigatures
ReaderWritingMode / WritingMode / VerticalInlineRunKind / VerticalAlign
```

### 2.6 L6 分页层【实证】

```
"Building reflow sections"       分节
pageIndex / pageCount / totalPages / pageInBook / pageInChapter
pageBreakAfter / pageBreakInsideAvoid
orphans / widows                 （CSS 属性表内）
DoublePageType / ReaderPhysicalPageSide / pageProgressionDirection
reader.scrollChapterBreakMode / scrollChapterBreakSpacingRatio
reader.simulationDoublePageSpineShadow
EbookFullscreenPageMode / FullscreenImageFitMode
```

### 2.7 L7 绘制与缓存层【实证】

```
BatchLayoutCacheManager           ← 类名被保留，批量排版缓存管理器
layoutCache
preLayout / flingPreLayout        ← 翻页/甩动时预排
reader.batchLayoutSilentProgress / reader.misc.batchLayoutSilentProgress
batch layout error section=       ← 批量排版以 section 为单位、可失败重试
PageAssetDiag / PageAssetInvalidationScope / PageAssetRetentionScope
PageLoadMiss / pageToken
reader.einkRefresh
reader.autoPager.*
```

`PageAssetInvalidationScope` + `PageAssetRetentionScope` 这一对说明：**分页产物（PageAsset）有独立的失效域与保留域**，改字号只失效受影响的域，不是全量重排。这是大书改字号不卡的真正原因。

---

## 三、关键机制深挖

### 3.1 断行策略：贪心 + 规则回退（不是 Knuth-Plass）

证据：
- 存在 `Paragraph::computeLineMetrics`（能一次拿全部行）但没有"代价/惩罚/最优解"类符号
- 存在 `lineBreakStrategy` / `TextLineBreak` / `TxtLineBreakStyle` 这类"策略枚举"，是**规则型**命名而非"最优断行"命名
- 存在 `Merge lines over 20 chars...` / `Split paragraphs over 100 characters...` 这类**预处理**规则 —— 若用 Knuth-Plass，这类预处理意义不大

【推断】Reeden 断行 = **按字符类别贪心填充 + 禁则回退 + 挤压补救**，三段式。这也是绝大多数阅读器的选择（成本/收益最优点）。

对我们的启示：**不要一上手就写 Knuth-Plass**。Legado 现有贪心 + 禁则回退的结构是对的，缺的是规则完备度。Knuth-Plass 放到 P4 做 A/B。

### 3.2 度量粒度：整段一次测量，按行切分

【强推断】流程：
1. 段落文本 + 样式 → 构建一次 `Paragraph`（Flutter）
2. `computeLineMetrics()` → `LineMetrics[]`（ascent/descent/height/baseline/lineNumber）
3. 每行 `getLineBoundary(offset)` 回溯真实断点（处理了 ICU 断词、连字符、代理对）
4. 自研规则在这套边界上做**微调**（禁则回退、挤压重排），而不是从零算断点

这条路线的好处：**词边界、复杂文种、连字、kerning 全都免费拿到 ICU/HarfBuzz 的正确结果**，自己只处理 CJK 那几条特殊规则。Legado 目前是"全部自己算"（`TextMeasure` 逐码点查宽度表），所以必须自己处理所有边界情况——这也是它 CJK 规则做了半套的原因（做全成本高）。

### 3.3 标点压缩的真实实现（本轮最重要发现）

三条独立证据拼出完整机制：

**证据 1 — 设置说明原文**【实证】
```
"Collapse the full-width gap between two adjacent punctuation marks,
 keeping the gap on the side that faces a Han character.
 Skipped when the font lacks the feature"
```
→ 规则是：**只压缩"相邻标点之间"的那一半空白，朝向汉字的一侧保留**；并且**依赖字体特性，字体不支持就跳过**。

**证据 2 — OpenType 标签**【实证】
字符串池中存在独立条目 `halt`（Alternate Half Widths，半角替代宽度），与 `liga`/`clig`/`dlig`/`hlig`/`tnum`/`pnum`/`vert` 同批出现。配置键 `fontFeatures` 存在。

**证据 3 — 墨迹探测**【实证】
```
"probe punctuation ink failed for "
```
→ 运行时会**探测标点的墨迹（ink）范围**，失败则降级。这是为了知道标点字形实际墨迹偏向哪一侧、留白多少——单纯按"半角宽度"数学切会切到墨迹。

**综合实现（强推断）**：

```
输入：全角标点 P（advance = 1em，墨迹偏向一侧）
1) 若字体支持 halt → 用 halt 特性渲染/测量，advance 变 0.5em
2) 否则探测墨迹 bounds：
     leftBearing  = bounds.left
     rightBearing = em - bounds.right
3) 相邻标点对 (P1, P2)：
     间隙 = P1.rightBearing + P2.leftBearing
     压缩掉 间隙 的一半，保留朝向汉字的一侧
4) 行首悬挂 / 行尾收进：用同一套 bearing 数据决定"能悬挂多少"
```

**为什么这条路线比"宽度乘 0.5"高级**：全角标点的墨迹并不居中（`。` 在左下、`「` 在右上），直接乘 0.5 会让标点贴到相邻汉字上。按 bearing 压才能做到"看起来等距"。

**Legado 现状**：`ZhLayout.kt:209-220` 写了 `getPostPancOffset` / `getPrePancOffset`（正是算 bearing 的两个函数！），**但全代码库没有任何调用点**（已 grep 确认）。也就是说 Legado 的作者已经把这一步想清楚并写出来了，只是没接上——这是本次迁移最"便宜"的一个收益点。

### 3.4 全角/半角转换与标点清洗

【实证】
```
fullWidthPunctuationToHalfWidth / halfWidthPunctuationToFullWidth
"Changed full-width punctuation to half-width"
"Changed half-width punctuation to full-width"
TxtPunctuationTransformAction.
"No punctuation needed cleaning in the selected chapters"
tidyPunctuationSpacing
twoEmPunctuation
_PunctuationType.
```
→ Reeden 有**独立的标点清洗管线**（按章可选执行）：全角→半角、半角→全角、间距整理、双 em 标点识别。用于 TXT 与低质量 EPUB。这是"看起来干净"的一半功劳，且**不改原文**（与排版分离）。

Legado 对应能力：只有替换规则（正则），没有标点专项清洗。书源书特别需要（各站点标点用法混乱）。

### 3.5 两端对齐

【实证】
```
TextJustificationMode. / textJustificationMode
justificationAndBottomAlignment
"Text Justification"
left | center | right | justify
```
`justificationAndBottomAlignment` 这个命名值得注意：CJK 排版里"两端对齐"常伴随"末行齐左 + 段落底部对齐"的组合需求（多栏/分页时）。【推断】它把"行内对齐"和"段落底部基线对齐"做成一个开关。

### 3.6 行高与基线

【实证】
```
cssLineHeightMode / cssLineHeightMode: （打印键）
lineHeightScaleFactorOverride
Paragraph::alphabeticBaseline / ideographicBaseline
TextLeadingDistribution.
```
【推断】`cssLineHeightMode` 处理的是 CSS 行高的经典歧义：`line-height: 1.6` 到底是"字体框的 1.6 倍"还是"字号 1.6 倍"。`lineHeightScaleFactorOverride` 则是覆盖层——用户调行距时不改 CSS，只乘一个系数。**这是 Legado 的一个真实痛点**：Legado 的 `lineSpacingExtra` 是加性 (dp)，不是乘性，所以不同字号下"行距观感"不一致。

### 3.7 分页

【实证】
- `Building reflow sections`：章节先切"节"再分页；`total_sections` / `sections.length` / `curSection=` / `batch layout error section=` 全部印证"以 section 为单位排版"
- `pageBreakAfter` / `pageBreakInsideAvoid`：分页约束（对应 `break-after` / `break-inside: avoid`）
- `orphans` / `widows`：段落在页首/页尾的最少行数
- `PageRegion` / `PageLine` / `PageInfo` / `PageData`：一页的数据模型（区域、行、元信息、状态）

【推断】分页算法：先按节排版成"行流"，再按 `visibleHeight` 切页；切页点受 `break-*` 与 orphans/widows 约束；图片块若放不下则先换页，若图高于页高则按 `FullscreenImageFitMode` 适配。

### 3.8 复杂块

| 类型 | 证据 | 备注 |
| --- | --- | --- |
| 整页图/跨页 | `duokan-page-fullscreen*`、`EbookFullscreenPageMode`、`spread` | 含左右跨页方向 |
| 出血图 | `duokan-bleed`、`bleed=` | 边距归零 |
| 图集 | `duokan-image-gallery(-cell)`、`GalleryImageUsageKind` | |
| 表格 | `colspan`/`rowspan`、`TableCellVerticalAlignment`、`TableBoxLayout`、`tableColSpan`/`tableRowSpan` | 真表格布局 |
| 注音 | `ruby-*`、`rubyFontFamily`、`VocabularyRubyContent` | |
| 脚注 | `duokan-footnote*`、`reeden-footnote*`、`epub:type="noteref"` / `"footnote"`、`Footnote` | 弹窗 |
| **首字下沉** | `"Match a Chinese character, English letter, or digit at the start of each section's first body paragraph, enlarge it, and float it left"`、`float: left; text-indent: 2em; font-size: 2em; ...` | 有完整 CSS 模板 |
| **浮动绕排** | `"Preserve drop caps, text wrap around images, and similar layouts; turn off to flow as regular paragraphs"`、`floatContainingBlockMarginLeft` | 图绕排 |
| 高亮 | `Multi-line background highlights within a paragraph fill the line spacing and merge into one block` | 跨行高亮合并 |

**浮动绕排是 Reeden 与 Legado 差距最大的单点**：Legado 的列模型假设"一行内的列水平连续"，无法表达"文字绕开左侧图片"。做这个要引入"行内可用区间"概念（每行 `[x0, x1]` 可变）。

### 3.9 缓存与预排版

```
BatchLayoutCacheManager
layoutCache
preLayout / flingPreLayout
reader.batchLayoutSilentProgress
PageAssetInvalidationScope / PageAssetRetentionScope
"registered after being used for layout, stale caches evicted"   ← 字体缓存
pageToken / PageLoadMiss
```

【强推断】三层缓存：
1. **字体/度量缓存**（`FontManager` + stale evict）：改了字体先失效
2. **排版缓存** `layoutCache`：章节 → 行流 + 页索引，键 = 章节 + 样式指纹 + 视口
3. **页面资产缓存** `PageAsset`：可绘制产物（含图片解码、背景、装饰），带失效域（改字号失效全部，改主题只失效颜色域）

【实证】触发时机：`preLayout`（进入章节前）、`flingPreLayout`（甩动方向预测）。

### 3.10 位置模型与笔记锚点

【实证】
```
selectionExtent / anchorX / anchorY / anchorJson / textPositions / initialPosition
"Failed to deep repair note positions"
HighlightRuleTarget / HighlightRuleScope / highlight_rule 表 + highlight_rule_group
"Highlights and notes count toward Excerpts, bookmarks do not"
"If the user asks you to ... first call get_book_chapter_content with for_annotation=true,
 then call create_book_annotations. Use exact quotes ... Do not invent coordinates."
```

`"Failed to deep repair note positions"` 说明 Reeden 有**锚点自修复**机制：书文件变了（重排、替换规则改了文本、重切章），旧坐标失效 → 用引文重新定位。这是做笔记系统的必备能力，Legado 目前只有 `durChapterPos` 一类字符偏移，文本一变就漂。

**锚点设计建议**（迁移时直接抄）：
```
Anchor {
  chapterIndex
  paragraphIndex          // 结构化内容才有；纯文本用 -1
  charOffsetInParagraph
  quoteBefore (8 字)      // 用于重定位
  quoteExact  (原文片段)
  quoteAfter  (8 字)
}
```
恢复顺序：精确偏移命中 → 段落内引文搜索 → 全文引文搜索 → 放弃并标记。

### 3.11 TXT / 低质量源的内容工程

【实证】
```
"Merge lines over 20 chars not ending with sentence punctuation, skipping short titles and indented paragraphs"
"Split paragraphs over 100 characters at sentence-ending punctuation"
"Show and jump by synthesized paragraphs in this chapter"
"When on, quotes that reopen each paragraph and close only at the last one (standard style) get no closing quote.
 When off, they are treated as a missing closing quote and one is added (common in web novels)"
textEditor.quotePair.multiParagraphQuotes / QuotePairIssueKind / SmartQuotesType
PurifyRuleApplyScene / PurifyRuleContentTarget / PurifyRulePreset / PurifyRuleScope / PurifyRuleUsageFilter
TxtAdDeleteScope / TxtChapterManagerOutputMode / TxtVirtualEditScope
reader.titleSplitPattern / reader.txtIgnoreBlankParagraph
"Ignore Blank Paragraphs" / "Remove Paragraph Indent" / "Add Paragraph Indent"
```

这套东西对**书源阅读**价值极高：
- **合并短行**：书源正文常被 `<br>` 拆成 10~20 字的碎片行，Legado 现在直接照排 → 每行都当成独立段落，段距乱、缩进乱
- **按句切长段**：某些源把整章塞成一段
- **引号配对修复**：网文常见"每段开头引号、只在最后收尾"
- **净化规则体系**（场景/目标/预设/作用域四维）比 Legado 的单一"替换规则"更结构化

---

## 四、精排规则规格（可直接当实现契约）

这一节把 Reeden 的规则反推成**可执行规格**，P1 阶段就按这个写。

### 4.1 字符类（CharClass）

```
HAN        汉字（U+4E00-9FFF, U+3400-4DBF, U+F900-FAFF）
KANA       仮名
PUNCT_OPEN 开标点（禁尾）： （ 《 「 『 【 〔 〈 “ ‘ ｛ ［ ｟ « 等
PUNCT_CLOSE 闭标点（禁首）： ） ， 。 、 ； ： ？ ！ 》 」 』 】 〕 〉 ” ’ ｝ ］ ％ ‰ ℃ 等
PUNCT_MID  中点类：· ・ ／ ～ — … ‥
LATIN      拉丁字母
DIGIT      数字
SPACE      空白
OTHER      其余
```

### 4.2 标点压缩规则（核心）

| 场景 | 处理 | 压缩量 |
| --- | --- | --- |
| 行首为 `PUNCT_CLOSE` | 押到上一行（避头）；压不下则悬挂（hanging，最多 0.5 em 出血到右边距） | 0.5 em |
| 行尾为 `PUNCT_OPEN` | 押到下一行（避尾） | — |
| 相邻两个 `PUNCT_CLOSE`（如 `。」`） | **折叠两者之间的全角间隙，保留朝向汉字一侧** | 0.5 em |
| 相邻 `PUNCT_CLOSE` + `PUNCT_OPEN`（如 `。」「`） | 同上 | 0.5 em |
| 连续 3 个以上标点 | 每对之间折 0.5 em，全行最多折 1.5 em（防过度压缩） | 0.5 em × n |
| 行末 `PUNCT_CLOSE`（行尾收进） | 右侧半边空白压掉 | 0.25 em（仅右侧） |
| 行首 `PUNCT_OPEN` | 左侧半边空白压掉 | 0.25 em（仅左侧） |
| 字体不支持 `halt` 且墨迹探测失败 | **跳过压缩**（宁可不压也不要压坏） | 0 |

**冲突处理优先级**：避头 > 避尾 > 相邻挤压 > 行尾收进 > 悬挂。理由：避头/避尾破坏的是"读起来断句错"，挤压只是观感。

### 4.3 间距规则

| 边界 | 间距 | 可拉伸 |
| --- | --- | --- |
| 汉字 ↔ 汉字 | 0 | 是（对齐时均分） |
| 汉字 ↔ 拉丁/数字 | 0.25 em（`cjkLatinSpacing`） | 是 |
| 拉丁 ↔ 拉丁（词内） | 0 | 否（不可断、不可拉） |
| 拉丁词 ↔ 拉丁词（空格） | 空格宽度 | 是（优先拉伸） |
| 标点压缩处 | 已压缩值 | **否**（对齐时跳过，否则压了又拉开） |
| 段首缩进 | 2 em（可配） | 否 |

### 4.4 对齐规则

```
若 段落 align == JUSTIFY 且 不是段末行 且 行内可拉伸间隙数 > 0：
    余量 = 行宽 - 实际宽
    均分到所有可拉伸间隙（汉字间 + 中西边界），每个间隙最多加 0.5 em
    若均分后仍有余量（间隙太少）→ 改为左对齐，不硬凑
否则：
    左对齐（标题按 align 居中/右）
```

**关键约束**：单行段落、段末行、以硬回车结束的行，全部不参与对齐。

### 4.5 行高与基线

```
lineHeight = cssLineHeight == normal
    ? fontMetrics.descent - fontMetrics.ascent + leading
    : cssLineHeight（绝对 px 或 em × fontSize）
基线 y = lineTop + ascent + (lineHeight - (descent - ascent)) / 2   // half-leading 居中
段距 = max(段后间距, 下一段段前间距)   // 折叠，不是相加
```

Reeden 的 `cssLineHeightMode` 就是决定第一行用哪种解释；`lineHeightScaleFactorOverride` 是用户行距滑块的乘性系数。

### 4.6 分页约束

| 约束 | 规则 |
| --- | --- |
| `break-after: page` | 强制换页 |
| `break-inside: avoid` | 块不跨页（图、表、代码块） |
| 标题 | 标题后至少跟 1 行正文，否则标题一起下移 |
| orphans = 2 | 段落跨页时，页尾至少留 2 行 |
| widows = 2 | 页首至少承载 2 行 |
| 整页图 | 独占一页；若图高于可视高 → 按 fit 缩放；若缩放后仍高于页 → 允许跨页裁切 |
| 出血图 | 左右边距归零，宽度 = 屏宽 |

---

## 五、Legado 现状精读（精确到行）

源码：`D:\webProgram\project\legado-E-main`（社区 fork，渲染核与上游一致，GPL-3.0）

### 5.1 管线

```
BookContent / EpubFile  ──(纯文本 + <img>)──▶  TextChapter
                                                  │  createLayout (TextChapter.kt:268-279)
                                                  ▼
                                            TextChapterLayout
                                     ┌────────────┴────────────┐
                           useZhLayout?                    否
                                 │                          │
                                 ▼                          ▼
                        ZhLayout(断行)              StaticLayout(系统)
                                 │                          │
                                 └────────────┬─────────────┘
                                              ▼
                            addCharsToLineFirst/Middle/Natural
                                              ▼
                                 TextLine + TextColumn（逐字 x）
                                              ▼
                                    ContentTextView.draw
```

### 5.2 度量：实际路径与两处死代码

**先修正一个此前的误判**：`TextMeasure.kt`（按码点查宽度表、CJK 等比假设）**是死代码**——全库 grep 确认它没有任何实例化点。实际测量路径是 `TextChapterLayout.kt:915` 的 `textPaint.getTextWidthsCompat(text, widthsArray, reviewCharWidth)` + `measureTextSplit()`（L1304-1326，按 `widths==0` 合并字素簇）。

也就是说 Legado 真实的度量行为是：**每个字素簇一个实测宽度（float，无取整），标点与汉字同等待遇**。这比 v2 之前描述的"CJK 等比假设"更简单也更准——CJK 等宽表那份代码写完没接上，和 `ZhLayout` 的 bearing 函数（L209-220）属于同一批"写了没接线"的遗留。

`TextMeasure` 死代码给迁移的启示：精排需要宽度缓存表时，可以复活它，但要先修掉 `ceil()` 取整（L33）——取整在长行会累积出几像素的系统误差，直接把本可放下的字挤到下一行。

死代码盘点（迁移前先通读，里面藏着作者的真实意图）：

| 死代码 | 位置 | 本来的用途 |
| --- | --- | --- |
| `TextMeasure` 整个类 | `TextMeasure.kt` | 码点级宽度缓存表 |
| `getPostPancOffset` / `getPrePancOffset` | `ZhLayout.kt:209-220` | 标点墨迹 bearing 计算（挤压/悬挂要用） |
| `ReviewColumn` 生产代码 | `TextChapterLayout.kt:1220-1226`（被注释） | 段评按钮列 |

### 5.3 断行：`ZhLayout` 五模式

`ZhLayout.kt:54-187` 主循环，命中宽度则选模式：

| 模式 | 触发条件（行 69-80） | 行为 | 缺陷 |
| --- | --- | --- | --- |
| `NORMAL` | 无异常 | 本字下移，正常断 | — |
| `BREAK_ONE_CHAR` | 前一字是开标点 / 当前字是闭标点 | 多下移一个字 | 只退 1 字，不够 |
| `BREAK_MORE_CHAR` | 上述仍冲突（行 100-117） | 向前找到合法断点 | 循环上界 `1 + startPos` 有 off-by-one 风险 |
| `CPS_1` | 当前 + 前一字都是闭标点 | `offset = 0`，本字仍算进本行 | 行超宽 → 靠 `exceed()` 事后均缩 |
| `CPS_2` | 前 1 前 2 都是开标点 | 同上 | 同上 |
| `CPS_3` | 当前闭标点 + 前 2 开标点 | 同上 | 同上 |

致命细节：`getPostPancOffset` / `getPrePancOffset`（209-220）**从未被调用**。`gap = cnCharWidth / 12.75`（208）是一个经验魔数，说明作者当时在调这个参数，最后没接上。

### 5.4 挤压的真相：`exceed()` 均缩

`TextChapterLayout.kt:1242-1267`：
```kotlin
val cc = (endX - visibleEnd) / size
for (i in 0..<size) {
    val py = cc * (size - i)      // 越靠后的字，回缩越多
    it.start -= py; it.end -= py
}
```
- 效果：整行每个字距平均减 `cc`
- 问题 1：**所有间隙一起缩**，包括汉字之间——不是"只缩标点"
- 问题 2：`textLine.exceed = true` → `checkFastDraw()` 返回 false（`TextLine.kt:256-264`）→ 该行退出 `fastDrawTextLine`，改为逐列绘制。**性能悬崖**：一本满是 `。」` 的书，大量行会走慢路径
- 问题 3：只处理"右溢出"，不管左侧悬挂

### 5.5 对齐：两条路径并存

| 路径 | 位置 | 机制 | 局限 |
| --- | --- | --- | --- |
| 普通文本 | `addCharsToLineMiddle` 1099-1162 | 有空格时调 `wordSpacing`；无空格时调 `extraLetterSpacing`（每字距 `+d`，`startX` 左移 `-d/2`） | 逐字 x 同步更新了，但 `letterSpacing` 在 API<35 不计入 `getTextWidths`，宽度计算与实际绘制可能差一点；且**不区分可拉伸间隙**——标点压缩处也被拉开 |
| HTML 列 | `justifyHtmlLine` 790-866 | 重排 `column.start/end` | 只调空格；`spaceCount <= 1` 时按"字距均分" |

`textFullJustify` 默认 **true**（`ReadBookConfig.kt:239`）。

### 5.6 绘制

`TextLine.kt:192-225`：
```kotlin
canvas.drawText(text, indentSize, text.length, startX + offsetX, lineBase - lineTop, paint)
```
- 快路径：整行一次 `drawText`，字距靠 `paint.letterSpacing` / `paint.wordSpacing`
- 慢路径：逐列 `column.draw()`（有图片、高亮、搜索结果、`exceed` 时）
- 另外还有 `CanvasRecorder`（`AppConfig.optimizeRender` 时把整行录成位图缓存）——**这是可以在精排改造后救性能的关键设施**

### 5.7 内容层：三次剥皮

| 位置 | 代码 | 后果 |
| --- | --- | --- |
| `EpubFile.kt:223` | `select("style").remove()` | 书籍 CSS 全删 |
| `EpubFile.kt:165` | `select("[style*=display:none]").remove()` | 内联隐藏元素直接删（多看常用来做条件版式） |
| `EpubFile.kt:169-176` | `if (it.attributesSize() <= 1) return; val src = attr("src"); clearAttributes(); attr("src", src)` | `<img>` 属性超 1 个就**清空全部再只写回 src** → 图片上的 `class`（`duokan-image-single` 等）丢失 |
| `EpubFile.kt:177-202` | `book.getDelTag(rubyTag)` 时把 `<ruby>` 的 `rp/rt` 删掉、文本合并进相邻 TextNode | **注音信息彻底丢弃**，且合并时可能引入/消除空白 |
| `EpubFile.kt:204` | `return HtmlFormatter.formatKeepImg(html)` | 进入压平 |
| `HtmlFormatter.kt:14` | `notImgHtmlRegex = "</?(?!img)[a-zA-Z]+(?=[ >])[^<>]*>"` | **除 `<img>` 外所有标签整体删除**，`class` 全灭 |
| `BookContent.kt:244` | 书源正文同样走 `formatKeepImg` | 书源也是纯文本 + img |

顺带一个此前没提的细节：`EpubFile.kt:164` 删 `<title>`、`165` 删 `display:none`、`166-168` 去重复封面图 —— 这几条对普通小说无害，但对**多看精排书是有损的**（多看用 `display:none` 做条件版式切换、用 `<title>` 做图注）。P2 的结构化分支要一并绕开。

所以"在导入层挂多看 shim"不成立——类名在到渲染层之前就没了。

### 5.8 能力对照矩阵（修正版）

| 能力 | Reeden | Legado | 结论 |
| --- | --- | --- | --- |
| 渲染架构 | 行度量 + 自绘 | 逐字符模型 + 自绘 | **同源**，Legado 粒度更细 |
| 断行 | 引擎边界 + 规则微调 | 全自算 + 5 模式 | Legado 可升级，不必重写 |
| 禁则表 | 完整（含 hanging） | 22 闭 + 11 开 | 补表即可 |
| 标点压缩 | `halt` + 墨迹 + 间隙折叠 | 溢出 + 全行均缩 | **需重写**（有现成死代码可复用） |
| 中西文间距 | 0.25 em | 无 | 新增，小 |
| 两端对齐 | 有（含底部对齐模式） | **已有**（文本 + HTML 两路径） | 修正"只调空格/不跳压缩处" |
| 行高 | 乘性 + CSS 语义模式 | 加性 dp | 改乘性，中 |
| 书籍样式优先 | 三态可继承 | 设置永远赢 | **新增，性价比最高** |
| 首字下沉 | 有 | 无 | 后置 |
| 浮动绕排 | 有 | 无 | 后置（要改行模型） |
| 表格 | 真布局 | 无 | 后置 |
| 注音 ruby | 有 | 无 | 后置 |
| 脚注 | 有 | ReviewColumn 可复用 | P3 |
| 结构化 HTML | 自研 DOM | **压平** | P2 必做 |
| 多看类名 | 15+ 映射 | 无 | P3 |
| 缓存 | 三层 + 失效域 | 章节内存 + 文本缓存 | 加样式指纹键 |
| 预排版 | preLayout/flingPreLayout | 预加载下一章 | 已够用 |
| 内容净化 | 整套规则体系 | 替换规则 | P1 加段净化 |

---

## 六、迁移总体设计

### 6.1 分层原则

**不要去改 Legado 的绘制模型，去改它的"决策层"。**

Legado 的 `TextLine + TextColumn`（每字带 x）已经是最适合精排的载体，问题只在"谁来决定 x"。所以改造边界划在：

```
┌ 规则层（新增）TypographyRules        ← 字类、禁则、挤压、间距参数
├ 决策层（重写）LineBreaker            ← 替代 ZhLayout，输出断点 + 挤压量 + 对齐量
├ 装配层（改）  TextChapterLayout       ← 消费决策结果，生成 TextLine/TextColumn
├ 绘制层（小改）TextLine               ← 分 Run 绘制，保住快路径
└ 内容层（分阶段）EpubFile/BookContent  ← P2 起才有结构化内容
```

### 6.2 新增类

```kotlin
// 1) 规则表
object TypographyRules {
    fun classOf(cp: Int): CharClass
    fun isProhibitedAtLineStart(cp: Int): Boolean     // 闭标点 + 小假名 + 长音
    fun isProhibitedAtLineEnd(cp: Int): Boolean       // 开标点
    fun compressRatio(a: CharClass, b: CharClass, atLineStart: Boolean, atLineEnd: Boolean): Float
    fun cjkLatinGapEm(settings: TypographySettings): Float
}

// 2) 决策结果
data class Atom(
    val start: Int, val end: Int,       // 文本区间
    val kind: CharClass,
    val advance: Float,                 // 实际推进宽度（已含挤压）
    val inkOffset: Float = 0f,          // 绘制时字形相对 advance 框的偏移
    val stretchable: Boolean = false,   // 是否可参与对齐拉伸
)

data class LineBox(
    val atoms: List<Atom>,
    val usedWidth: Float,
    val lineHeight: Float,
    val isParagraphEnd: Boolean,
    val indentPx: Float,
)

// 3) 断行器
class KinsokuLineBreaker(
    private val measure: Measurer,       // 包装 TextMeasure，支持 halt 两种笔
    private val rules: TypographyRules,
) {
    fun breakParagraph(text: String, style: ParaStyle, maxWidth: Float): List<LineBox>
}
```

### 6.3 断行主循环（伪码，可直接翻成 Kotlin）

```kotlin
fun breakParagraph(text, style, maxWidth): List<LineBox> {
    val atoms = tokenize(text, style)          // 汉字单字 / 拉丁整词 / 空格 / 标点 / 图占位
    val lines = mutableListOf<LineBox>()
    var i = 0
    var firstLine = true
    while (i < atoms.size) {
        val indent = if (firstLine) style.indentPx else 0f
        var x = indent
        var j = i
        var lastStretchIdx = -1
        var pending: Atom? = null

        while (j < atoms.size) {
            val a = atoms[j]
            if (a.isHardBreak) { j++; break }
            val gap = gapBefore(atoms, j, style)         // 中西文 0.25em
            val w = a.advance + gap
            if (x + w > maxWidth) {
                // ① 避头：下一个是闭标点
                if (a.isProhibitedAtLineStart) {
                    if (canHang(a, x + w - maxWidth)) {  // 悬挂不超过 0.5em
                        place(a, x); x += w; j++; continue
                    }
                    // 否则本字下移，先尝试挤压行尾
                    if (tryCompressTail(atoms, j, maxWidth - x)) { /* 更新 advance */ continue }
                    break
                }
                // ② 避尾：行尾是开标点
                if (j > i && atoms[j - 1].isProhibitedAtLineEnd) { j--; break }
                // ③ 拉丁词断词
                if (a.kind == LATIN && style.hyphenation && a.text.length > 4) { /* 拆分 */ }
                // ④ 普通断行
                break
            }
            place(a, x); x += w; j++
            if (a.stretchable) lastStretchIdx = j - 1
        }
        if (j == i) j = i + 1   // 死循环保护：至少放一个原子

        val isEnd = j >= atoms.size || atoms[j - 1].isHardBreak ||
                    (j < atoms.size && atoms[j].isHardBreak)
        val line = LineBox(atoms.subList(i, j), x, style.lineHeight, isEnd, indent)
        lines += if (style.align == JUSTIFY && !isEnd) justify(line, maxWidth) else line
        i = j
        firstLine = false
    }
    return lines
}
```

### 6.4 挤压实现（三档降级，必须有）

```kotlin
// 档 1：字体支持 halt → 用 halt 笔测量 + 绘制（最准，零偏移）
// 档 2：不支持 → 墨迹探测（getTextBounds），手动压 advance，字形按 inkOffset 回移
// 档 3：探测失败 → 不压（宁可不压，也别压坏）

fun punctuationAdvance(cp: Int, paint: TextPaint): Pair<Float, Float> {
    val haltPaint = paint.haltVariant()          // setFontFeatureSettings("halt")
    val normalW = paint.measureText(String(Character.toChars(cp)))
    val haltW = haltPaint.measureText(String(Character.toChars(cp)))
    return if (haltW < normalW - 0.01f) {
        haltW to 0f                            // 档 1
    } else {
        val b = Rect(); paint.getTextBounds(...)
        if (b.width() == 0) normalW to 0f      // 档 3
        else (normalW * 0.5f) to (normalW * 0.5f - b.left)  // 档 2
    }
}
```

**注意**：档 2 绘制时必须让字形按 `inkOffset` 平移，否则会切到墨迹（全角标点墨迹偏侧）。

### 6.5 绘制：保住快路径

改造后如果每行都逐列绘制，性能会崩（Legado 现在靠 `fastDrawTextLine` 整行一次 `drawText`）。设计：

```kotlin
// TextLine 新增：把列切成"等距 Run"，每 Run 一次 drawText
data class DrawRun(val startChar: Int, val endChar: Int, val x: Float)

fun buildRuns(line: TextLine): List<DrawRun> {
    // 连续列满足 |(col.start - prev.end)| < ε 且 charData 宽度一致 → 合并
    // 通常一整行只有 1~3 个 Run（除标点压缩处）
}
```

- 常规行（无压缩）→ 1 个 Run → 与现在的 `fastDrawTextLine` 等价
- 有压缩行 → 2~4 个 Run → 仍然只是几次 `drawText`，比逐字快一个量级
- `CanvasRecorder` 继续用于整行位图缓存，翻页时零绘制成本

### 6.6 缓存键

```
key = sha1(
  chapterIndex, contentHash,          // 内容变了（书源刷新）要失效
  fontSize, lineSpacingMul, letterSpacing, typefacePath,
  viewportW, viewportH, paddingL/R/T/B,
  flags: {punctCompress, cjkLatinGap, justify, indentEm, kinsoku, titleStyleId, layoutVersion}
)
```
`layoutVersion` 是关键：精排算法升级时必须让旧缓存失效，否则用户升级后看不到改善。

---

## 七、分阶段改造清单

### P1 书源书精排（1-2 周，收益立现）

书源书是纯文本 + img，**不需要内容层改造**，直接吃精排。

| # | 文件 | 改动 | 验收 |
| --- | --- | --- | --- |
| 1.1 | 新增 `provider/TypographyRules.kt` | 字类表、JLREQ 禁则表（闭 35 / 开 15）、挤压规则、间距规则 | 单元测试：200 个字符分类用例 |
| 1.2 | 新增 `provider/KinsokuLineBreaker.kt` | 按 §6.3 实现；替代 `ZhLayout` | 同一段文本，断点数与多看/Reeden 相差 ≤ 1 行/页 |
| 1.3 | 改 `ZhLayout.kt` | 保留为 fallback（老开关），或在 `useZhLayout` 分支切到新类 | 老开关仍可用 |
| 1.4 | 改 `TextChapterLayout.kt:915`（测量入口） | 实际测量在 `getTextWidthsCompat`（非 TextMeasure，那是死代码）：新增标点测量通道——`halt` 笔 / bearing 兜底，输出 `advance + inkOffset`；`measureTextSplit` 的字素簇合并规则（`isZeroWidthChar`）必须原样复用，否则选择/搜索错位 | 标点 advance 实测值与 `getTextBounds` 一致 |
| 1.5 | 改 `TextChapterLayout.kt:1099-1162` | 对齐时跳过"压缩间隙"与"标点前后"；剩余量按可拉伸间隙数均分，上限 0.5em | 行末标点不再被拉开 |
| 1.6 | 改 `TextChapterLayout.kt:1242-1267` | `exceed()` 删除（挤压改在断行期完成），不再事后均缩 | `exceed` 命中率为 0 |
| 1.7 | 改 `TextLine.kt:256-264` | `checkFastDraw` 增加"仅等距 Run 合并"路径；`exceed` 不再直接降级 | 10 万字章节首排 ≤ 800ms |
| 1.8 | 改 `BookContent.kt:244` 前 | 新增 `sanitizeForLayout()`：合并 ≤20 字且非句末的碎行、按句切 >100 字长段、去零宽字符 | 三本典型书源正文，段数下降 20~40% |

**P1 的检验标准（可量化）**：
- 随机 20 页，与多看官方阅读器逐行对比，行数差异 ≤ 3%
- 标点压缩：`。」`、`，」` 等组合的视觉间距 = 0.5 em（截图测量）
- 无"行末悬挂标点半截断"（墨迹出界）

### P2 本地 EPUB 结构化（2 周）

| # | 文件 | 改动 |
| --- | --- | --- |
| 2.1 | `EpubFile.kt:169/204/223` | 新增分支：命中"结构化排版"开关时，不动 `<style>`、不清 img 属性、不走 `formatKeepImg`；输出 `StructuredChapter(blocksJson)` |
| 2.2 | 新增 `engine/MiniCss.kt` | 迷你 CSS：解析 `<style>` 与 `style=""`；只做 `tag / .class / #id / 后代`；只实现 `text-indent / text-align / margin-* / font-size / font-weight / font-style / line-height / break-* / orphans / widows / color`；其余忽略（但**记录**，便于调试） |
| 2.3 | 新增 `engine/BlockParser.kt` | XHTML → Block 树：`Text(Paragraph) / Image / Table / FootnoteRef / Ruby / Hr`，每个 Block 带 `ParaStyle` |
| 2.4 | `TextChapterLayout.kt:900` | 新增 `setStructured()`：Block → LineBox → TextLine；图片块复用 `ImageColumn` |
| 2.5 | `BookHelp.kt` `saveText` 旁 | 新增 `saveStructured()`，与文本缓存并存；缓存键含 CSS 文件哈希 |
| 2.6 | 设置项 | 新增"书籍样式优先"三态：跟随书籍 / 跟随设置 / 混合（对齐跟书籍，字号跟设置）——对标 Reeden 的 `ReaderLayoutSource` |

**P2 验收**：章节缓存里能 grep 到 `duokan-` 与 `class=`；同一本多看书，段落缩进/居中/段距与多看官方一致。

### P3 多看兼容（1-2 周）

| # | 内容 |
| --- | --- |
| 3.1 | `engine/DuokanMapper.kt`：15+ 类名 → Block 类型 / ParaStyle（映射表见附录 C） |
| 3.2 | 图片块：`duokan-image-single` 居中、`-page-fullscreen` 整页、`-spread-left/right` 跨页方向、`duokan-bleed` 边距归零、`-gallery(-cell)` 图集 |
| 3.3 | `entities/column/FootnoteColumn.kt`：复用 `ReviewColumn` 的点击弹窗机制，锚点 `duokan-footnote-content` 取内容 |
| 3.4 | `duokan-audio` 锚点 + 去重（Reeden 原文："Drop duplicated standard audio after duokan"） |
| 3.5 | `duokan-table-interactive`：先按原样渲染（等 P4 表格） |

**P3 验收**：《诡秘之主》插图版，整页图不出边、跨页方向正确、脚注可弹。

### P4 打磨（1-2 周）

- orphans / widows 分页约束
- ruby 注音列（新列类型 `RubyColumn`，行高按上标扩展）
- 表格块（`TableBoxLayout` 思路：先算列宽 = max intrinsic width，再逐格排版）
- 首字下沉 + 图片绕排（需引入"行内可用区间"：`LineBox.availableRanges: List<IntRange>`）
- Knuth-Plass 可选开关（A/B 对比再决定是否默认开）
- 缓存指纹 + 失效域（对标 `PageAssetInvalidationScope`）

---

## 八、性能预算

| 场景 | 目标 | 手段 |
| --- | --- | --- |
| 10 万字章节首排 | < 800 ms | 原子化 + 单次测量；断行 O(n)；不在断行里做 `measureText` 单字循环 |
| 翻页 | 0 掉帧 | 页资产缓存 + `CanvasRecorder` 整行位图 |
| 改字号 | < 300 ms 出首页 | 只重排当前节（section），后台续排 |
| 大书滚动 | 内存 < 80 MB | 章节 LRU 前后各 1，位图按页释放；缓存落盘为 Block（不落行坐标） |
| 预排版 | 翻章不等待 | `preLayout` 进入章节前 + `flingPreLayout` 甩动方向预测 |

**必须避免的坑**：
1. 断行循环里逐字 `paint.measureText(String)` —— 必须走 `TextMeasure` 缓存表
2. 每字一个 `TextColumn` 对象的 GC 压力 —— 复用对象池（Legado 已有 `PaintPool`，照抄一个 `ColumnPool`）
3. `exceed` 触发的逐列绘制 —— 用 Run 合并消掉
4. 样式指纹计算放进热路径 —— 只在章节级算一次

---

## 九、风险与验证

| 风险 | 影响 | 对策 |
| --- | --- | --- |
| `Paint.setFontFeatureSettings("halt")` 对中文字体支持不一 | 挤压降级为档 2 | 启动时用"。"探测一次，结果缓存；档 2 兜底 |
| API < 35 `getTextWidths` 不含 letterSpacing | 宽度与实际绘制偏移不一致 | 手动加 `letterSpacing * textSize`；或统一改为"逐字 x 直绘" |
| 对齐与挤压互相打架 | 压了又被拉开 | 挤压处标记 `stretchable = false`，对齐跳过 |
| 缓存键漏项 | 改设置不生效 | `layoutVersion` 常量 + 全参数哈希，写单测 |
| 笔记锚点漂移 | 用户笔记错位 | 锚点存引文 + 段落索引（§3.10），不存纯字符偏移 |
| GPL 传染 | fork 后必须开源 | 自用无所谓；商用需换 Readium（BSD-3）路线 |

**验证样本**（工作区现成）：
1. `《诡秘之主》插图版（含番外）.epub` —— 多看格式，P2/P3 主样本
2. `全职高手.epub` / `神域囚徒.epub` —— 普通 EPUB，P2 回归
3. 任意书源书 —— P1 主样本
4. `《科幻世界（译文版）》2026年第05期.pdf` —— PDF 不参与（Legado 无 PDF 重排）

**逐项通过标准**：
- 断行：随机 20 页 vs 多看官方，行数差 ≤ 3%
- 挤压：`。」` 组合间距 = 0.5 em（截图量）
- 对齐：行末字符右边缘与右边距差 ≤ 1 px（排除压缩行）
- 中西间距：`中文English中文` 边界 = 0.25 em
- 分页：无孤行（页尾单行段落）出现
- 性能：见 §8 表

---

## 十、一句话总结

Reeden 的精排**不是玄学，是四件事做扎实**：
1. 内容不压平（结构 + 类名 + 书籍 CSS 都留着）
2. 规则完备（禁则全表 + 相邻标点间隙折叠 + 中西间距 + 完整对齐）
3. 挤压按墨迹算（`halt` 特性 / bearing 探测），不是按数学宽度硬切
4. 只做必要的自研（引擎给行度量，自己只决定断点与微调）

Legado 的底座比预期好（逐字模型 + 已对齐 + 已有避头尾骨架 + 已有未接线的 bearing 函数），**改造量集中在"规则层重写"，不是"引擎重写"**。P1 两周就能让所有书源书变精排，这是投入产出比最高的一步。

---

## 附录 A：Reeden CSS 属性表（358 项，完整见 `css_properties.txt`）

```
writing-mode, text-orientation, text-justify, text-indent, text-emphasis-style,
text-emphasis-position, text-emphasis-color, text-emphasis, line-break, word-break,
word-wrap, word-spacing, letter-spacing, line-height, hyphens, hanging-punctuation,
white-space, vertical-align, unicode-bidi, direction, ruby-position, ruby-align,
page-break-before, page-break-after, page-break-inside, break-before, break-after,
break-inside, orphans, widows, columns, column-count, column-width, column-span,
column-gap, column-fill, column-rule, margin-block, margin-inline, padding-block,
padding-inline, inline-size, block-size, box-decoration-break, image-resolution,
image-rendering, image-orientation, object-fit, object-position, font-variation-settings,
font-variant-ligatures, font-feature-settings, font-kerning
```

## 附录 B：Reeden 设置键（渲染相关）

```
reader.typography.punctuationCompress / cjkLatinSpacing / englishHyphenation
reader.englishKerningLigatures / typographyEnhancement / openccToggleType
reader.bionicReading / css / cssStyle.scopeTab / cssFontFamilyMappings
reader.layout / layoutScope.config / marginMax / themePage.width / themePage.height
reader.scrollChapterBreakMode / scrollChapterBreakSpacingRatio / scrollFlingCurve
reader.simulationDoublePageSpineShadow / simulationPageBackTextOpacity
reader.pdf.doubleTapZoom / pdfReflowTrialBookIds / comicMode
reader.einkRefresh / batchLayoutSilentProgress / autoPager.mode / autoPager.pageTurnIntervalSec
reader.titleSplitPattern / titleStyleId / titleStyle.bookTypeScope
reader.txtIgnoreBlankParagraph / character_extraction / continuousUnderlineMode
textEditor.quotePair.multiParagraphQuotes
```

## 附录 C：多看类名 → 处理方式

| 多看类名 | Legado 处理 |
| --- | --- |
| `duokan-image-single` | 图片块居中，独立段，上下各 0.8em 间距 |
| `duokan-image-maintitle` / `-subtitle` | 图片块 + 标题样式（居中、字重） |
| `duokan-image-gallery` / `-cell` | 图片容器，cell 按序纵向排列（暂不做网格） |
| `duokan-page-fullscreen` | 整页图：独占页、按可视区 fit |
| `duokan-page-fullscreen-spread` / `-left` / `-right` | 整页图 + 跨页方向（双页模式左右各半） |
| `duokan-bleed: leftright` / `lefttopright` | 图片块 `marginLeft/Right = -paddingLeft/Right` |
| `duokan-footnote` / `-content` / `-item` | `FootnoteColumn`，点击弹窗读 `-content` |
| `duokan-table-interactive` | 表格块（P4 前先原样转图或纯文本） |
| `duokan-audio` | 音频锚点列（去重：标准 audio 已存在则丢弃） |
| `duokan-text-indent` | `ParaStyle.indentEm = 2` |
| `duokan-text-decoration-color` | `TextColumn` 装饰线颜色 |
| `duokan-wavyline` | 波浪下划线（`PathEffect`） |

## 附录 D：Legado 关键文件索引（含行号）

| 文件 | 关键位置 | 职责 |
| --- | --- | --- |
| `model/localBook/EpubFile.kt` | 169 / 204 / 223 | EPUB 解析；**三个压平点** |
| `model/webBook/BookContent.kt` | 244 | 书源正文格式化；**压平点** |
| `utils/HtmlFormatter.kt` | 14 / 37-39 | `formatKeepImg`，**类名杀手** |
| `help/book/BookHelp.kt` | `saveText` | 章节文本缓存落盘 |
| `ui/.../provider/TextChapterLayout.kt` | 900-1027 / 1099-1162 / 1167-1192 / 1242-1267 | 排版主流程 / 对齐 / 自然排 / **事后均缩** |
| `ui/.../provider/ZhLayout.kt` | 25-29 / 54-187 / 138-155 / 209-220 | 禁则表 / 断行主循环 / **CPS 溢出** / **未接线的 bearing 函数** |
| `ui/.../provider/TextMeasure.kt` | 14-23 / 33 | 字宽表；**CJK 等比假设 + ceil 累积误差** |
| `ui/.../provider/ChapterProvider.kt` | 190-199 / 313-358 | 缩进宽 / 视口计算 |
| `ui/.../entities/TextLine.kt` | 45-49 / 192-225 / 256-264 | 行度量字段 / 快路径绘制 / **慢路径判定** |
| `ui/.../entities/TextChapter.kt` | 268-279 | 触发排版 |
| `ui/.../entities/column/*` | — | TextColumn / ImageColumn / ReviewColumn / TextHtmlColumn |
| `utils/PaintExtensions.kt` | 20-45 | `getTextWidthsCompat`，letterSpacing 补偿 |
| `help/config/ReadBookConfig.kt` | 239 / 248 / 561-564 | `textFullJustify` 默认 true / `useZhLayout` / 默认排版参数 |

## 附录 E：可直接参考的开源实现

| 项目 | 借鉴点 |
| --- | --- |
| **crengine**（KOReader 核心，GPL） | 唯一完整实现 CJK 精排的开源引擎：禁则、挤压、ruby、竖排；**只读代码学行为，别抄（GPL 传染）** |
| **W3C 《中文排版需求》CLREQ / JLREQ** | 禁则字符分类表、挤压规则的权威定义 —— 抄规范不侵权 |
| **typst** `linebreak.rs` | 干净的 Knuth-Plass 实现（P4 升级用） |
| **foliate-js** `paginator.js` | 分页边界情况（图注、跨页元素） |
| **Pangu.js** | 中西文间距的边界判定 |
| **Readium kotlin-toolkit**（BSD-3） | 若最终不想背 GPL，用它当 EPUB 骨架 |
