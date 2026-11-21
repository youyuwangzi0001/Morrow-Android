# 八个页面

> 截图全部来自模拟器安装 release 包后的真实界面；会话名、审批内容与成员任务来自中继侧样例载荷，不是真实用户数据。尺寸 1080×1920，未缩放。

## 工位

未配对时显示空态与配对入口：

![工位未配对空态](screens/workbench-unpaired.png)

在线后显示连接状态、运行中的任务（步数与已用时长）、待审批数量、今日统计与最近四件成品：

![在线工位](screens/workbench-online.png)

## 会话

会话列表按「待我决定 / 运行中 / 其他会话」分组：

![会话列表](screens/sessions.png)

切换会话后只显示目标会话自己的内容：

![切换后的会话](screens/session-switched.png)

## 对话

消息历史 + 输入框；结构化表格、代码块、行级 diff 与工具卡按桌面下发的块渲染：

![对话里的表格、行级 diff 与折叠](screens/thread-rich.png)

键盘弹出时输入框完整露在键盘上方：

![输入框与键盘 insets](screens/thread-ime.png)

手机发消息触发桌面一轮：计划卡与回复表格：

![手机发消息触发的回复](screens/thread-reply.png)

## 团队协作

总目标 + 成员卡片：状态、步数、最近动作、用量、卡住依据与可执行操作。协议方法名仍是历史 `swarm.*`，界面统一称团队协作。

![团队协作成员页](screens/collaboration.png)

## 权限审批

两条待处理，每条给出工具、目标、参数、类别与 120 秒倒计时；允许前过系统生物识别，危险工具禁用允许：

![审批队列](screens/approvals.png)

## 作品

按需拉取作品库并展示成品清单；图片、PDF 首页、受限 WebView 中的 HTML 与系统可解码视频可预览，单件上限 4 MiB。

## 配对

第一步复制配对请求：

![配对第一步](screens/pairing-step1.png)

第二步粘贴票据并输入六位码：

![配对第二步](screens/pairing-step2.png)

## 设置

深色主题：

![设置深色主题](screens/settings-dark.png)

浅色主题：

![设置浅色主题](screens/settings-light.png)

设置包含主题切换、通知权限状态、两步清除配对、版本与生物识别状态。

## 页面进不去时

- 配对页进不去：确认桌面已开启远程通道并生成票据。
- 工位一直离线：看 [TROUBLESHOOTING.md](TROUBLESHOOTING.md) 的连接条目。
- 团队协作页只读：桌面没有同时下发项目、会话与成员任务 id 时，干预按钮不会出现，这是预期行为。
