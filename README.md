# True Rotation Lock

为小米 HyperOS 补全方向锁定逻辑的轻量级 LSPosed 模块。

> **兼容性说明**：本模块仅在 **HyperOS 4** 上测试通过，其他系统版本（HyperOS 1/2/3、MIUI 或其他 Android 13+ 系统）请自行测试。

## 为什么需要这个模块？

在 Android / HyperOS 原生逻辑中，设置里的「自动旋转屏幕」与控制中心的「方向锁定」仅约束声明为 `UNSPECIFIED` / `USER` / `USER_LANDSCAPE` 的应用：

1. 绝大多数横屏游戏和部分视频应用声明为 `SCREEN_ORIENTATION_SENSOR_LANDSCAPE`，会直接绕过方向锁定开关，手机一不小心倒转 180° 画面就会跟着翻转；
2. 普通应用横屏时点击控制中心「方向锁定」，直板机默认会把系统方向强制弹回竖屏 `0°`。

**True Rotation Lock** 仅 Hook 系统框架（`system_server`），对游戏和第三方应用**零注入**，补全符合直觉的方向锁定体验。

## 核心特性

- **零游戏注入**：LSPosed 作用域**仅需勾选「系统框架 (`android`)」**，完全不注入游戏进程，避免反作弊风控。
- **横屏顺应姿态并立即锁死**：系统「方向锁定」开启时，从竖屏进入横屏应用瞬间自动顺应当前握持的 `90°` 或 `270°` 方向，进入后立即锁死，不再响应 180° 翻转；退回桌面换方向再进入，自动顺应新方向进入并锁死。
- **普通应用就地锁横屏，绝不传染**：在普通应用横屏状态下开启「方向锁定」，仅对该应用生效，系统全局基准永远保持竖屏 `0°`——多任务切到其他应用、返回桌面、或游戏侧边栏小窗展开成全屏，其他应用始终保持竖屏。切回已锁定的普通应用保持横屏；关闭一次方向锁定或划掉后台卡片自动解除。
- **可选全向/倒竖屏传感器接管**：默认仅接管横屏应用，可在设置页按需开启对 `SENSOR` / `FULL_SENSOR` / `SENSOR_PORTRAIT` 应用的接管（推荐保持默认关闭）。
- **排除黑名单（热生效）**：勾选不想受模块影响的应用，按系统原生旋转行为运行，无需重启手机或目标应用。
- **玻璃质感 UI**：参考 FlClash 玻璃风格设计，默认跟随系统日间/夜间模式，适配 Android 17 全面屏与屏幕原生高刷新率。

## 安装与使用

1. 从 [Releases](https://github.com/GloamingCity/True-Rotation-Lock/releases) 下载并安装最新 APK；
2. 打开 LSPosed 管理器，启用 **True Rotation Lock**，**仅勾选「系统框架 (`android`)」**；
3. 重启手机生效；
4. 可从桌面图标或 LSPosed 模块设置入口打开设置页管理黑名单与选项。

## 本地构建

环境需求：JDK 17+、Android SDK（含 `platforms/android-37.0` 与 `build-tools/37.0.0`）、Python 3。

```bash
python tools/build.py
# 编译并直接通过 ADB 安装
python tools/build.py --install
```

签名证书配置位于 `tools/keystore.properties`（已加入 `.gitignore`，参考 `tools/keystore.properties.example`）。首次运行 `tools/build.py` 若未配置签名文件，会自动在本地生成新的正式 PKCS12 签名证书并写入 `tools/keystore.properties`。
