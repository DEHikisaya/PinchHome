# PinchHome (Universal 分支 —— 全机型通用轻量版 v1.1)

本分支为 **全机型通用轻量版**（对应安装包 `PinchHome-v1.1-Universal.apk`），适用于 **Android 12 – 15** 几乎所有品牌的已 Root + LSPosed 平板（包括小米澎湃 OS、vivo OriginOS、荣耀 MagicOS、三星 One UI、OPPO ColorOS 等非类原生桌面系统）。

> 如果你的设备是 **联想拯救者平板 Y700 系列 (ZUXOS / ZUI)**、**Google Pixel** 或 **类原生 Launcher3 系统**，推荐切换到 [`main`](../../tree/main) 分支或下载 `PinchHome-v2.2-Quickstep.apk`，可获得 144Hz 真实应用窗口随手指缩放平移、Wallpaper Engine 动态壁纸实时模糊等原生动画体验。

---

## 原理与特点

1. 模块注入 `com.android.systemui`（系统界面），调用 `InputManager.monitorGestureInput()` 注册全屏手势监视器；
2. 识别到四指 / 五指捏合后调用 `pilferPointers()` 拦截触摸，下层应用收到 `ACTION_CANCEL` 不会误触；
3. **捏合松手** → 注入 `KEYCODE_HOME` 返回桌面；
4. **捏合停顿** → 震动提示并注入 `KEYCODE_APP_SWITCH` 呼出系统最近任务（支持选择“停顿时先震动、松手再进后台”或“停顿立即进后台”）。

---

## 安装与启用

1. 安装 `PinchHome-v1.1-Universal.apk`；
2. 打开 **LSPosed 管理器** → 模块 → 启用「捏合手势 (通用版)」，作用域勾选 **系统界面 (`com.android.systemui`)**；
3. 打开 App 点击「**重启系统界面**」（或重启设备）即可生效。

---

## License

MIT License
