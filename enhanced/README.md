# PixelLab 像素工坊 · 加强版（主 App 内嵌伴生模块）

本目录是**加强版**：一个 App、一个 APK（`:app`，`com.pixellab.app`），
在主 App **内部**附带伴生模块（桌面小组件 + 分享导出卡片）。
伴生模块**不是独立 App**：没有第二个模块、第二个 `applicationId`、第二个 launcher，
与主 App 同进程、共用同一份 Room 数据，只通过系统入口向外提供能力。
基础版见 `../basic/`（同样的主 App，不含伴生模块）。

## 构建

```bash
cd enhanced
./gradlew :app:assembleDebug        # Windows: gradlew.bat :app:assembleDebug
```

产物为 `app/build/outputs/apk/debug/app-*.apk`。首次构建需 `local.properties`
指向本机 SDK（Android Studio 会自动生成）。minSdk 26，AGP 9.5 + Gradle 9.6。

## 内嵌伴生模块

### P1 桌面小组件

`widget/RecentWidgetProvider.kt`，在 `AndroidManifest.xml` 注册
`APPWIDGET_UPDATE`，元信息 `res/xml/recent_widget_info.xml`（2×2 可缩放，
`updatePeriodMillis=1800000`），布局 `res/layout/widget_recent.xml` 只用
RemoteViews 支持的控件。

要点：

- `AppWidgetProvider.onUpdate` 跑在主线程，用 `goAsync()` 拿 `PendingResult`，
  独立 `CoroutineScope(SupervisorJob() + Dispatchers.IO)` 里一次完成查库 +
  `Transformer.decodeScaled` 限尺寸解码，再回主线程构建 `RemoteViews` 并 `finish()`；
- 数据直接 `app.db.photoDao().getLatest()`，无需跨进程通信；
- `PendingIntent.getActivity(FLAG_UPDATE_CURRENT | FLAG_IMMUTABLE)` 点按回主页；
- 系统 30 分钟轮询太慢，保存记录（`EditorViewModel`）和批量完成（`BatchWorker`）
  都调用 `RecentWidgetProvider.notifyDataChanged()` 发 `ACTION_APPWIDGET_UPDATE`，
  带 `EXTRA_APPWIDGET_IDS` 显式刷新，做到"保存即刷新"；
- 无记录显示 `widget_empty`，解码异常走 `catch` 后 `pending.finish()`，不阻塞主屏。

### P4 分享 / 导出卡片

`share/CardGenerator.kt`、`ReportGenerator.kt`、`BatchReportGenerator.kt`
把记录、参数与量化指标拼成 PNG，落到 `files/share/`，由 `AndroidManifest.xml`
中的 `FileProvider`（`com.pixellab.app.fileprovider`，`res/xml/file_paths.xml`）
提供临时 URI。调 `ACTION_SEND` 时设置 `clipData`、遍历 `queryIntentActivities`
逐个 `grantUriPermission()`，并给 chooser 加 `FLAG_GRANT_READ_URI_PERMISSION`，
避免系统分享面板预览时出现 `Permission Denial`。

## 目录

```
app/src/main/java/com/pixellab/app/
├── image/      # 卷积核、高斯、灰度、直方图、变换引擎
├── worker/     # 批量处理 CoroutineWorker（完成后刷新小组件 + 系统通知）
├── share/      # 报告 / 分享卡片生成（P4）
├── data/       # Room 数据库、DataStore 设置
├── widget/     # RecentWidgetProvider（P1，内嵌伴生模块）
└── ui/         # 图库 / 编辑 / 相机 / 批量 / 统计 / 设置 / 查看器 / AI 助手
```

## 单元测试

`./gradlew :app:testDebugUnitTest`（78 项，覆盖算法层与离线问答匹配）。
