# 项目开发规格说明书：安卓平板 AI 论文阅读器（双栏对照 + 原页触控笔批注）

## 1. 项目概述

开发一款面向 **Android 平板（横屏优先）** 的学术论文阅读器。核心能力包括：

1. **双栏联动阅读**：左侧为原版 PDF 页面，右侧为 AI 翻译与问答面板，支持基于段落坐标的双向高亮联动。
2. **原页触控笔直接批注**：支持手写笔直接在左侧 PDF 页面上低延迟书写、荧光笔标记、橡皮擦除，笔迹随 PDF 缩放精准贴合且本地持久化。
3. **MinerU 版面解析**：通过 MinerU 异步 API 将 PDF 解析为带坐标（`page_idx` + `bbox`）的结构化 Markdown/LaTeX/表格/图片。
4. **AI 翻译与问答**：内置学术翻译 Prompt（支持术语表提取与流式输出）；问答环节通过 OpenAI 兼容协议的 Function Calling 调用本地 PDF 工具检索全文。

---

## 2. 技术栈与强制约束

* **语言与 UI**：Kotlin、Jetpack Compose、Material 3（最低支持 Android 10 / API 29，目标 API 35）。
* **架构模式**：MVVM + Unidirectional Data Flow (StateFlow / SharedFlow) + Hilt 依赖注入。
* **PDF 渲染**：`PdfiumAndroid`（自定义分页 Canvas 渲染，禁止使用仅支持静态预览的简单封装库，必须暴露页面宽高与变换矩阵）。
* **触控笔与手写引擎**：**Jetpack Ink API (`androidx.ink`)**（`ink-authoring`、`ink-rendering`、`ink-strokes`、`ink-geometry`）。
* **译文渲染**：本地离线 WebView + `markdown-it` + `KaTeX`（打包至 `assets/`，用于无损渲染 LaTeX 公式和 HTML 表格）。
* **本地存储**：Room (SQLite) + FTS5 全文检索虚表。
* **网络层**：OkHttp + `okhttp-sse`（流式输出）+ Kotlinx Serialization。
* **API 接入**：支持用户自定义配置（BYOK）：MinerU API Endpoint/Token、翻译模型（BaseURL / Key / Model）、问答模型（BaseURL / Key / Model）。

---

## 3. 核心功能模块设计

### 3.1 平板双栏工作区

* **布局比例**：横屏默认左栏（PDF + 批注）55%，右栏（译文 / AI 问答 Tab）45%。中间提供可拖拽分割线（支持 30%–70% 调节）及一键收起右栏按钮。
* **顶部/悬浮工具栏**：提供触控笔工具切换（钢笔、荧光笔、橡皮擦、AI 套索、撤销/重做、颜色与粗细选择）及文档解析状态指示器。
* **双栏精准联动**：
  * 点击左侧 PDF 任意区域 → 根据点击的归一化坐标命中对应 `PaperBlock.bbox` → 右侧译文栏滚动至对应 `blockId` 并高亮。
  * 点击右侧译文段落或 AI 回答中的 `[Page X]` 溯源标签 → 左侧 PDF 跳转至对应页并在 `bbox` 区域绘制脉冲高亮框。

### 3.2 原页触控笔批注系统（核心模块）

必须在左侧 PDF 阅读器上构建**四层叠加渲染架构**，确保手写低延迟且缩放不错位：

1. **Layer 1：PDF 底层画布**（Pdfium 渲染当前视口页的高清 Bitmap，支持双指缩放与平移）。
2. **Layer 2：语义高亮层**（绘制双栏联动时的 `bbox` 定位高亮框）。
3. **Layer 3：干墨层（Dry Ink）**（使用 `CanvasStrokeRenderer` 绘制当前页所有已保存的历史笔迹）。
4. **Layer 4：湿墨层（Wet Ink）**（使用 Jetpack Ink `InProgressStrokesView` 处理实时落笔渲染，抬笔后立即固化并转入 Layer 3）。

**关键工程约束（必须严格实现）：**

* **手笔分离与防误触**：
  * 仅响应 `MotionEvent.TOOL_TYPE_STYLUS` 触发书写/擦除/套索。
  * `MotionEvent.TOOL_TYPE_FINGER` 专职处理翻页、单指滑动、双指缩放与点击联动，手掌搭屏完全屏蔽书写。
* **坐标系归一化契约**：
  * PDF 缩放与平移维护统一的变换矩阵 `pageTransformMatrix`。
  * 落笔时在屏幕坐标系采集，抬笔固化时通过 `pageTransformMatrix` 的逆矩阵，将笔迹点集转换为 **PDF 页面归一化坐标（`x ∈ [0f, 1f], y ∈ [0f, 1f]`）** 存入 Room。
  * 渲染干墨层时，将归一化坐标乘以当前 `pageTransformMatrix` 实时绘制，保证任意缩放倍率下笔迹与原文严丝合缝。
* **批注工具集**：
  * **钢笔（PEN）**：支持压感粗细变化（Pressure）与倾斜（Tilt）。
  * **荧光笔（HIGHLIGHTER）**：半透明混合模式（`BlendMode.Multiply` 或 Alpha 叠加），不遮挡底层 PDF 黑色文字。
  * **橡皮擦（ERASER）**：使用 `androidx.ink.geometry` 进行笔迹碰撞检测，划过即整笔删除（Stroke Eraser），支持撤销/重做栈（Undo/Redo Stack）。
  * **AI 套索（LASSO，Phase 3 实现）**：圈选 PDF 区域后，按圈选范围裁切高清 Bitmap（同时匹配范围内的 `PaperBlock` 文本），一键发送到右侧 AI 问答输入框。

### 3.3 MinerU 解析与缓存管线

* **异步非阻塞**：导入 PDF 后立即计算文件 SHA-256 哈希，先用 Pdfium 打开供阅读和批注；若本地无缓存，后台静默上传至 MinerU 异步解析接口并轮询状态。
* **结果消费**：下载 MinerU 输出的 ZIP 包，解析其中的结构化 JSON（提取每个块的 `page_idx`、`bbox`、`type`、`content`）以及提取出的图片文件保存至应用私有目录，入库 Room 并建立 FTS5 索引。

### 3.4 AI 翻译与问答管线

* **逐页翻译（确定性流水线，不走 Tool Calling）**：
  1. 解析完成后，后台提取论文 Title + Abstract + Introduction 生成 JSON 格式术语表（Glossary）存入文档表。
  2. 用户停留在第 N 页时，查询该页未翻译的 `PaperBlock`，拼接**内置学术翻译 Prompt + 术语表 + 上一段上下文**，发起 SSE 流式翻译并写入 Room 缓存；跳过 `equation` 和 `image` 类型块。
  3. 当前页完成后后台静默预翻译第 N+1 页。
* **论文问答（本地 Tool Calling）**：
  * 向 OpenAI 兼容接口注册 5 个本地工具：`get_outline()`、`search_blocks(query)`、`read_page_blocks(start_page, end_page)`、`get_reference(ref_id)`、`render_region_image(page_idx, bbox)`。
  * 端侧 Agent Loop 强制限制 `max_steps = 5`，单次读取最多 3 页，UI 实时展示工具调用状态（如“正在检索关键词…”）。

---

## 4. 数据库 Schema 定义（Room）

```kotlin
// 1. 文档主表
@Entity(tableName = "documents")
data class DocumentEntity(
    @PrimaryKey val docHash: String,       // PDF 文件 SHA-256
    val title: String,
    val fileUri: String,
    val pageCount: Int,
    val parseStatus: String,               // PENDING, PARSING, DONE, FAILED
    val mineruTaskId: String? = null,
    val glossaryJson: String? = null,      // 术语表 JSON
    val lastReadPage: Int = 0,
    val updatedAt: Long
)

// 2. MinerU 结构化内容块表（需同步建立 FTS5 虚表用于本地检索）
@Entity(
    tableName = "paper_blocks",
    indices = [Index(value = ["docHash", "pageIdx"])]
)
data class PaperBlockEntity(
    @PrimaryKey val blockId: String,       // "${docHash}_${pageIdx}_${orderIdx}"
    val docHash: String,
    val pageIdx: Int,
    val orderIdx: Int,
    val type: String,                      // title, text, equation, table, image
    val bboxJson: String,                  // [x0, y0, x1, y1] 归一化坐标
    val rawContent: String,
    val translatedContent: String? = null
)

// 3. 触控笔原页批注表
@Entity(
    tableName = "ink_strokes",
    indices = [Index(value = ["docHash", "pageIdx"])]
)
data class InkStrokeEntity(
    @PrimaryKey val strokeId: String,      // UUID
    val docHash: String,
    val pageIdx: Int,
    val toolType: String,                  // PEN, HIGHLIGHTER
    val colorArgb: Int,
    val brushSize: Float,                  // 相对页面宽度的归一化粗细
    val strokeDataBlob: ByteArray,         // 序列化后的归一化笔迹点集 (x, y, pressure, tilt, time)
    val createdAt: Long
)

// 4. AI 问答记录表
@Entity(tableName = "chat_messages")
data class ChatMessageEntity(
    @PrimaryKey val messageId: String,
    val docHash: String,
    val role: String,                      // user, assistant, tool
    val content: String,
    val citedBlockIdsJson: String? = null, // 溯源块 ID 列表
    val imageAttachmentPath: String? = null,
    val createdAt: Long
)
```

---

## 5. 推荐工程目录结构

```text
app/src/main/java/com/paperreader/
├── data/
│   ├── local/          # Room Database, DAOs, Entities, FTS5
│   ├── remote/         # MinerU API Client, OpenAI-Compatible SSE Client
│   └── repository/     # DocumentRepository, InkRepository, AiRepository
├── domain/
│   ├── model/          # 领域模型（含归一化坐标、TransformMatrix 封装）
│   ├── ink/            # 笔迹序列化、归一化坐标双向转换、撤销栈管理
│   └── agent/          # 5个本地 PDF Tool 实现与 Agent Loop 控制器
├── ui/
│   ├── workspace/      # 平板双栏主界面、拖拽分割线
│   ├── pdf/            # Pdfium 渲染器 + 四层叠加画布 + Jetpack Ink 集成
│   ├── translation/    # 离线 WebView (KaTeX + Markdown) 封装与 JS 桥接
│   ├── chat/           # AI 问答面板、工具调用状态条、溯源点击跳转
│   └── settings/       # BYOK API Key 与模型配置页
└── di/                 # Hilt Modules
```

---

## 6. 分阶段开发任务与验收标准

### Phase 1：工程骨架、PDF 渲染与原页触控笔批注闭环

* **任务**：
  1. 初始化 Android 工程，配置 Compose、Hilt、Room、`PdfiumAndroid`、`androidx.ink` 依赖。
  2. 实现平板横屏双栏框架（可拖拽分割线）及本地 PDF 文件导入。
  3. 实现左侧 PDF 四层叠加架构，集成 Jetpack Ink 实现手笔分离、钢笔/荧光笔/橡皮擦、撤销重做。
  4. 实现笔迹归一化坐标转换与 `ink_strokes` 表持久化。
* **验收标准**：
  * 导入任意论文 PDF，手指双指缩放和翻页流畅，手掌搭屏不误触发书写。
  * 用触控笔在 PDF 原页写字和荧光笔划线，缩放至 200% 或关闭 App 重开后，笔迹依然精准贴合原文字位置。

### Phase 2：MinerU 解析接入与双栏联动

* **任务**：
  1. 实现 MinerU 异步上传、状态轮询、ZIP 解压与 `paper_blocks` 入库逻辑。
  2. 在 `assets/` 中集成离线 `markdown-it` + `KaTeX`，构建右侧译文 WebView 组件及 JS-Native 双向通信桥。
  3. 实现基于 `bbox` 的左右栏双向点击高亮与滚动定位。
* **验收标准**：
  * 导入双栏含复杂公式的 PDF，后台解析完成后右侧能清晰渲染公式、表格与图片。
  * 点击左侧任意段落，右侧自动滚动到对应块；点击右侧块，左侧在对应坐标绘制高亮框。

### Phase 3：AI 翻译流水线与问答 Agent

* **任务**：
  1. 实现设置页（支持配置 MinerU、翻译模型、问答模型的 BaseURL/Key/Model）。
  2. 实现术语表提取、内置学术翻译 Prompt、当前页 SSE 流式翻译与 Room 缓存、下一页预加载。
  3. 实现 5 个本地 PDF Tool 与带 `max_steps = 5` 限制的问答 Agent Loop。
  4. 实现触控笔“AI 套索”功能，支持圈选 PDF 公式/图表直接发送至右侧问答。
* **验收标准**：
  * 翻页时右侧流式输出学术译文，二次打开同一页毫秒级命中缓存不重复请求 API。
  * 在右侧提问论文细节（如“引用的 [12] 是什么”或“解释我圈选的公式”），Agent 能正确触发本地工具并给出带页码跳转的回答。
