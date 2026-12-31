# 悬浮小窗 UI

小窗是 `TYPE_APPLICATION_OVERLAY` 类型的悬浮窗，内容是一个暗色玻璃卡片。
所有 UI 都是纯原生 `View`（无 Compose、无第三方库）。

## 1. 三态

```
EXPANDED 展开  ──点 X──▶  MINI 小窗  ──点小 X──▶  CAPSULE 胶囊
     ▲                        │                        │
     └────────点画面─────────┘       点胶囊──▶ 回展开
```

| 状态 | 尺寸 | 内容 |
|---|---|---|
| **EXPANDED** | 宽 = min(0.68×可用宽, 按纵横比能放下的最大宽)；高 = 44dp 顶栏 + 宽×纵横比 | 顶栏（状态点 + 「虚拟屏」/副标题 + 「关闭虚拟屏」按钮 + 「实时」胶囊 + X）+ 画面区 + 右下角缩放手柄 |
| **MINI** | 宽 96dp，高 = 宽×纵横比 | 只剩实时画面 + 右上角小 X（→胶囊）+ 底部「点此展开」 |
| **CAPSULE** | 104×36dp 药丸 | 状态点 + 「虚拟屏」，点按展开 |

- 三态切换动画：280ms `PathInterpolator(0.22, 1, 0.36, 1)`（float 动画过于复杂时可合成）。
- 顶栏可拖动窗口；MINI / CAPSULE 也可拖动；右下角手柄缩放（保持纵横比，锚定左上角）。
- 窄窗口（宽 < 210dp）自动紧凑：隐藏「实时」胶囊与「关闭虚拟屏」按钮、副标题去掉 `@dpi`；极窄（宽 < 120dp）再隐藏副标题；展开态最小宽度 100dp。
- **顶栏「关闭虚拟屏」按钮**（「实时」胶囊左侧，自绘「门框 + 向右箭头」图标）：点击后 `detachSurface()` → 向 daemon 发 `{"cmd":"quit"}`（销毁虚拟屏并退出 daemon）→ 收起小窗；主界面（`MainActivity.onCloseRequested`）与后台 `OverlayService` 两条路径行为一致。

## 2. 颜色（暗色玻璃色板）

| 名称 | 值 | 用途 |
|---|---|---|
| GLASS | `#1E2026` | 卡片底 |
| GLASS_EDGE | `#3E434F` | 卡片描边 1dp |
| WELL | `#101216` | 画面区底 |
| CHIP_BG | `#2A2E37` | 圆按钮底 |
| CHIP_EDGE | `#454B58` | 圆按钮描边 |
| INK | `#F1F3F8` | 主文字 |
| INK2 | `#9AA3B2` | 副文字 |
| LIVE | `#34D399` | 状态点 / 实时胶囊 |
| LIVE_SOFT | `#2634D399` | 实时胶囊底 |

## 3. 画面与旋转

- 画面用 `TextureView`（不是 `SurfaceView`）：`new Surface(surfaceTexture)` 交给 daemon，
  虚拟屏的帧直通写入。
- **注意**：`TextureView` 每次尺寸变化会把 `SurfaceTexture.defaultBufferSize` 重置为视图尺寸，
  导致画面按原始像素 1:1 裁剪；所以必须在 `onSurfaceTextureSizeChanged` 里重新
  `setDefaultBufferSize(vw, vh)`。
- 虚拟屏旋转（`state.rotation`）时，小窗按**逻辑**纵横比重排（r=1/3 时宽高互换），
  并用 `TextureView.setTransform(Matrix)` 把画面转正：

| rotation | 矩阵（W,H = TextureView 宽高） |
|---|---|
| 0 | 单位矩阵 |
| 1 | `[0, W/H, 0;  -H/W, 0, H]` |
| 2 | `[-1, 0, W;  0, -1, H]` |
| 3 | `[0, -W/H, W;  H/W, 0, 0]` |

> 实测中 r=1 与 r=3 的公式与直觉相反（缓冲仍是竖向 1080×2400），所以上述两式已对调；
> 实测横屏游戏画面正立、触控命中「开始游戏」。

- 触控坐标：`TextureView` 视图坐标（画面已正立）线性缩放到逻辑尺寸
  `logicalW × logicalH` 后注入；daemon `setDisplayId` + `injectInputEvent` 使用旋转后的逻辑坐标系。

## 4. 物理屏几何（折叠屏 / 双屏）

daemon 在 `state` 里返回物理屏的旋转与模式宽高（`physRotation/physModeW/physModeH` 及 `phys1*`）。

- App 轮询拿到后置 `useDaemonPhys=true`，停用本地 `Display` 几何兑底
  （折叠屏上 App 所在 Activity 可能位于副屏，本地读到的几何不可靠）；
- 用 `(rot&1) ? 交换 : 不交换` 算逻辑尺寸；
- 物理屏方向变化时（`physOrient` 变化）重置宽度并居中到可用区域。

## 5. 小窗与虚拟屏的关系

- **「隐藏小窗」**：只是把窗口变 `INVISIBLE`，虚拟屏与里面的 App 继续运行，再点「主屏显示 / 副屏显示」即可重新显示。
- **「关闭虚拟屏」**：同时 `detachSurface()` + `overlay.destroy()` + 向 daemon 发 `{"cmd":"destroy"}`，
  虚拟屏被销毁，里面的 App 退出。
- **顶栏「关闭虚拟屏」按钮**：走更彻底的 `quit` —— `detachSurface()` + `{"cmd":"quit"}`，销毁虚拟屏并退出 daemon（小窗同时收起）。
- `statePoller` 每 1.5s 查一次 `state`：若 `displayId >= 0` 但无 Surface，则自动重新 `attachSurface`；
  若 `displayId < 0`（虚拟屏已不存在）则不会自动重建。
- 控制台使用单实例（`sActive`）：如果因 `am start` / 启动器各开了一个 `MainActivity`，
  新实例会先关掉旧的 overlay 再接管，避免出现两个小窗。

## 6. 已知限制

- 物理屏旋转后窗口自适应有 ≤1.5s 轮询延迟；
- 首次 attach 时，折叠屏上 App 本地读到的几何可能方向不对，约 1 秒后由 daemon 几何自动纠正；
- `Display.getRotation()` 对虚拟屏在 App 进程内正常，用于虚拟屏旋转判断。
