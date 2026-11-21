# 交付物与验证记录

这一篇是唯一可以引用交付哈希与检查结果的地方。其他地方只写结论，不复制数字。所有数字来自本机实测（2026-12-16）。

## 交付产物

| 文件 | 字节数 | SHA-256 |
|---|---:|---|
| `Morrow-Android-0.2.0.apk` | 2,421,822 | `26fc5ddef3e6e14be7b9548d0d90c3cd81ba49adad97e310415a2346621f377e` |

与 `deliver/SHA256SUMS.txt` 逐条一致。APK 的静态事实（`aapt2 dump badging` 实测）：

| 字段 | 值 |
|---|---|
| 包名 | `studio.morrow.android` |
| versionName / versionCode | `0.2.0` / 2 |
| minSdk / targetSdk / compileSdk | 26 / 35 / 36 |
| 声明的权限 | `INTERNET`、`USE_BIOMETRIC`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_DATA_SYNC`、`POST_NOTIFICATIONS`、`USE_FINGERPRINT` |
| 签名 | release keystore（自签名，`CN=Morrow Release`，证书 SHA-256 `567199120a48ec8e954add6aa5ac77cb257cefcbde62261598d9aad55c57ad63`） |

`INTERNET` 权限在 0.2.0 的包里是存在的。较早的文档曾写过「随包 APK 缺 INTERNET 权限」，那是 0.2.0 之前的构建状态，已不再成立。

## 测试与检查

| 检查 | 规模 | 结果 |
|---|---|---|
| JVM 用例（`scripts/run-jvm-tests.sh`） | 84 个测试类、35 个测试文件、1,119 项 | 全部通过（2026-12-16 精简后完整复跑：84 个测试类并行汇总「通过 1119 项，失败类 0 个」，汇总与逐类日志归档在 `docs/evidence/jvm-all-2026-12-16.log` 与 `docs/evidence/jvm-2026-12-16/`） |
| 静态验收（`scripts/verify.sh`） | 32 节、279 项断言 | 279 通过 / 0 失败（2026-12-16 精简后复跑，日志 `docs/evidence/verify-run-2026-12-16.log`） |
| 文档校验（`scripts/check-docs.py`） | 43 个 Markdown | 通过：链接、锚点、截图尺寸与引用齐全（2026-12-16 复跑） |
| 构建 | `:app:assembleRelease` | 通过，产出已签名 APK（2026-12-16 清理缓存后全量重建，日志 `docs/evidence/android-release-2026-12-16.log`） |
| 生产代码规模 | 36 个文件 / 14,250 行 / 508,164 B | 无子包，一个域一到两个文件；较精简前 16,851 行（−15.4%）、591,442 B（−14.1%） |

- `verify.sh` 覆盖：debug 构建、清单与 SDK 等级、图标密度、v2 签名、设计令牌、insets、协议向量、各卡功能断言。它不跑 Robolectric（那一步由 `run-jvm-tests.sh` 并行跑，结果日志在 `docs/evidence/`）。
- 本机工作区路径含中文，Gradle 的 test worker 无法启动（`ClassNotFoundException`），因此 JVM 用例一律走 `scripts/run-jvm-tests.sh`；这是环境限制，不是工程缺陷。
- Robolectric 运行时（SDK 34 / 35 的 `android-all-instrumented`）需要从 Maven 仓库下载。本机直连较慢，可用镜像预取到 `../.build/robo-home/.m2/repository/org/robolectric/android-all-instrumented/`（SDK 34 为 `14-robolectric-10818077-i7`，SDK 35 为 `15-robolectric-13954326-i7`）。缓存清理后重跑 `verify.sh` 前需要重新准备。

## 本轮（2026-12-16）改动

| 项 | 内容 |
|---|---|
| 命名统一 | `Swarm.kt` → `Collaboration.kt`；`SwarmState` / `SwarmReducer` / `SwarmProjection` / `SwarmCommand` / `SwarmScreen` / `Route.Swarm` / `swarmMembers` 等统一改为 `Collaboration*`；测试类改为 `CollaborationTests` / `CollaborationCommandWiringTest` / `CollaborationProjectionTest`；测试标签常量 `ComposerTags.SWARM_ENTRY` 改名 `COLLABORATION_ENTRY`；协作页标题与文档统一为「团队协作」；主源码不再出现 `Swarm` 功能符号 |
| 协议兼容 | 桌面协议里的三个历史方法名 `swarm.stopMember` / `swarm.retryMember` / `swarm.instruction` 保持原值，集中定义为 `Collaboration.kt` 中的 `COLLABORATION_METHOD_*` 常量，由 `MainActivity` 在 Stop / Retry / Instruction 命令中直接使用；`grep -rn 'swarm\.' app/src/main` 只命中这三行常量定义 |
| 代码精简 | Kotlin 词法级移除注释与空行（正确处理字符串模板、原始字符串、字符字面量与嵌套块注释）；除字符串/原始字符串内部以外功能代码空行全部清除（392 行）；主源码 16,851 → 14,250 行（−2,601，−15.4%），字节 591,442 → 508,164（−14.1%）；保留 `verify.sh` 静态断言引用的 2 处关键说明注释（`EventStreamViewModel.kt` 顺序保证、`SecureChannel.kt` 解密成功才推进计数） |
| 验收脚本兼容 | `scripts/token-parity.mjs` 的桌面 CSS 读取器改为兼容单行压缩与多行可读两种格式（`:root{...}` / `:root {`、`[data-theme='light']{...}`），仍比对 73 项并输出 73 项全部一致；`verify.sh` 的断言没有放宽 |
| 文档重写 | 根 `README.md` / `README.zh.md` 与 `docs/` 正文按当前实现重写；截图 `screens/swarm.png` 改名 `screens/collaboration.png`，`scripts/build-assets.py` 与封面/示意图同步重生成；清理 7 个 2026-11-23 遗留且未被引用的旧证据日志（其中 2 个为 `swarm-*.log`，5 个为其他旧命名） |
| 重新构建 | 清理 `app/build`、`.gradle`、`.kotlin`、`build-evidence-prerun` 后重跑 `:app:assembleRelease`（1 分 42 秒），产出已签名 APK 并更新 `deliver/SHA256SUMS.txt`；`aapt2` 核对 versionName 0.2.0 / versionCode 2 / 权限列表，`apksigner verify` 核对 v2 签名与证书指纹 `567199…ad63` |

界面与代码中的功能名统一为「团队协作 / 协作成员」；历史协议名只在协议说明与兼容常量里出现，不再作为功能名。

## 模拟器运行记录（2026-11 轮次，本轮未重跑）

2026-11 轮在 Android 14（API 34，x86_64，1080×1920）模拟器上安装过当轮 APK，并用桌面中继完成过一次真实配对：

1. 桌面中继签发六位码票据，手机粘贴票据并输入六位码，界面转为「配对成功」。
2. 中继日志依次出现 `welcome`、`snapshot`，连接计数变为 1。
3. 重启应用后工位页显示在线、运行中任务与待审批，倒计时正常走字。
4. 对话页发送消息后，桌面真的启动一轮（`run_started` → `message_delta` → `message_completed` → `run_finished`），手机显示计划卡与回复表格。

这一条记录证明的是「安装、配对、握手、快照、消息往返与界面投影能跑通」，不构成真机证据。本轮只做了构建与 JVM/静态验收，没有重跑模拟器，也没有重新截图。

同轮还修掉三个上行缺陷并留有用例：上行在主线程写 socket 改走 IO 线程、`RelaySocketClient.lastSendFailure` 记录失败原因、空闲超时改为发 ping 而不是判死。

## 截图清单

| 文件 | 页面 | 状态 |
|---|---|---|
| `screens/workbench-unpaired.png` | 工位 | 未配对空态 |
| `screens/workbench-online.png` | 工位 | 在线，含运行中任务与两条待审批 |
| `screens/sessions.png` | 会话 | 待我决定 / 运行中 / 其他会话三组 |
| `screens/session-switched.png` | 会话 | 切换后只显示目标会话自己的内容 |
| `screens/thread-rich.png` | 对话 | 表格、行级 diff、展开全文入口（README 正文引用这张） |
| `screens/thread-ime.png` | 对话 | 键盘弹出，输入框完整露在键盘上方 |
| `screens/thread-reply.png` | 对话 | 手机发消息触发的一轮：计划卡 + 回复表格 |
| `screens/collaboration.png` | 团队协作 | 总目标 + 三个成员卡（原 `swarm.png`，本轮改名） |
| `screens/approvals.png` | 审批 | 两条待处理，四段信息与倒计时 |
| `screens/settings-dark.png` | 设置 | 深色主题 |
| `screens/settings-light.png` | 设置 | 浅色主题 |
| `screens/pairing-step1.png` | 配对 | 第一步，配对请求 |
| `screens/pairing-step2.png` | 配对 | 第二步，票据与六位码 |

截图来自 2026-11 轮次的模拟器 `screencap`，未经缩放或重绘；界面里的会话名、审批内容与成员任务来自中继侧的样例载荷，不是真实用户数据。本轮只校验了尺寸与引用，没有重拍。

另有 `diagrams/architecture.png`、`diagrams/pairing-flow.png` 两张示意图与 `cover.png` 一张封面，均由 `scripts/build-assets.py` 生成；本轮已按「团队协作」命名重新生成。

## 验证边界

以下事项**没有**验证过，不能当成已验证：

- 真机运行。界面证据来自模拟器，且是 2026-11 轮次的记录；本轮没有重跑模拟器。
- 通知投递、通知动作按钮、免打扰合并的实际表现。
- 生物识别弹窗。模拟器没有录入指纹。
- 后台保活与前台服务在系统省电策略下的存活时间。
- 公网中继。它仍是占位实现，跨网络连接不可用。
- 与除本仓库记录之外的其他桌面版本配对。
- 本轮未重新截取界面截图；截图内容对应 2026-11 轮次的界面，协作页标题统一为「团队协作」后的截图更新留待下次模拟器轮次。
- 精简后的全量 JVM 用例（84 类 / 1,119 项）与 `verify.sh` 32 节 / 279 项断言均在 2026-12-16 重新执行并通过；Robolectric 运行时使用预先从镜像拉取的 SDK 34 / 35 `android-all-instrumented` 缓存。

## 复现

```bash
# 1. 校验分发文件
sha256sum deliver/Morrow-Android-0.2.0.apk

# 2. 构建并验收（需要 JDK 21 与 Android SDK；环境变量按本机路径设置）
export GRADLE_BIN=/path/to/gradle-8.14.3/bin/gradle
export ANDROID_HOME=/path/to/android-sdk
bash scripts/verify.sh

# 3. 装到设备
adb install -r deliver/Morrow-Android-0.2.0.apk
```

- 构建前请确认工程路径与 Android SDK 路径都是纯 ASCII，否则 `aapt2` 与模拟器会读不到资源。
- `scripts/run-jvm-tests.sh` 默认从 `../.build/gradle-8.14.3` 找 Gradle；不在该位置时用 `GRADLE_BIN` 指定。
- `docs/evidence/` 下的日志由 `verify.sh` 重写，记录最近一次本机运行。
