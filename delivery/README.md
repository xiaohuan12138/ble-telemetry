# 交付物清单

## 两个版本（清楚区分）

| 版本 | 源码目录 | 源码包 | 安装包 | 说明 |
|---|---|---|---|---|
| **基础版**（仅主 App） | `../basic/` | `PixelLab-基础版-源码.zip` | `PixelLab-基础版-x86_64-debug.apk` | 单个 APK，不含伴生模块 |
| **加强版**（主 App 内嵌伴生模块） | `../enhanced/` | `PixelLab-加强版-源码.zip` | `PixelLab-加强版-x86_64-debug.apk` | 单个 APK，伴生模块内嵌于主 App |

两版都只有 `:app` 一个模块、一个 `applicationId`（`com.pixellab.app`）、一个 APK；
加强版不额外拆分独立 App，桌面小组件与分享卡片都在主 App 内部，同进程直读 Room 数据。
版本标签：`v1.0-basic`、`v2.0-enhanced`。文档均以**加强版**为准。

## 文档

| 文件 | 说明 |
|---|---|
| `PixelLab-开发文档-完整版-V4.pdf` / `.docx` | 最终版开发文档（PDF 为提交版），按加强版内嵌伴生模块架构编写 |
| `PixelLab-用户测试与迭代说明.pdf` / `.docx` | 用户测试报告、反馈闭环、迭代路径与版本记录 |
| `PixelLab-演示文稿.pptx` | 技术汇报演示文稿 |
| `PixelLab-界面总览.pptx` / `.html` | 界面模块总览（一模块一页）与截图画廊 |
| `PixelLab-核心代码清单.md` | 关键实现索引 |
| `../README.md`、`../basic/README.md`、`../enhanced/README.md`、`../docs/` | 工程说明、两版差异、加强版内嵌伴生模块说明与设计概览 |

## 录屏演示

| 文件 | 时长 | 内容 |
|---|---|---|
| `主App-202404100214-谢依诺.mp4` | 3:40 | 主 App 完整流程：图库→拍照→编辑→批量→统计→演示→设置 |
| `加强版伴生模块-202404100214-谢依诺.mp4` | 1:39 | 加强版：主 App 各页、系统 Widgets 面板中的内嵌 PixelLab 小组件、编辑页前后对比与全屏查看 |
| `PixelLab-录屏脚本.md` / `PixelLab-字幕.srt` | — | 分镜脚本与字幕时间轴 |

均为 1080×1920 竖屏、连续真实录屏，无字幕、无水印、无虚化边。

## 截图

`pixellab-*.png` 为各功能页与迭代过程的实机截图，界面总览页按模块收录。

## 构建与验证

```bash
cd ../basic    && ./gradlew :app:assembleDebug :app:testDebugUnitTest
cd ../enhanced && ./gradlew :app:assembleDebug :app:testDebugUnitTest
```

两版单元测试均为 78 项，全部通过。
