# 交付物清单

两个版本均已在仓库中，各自可独立编译：

| 版本 | 源码位置 | 源码包 | 安装包 |
|---|---|---|---|
| 基础版（仅主 App） | `../basic/` | `PixelLab-基础版-源码.zip` | 随加强版主 App APK |
| 加强版（主 App + 伴生模块） | `../android/` | `PixelLab-源码.zip` | `PixelLab-主App-x86_64-debug.apk`、`PixelLab-伴生App-debug.apk` |

## 文档

| 文件 | 说明 |
|---|---|
| `PixelLab-开发文档-完整版-V3.pdf` / `.docx` | 最终版开发文档（PDF 为提交版），含独立伴生 App 设计与接口表 |
| `PixelLab-用户测试与迭代说明.pdf` / `.docx` | 用户测试报告、反馈闭环、迭代路径与版本记录 |
| `PixelLab-演示文稿.pptx` | 技术汇报演示文稿 |
| `PixelLab-界面总览.pptx` / `.html` | 界面模块总览（一模块一页）与截图画廊 |
| `PixelLab-核心代码清单.md` | 关键实现索引 |
| `../README.md`、`../docs/` | 工程说明与设计概览 |

## 录屏演示

| 文件 | 时长 | 内容 |
|---|---|---|
| `主App-202404100214-谢依诺.mp4` | 3:40 | 主 App 完整流程：图库→拍照→编辑→批量→统计→演示→设置 |
| `伴生模块-202404100214-谢依诺.mp4` | 1:50 | 独立伴生 App：读主 App 数据、刷新、生成分享卡片、打开主 App |
| `PixelLab-录屏脚本.md` / `PixelLab-字幕.srt` | — | 分镜脚本与字幕时间轴 |

均为 1080×1920 竖屏、连续真实录屏，无字幕、无水印、无虚化边。

## 截图

`pixellab-*.png` 为各功能页与迭代过程的实机截图，界面总览页按模块收录。

## 构建与验证

```bash
cd ../basic   && ./gradlew :app:assembleDebug :app:testDebugUnitTest
cd ../android && ./gradlew :app:assembleDebug :companion:assembleDebug :app:testDebugUnitTest
```

单元测试 78 项全部通过。
