package com.paperreader.domain.model

import androidx.ink.strokes.Stroke
import com.paperreader.data.local.InkStrokeEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonPrimitive

@Serializable
data class NormalizedBBox(
    val x0: Float,
    val y0: Float,
    val x1: Float,
    val y1: Float
) {
    fun contains(nx: Float, ny: Float, padding: Float = 0.008f): Boolean {
        return nx >= (x0 - padding) && nx <= (x1 + padding) &&
            ny >= (y0 - padding) && ny <= (y1 + padding)
    }

    fun intersects(other: NormalizedBBox): Boolean {
        return x0 <= other.x1 && x1 >= other.x0 && y0 <= other.y1 && y1 >= other.y0
    }

    fun area(): Float = ((x1 - x0).coerceAtLeast(0f)) * ((y1 - y0).coerceAtLeast(0f))

    fun toJsonArrayString(): String = "[$x0,$y0,$x1,$y1]"

    companion object {
        fun fromMinerU1000(coords: List<Float>): NormalizedBBox {
            if (coords.size < 4) return NormalizedBBox(0f, 0f, 1f, 1f)
            val maxVal = coords.maxOrNull() ?: 1f
            val divisor = if (maxVal > 1.5f) 1000f else 1f
            val x0 = (coords[0] / divisor).coerceIn(0f, 1f)
            val y0 = (coords[1] / divisor).coerceIn(0f, 1f)
            val x1 = (coords[2] / divisor).coerceIn(0f, 1f)
            val y1 = (coords[3] / divisor).coerceIn(0f, 1f)
            return NormalizedBBox(
                x0 = minOf(x0, x1),
                y0 = minOf(y0, y1),
                x1 = maxOf(x0, x1),
                y1 = maxOf(y0, y1)
            )
        }

        fun parseJson(jsonStr: String?): NormalizedBBox? {
            if (jsonStr.isNullOrBlank()) return null
            return runCatching {
                val arr = Json.parseToJsonElement(jsonStr).jsonArray
                if (arr.size < 4) return null
                NormalizedBBox(
                    x0 = arr[0].jsonPrimitive.floatOrNull ?: 0f,
                    y0 = arr[1].jsonPrimitive.floatOrNull ?: 0f,
                    x1 = arr[2].jsonPrimitive.floatOrNull ?: 1f,
                    y1 = arr[3].jsonPrimitive.floatOrNull ?: 1f
                )
            }.getOrNull()
        }
    }
}

enum class InkTool(val label: String) {
    PEN("钢笔"),
    HIGHLIGHTER("荧光笔"),
    ERASER("橡皮擦"),
    LASSO("选区")
}

enum class EraserMode(val label: String) {
    PARTIAL("局部擦"),
    WHOLE_STROKE("整笔擦")
}

data class InkToolConfig(
    val tool: InkTool = InkTool.PEN,
    val eraserMode: EraserMode = EraserMode.PARTIAL,
    val penColorArgb: Int = 0xFF1A237E.toInt(),
    val highlighterColorArgb: Int = 0x66FFEB3B,
    val penSizeNormalized: Float = 0.0022f,
    val highlighterSizeNormalized: Float = 0.020f,
    val eraserRadiusNormalized: Float = 0.016f
) {
    val activeColorArgb: Int
        get() = if (tool == InkTool.HIGHLIGHTER) highlighterColorArgb else penColorArgb

    val activeNormalizedSize: Float
        get() = when (tool) {
            InkTool.PEN -> penSizeNormalized
            InkTool.HIGHLIGHTER -> highlighterSizeNormalized
            InkTool.ERASER -> eraserRadiusNormalized
            InkTool.LASSO -> 0.004f
        }
}

data class NormalizedStrokePoint(
    val x: Float,
    val y: Float,
    val pressure: Float,
    val tiltRadians: Float,
    val orientationRadians: Float,
    val elapsedTimeMillis: Long
)

data class RenderableInkStroke(
    val entity: InkStrokeEntity,
    val stroke: Stroke,
    val isHighlighter: Boolean
)

data class LassoAttachment(
    val docHash: String,
    val pageIdx: Int,
    val bbox: NormalizedBBox,
    val imagePath: String,
    val matchedText: String,
    val matchedBlockIds: List<String>
)

data class HighlightTarget(
    val blockId: String,
    val pageIdx: Int,
    val bbox: NormalizedBBox,
    val triggerTimestamp: Long = System.currentTimeMillis()
)

@Serializable
data class ApiEndpointProfile(
    val id: String,
    val name: String,
    val baseUrl: String,
    val apiKey: String,
    val translateModel: String = "gpt-4o-mini",
    val chatModel: String = "gpt-4o"
)

data class SettingsConfig(
    val mineruBaseUrl: String = DEFAULT_MINERU_BASE_URL,
    val mineruToken: String = "",
    val mineruModelVersion: String = "vlm",
    val translateBaseUrl: String = DEFAULT_OPENAI_BASE_URL,
    val translateApiKey: String = "",
    val translateModel: String = "gpt-4o-mini",
    val chatBaseUrl: String = DEFAULT_OPENAI_BASE_URL,
    val chatApiKey: String = "",
    val chatModel: String = "gpt-4o",
    val profiles: List<ApiEndpointProfile> = emptyList(),
    val activeProfileId: String? = null
) {
    val isMinerUConfigured: Boolean get() = mineruBaseUrl.isNotBlank() && mineruToken.isNotBlank()
    val isTranslateConfigured: Boolean get() = translateBaseUrl.isNotBlank() && translateApiKey.isNotBlank() && translateModel.isNotBlank()
    val isChatConfigured: Boolean get() = chatBaseUrl.isNotBlank() && chatApiKey.isNotBlank() && chatModel.isNotBlank()

    val activeProfile: ApiEndpointProfile?
        get() = profiles.firstOrNull { it.id == activeProfileId } ?: profiles.firstOrNull()

    companion object {
        const val DEFAULT_MINERU_BASE_URL = "https://mineru.net"
        const val DEFAULT_OPENAI_BASE_URL = "https://api.openai.com/v1"
    }
}

data class OnlinePaperItem(
    val id: String,
    val source: String,           // "arXiv" | "Semantic Scholar" | "CrossRef"
    val title: String,
    val authors: String,
    val year: String,
    val venue: String,
    val doi: String,
    val arxivId: String,
    val abstractText: String,
    val pdfUrl: String?,
    val webUrl: String,
    val citationCount: Int? = null
)

enum class RightPaneTab(val label: String) {
    TRANSLATION("双语译文"),
    QA_CHAT("AI 问答"),
    WHITEBOARD("无界白板")
}
