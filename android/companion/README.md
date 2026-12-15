# companion · 独立伴生 App

`com.pixellab.companion`，与主 App（`com.pixellab.app`）相互关联但**独立可运行、独立验收**。
本模块不依赖主 App 的进程，单独安装即可从 launcher 启动。

## 定位

小而完整的伴生单元，只做三件事：

1. P1 桌面小组件：主屏展示主 App 最近处理记录与缩略图；
2. P4 分享/导出卡片：把记录参数、指标与前后图拼成 PNG 并调起系统分享；
3. 独立入口 `CompanionActivity`：展示最近处理列表，提供刷新、打开主 App、生成分享卡片。

主 App 承担算法深度（滤镜、编辑、批量、统计、Room 持久化），本模块不重复实现这些能力。

## 独立构建与安装

```bash
cd android
./gradlew :companion:assembleDebug
adb install -r companion/build/outputs/apk/debug/companion-debug.apk
```

产物为 `companion-debug.apk`，有自己的 launcher 图标，不需要主 App 同时安装。

## 数据打通

| 方向 | 机制 |
|---|---|
| 读记录 | `ContentResolver.query(content://com.pixellab.app.photos/records)` |
| 读缩略图 | `ContentResolver.openInputStream(content://com.pixellab.app.photos/thumb/<id>)` |
| 权限 | `com.pixellab.app.permission.READ_PHOTOS`（自定义 signature 权限，仅同签名应用可读） |
| 变更通知 | 主 App 发 `com.pixellab.companion.DATA_CHANGED` 显式广播 + `notifyChange()` |
| 写操作 | 仍归主 App 的 Room，Provider 只读 |

主 App 侧对应 `app/.../data/provider/PhotoProvider.kt` 与
`app/.../widget/CompanionNotifier.kt`；本模块侧对应 `data/PhotoRepository.kt` 与
`widget/CompanionRefreshReceiver.kt`。

## 异常处理

- 主 App 未安装 / Provider 不可达：`isMainAppInstalled()` 检测 + 三态 UI 给出降级提示；
- 无历史记录：显示空态引导，可一键跳到主 App；
- 查询或缩略图解码失败：`try/catch` 降级为空列表/占位图，不崩溃；
- `FileProvider` 白名单只暴露 `files/share/`，不越权访问外部存储；
- 小组件用 `goAsync()` 异步取数，避免阻塞广播主线程。

## 目录

```
companion/src/main/java/com/pixellab/companion/
├── CompanionActivity.kt            # 独立启动入口
├── data/PhotoRepository.kt         # ContentResolver 读取与降级
├── widget/RecentWidgetProvider.kt  # P1 桌面小组件
├── widget/CompanionRefreshReceiver.kt
└── share/CardGenerator.kt          # P4 分享卡片
```
