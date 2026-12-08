package com.paperreader.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

object ParseStatus {
    const val PENDING = "PENDING"
    const val PARSING = "PARSING"
    const val PAUSED = "PAUSED"
    const val DONE = "DONE"
    const val FAILED = "FAILED"
}

object BlockType {
    const val TITLE = "title"
    const val TEXT = "text"
    const val EQUATION = "equation"
    const val TABLE = "table"
    const val IMAGE = "image"
}

// 0. 论文库文件夹（Zotero Collections）
@Entity(tableName = "collections")
data class CollectionEntity(
    @PrimaryKey val collectionId: String,
    val name: String,
    val createdAt: Long
)

// 1. 文档主表（含 Zotero 风格元数据）
@Entity(tableName = "documents")
data class DocumentEntity(
    @PrimaryKey val docHash: String,
    val title: String,
    val fileUri: String,
    val pageCount: Int,
    val parseStatus: String,
    val mineruTaskId: String? = null,
    val glossaryJson: String? = null,
    val lastReadPage: Int = 0,
    val updatedAt: Long,
    val authors: String = "",
    val venue: String = "",
    val year: String = "",
    val doi: String = "",
    val tagsJson: String = "[]",
    val collectionId: String? = null,
    val isStarred: Boolean = false,
    val notes: String = "",
    val createdAt: Long = 0L
)

// 2. MinerU 结构化内容块表（同步维护 FTS5/FTS4 虚表 paper_blocks_fts）
@Entity(
    tableName = "paper_blocks",
    indices = [Index(value = ["docHash", "pageIdx"])]
)
data class PaperBlockEntity(
    @PrimaryKey val blockId: String,
    val docHash: String,
    val pageIdx: Int,
    val orderIdx: Int,
    val type: String,
    val bboxJson: String,
    val rawContent: String,
    val translatedContent: String? = null
)

// 3. 触控笔原页批注表
@Entity(
    tableName = "ink_strokes",
    indices = [Index(value = ["docHash", "pageIdx"])]
)
data class InkStrokeEntity(
    @PrimaryKey val strokeId: String,
    val docHash: String,
    val pageIdx: Int,
    val toolType: String,
    val colorArgb: Int,
    val brushSize: Float,
    val strokeDataBlob: ByteArray,
    val createdAt: Long
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is InkStrokeEntity) return false
        return strokeId == other.strokeId &&
            docHash == other.docHash &&
            pageIdx == other.pageIdx &&
            toolType == other.toolType &&
            colorArgb == other.colorArgb &&
            brushSize == other.brushSize &&
            strokeDataBlob.contentEquals(other.strokeDataBlob) &&
            createdAt == other.createdAt
    }

    override fun hashCode(): Int {
        var result = strokeId.hashCode()
        result = 31 * result + docHash.hashCode()
        result = 31 * result + pageIdx
        result = 31 * result + toolType.hashCode()
        result = 31 * result + colorArgb
        result = 31 * result + brushSize.hashCode()
        result = 31 * result + strokeDataBlob.contentHashCode()
        result = 31 * result + createdAt.hashCode()
        return result
    }
}

// 4. AI 问答记录表
@Entity(
    tableName = "chat_messages",
    indices = [Index(value = ["docHash", "createdAt"])]
)
data class ChatMessageEntity(
    @PrimaryKey val messageId: String,
    val docHash: String,
    val role: String,
    val content: String,
    val citedBlockIdsJson: String? = null,
    val imageAttachmentPath: String? = null,
    val createdAt: Long
)

// 5. 无界白板摘录卡片表（关联原页 pageIdx + bbox 溯源）
@Entity(
    tableName = "whiteboard_items",
    indices = [Index(value = ["docHash"])]
)
data class WhiteboardItemEntity(
    @PrimaryKey val itemId: String,
    val docHash: String,
    val pageIdx: Int,
    val bboxJson: String,
    val imagePath: String,
    val caption: String = "",
    val worldX: Float,
    val worldY: Float,
    val worldWidth: Float,
    val worldHeight: Float,
    val zIndex: Int = 0,
    val createdAt: Long
)

// 6. 无界白板手写笔迹表（世界坐标系持久化）
@Entity(
    tableName = "whiteboard_strokes",
    indices = [Index(value = ["docHash"])]
)
data class WhiteboardStrokeEntity(
    @PrimaryKey val strokeId: String,
    val docHash: String,
    val toolType: String,
    val colorArgb: Int,
    val brushSize: Float,
    val strokeDataBlob: ByteArray,
    val createdAt: Long
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WhiteboardStrokeEntity) return false
        return strokeId == other.strokeId &&
            docHash == other.docHash &&
            toolType == other.toolType &&
            colorArgb == other.colorArgb &&
            brushSize == other.brushSize &&
            strokeDataBlob.contentEquals(other.strokeDataBlob) &&
            createdAt == other.createdAt
    }

    override fun hashCode(): Int {
        var result = strokeId.hashCode()
        result = 31 * result + docHash.hashCode()
        result = 31 * result + toolType.hashCode()
        result = 31 * result + colorArgb
        result = 31 * result + brushSize.hashCode()
        result = 31 * result + strokeDataBlob.contentHashCode()
        result = 31 * result + createdAt.hashCode()
        return result
    }
}
