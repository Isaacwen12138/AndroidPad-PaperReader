# PaperReader AI — 安卓平板 AI 论文阅读器

面向 **Android 平板（横屏优先，Android 10 / API 29 ~ API 35）** 的学术论文阅读器，集成 **双栏联动精读**、**原页触控笔低延迟批注（Jetpack Ink）**、**MinerU v4 结构化版面解析** 与 **BYOK AI 学术翻译 + 本地 Tool Calling 深度问答**。

详细工程规格见 [SPEC.md](./SPEC.md)。

---

## 核心特性

1. **平板横屏双栏工作区**
   - 默认左栏（PDF + 批注）55% / 右栏（双语译文 & AI 问答）45%，支持 30%–70% 自由拖拽分割线及一键收起右栏。
   - 顶部工具栏集成论文库、PDF 导入、触控笔工具（钢笔 / 荧光笔 / 橡皮擦 / AI 套索）、颜色与粗细调节、撤销/重做、MinerU 解析状态指示器与 BYOK 设置。
2. **四层叠加原页触控笔批注系统**
   - **Layer 1**：`PdfiumAndroid` 高清分页 Canvas 渲染，支持双指缩放与高分辨率重绘。
   - **Layer 2**：双栏联动 `bbox` 脉冲高亮定位层。
   - **Layer 3**：干墨层（Jetpack Ink `CanvasStrokeRenderer`），荧光笔采用 `BlendMode.MULTIPLY` 图层混合，不遮挡 PDF 黑色正文。
   - **Layer 4**：湿墨层（Jetpack Ink `InProgressStrokesView` + `MotionEventPredictor`）。
   - **严格手笔分离**：仅 `MotionEvent.TOOL_TYPE_STYLUS`（及笔尾 `TOOL_TYPE_ERASER`）触发书写/擦除/套索；手指专职缩放/平移/翻页/点击联动，手掌搭屏完全屏蔽误写。
   - **坐标系归一化持久化**：笔迹以 PDF 归一化坐标 `[0,1]×[0,1]` 持久化至 Room `ink_strokes`，任意缩放倍率及重开 App 均严丝合缝。
3. **MinerU v4 异步解析 & 离线 KaTeX/Markdown 渲染**
   - 导入 PDF 后计算 SHA-256 哈希立即打开阅读与批注，后台非阻塞上传 MinerU v4 批量接口、轮询并解压 `content_list.json` 与提取图片至应用私有目录，入库 Room + SQLite FTS5 全文检索虚表。
   - 右侧离线 WebView 通过 `WebViewAssetLoader` 加载打包在 `assets/viewer/` 中的 `markdown-it` + `KaTeX` 完整字体与脚本，无损渲染 LaTeX 公式与 HTML 表格，支持左右双向点击联动。
4. **AI 学术翻译流水线 & 端侧 Agent 问答**
   - 自动提取 Title + Abstract + Introduction 术语表（Glossary），翻页时逐段 SSE 流式翻译并写入 Room 缓存（跳过公式与图片块），完成后静默预翻译第 `N+1` 页。
   - 论文问答内置 5 个本地 PDF Tool（`get_outline`、`search_blocks`、`read_page_blocks`、`get_reference`、`render_region_image`），端侧 Agent Loop 强制 `max_steps = 5`，实时展示工具调用状态与可点击 `[Page X]` 溯源跳转标签。
   - **AI 套索**：用触控笔圈选任意公式或图表，自动裁切高清截图并匹配对应原文块一键送入右侧问答框。

---

## 通过 GitHub Actions 直接打包 APK

本仓库已配置开箱即用的 GitHub Actions 工作流 [`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml)：

1. 将本项目推送至你的 GitHub 仓库（`main` 或 `master` 分支）：
   ```bash
   git init
   git add .
   git commit -m "feat: initial PaperReader AI Android tablet app"
   git branch -M main
   git remote add origin https://github.com/<你的用户名>/<仓库名>.git
   git push -u origin main
   ```
2. 打开 GitHub 仓库的 **Actions** 页面，工作流 `Build Android APK` 会自动触发（也可点击 **Run workflow** 手动触发并选择 `debug` / `release` / `both`）：
   - 自动下载并打包离线 `markdown-it` (14.1.0) 与 `KaTeX` (0.16.11 含全部字体) 至 `app/src/main/assets/viewer/vendor/`
   - 运行全部 JVM 单元测试（`gradle testDebugUnitTest`）
   - 构建 Debug & Release APK（`assembleDebug` / `assembleRelease`）
3. 构建完成后，在对应 Run 页面底部的 **Artifacts** 区域下载：
   - `PaperReader-debug-apk`（`app-debug.apk`）
   - `PaperReader-release-apk`（`app-release.apk`）
4. 将 `.apk` 传输至安卓平板直接安装即可使用；首次使用点击右上角 **设置（齿轮图标）** 填写你的 MinerU Token 与翻译/问答模型 API Key（支持任意 OpenAI 兼容端点）。

### 本地构建（可选）

如果本地已安装 Android SDK (API 35) 与 Gradle 8.11.1+：

```bash
# 拉取离线 markdown-it 与 KaTeX 资源（Windows 可运行 .\scripts\fetch-assets.ps1）
bash scripts/fetch-assets.sh

# 运行单元测试并打包 Debug APK
gradle testDebugUnitTest assembleDebug
```
