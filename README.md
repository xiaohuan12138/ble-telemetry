# PixelLab 像素工坊 · 智能图像处理

Android 图像信号处理工具 —— 核心算法纯手写，不依赖任何第三方图像处理库。

## 两个交付版本

按验收要求交付**两个版本**，各自可独立编译、独立安装、独立运行：

| 版本 | 位置 | 内容 | 构建 |
|---|---|---|---|
| **基础版**（仅主 App） | `basic/` | 只有 `:app`，不含伴生模块；主 App 全部核心功能完整保留 | `cd basic && ./gradlew :app:assembleDebug` |
| **加强版**（主 App + 伴生模块） | `android/` | `:app` + `:companion` 两个可分别安装的 App，通过 `PhotoProvider` 数据打通 | `cd android && ./gradlew :app:assembleDebug :companion:assembleDebug` |

基础版不是功能阉割：26 滤镜、参数快照模型、分块并行、配方链、端上 OCR、
WorkManager 批量、直方图统计、卷积演示、AI 助手这些主 App 能力与加强版完全一致，
差别只在**是否附带伴生模块**。两版差异对照见 `basic/README.md`。

版本标签：`v1.0-basic`（基础版）、`v2.0-full`（加强版）。

## 功能

| 模块 | 说明 |
|---|---|
| 卷积滤镜引擎 | 通用 3×3 卷积（锐化 / 边缘检测 / 浮雕 / Sobel 垂直边缘）+ 可分离高斯模糊 O(N·2k) + BT.601 灰度化 |
| 几何变换 | 旋转 90°、1:1 / 4:3 / 16:9 裁剪 |
| 文字识别 | ML Kit 中文识别（bundled 离线模型） |
| 批量处理 | WorkManager 后台队列，多选 9 张整批套用滤镜，进度上报、失败跳过 |
| 图像统计 | 处理前后灰度直方图对比 + 9 项量化指标（μ / σ / 极值 / 中位数 / 众数 / 信息熵 / 过曝欠曝率 / RGB 均值） |
| 全屏查看器 | 微信式大图查看：捏合缩放、双击放大、拖动平移、鼠标滚轮缩放 |
| AI 助手 | 可拖拽浮窗球 + 离线关键词问答（滤镜原理 / 使用流程 / 省略模型服务） |
| 分享卡片（伴生 App） | 记录 + 参数 + 指标 + 学号姓名水印拼成 PNG，FileProvider 调起系统分享 |
| 桌面小组件（伴生 App） | 主屏展示最近处理图，主 App 保存即刷新 |

## 两个独立 App

交付 **2 个可分别安装、独立运行与验收的 App**：

| App | 工程 | applicationId | 定位 |
|---|---|---|---|
| 主 App（技术深度） | `:app` | `com.pixellab.app` | 图像算法、编辑、批量处理、统计与持久化 |
| 伴生模块（小而完整） | `:companion` | `com.pixellab.companion` | 桌面小组件 + 分享导出卡片 |

伴生模块含 P1 桌面小组件 + P4 分享/导出卡片，有自己的 launcher、`AppWidgetProvider`
和 `FileProvider`，不依赖主 App 的进程即可独立启动（主 App 未安装时给出降级提示）。

**数据打通**：主 App 通过 `PhotoProvider`（`content://com.pixellab.app.photos`）暴露处理历史
与缩略图；伴生 App 用 `ContentResolver` 跨进程读取。主 App 保存记录或批量完成后发
`com.pixellab.companion.DATA_CHANGED` 显式广播，伴生小组件立即刷新，不等系统
30 分钟轮询。读取受自定义 `READ_PHOTOS` 权限保护，写操作仍归主 App 的 Room。

## 结构

```
android/app/src/main/java/com/pixellab/app/
├── image/      # 卷积核、高斯、灰度、直方图、变换引擎
├── worker/     # 批量处理 CoroutineWorker
├── share/      # 主 App 内的报告/卡片生成
├── data/       # Room 数据库、DataStore 设置、PhotoProvider 数据出口
├── widget/     # CompanionNotifier：通知独立伴生 App 刷新
└── ui/         # 图库 / 编辑 / 相机 / 批量 / 统计 / 设置 / 查看器 / AI 助手

android/companion/src/main/java/com/pixellab/companion/
├── data/       # PhotoRepository：ContentResolver 读主 App 数据
├── widget/     # P1 桌面小组件 + 刷新广播接收器
├── share/      # P4 分享卡片生成与 FileProvider 分享
└── CompanionActivity.kt   # 独立启动入口
```

## 构建

Android Studio 打开 `android/` 目录即可；命令行构建（minSdk 26，AGP 9.5 + Gradle 9.6）：

```bash
cd android
./gradlew :app:assembleDebug :companion:assembleDebug     # Windows: gradlew.bat ...
```

产物为两个独立 APK：
`app/build/outputs/apk/debug/app-*.apk`（主 App）、
`companion/build/outputs/apk/debug/companion-debug.apk`（伴生模块）。

首次构建前需要一份 `android/local.properties` 指向本机 SDK（Android Studio 会自动生成）：

```properties
sdk.dir=/path/to/Android/sdk
```

## 单元测试

共 **78 项**，全部通过（`./gradlew :app:testDebugUnitTest`）：

| 测试类 | 项数 | 覆盖内容 |
|---|---|---|
| `ConvolverTest` | 25 | 手工可算小图逐核验证卷积数学行为（3×3 卷积 / 中值 / 高斯 / 灰度 / 均衡 / Otsu / 调参 LUT） |
| `AdvancedFiltersTest` | 18 | Canny / CLAHE / USM / 双边 / 插值 / HSV / DCT 的数学性质断言 |
| `CatalogTest` | 7 | 滤镜目录与风格预设一致性（key 唯一、展示名非空、分类完整） |
| `ParallelEquivalenceTest` | 6 | **串行 == 并行**逐元素一致（卷积 / 中值 / 高斯 / DCT）+ 分块异常必须传回调用方 |
| `FrequencyFiltersTest` | 6 | FFT 低通 / 高通的保留与抑制性质 |
| `HistogramTest` | 6 | 直方图匹配的分布性质（自匹配近似恒等、亮暗参考方向正确） |
| `RecipeChainTest` | 3 | 配方链 JSON 往返 / 空链 / 中文摘要 |
| `AssistantBrainTest` | 7 | 离线问答关键词匹配（误触词排除、长度加权计分、默认引导） |

`ParallelEquivalenceTest` 是"分块并行不改变算法语义"的量化证据：同一随机输入，
串行整图算一遍、按行分块并行算一遍，逐元素 `assertArrayEquals`。
