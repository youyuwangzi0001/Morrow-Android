# Morrow 安卓端文档地图

> 第一次用按 [GETTING-STARTED.md](GETTING-STARTED.md) → [SCREENS.md](SCREENS.md) 的顺序读；要改代码或出包查 [BUILD.md](BUILD.md) 与 [ARCHITECTURE.md](ARCHITECTURE.md)。英文首页见 [README.md](../README.md)，中文首页见 [README.zh.md](../README.zh.md)。

当前版本 **0.2.0**，功能命名统一为「团队协作 / 协作成员」。

## 按任务找文档

| 你想做的事 | 读这篇 |
|---|---|
| 装上 APK、完成第一次配对 | [GETTING-STARTED.md](GETTING-STARTED.md) |
| 看每个页面长什么样、有哪些状态 | [SCREENS.md](SCREENS.md) |
| 搞清配对、局域网通道与安全边界 | [PAIRING.md](PAIRING.md) |
| 连不上、收不到通知、配对失败 | [TROUBLESHOOTING.md](TROUBLESHOOTING.md) |
| 搭环境、跑测试、出 release 包 | [BUILD.md](BUILD.md) |
| 看懂源码分域、事件流与状态归并 | [ARCHITECTURE.md](ARCHITECTURE.md) |
| 核对 APK 哈希、测试规模与验证边界 | [VERIFICATION.md](VERIFICATION.md) |

## 文档约定

- 功能名统一：团队协作、协作成员、成果、验收、工位、配对票据。
- 协议兼容名 `swarm.stopMember` / `swarm.retryMember` / `swarm.instruction` 只在协议说明里出现，不作为功能名。
- 数字只写一处来源：测试规模以 `app/src/test` 实际用例与 `scripts/verify.sh` 输出为准，APK 哈希只写在 [VERIFICATION.md](VERIFICATION.md)。
- 截图必须来自真实构建与模拟器，尺寸 1080×1920；示意图只解释结构，不伪装成界面。
- 不写路线图与“后续将支持”；未实现或未验证的能力当场标注。

## 截图与示意图

| 类型 | 位置 | 说明 |
|---|---|---|
| 手机截图 | `docs/screens/*.png` | 模拟器安装 release 包后 `adb exec-out screencap` 导出，1080×1920 |
| 示意图 | `docs/diagrams/*.png` | 手工绘制并提交，只解释结构与时序 |
| 封面 | `docs/cover.png` | 2560×1280，三张界面拼合 |

全部截图由 `scripts/check-docs.py` 校验：文件存在、尺寸正确、至少被一篇文档引用。
