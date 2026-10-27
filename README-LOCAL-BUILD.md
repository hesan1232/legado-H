# 本地编译说明（Windows）

本仓库为 legado-E 的本地工作副本，已包含两处本地补丁：

| 补丁 | 位置 | 作用 |
|---|---|---|
| `versionCode` 容错 | `app/build.gradle` | 源码无 `.git` 时 `git rev-list HEAD --count` 返回空串会炸构建 |
| `RssJsExtensions.jumpChapter(index, message)` | `app/src/main/java/io/legado/app/ui/rss/read/RssJsExtensions.kt` | 书源 JS 调用的跳章通道（确认弹窗 + `ReadBook.openChapter`，主线程执行） |

## 一、环境

| 组件 | 本机路径 / 版本 |
|---|---|
| JDK | `C:\Program Files\Java\jdk-17`（**必须显式指定**：`JAVA_HOME` 默认指向 JDK 1.8） |
| Android SDK | `%LOCALAPPDATA%\Android\Sdk`（android-36 由 AGP 自动补下载；licenses 已接受） |
| Gradle | wrapper 8.14.4（首次自动下载） |
| Gradle 缓存 | `D:\webProgram\project\.gradle-home`（**必须与项目同盘符**，见坑 2） |

## 二、构建

```bash
cd /d/webProgram/project/legado-E-main

# debug（包名 io.legado.app.debug，可与官方 release 共存，直接装机验证）
GRADLE_USER_HOME="D:\webProgram\project\.gradle-home" \
JAVA_HOME="C:\Program Files\Java\jdk-17" \
./gradlew assembleAppDebug

# release（签名包，包名 io.legado.app.release —— 与官方包签名不同，需卸载重装）
GRADLE_USER_HOME="D:\webProgram\project\.gradle-home" \
JAVA_HOME="C:\Program Files\Java\jdk-17" \
./gradlew assembleAppRelease \
  -PRELEASE_STORE_FILE="D:\webProgram\project\legado-E-main\keystore\legado-local.jks" \
  -PRELEASE_STORE_PASSWORD=legado2026 \
  -PRELEASE_KEY_ALIAS=legado \
  -PRELEASE_KEY_PASSWORD=legado2026
```

产物：

```
app/build/outputs/apk/app/debug/legado_app_<version>.apk
app/build/outputs/apk/app/release/legado_app_<version>.apk
```

耗时：debug 全量约 10 分钟、增量约 3 分钟；release（R8 + 资源压缩）约 20 分钟。

## 三、签名

`keystore/legado-local.jks`（alias `legado`，store/key 口令均为 `legado2026`，RSA 2048 位、
有效期 100 年）是本地自签证书，**不入 git**（`.gitignore` 已排除 `keystore/` 与 `*.jks`）。

换机或换库时请自己重新生成：

```bash
keytool -genkeypair -v -keystore keystore/legado-local.jks -alias legado \
  -keyalg RSA -keysize 2048 -validity 36500 \
  -storepass <口令> -keypass <口令> -dname "CN=legado local, O=local, C=CN"
```

⚠️ release 包与官方 `io.legado.app.release` 签名不同，**覆盖安装会失败**，必须先卸载
（书架、阅读进度、书源会清空；先做 WebDAV 备份）。

## 四、两个必踩的坑

1. **源码无 `.git`** → `parseInt("")` 让 Gradle 配置阶段直接失败。已改成 `isInteger()` 容错；
   若要合上游，先 `git init` 并提交基线。
2. **KSP + Glide 跨盘符崩溃**（`this and base files have different roots`）：项目在 D 盘、
   Gradle 缓存在 C 盘时，Glide 注解索引器做路径相对化会崩。解法是把缓存整体放到 D 盘
   （`GRADLE_USER_HOME`）。复制缓存时 Git Bash 会把 `robocopy /E` 的开关当路径，需用 PowerShell。
