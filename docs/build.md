# 构建与部署

## 1. 工具链

需要：

- OpenJDK（`javac`、`keytool`）
- Android SDK：`android.jar`（platform 35）和 `build-tools` 中的 `aapt2`、`d8`、`apksigner`、`zipalign`
- `zip`、`bash`

构建脚本默认从 `$HOME/vdisp/tc` 读取工具链：

```
$HOME/vdisp/tc/
├── pf/android-35/android.jar
└── bt/android-14/{aapt2,d8,apksigner,zipalign}
```

可用环境变量覆盖：`TC=/your/toolchain bash app/build.sh`；也可以单独指定 `AAPT2`。

> `aapt2 link` 会带 `-A app/assets`，把 `vdisp.dex` 与 `vdisp_start.sh` 打进 APK 的 assets。
> 构建前会先复制 `daemon/build/vdisp.dex` → `app/assets/vdisp.dex`（缺 dex 会直接报错退出）。

## 2. 构建

```bash
bash daemon/build.sh     # javac + d8 → daemon/build/vdisp.dex
bash app/build.sh        # aapt2 + javac + d8 + apksigner → app/build/vdisp-app.apk
bash plugin/build.sh     # zip → plugin/build/vdisp_bridge.toolpkg
# 或者：
bash scripts/build_all.sh
```

产出：

| 文件 | 说明 |
|---|---|
| `daemon/build/vdisp.dex` | daemon 的 dex（app_process 加载） |
| `app/build/vdisp-app.apk` | App（内含 `assets/vdisp.dex` + `assets/vdisp_start.sh`） |
| `plugin/build/vdisp_bridge.toolpkg` | Operit 插件包 |

### dsh-go 插件（`vdisp-dshgo/`）

```bash
cp daemon/build/vdisp.dex vdisp-dshgo/assets/vdisp.dex          # 同步最新 daemon
cp app/assets/vdisp_start.sh vdisp-dshgo/assets/vdisp_start.sh   # 启动脚本
(cd vdisp-dshgo && npm pack)   # → vdisp-dshgo/local-vdisp-<version>.tgz
```

源码：`vdisp-dshgo/lib/index.js`（12 个 `vd_*` 工具 + 状态条 + 「虚拟屏」面板）、`package.json`、`cordis.patch.yml`。
`assets/` 里的 `vdisp.dex` / `vdisp_start.sh` 随插件分发，需与 daemon 构建保持一致。

### 签名

`app/build.sh` 默认使用 `app/keystore/debug.jks`（密码 `android`），如果不存在会自动用 `keytool` 生成。
**这只是调试签名**。正式分发请用你自己的 keystore：

```bash
KS=/path/to/release.jks KS_PASS=yourpass bash app/build.sh
```

`app/keystore/` 已在 `.gitignore` 中，不会被提交。

## 3. 安装

```bash
cp app/build/vdisp-app.apk /data/local/tmp/
pm install -r /data/local/tmp/vdisp-app.apk
appops set com.vdisp.app SYSTEM_ALERT_WINDOW allow
```

部分厂商（如 vivo）用 shell `pm install` 后会弹一个「安全守护提示 · 继续安装」确认框，
需要点一下蓝色按钮才会真正安装成功（可看 `dumpsys activity activities` 里的 `topResumedActivity`）。

## 4. 启动 daemon

### 方式 A：App 内通过 Shizuku（推荐）

1. 设备上有 Shizuku 或兼容服务（如 Stellar）在运行；
2. 打开 VDisp 控制台 → 点 **①b 启动 daemon（Shizuku · shell 身份）**；
3. 首次会弹「授权请求」，选「始终允许」；
4. 日志出现 `daemon 已启动并连接` 即可。

App 会从自己的 APK assets 读出 `vdisp.dex` 与 `vdisp_start.sh`，以 shell 身份写入 `/data/local/tmp/`
（先写 `.new` 再 `mv -f`），然后 `nohup sh vdisp_start.sh --w=… --h=… --dpi=…` 启动。
**不依赖任何 `/sdcard` 目录**，换设备/删目录也能用。

### 方式 B：adb / 手动

```bash
adb push daemon/build/vdisp.dex /data/local/tmp/vdisp.dex
adb push app/assets/vdisp_start.sh /data/local/tmp/vdisp_start.sh
adb shell chmod 755 /data/local/tmp/vdisp_start.sh
adb shell "setsid sh /data/local/tmp/vdisp_start.sh --w=1080 --h=2400 --dpi=480 \
    >> /data/local/tmp/vdisp.log 2>&1 < /dev/null & echo \$! > /data/local/tmp/vdisp.pid"
```

> 必须 `setsid` 脱离 shell 会话：普通 `nohup ... &` 在 android_shell（命令结束会回收进程组）里 daemon 活不下来。

查看日志：`adb shell cat /data/local/tmp/vdisp.log`（每行以 `VDISP ` 开头）。

## 5. 自动启动控制台（可选）

```bash
am start -n com.vdisp.app/.MainActivity --ez autostart true --ei display 1 --es size secondary
```

- `--ez autostart true`：自动尝试用 Shizuku 启动 daemon（若未连），然后创建虚拟屏 + 显示小窗；
- `--ei display 0|1`：物理屏 0（主屏）或 1（副屏）；
- `--es size main|secondary`：主屏预设 1080×2400@480 或副屏预设 422×682@180。

## 6. 常见问题

| 现象 | 排查 |
|---|---|
| `ANDROID_DATA environment variable unset` / ART abort | 启动脚本需要 shell 进程的完整 env；`vdisp_start.sh` 会从其他 uid 2000 进程的 `/proc/<pid>/environ` 拄一份 |
| `packageName must match the calling uid` | daemon 必须以 uid 2000 运行；这是创建虚拟屏时 Context 包名与 uid 不匹配的报错 |
| `SecurityException` on `createVirtualDisplay` | flags 阶梯会自动降档；仍失败看 `vdisp.log` 里是哪一档 |
| `ui_dump` 报 `ok:false` | 某些 ROM 限制 `UiAutomation` 连接；可用 `screenshot` 代替 |
| HTTP 18502 返回 403 | App 控制台里「暴露给 Operit 的接口」开关被关了，打开即可 |
| 小窗不显示 | 确认 `SYSTEM_ALERT_WINDOW` 已 allow（`appops set com.vdisp.app SYSTEM_ALERT_WINDOW allow`） |
| 点 ⑦ 后虚拟屏还在 | 旧版本的 bug；本版本 ⑦ 会同时发 `destroy` 并停止轮询重建 |

## 7. 卸载

```bash
adb shell kill $(cat /data/local/tmp/vdisp.pid)   # 停 daemon
adb uninstall com.vdisp.app
```
