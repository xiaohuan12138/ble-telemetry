# PixelLab 像素工坊 · 智能图像处理

Android 图像信号处理工具 —— 核心算法纯手写，不依赖任何第三方图像处理库。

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
| 分享卡片 | 处理前后对比 + 指标 + 水印，FileProvider 调起系统分享 |
| 桌面小组件 | 最近一次处理记录，保存即刷新 |

## 结构

```
android/app/src/main/java/com/pixellab/app/
├── image/      # 卷积核、高斯、灰度、直方图、变换引擎
├── worker/     # 批量处理 CoroutineWorker
├── share/      # 分享卡片生成
├── widget/     # 桌面小组件
├── data/       # Room 数据库、DataStore 设置
└── ui/         # 图库 / 编辑 / 相机 / 批量 / 统计 / 设置 / 查看器 / AI 助手
```

## 构建

Android Studio 打开 `android/` 目录即可；命令行构建（minSdk 26，AGP 9.5 + Gradle 9.6）：

```bash
cd android
./gradlew :app:assembleDebug        # Windows: gradlew.bat :app:assembleDebug
```

首次构建前需要一份 `android/local.properties` 指向本机 SDK（Android Studio 会自动生成）：

```properties
sdk.dir=/path/to/Android/sdk
```

## 单元测试

共 **71 项**，全部通过（`./gradlew :app:testDebugUnitTest`）：

| 测试类 | 项数 | 覆盖内容 |
|---|---|---|
| `ConvolverTest` | 25 | 手工可算小图逐核验证卷积数学行为（3×3 卷积 / 中值 / 高斯 / 灰度 / 均衡 / Otsu / 调参 LUT） |
| `AdvancedFiltersTest` | 18 | Canny / CLAHE / USM / 双边 / 插值 / HSV / DCT 的数学性质断言 |
| `CatalogTest` | 7 | 滤镜目录与风格预设一致性（key 唯一、展示名非空、分类完整） |
| `ParallelEquivalenceTest` | 6 | **串行 == 并行**逐元素一致（卷积 / 中值 / 高斯 / DCT）+ 分块异常必须传回调用方 |
| `FrequencyFiltersTest` | 6 | FFT 低通 / 高通的保留与抑制性质 |
| `HistogramTest` | 6 | 直方图匹配的分布性质（自匹配近似恒等、亮暗参考方向正确） |
| `RecipeChainTest` | 3 | 配方链 JSON 往返 / 空链 / 中文摘要 |

`ParallelEquivalenceTest` 是"分块并行不改变算法语义"的量化证据：同一随机输入，
串行整图算一遍、按行分块并行算一遍，逐元素 `assertArrayEquals`。
