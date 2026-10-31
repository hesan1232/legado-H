# 书源正文 CSS 出参规范

> 面向：番茄 / 微信读书这类「自己拼正文 HTML」的书源作者。
> 目的：让章节正文在**本版**能带样式，同时在**老版本阅读**里不出错、不改旧交互。
> 全部结论都在 legado-E 源码里取过证，行号对应当前 HEAD。

---

## 0. 一句话结论

**书源必须输出「保留 class 的结构化 HTML」，样式表写在 `ruleContent.css`。**
把正文洗干净成纯文本（现在的 `fqCleanContent`）和「让正文带 CSS」是互斥的 ——
CSS 没有选择器靶子，写了也不会命中。

---

## 1. App 侧到底有几条通路

同一章正文，本版有三条互斥的渲染通路，进哪条由**书源输出形态 + 开关**决定：

| 通路 | 触发条件 | 消费的东西 | 能用的样式粒度 |
|---|---|---|---|
| **结构化（精排）** | ① 开关「按书籍样式排版」= `ReadBookConfig.useStructuredEpub` 打开<br>② 本章采到了原始 HTML（`.rh` 缓存） | `SourceStructuredLoader.buildFromHtml`：raw + `ruleContent.css` → `EpubStyleComputer` 算样式 → `EpubParagraphBuilder` 出段落 | **全量**：字号/字色/加粗/斜体/下划线/上下标/对齐/缩进/行高/盒子边框背景/图片绕排 |
| **`<usehtml>` Span** | 正文里有 `<usehtml>…</usehtml>` 且开关「适配特殊样式」`AppConfig.adaptSpecialStyle` 打开 | `TextChapterLayout.setTypeHtml` → `HtmlCompat.parseAsHtml` | **六种**：`<big>/<small>`（相对字号）、`<font color>`/`<span style="color">`（字色）、`<a href>`（链接）、`<b>/<strong>`（粗）、`<i>/<em>`（斜）、`<u>`（下划线） |
| **压平纯文本** | 以上都不满足 | `HtmlFormatter.formatKeepImg` 剥成文本 + `img` | 只有阅读器全局的字号/行距/缩进 |

### 1.1 三个必须知道的约束

1. **`.rh` 只在开关打开时才采**（`BookContent.shouldCaptureRaw`）。
   开关关着 → 没有 raw → 结构化路径直接 `return null`，`ruleContent.css` 一行都不生效。
2. **书源不解析任何外部样式表**（`SourceStructuredLoader` 里 `loadCss = { _, _ -> "" }` 是刻意的）。
   站点 `<link rel=stylesheet>` 一律不抓 —— 抓它会让排版随网络/防盗链/UA 随机变化。
3. **书源 css 拼在 body 末尾**，层叠顺序：
   `多看合成规则 → 站点内联 <style> → 书源 ruleContent.css`。
   同特异度时书源赢，这是书源作者唯一能压住站点的地方。

---

## 2. 书源该怎么出参

### 2.1 正文规则（`ruleContent.content`）

**要 CSS 就输出 HTML，别输出纯文本。** 最低要求：段落用 `<p>`，标题用 `<h1>~<h6>`，
要区分的块加 `class`。示例（出版书场景）：

```html
<usehtml><h2 class="yjbt">第一章 湖面隆起的黑色团块</h2><p class="zw">正文第一段……</p><p class="tz"><img src="https://…/fig1.jpg" alt="图1"></p></usehtml>
```

四条硬规则，踩一条就白干：

| 规则 | 为什么 |
|---|---|
| `<usehtml>` 块**必须在本段内闭合、不能跨行** | `TextChapterLayout` 按 `\n` 切段后逐段判 `startsWith("<usehtml>")`，再用 `lastIndexOf("<")` 找闭合点。跨行 = 后半截脱离保护、被当普通文本净化 |
| 正文里**禁止 `<style>` / `<script>` 块** | `HtmlFormatter.formatKeepImg` 只剥标签不剥文本 ⇒ CSS 源码会以正文文字显示给读者。`AppPattern.styleScriptRegex` 是兜底，不是许可 |
| **`class` 必须留着** | 压平路径本来会剥掉所有非 img 标签，但 raw 采集发生在压平之前（`restoreUseHtml` 之后），class 是 CSS 唯一的锚 |
| 图片 `src` **绝对地址** | 相对路径在结构化路径里按章节 URL 解析；跨域/防盗链要自己处理 |

### 2.2 样式表（`ruleContent.css`）

书源 JSON 里新增一个字段即可（`ContentRule.css`，P3-0b 引入）：

```json
"ruleContent": {
  "content": "<js>…</js>",
  "css": ".yjbt{text-align:center;font-size:1.3em;font-weight:bold;margin:1.2em 0 .8em}\n.zw{text-indent:2em;line-height:1.6}\n.tz{text-align:center;font-size:.85em;color:#888}"
}
```

- 支持完整 CSS 选择器（标签/类/后代/属性），因为消费方就是一套真级联引擎。
- `url(...)` 会按**章节 URL** 自动绝对化（`SourceStructuredLoader.absolutizeCssUrls`）：
  `data:` / `http(s):` 原样，`//host/x` 补 `https:`，其余按章节页解析。
- **改了 css 会自动重建缓存**：`.st` 缓存桶名里拼了 css 的 hash（`cssCacheTag`），
  不会出现「改了没反应」。

### 2.2.1 动态 css（`@js:` / `<js>`，P4-13）

`css` 以 `@js:` 或 `<js>` 开头时按**规则**求值，作用域有 `book` / `chapter` /
`java` / `cache` / `cookie`，返回值当样式表用。适用两种真实场景：

```json
"css": "@js: book.name.indexOf(\"画集\")>=0 ? \".zw{text-align:center;text-indent:0}\" : \".zw{text-indent:2em}\""
```

```json
"css": "<js>var u=book.getVariable('cssUrl');return java.ajax(u)</js>"
```

- **整本一致的样式**：规则里返回同一份字符串即可（建议配 `cache`，别每章重算）。
- **每章不同的样式**：按 `chapter.title` / `chapter.index` 分支返回。
- 求值发生在**读章时**，网络请求会计入翻章耗时 ⇒ 书源自己用 `cache` 缓存。
- **求值失败 = 本章没有书源 css**（返回 null 而不是 `@js:` 原文），
  绝不会因为一条坏规则把整张样式表搞崩。
- 结果进缓存桶指纹：每章各自的 css 形成独立桶，互不污染。


### 2.3 老版本兼容写法（双保险）

老版本不认识 `ruleContent.css`（`ContentRule` 的自定义 `JsonDeserializer` 会**忽略未知字段**，
导入不报错、只是没样式），所以还要在 HTML 里留一层老版本能吃的语义：

```html
<p class="zw"><big>小标题</big></p>          <!-- 老版：1.25x；新版：走 css -->
<p><font color="#888">图注</font></p>        <!-- 老版：字色；新版：走 css -->
```

`<big>/<small>/<font color>/<a>` 是 androidx `HtmlCompat` 唯三映射成 span 的写法，
两边都不冲突。

> **P4-13 起**：`<b>/<strong>`（粗）、`<i>/<em>`（斜）、`<u>`（下划线）在 Span 通路里
> **也已经生效**（`TextHtmlColumn` 带上 `bold/italic/underline`）。所以双保险写法可以扩成
> `<b>书名</b>`、`<u>脚注</u>` —— 老版本照样认这两个标签。


---

## 3. 兼容矩阵

| | 老版本阅读（无 `ContentRule.css`） | 本版·开关 OFF | 本版·开关 ON |
|---|---|---|---|
| 书源输出纯文本（现状） | 正常 | 正常 | 正常，但**没有样式可上** |
| 书源输出 `<usehtml>` + `<big>/<font>/<a>` | 部分生效 | 部分生效（Span 通路照走） | **全量生效**（结构化优先） |
| 书源输出 `<p class>` + `ruleContent.css` | 忽略 css，压平成文本（不报错） | 同左（开关关着不采 raw） | **全量生效** |
| 书源输出 `<style>` 块 | **CSS 源码泄漏成正文** | 同左 | 同左（`formatKeepImg` 先删块） |

要点：
- **开关关着的时候，本版的行为 = 老版本**。所以书源出参只要保证「压平后仍是通顺正文」，
  就不可能把老用户搞坏。
- 唯一会真的搞坏的是 `<style>` 块 —— 任何版本都会把 CSS 当正文显示。

---

## 4. 现状实测（番茄 / 微信读书）

| 项 | 番茄小说书源 | 微信读书书源 |
|---|---|---|
| `ruleContent.css` | **没有** | **没有** |
| 正文形态 | `<js>` 拼装后经 `fqCleanContent` **洗成纯文本 + img** | `@js: WRRULES.content(...)`，同样是压平正文 |
| 能否吃到 CSS | **不能**（class/标签全被剥，CSS 无靶子） | 不能 |
| 书架同步 | 登录面板「📤 复制番茄书单」→ 书架→切分组→导入书单（批量，`name+author` 精确匹配） | 只有发现页「📖 我的书架」分类，**逐本**长按加入，无批量 |

### 4.1 番茄为什么现在洗得这么狠

`fqCleanContent` 剥掉一切非 img 标签，是被**旧问题**逼出来的，不是偏爱纯文本：

- 出版书版权页整块 `<style>`，不删就变成正文文字；
- 番茄网页 `p>blk` 的 `blk` 是私有标签，留着压平路径也不认；
- 段评气泡 `@@FQCHIP:N@@`、分隔线 `@@FQDIV@@` 两个标记都靠「剥标签后纯文本仍在」才活得下来。

⇒ **要开 CSS，必须动 `fqCleanContent`**：至少保留 `<p>` 与 `class`，其余（PUA 解码、标记替换、
图片 https 化、块级换行）保持原样。这是一次有回归风险的改动，需要单独一批做，
配套 `_test_clean.js` 断言，并抽样 5 本书对比清洗前后段落数与标记存活。

### 4.2 微信读书书源的差距

它连「复制书单」都没有。补法照番茄：登录面板加一个按钮，
`GET /web/shelf/sync?userVid=&synckey=0` 取 `books[]` → 拼 `[{name,author,origin}]` →
`java.copyText`。`origin` 用书源自己的 `bookSourceUrl`，配合 App 侧新增的锁源匹配。

---

## 5. 落地清单（按性价比排序）

| 优先级 | 事项 | 风险 |
|---|---|---|
| P0 | 书源补 `ruleContent.css`（纯增量，无 css 就等价于现在） | 极低 |
| P1 | `fqCleanContent` 保留 `<p>` + `class`，补 `_test_clean.js` 断言 | 中（影响现有交互） |
| P1 | 微信读书书源补「复制书单」按钮 | 低 |
| P2 | `setTypeHtml` 支持 `StyleSpan(BOLD/ITALIC)` / `UnderlineSpan`（复用 `RunStyle`） | 中（热路径，需逐行取 span 缓存） |
| P2 | 番茄出版书的 `class → 语义` 映射表（`yjbt/ejbt/sjbt/zw/tz`） | 低（纯数据） |

---

## 附：代码锚点

| 结论 | 位置 |
|---|---|
| `ruleContent.css` 字段定义与层叠说明 | `data/entities/rule/ContentRule.kt:26-35` |
| 书源 css 拼 body 末尾 / url 绝对化 / 缓存指纹 | `help/book/SourceStructuredLoader.kt:79-125,156-183` |
| raw 采集门禁 | `model/webBook/BookContent.kt:324-328` |
| `<usehtml>` 占位保护与还原 | `model/webBook/BookContent.kt:271-296,338-348` |
| `usehtml` 段落识别（单行约束来源） | `ui/book/read/page/provider/TextChapterLayout.kt:560-566` |
| Span 通路只抽三种 span | `TextChapterLayout.kt:884-886`（`extractTextSize/Color/LinkUrl`） |
| 压平会剥掉一切非 img 标签 | `utils/HtmlFormatter.kt:15,38-48` |
| `style/script` 整块删除 | `utils/HtmlFormatter.kt:46`、`utils/AppPattern.kt` `styleScriptRegex` |
