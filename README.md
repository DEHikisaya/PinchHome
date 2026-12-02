# PinchHome —— 安卓平板 iPadOS 风格多指捏合手势（LSPosed 模块）

在已 Root 的安卓平板上实现类似 iPadOS 的**全局四指 / 五指捏合返回桌面、捏合停顿进入多任务后台**体验。支持触摸拦截（触发手势时自动取消下层应用触摸，防误操作）。

本项目提供**两个版本（两个分支 & 两个独立安装包）**，可在 [Releases](../../releases) 页面按你的平板系统选择下载：

| 版本 | 对应源码分支 | 适用设备 | 特点 |
| --- | --- | --- | --- |
| **v2.x 原生窗口动画版**<br>(`PinchHome-v2.2-Quickstep.apk`) | `main`（当前分支） | **联想拯救者 Y700 系列 (ZUXOS / ZUI)**、Google Pixel、LineageOS / PixelOS 等基于 Launcher3 Quickstep 的系统 | 144Hz 真实应用窗口随手指缩放与左右平移、停顿震动后松手丝滑落入后台卡片槽、支持 Wallpaper Engine 动态壁纸与实时跨窗口模糊、支持全屏游戏直接触发 |
| **v1.x 全机型通用轻量版**<br>(`PinchHome-v1.1-Universal.apk`) | [`universal`](../../tree/universal) | **几乎所有 Android 13–15 设备**（含小米澎湃 OS、vivo OriginOS、荣耀 MagicOS、三星 One UI、OPPO ColorOS 等） | 基于 `SystemUI` 全局输入监听 + 虚拟按键注入，不依赖桌面架构，轻量通吃各品牌定制系统（无跟手窗口缩放动画） |

---

## v2.x 原生窗口动画版（`main` 分支）功能特性

- **真实应用窗口实时缩放（144Hz 原生图层）**：直接驱动 `TouchInteractionService` 与 `RecentsAnimation`，捏合过程中前台应用画面实时运行，松手后按系统原生弹簧动画飞回对应桌面图标。
- **两段式“捏合停顿震动 → 松手归位后台”**：
  - 捏合至阈值并停顿时，触发系统原生悬停震动反馈并呼出两侧后台预览卡片；
  - 手指未松开前窗口依然跟手可控（若临时反悔重新张开手指，可取消后台就绪并自然回弹回原应用）；
  - 松手瞬间，前台窗口从手指所在位置丝滑落入后台任务卡片槽位。
- **多指整体平移跟手**：缩放与平移解耦，四/五指整体左右、上下移动时，缩小的应用窗口实时跟随手指移动。
- **动态壁纸（Wallpaper Engine）与实时高斯模糊**：过渡期间底层直接渲染真实桌面与动态壁纸，并接管 `BaseDepthController` 支持调节 `0–150 px` 跨窗口实时 GPU 模糊半径。
- **全屏游戏 / 视频免二次上滑**：针对沉浸式隐藏状态栏与联想游戏模式做多指精准放行，无需先从底部滑出状态栏即可一次捏合触发，同时完整保留游戏底部单指边缘防误触。
- **丰富可调参数 + 沙盒测试区**：内置独立设置页，修改任何滑块参数后立即生效，无需重启。

---

## 安装与使用步骤

### 如果你下载的是 `PinchHome-v2.2-Quickstep.apk`（原生窗口动画版）
1. 安装 APK，打开 **LSPosed 管理器** →「模块」→ 启用「**捏合手势**」；
2. 作用域勾选你的**系统桌面**（例如联想平板勾选 `ZUI桌面 / com.zui.launcher`，Pixel/类原生勾选对应 Launcher）；
3. 打开桌面上的「**捏合手势**」App，点击「**重启系统桌面**」（或重启设备）即可生效。

### 如果你下载的是 `PinchHome-v1.1-Universal.apk`（全机型通用轻量版）
1. 安装 APK，打开 **LSPosed 管理器** →「模块」→ 启用「**捏合手势**」；
2. 作用域勾选「**系统界面 (`com.android.systemui`)**」；
3. 打开「**捏合手势**」App，点击「**重启系统界面**」（或重启设备）即可生效。

---

## 从源码编译

环境要求：**JDK 17**、**Android SDK (Platform 34)**。

```bash
# 编译当前分支 Release APK (Windows PowerShell)
.\gradlew.bat assembleRelease

# macOS / Linux
./gradlew assembleRelease
```

编译产物位于：`app/build/outputs/apk/release/app-release.apk`。

---

## License

MIT License
