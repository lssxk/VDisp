# 参与贡献

欢迎 issue 和 PR。开始前请先读：

- [`docs/licensing.md`](docs/licensing.md) —— 许可证与本项目为什么是 AGPL-3.0
- [`docs/architecture.md`](docs/architecture.md) —— 架构与链路
- [`docs/api.md`](docs/api.md) —— 命令表与协议

## 开发环境

见 [`docs/build.md`](docs/build.md)。核心就两条：

```bash
bash scripts/build_all.sh
```

改完最好在真机上跑一遂（Android 11+，需要 shell 入口）。

## 提交规范

- 一个 PR 一个主题；改动 UI 的附一张截图。
- 提交信息用中文/英文均可，建议格式：`模块: 简述`（如 `daemon: 修复 xxx`）。
- **不要删除或修改** `LICENSE`、`THIRD_PARTY_NOTICES.md` 以及两个衍生文件
  （`DisplayInput.java`、`ShellUiAutomation.java`）头部的来源声明。
- 不要提交 `app/keystore/`、`*/build/`、APK/dex 等构建产物（已在 `.gitignore`）。
- 如果新增了第三方代码/依赖/素材，请在 `THIRD_PARTY_NOTICES.md` 里补上它的许可与出处。

## 代码约定

- 只用 Android SDK 自带 API，不引入第三方库（`app/libs/` 的 Shizuku jar 除外）。
- Java 8 语法兼容（`javac -source 8 -target 8`）。
- 错误处理：不要捕获后默默吞掉除非是有意为之（回退分支）。
- 日志统一用 `Daemon.log(...)`（行首自动加 `VDISP `）。

## 报告问题

请附上：

- Android 版本 / 机型（如 vivo Android 15）
- 当前状态：`curl -s 127.0.0.1:18502/state` 的输出
- `vdisp.log` 相关行
