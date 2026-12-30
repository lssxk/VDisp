# 许可证说明与合规要点

## 为什么是 AGPL-3.0

VDisp 的 `daemon/src/com/vdisp/DisplayInput.java` 和 `ShellUiAutomation.java` 两个文件
**移植自 Operit2**（https://github.com/AAswordman/Operit2）的 `android-ui-server/`。
Operit2 仓库根 `LICENSE` 是 **AGPL-3.0**，而 `android-ui-server/` 目录内没有单独的许可证声明，
所以继承 AGPL-3.0。衍生产品必须沿用同一许可，因此 VDisp 整体以 AGPL-3.0 发布。

两个文件的修改（均已在文件头注明）：

| 文件 | 相对 Operit2 原版 |
|---|---|
| `DisplayInput.java` | 精简；新增 `tap` / `longPress` / `swipe` 便捷手势 |
| `ShellUiAutomation.java` | 精简为 `windows` / `dumpTree` / `screenshot` / `setText` / `close`；适配 `com.vdisp` |

## AGPL-3.0 对你意味着什么

- 你可以自由使用、修改、分发、甚至商业使用 VDisp；
- 如果你修改后**分发**（比如发 APK、发源码、发改进版），必须同样以 AGPL-3.0 开源，
  并保留 `LICENSE` 与版权声明；
- AGPL 第 13 条：如果你把（修改后的）VDisp 作为网络服务提供给他人使用，
  也必须向他们提供对应源码；
- 不要删除 `LICENSE`、`THIRD_PARTY_NOTICES.md` 以及两个衍生文件头部的来源声明。

## 想换成 MIT / Apache-2.0？

如果你想用更宽松的许可证，可以**重写这两个文件**（clean-room）：

- `DisplayInput`（116 行）：只需要 `InputManagerGlobal.injectInputEvent` + `setDisplayId`，
  再实现 `tap/longPress/swipe/key`，都是通用技术；
- `ShellUiAutomation`（458 行）：反射 `UiAutomationConnection` 连接 `UiAutomation`，
  然后遍历 `getWindowsOnAllDisplays()` 读控件树、`captureDisplay` 截图、`ACTION_SET_TEXT` 设文字。

重写后其余代码（App UI、`Daemon` 主体、`VdDisplay`、`VdServer`、`HttpApi`、插件、脚本）
都是原创，可以把整体换成 MIT 或 Apache-2.0（保留 Shizuku 的 MIT 声明）。

> 另一个选择：删除这两个文件，改用 `input tap` 子进程 + 完全不提供 `ui_dump`（不推荐，会失掉核心能力）。

## 其他第三方

| 组件 | 许可 | 义务 |
|---|---|---|
| Shizuku API 13.0.0（`app/libs/*.jar`） | MIT | 保留版权与许可声明（见 `THIRD_PARTY_NOTICES.md`） |
| CodexGo（借用部分小窗常量与 flags 思路，未复制源码） | Apache-2.0 | 注明出处、附许可全文（`licenses/Apache-2.0.txt`）；已写入 `THIRD_PARTY_NOTICES.md` |
| Android / AOSP 常量 | Apache-2.0 | 常量数值本身无版权，仅说明 |

## 发布清单（开源前自查）

- [x] `LICENSE`（AGPL-3.0 全文，带项目头）
- [x] `THIRD_PARTY_NOTICES.md`
- [x] 两个衍生文件头注明来源与许可
- [x] 不含 keystore（`.gitignore` 忽略 `app/keystore/`）
- [x] 不含构建产物 / 历史截图
- [x] 不含本机个人信息、真实 IP、签名密钥
- [x] CodexGo 借用部分：已注明出处、附 `licenses/Apache-2.0.txt`、源文件头已标注
