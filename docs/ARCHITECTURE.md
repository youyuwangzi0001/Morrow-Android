# 源码结构与状态流

示意图：安卓端从局域网 WSS 接收到页面状态的路径。

![安卓端架构示意图](diagrams/architecture.png)

## 源码分域

生产源码在 `app/src/main/java/studio/morrow/android/`，36 个文件，无子包，一个域一到两个文件：

| 域 | 文件 | 职责 |
|---|---|---|
| 入口与壳 | `MainActivity.kt`、`Shell.kt`、`DesignTokens.kt` | Activity、主题、路由、页面装配与 insets |
| 配对与安全 | `Pairing.kt`、`PairRequest.kt`、`PairConfirmClient.kt`、`EcdhPairing.kt`、`SecureChannel.kt`、`SecretKeyProvider.kt`、`RelayCredentials.kt` | 配对状态机、ECDH、帧加密、Keystore 凭据 |
| 通道 | `RelaySocketClient.kt`、`RelayConnectionController.kt`、`RelayConnectionState.kt`、`RelayEnvelope.kt`、`RelayProtocol.kt`、`WebSocketFrames.kt`、`RelayEventSink.kt`、`RelayHint.kt` | WebSocket、信封、重连与事件落点 |
| 事件与状态 | `EventParser.kt`、`EventReducer.kt`、`EventStreamViewModel.kt`、`MorrowUiState.kt`、`ReplayPack.kt`、`IgnoreBridges.kt` | 解析、归并、去重、投影 |
| 页面 | `Workbench.kt`、`Thread.kt`、`RichText.kt`、`Sessions.kt`、`Collaboration.kt`、`Approvals.kt`、`Works.kt`、`Preview.kt`、`Settings.kt` | 工位、对话、会话、团队协作、审批、作品与设置 |
| 基础设施 | `Notifications.kt`、`Formatters.kt`、`MessageCodec.kt` | 通知、格式化、消息编解码 |

## 事件流

1. `RelaySocketClient` 收到帧，`SecureChannel` 校验计数并解密。
2. `RelayEnvelope` 解析信封，`EventParser` 把 `event` 转为强类型事件；未知类型进入 `unparsedTypes`，不崩溃。
3. `EventReducer` 归并到 `MorrowUiState`：会话、运行态、消息块、审批、团队协作成员与作品。
4. `EventStreamViewModel` 暴露状态；`Shell` 用投影函数生成各页面数据。
5. 页面只读状态并回调动作；动作经白名单方法上行，不直接改桌面数据。

## 团队协作

- `CollaborationState` 保存目标、计划版本、成员列表、并发上限与卡住提醒开关。
- `CollaborationReducer` 处理成员更新、操作追加、卡住出现/解除与乐观干预；局部事件不把未变化字段冲成空。
- `CollaborationProjection.fromState` 用桌面事件流覆盖本地基础状态；没有事件流时用本地 reducer 状态。
- 上行干预封装为 `CollaborationCommand`；协议方法名保留 `swarm.stopMember` / `swarm.retryMember` / `swarm.instruction`，集中定义为 `COLLABORATION_METHOD_*` 常量。
- 成员卡片只展示桌面给出的真实字段；没有卡住依据时明说「原因未上报」，不编理由。

## 状态与恢复

- `ReplayPack` 与 `IgnoreBridges` 处理重放包与忽略桥接，重复事件按 id 去重。
- `ApprovalQueue` 只保留手机端可做的两种决定：允许一次 / 拒绝；危险工具禁用允许。
- `Preview` 用受限 WebView 与系统解码器，单件上限 4 MiB。
- 主题、配对与通知状态分别由 `Settings`、`RelayCredentials`、`Notifications` 管理。

## 测试分层

- JVM 纯逻辑：事件解析/归并、配对与协议向量、凭据、通知策略、团队协作 reducer 与投影。
- Robolectric：页面渲染、审批交互、导航、会话列表与 Shell 装配。
- 静态验收：`scripts/verify.sh` 检查清单、签名、insets、令牌一致性与源码不变式。
- 没有仪器测试与真机证据；边界见 [VERIFICATION.md](VERIFICATION.md)。
