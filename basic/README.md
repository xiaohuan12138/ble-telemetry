# PixelLab 像素工坊 · 基础版（仅主 App）

本目录是**基础版**：只包含主 App（`:app`，`com.pixellab.app`），**不含伴生模块**，
可独立编译、独立安装、独立运行，产出 1 个 APK。
加强版见仓库根目录的 `enhanced/`（同一个主 App，内部附带伴生模块）。

## 构建

```bash
cd basic
./gradlew :app:assembleDebug        # Windows: gradlew.bat :app:assembleDebug
```

产物为 `app/build/outputs/apk/debug/app-*.apk`。首次构建需 `local.properties`
指向本机 SDK（Android Studio 会自动生成）。minSdk 26，AGP 9.5 + Gradle 9.6。

## 与加强版的差异

| 项 | 基础版（本目录） | 加强版（`../enhanced/`） |
|---|---|---|
| 模块 | 仅 `:app` | 仅 `:app`（伴生模块内嵌，不单独成 App） |
| 安装产物 | 1 个 APK | 1 个 APK |
| 桌面小组件 | 无 | 内嵌 P1 小组件（`RecentWidgetProvider`） |
| 数据通路 | 仅主 App 内部 Room | 同左，同进程直读，无需跨进程 Provider |
| 保存后刷新 | 无 | 主 App 发 `ACTION_APPWIDGET_UPDATE` 显式刷新 |
| 分享导出卡片 | 报告生成保留 | 内嵌 P4 分享卡片，FileProvider 授权系统面板 |
| 主 App 功能 | 滤镜/编辑/相机/批量/统计/演示/设置/AI 助手，完整保留 | 同左 |

基础版并非功能阉割：主 App 的全部核心能力（26 滤镜、参数快照模型、分块并行、
配方链、端上 OCR、WorkManager 批量、直方图统计、卷积演示）与加强版完全一致，
差别只在**是否附带内嵌伴生模块**。

## 单元测试

`./gradlew :app:testDebugUnitTest`（78 项，覆盖算法层与离线问答匹配）。
