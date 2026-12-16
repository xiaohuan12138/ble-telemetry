# 交付物清单

## 两个版本（清楚区分）

| 版本 | 源码目录 | 源码包 | 安装包 | 说明 |
|---|---|---|---|---|
| **基础版**（仅主 App） | `../basic/` | `PixelLab-基础版-源码.zip` | `PixelLab-基础版-x86_64-debug.apk` | 单个 APK，不含伴生模块 |
| **加强版**（主 App 内嵌伴生模块） | `../enhanced/` | `PixelLab-加强版-源码.zip` | `PixelLab-加强版-x86_64-debug.apk` | 单个 APK，伴生模块内嵌于主 App |

两版都只有 `:app` 一个模块、一个 `applicationId`（`com.pixellab.app`）、一个 APK；
加强版不额外拆分独立 App，桌面小组件与分享卡片都在主 App 内部，同进程直读 Room 数据。
版本标签：`v1.0-basic`、`v2.0-enhanced`。两版项目报告与问答卷分别成文，一一对应。

## 期末项目提交（每版一份）

| 版本 | 项目报告 | 代码问答卷 | 源码包 |
|---|---|---|---|
| 基础版 | `PixelLab-基础版-项目报告.docx` / `.pdf` | `代码问答卷-基础版.docx` / `.pdf` | `PixelLab-基础版-源码.zip` |
| 加强版 | `PixelLab-加强版-项目报告.docx` / `.pdf` | `代码问答卷-加强版.docx` / `.pdf` | `PixelLab-加强版-源码.zip` |

两个源码包对应两门不同课程；源码包已移除全部编译中间物（build/.gradle/local.properties/APK）。
代码问答卷统一回答三问：① 数据如何存储 ② UI 如何设计 ③ 哪部分功能需要联网。

## 文档

| 文件 | 说明 |
|---|---|
| `PixelLab-开发文档-完整版-V4.pdf` / `.docx` | 开发文档完整版（加强版架构），项目报告的详细技术底稿 |
| `PixelLab-基础版-项目报告.docx` / `.pdf` | 基础版项目报告（纯主 App，不含伴生模块） |
| `PixelLab-加强版-项目报告.docx` / `.pdf` | 加强版项目报告（主 App 内嵌桌面小组件 + 分享导出卡片） |
| `代码问答卷-基础版.docx` / `.pdf`、`代码问答卷-加强版.docx` / `.pdf` | 两版代码问答卷（三问统一） |
| `PixelLab-用户测试与迭代说明.pdf` / `.docx` | 用户测试报告、反馈闭环、迭代路径与版本记录 |
| `PixelLab-演示文稿.pptx` | 技术汇报演示文稿 |
| `PixelLab-界面总览.pptx` / `.html` | 界面模块总览（一模块一页）与截图画廊 |
| `PixelLab-核心代码清单.md` | 关键实现索引 |
| `../README.md`、`../basic/README.md`、`../enhanced/README.md`、`../docs/` | 工程说明、两版差异、加强版内嵌伴生模块说明与设计概览 |

## 录屏演示

| 文件 | 时长 | 内容 |
|---|---|---|
| `主App-202404100214-谢依诺.mp4` | 3:39 | 主 App 完整流程：图库→拍照→编辑→批量→统计→演示→设置 |
| `加强版伴生模块-202404100214-谢依诺.mp4` | 1:39 | 加强版：主 App 各页、系统 Widgets 面板中的内嵌 PixelLab 小组件、编辑页前后对比与全屏查看 |
| `P1桌面小组件-202404100214-谢依诺.mp4` | 0:58 | P1 伴生模块专题：主屏常驻的 PixelLab 小组件（3×3，显示最近处理缩略图与尺寸）→ 点击跳转 App 编辑页 → 回桌面 → 再次点击进入 |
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
