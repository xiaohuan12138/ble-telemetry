# PixelLab 像素工坊 · 智能图像处理

Android 图像信号处理工具 —— 核心算法纯手写，不依赖任何第三方图像处理库。

## 两个交付版本

| 版本 | 目录 | 内容 | 安装产物 | 构建 |
|---|---|---|---|---|
| **基础版** | `basic/` | 仅主 App（`:app`），**不含伴生模块** | 1 个 APK | `cd basic && ./gradlew :app:assembleDebug` |
| **加强版** | `enhanced/` | 主 App（`:app`）**内嵌伴生模块**：桌面小组件 + 分享导出卡片 | 1 个 APK | `cd enhanced && ./gradlew :app:assembleDebug` |

两版**分两个文件夹交代码**：`basic/` 与 `enhanced/` 各是一份完整、独立的
Gradle 工程，各自可独立编译、独立安装、独立运行，都是**单个 App、单个 APK**。
区别只有一处：**加强版在主 App 内部附带伴生模块，基础版不带**。
伴生模块不是独立 App，没有第二个 `applicationId`、没有第二个 launcher，
与主 App 同进程、共用同一份 Room 数据，只是通过系统入口（主屏小组件、
系统分享面板）提供"小而完整"的外延能力。

基础版不是功能阉割：26 滤镜、参数快照模型、分块并行、配方链、端上 OCR、
WorkManager 批量、直方图统计、卷积演示、AI 助手这些主 App 能力与加强版完全一致。
两版差异对照见 `basic/README.md` 与 `enhanced/README.md`。

版本标签：`v1.0-basic`（基础版）、`v2.0-enhanced`（加强版）。

开发过程的 Git 提交历史导出副本见 `COMMIT-HISTORY.md`（73 次提交，2026-11-18 ~ 2026-12-17）。

## 提交物文件夹

每个版本除源码工程外，另有一份完整提交物（演示视频 / PPT / 源码包 / 代码问答卷 / 开发文档）：

| 文件夹 | 对应版本 |
|---|---|
| `Basic-Submission/` | 基础版提交物 |
| `Enhanced-Submission/` | 加强版提交物 |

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
| 分享导出卡片 | 记录 + 参数 + 指标拼成 PNG，FileProvider 调起系统分享面板 |
| 桌面小组件（加强版内嵌伴生模块） | 主屏展示最近处理图，主 App 保存即刷新 |

## 加强版的内嵌伴生模块

加强版把伴生模块做在**主 App 内部**，由两部分组成：

| 能力 | 入口 | 实现 |
|---|---|---|
| P1 桌面小组件 | 主屏长按 → 添加小组件 | `AppWidgetProvider` + `RemoteViews`，`goAsync()` 把查库与限尺寸解码放到 IO 线程，`PendingIntent` 点按回主 App |
| P4 分享/导出卡片 | 系统 `ACTION_SEND` 面板 | 主 App 内 `share/` 生成 PNG，`FileProvider` + `clipData` + 逐个 `grantUriPermission()` 授权 |

**数据通路**：伴生模块与主 App 同进程，直接读 `Room` 的 `photos` 表，不需要跨进程
`ContentProvider`，也不需要自定义权限。系统 `updatePeriodMillis` 最快 30 分钟，
因此保存历史或批量完成时，主 App 显式发 `ACTION_APPWIDGET_UPDATE` 广播，
做到"保存即刷新"；小组件查不到记录时显示空态文案，解码失败也不影响主流程。

## 结构

```
enhanced/app/src/main/java/com/pixellab/app/
├── image/      # 卷积核、高斯、灰度、直方图、变换引擎
├── worker/     # 批量处理 CoroutineWorker
├── share/      # 报告 / 分享卡片生成（P4）
├── data/       # Room 数据库、DataStore 设置
├── widget/     # RecentWidgetProvider：内嵌伴生模块（P1）
└── ui/         # 图库 / 编辑 / 相机 / 批量 / 统计 / 设置 / 查看器 / AI 助手

basic/                # 基础版：与 enhanced/app 相同的主 App，不含伴生模块
Basic-Submission/     # 基础版提交物（视频/PPT/源码包/问答卷/文档）
Enhanced-Submission/  # 加强版提交物（视频/PPT/源码包/问答卷/文档）
docs/                 # 设计概览
```

## 构建

Android Studio 分别打开 `basic/` 或 `enhanced/` 目录即可；命令行构建
（minSdk 26，AGP 9.5 + Gradle 9.6）：

```bash
cd enhanced
./gradlew :app:assembleDebug      # Windows: gradlew.bat :app:assembleDebug
```

产物为 `app/build/outputs/apk/debug/app-*.apk`。首次构建前需要一份
`local.properties` 指向本机 SDK（Android Studio 会自动生成）：

```properties
sdk.dir=/path/to/Android/sdk
```

## 单元测试

共 **78 项**，两版均全部通过（`./gradlew :app:testDebugUnitTest`）：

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
