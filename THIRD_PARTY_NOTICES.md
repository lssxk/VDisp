# Third-Party Notices / 第三方组件与许可声明

VDisp 以 **GNU Affero General Public License v3.0 (AGPL-3.0)** 发布（见 `LICENSE`）。
本文件列出项目中使用的第三方代码、参考实现与相应许可。

---

## 1. Operit2（AGPL-3.0）— 衍生文件

- 项目：Operit2 — https://github.com/AAswordman/Operit2
- 许可：GNU Affero General Public License v3.0（仓库根 `LICENSE`）
- 版权：Operit2 contributors

以下两个文件**移植自 Operit2 的 `tools/apps/builtin/android-ui-server/`**，
经过精简与修改后用于 VDisp 的 daemon：

| VDisp 文件 | Operit2 原文件 | 修改 |
|---|---|---|
| `daemon/src/com/vdisp/DisplayInput.java` | `android-ui-server/.../DisplayInput.java` | 精简；新增 `tap` / `longPress` / `swipe` 便捷手势 |
| `daemon/src/com/vdisp/ShellUiAutomation.java` | `android-ui-server/.../ShellUiAutomation.java` | 精简为 `windows` / `dumpTree` / `screenshot` / `setText` / `close`；适配 `com.vdisp` 包名 |

这两个文件按 AGPL-3.0 第 5 条（衍生产品）保留原许可，并在文件头注明来源与修改。
因此 **VDisp 整体以 AGPL-3.0 分发**。

---

## 2. Shizuku API（MIT）

- 项目：Shizuku-API — https://github.com/RikkaApps/Shizuku-API
- 许可：MIT License
- 版权：Copyright (c) 2021 RikkaW
- 使用方式：以预编译 jar 形式放在 `app/libs/`，并打包进 APK：
  - `shizuku-api-13.0.0.jar`
  - `shizuku-provider-13.0.0.jar`
  - `shizuku-aidl-13.0.0.jar`
  - `shizuku-shared-13.0.0.jar`

```
MIT License

Copyright (c) 2021 RikkaW

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

---

## 3. CodexGo / Sol Next（Apache-2.0）— 借用的常量与设计

- 项目：CodexGo（`ai.sol.next`）— https://github.com/chongyangzhang92-hub/codex-go
- 许可：Apache License 2.0（全文见 [`licenses/Apache-2.0.txt`](licenses/Apache-2.0.txt)）
- 版权：Copyright (c) 2026 张重阳 (Chongyang Zhang) — Sol Next Project

VDisp **没有复制 CodexGo 的源码文件，也没有逐行搬运 Kotlin 代码**；但小窗的**部分常量与设计**直接取自
CodexGo 的虚拟屏实现（主要来自 `SolVirtualPhonePip.kt` 与 `SolBgShellService.kt`），
属于 Apache-2.0 下的「修改/再利用」，已按 Apache-2.0 第 4 条注明出处并附许可全文：

| 借用内容 | VDisp 位置 | CodexGo 出处 |
|---|---|---|
| 暗色玻璃色板：`#1E2026` `#3E434F` `#101216` `#2A2E37` `#454B58` | `app/.../WindowChrome.java` | `SolVirtualPhonePip.kt` `pipColors()`（dark 分支） |
| 顶栏高度 44dp | `WindowChrome.HEADER_HEIGHT_DP` | `ExpandedHeaderHeight = 44.dp` |
| mini 小窗宽度 96dp | `OverlayWindow.miniWidth()` | `CollapsedWidth = 96.dp` |
| 形态过渡：280ms + cubic-bezier `(0.22, 1, 0.36, 1)` | `OverlayWindow.animateFrame()` / `PathInterpolator` | `PipMorphDurationMs = 280` / `PipMorphEase = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)` |
| 虚拟屏 flags 五级阶梯 + 「不设 `STEAL_TOP_FOCUS_DISABLED`」的处理 | `daemon/.../VdDisplay.java` `flagLadder()` | `SolBgShellService.kt` `buildDisplayFlagsForTier()` |

VDisp 的其余小窗实现（三态结构、原生 View 绘制的 chrome、旋转矩阵、触控坐标映射、
状态轮询与 daemon 交互）为自行编写；三态（展开 / mini / 胶囊）与旋转适配为受到 CodexGo 设计思路启发后重写。

> 如需彻底摆脱 Apache-2.0 的署名要求，把这几个常量（色值 / 44dp / 96dp / 280ms / 曲线参数）
> 与 flags 阶梯自行重写或换成你自己的数值即可。

---

## 4. Android / AOSP 常量

`VdDisplay.java` 中使用了一些 AOSP 的 `DisplayManager` / `WindowManager` 常量值
（部分为 `@hide`，数值取自 AOSP）。AOSP 以 Apache-2.0 发布，常量数值本身不受版权保护，
此处仅作说明。

---

## 5. 其他

- 本项目的其余源码（App UI、daemon 主体、插件、脚本、文档）为原创，同样以 AGPL-3.0 发布。
- 无其他第三方代码、字体或图片素材。`docs/images/overlay_calc.png` 为本项目运行时截图。
