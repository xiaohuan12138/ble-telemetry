# PixelLab 像素工坊 · 基础版（仅主 App）

本目录是**基础版**：只包含主 App（`:app`，`com.pixellab.app`），**不含伴生模块**，
可独立编译、独立安装、独立运行。加强版见仓库根目录的 `android/`（`:app` + `:companion`）。

## 构建

```bash
cd basic
./gradlew :app:assembleDebug        # Windows: gradlew.bat :app:assembleDebug
```

产物为 `app/build/outputs/apk/debug/app-*.apk`。首次构建需 `local.properties`
指向本机 SDK（Android Studio 会自动生成）。minSdk 26，AGP 9.5 + Gradle 9.6。

## 与加强版的差异

| 项 | 基础版（本目录） | 加强版（仓库根目录） |
|---|---|---|
| 模块 | 仅 `:app` | `:app` + `:companion` |
| 安装产物 | 1 个 APK | 2 个可分别安装的 APK |
| 桌面小组件 | 无 | 独立伴生 App 的 P1 小组件 |
| 跨进程数据出口 | 无 | `PhotoProvider` + `READ_PHOTOS` 签名权限 |
| 变更通知 | 无 | `DATA_CHANGED` 显式广播 + `notifyChange()` |
| 分享导出卡片 | 主 App 内生成 | 伴生 App 的 P4 卡片 |
| 主 App 功能 | 滤镜/编辑/相机/批量/统计/演示/设置/AI 助手，完整保留 | 同左 |

基础版并非功能阉割：主 App 的全部核心能力（26 滤镜、参数快照模型、分块并行、
配方链、端上 OCR、WorkManager 批量、直方图统计、卷积演示）与加强版完全一致，
差别只在**是否附带伴生模块**。

## 单元测试

`./gradlew :app:testDebugUnitTest`（78 项，覆盖算法层与离线问答匹配）。
