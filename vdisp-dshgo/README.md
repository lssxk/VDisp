# local-vdisp（dsh-go 虚拟屏插件）

> 版本 3.3.0，适配 DSH 0.2.x / 0.3.x（`engines.dsh` 包含 `>=0.3.0-alpha.1 <0.4.0-0`）。

给 dsh-go 的 AI 注册 VDisp 虚拟屏工具，功能与 Operit 版插件一致：

- 工具（12 个）：`vd_create` `vd_state` `vd_destroy` `vd_tap` `vd_longpress` `vd_swipe`
  `vd_text` `vd_key` `vd_launch` `vd_ui_dump` `vd_screenshot` `vd_overlay`
- dsh-go 原生界面：输入框上方状态条 `vd-status`、面板 `vdisp`
- 请求走 daemon HTTP `127.0.0.1:18502`，固定 key（`X-VDisp-Key` + body `key`）
- daemon 未运行时尝试拉起启动脚本；失败时工具结果带 `hint.tool = android_shell` 和命令，
  AI 可调用系统的 `android_shell` 工具执行（需要用户确认一次），然后重试原工具
- 依赖 assets：`assets/vdisp.dex`、`assets/vdisp_start.sh`

## 安装

```sh
P="${DSH_HOME:-$HOME/.dsh}/dsh-go/plugins/local-vdisp"
mkdir -p "$(dirname "$P")"
cp -r vdisp-dshgo "$P"
dsh plugin --profile web add "$P"
```

## 自检

```sh
node "$DSH_HOME/skills/dsh-go-plugin/kit/bin/check.mjs" vdisp-dshgo --load --lang zh
```
