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
