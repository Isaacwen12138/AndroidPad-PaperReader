package com.paperreader.data.repository

import com.paperreader.data.local.WhiteboardDao
import com.paperreader.data.local.WhiteboardItemEntity
import com.paperreader.data.local.WhiteboardStrokeEntity
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

private sealed interface WhiteboardCmd {
    data class AddStroke(val stroke: WhiteboardStrokeEntity) : WhiteboardCmd
    data class ReplaceStrokes(
        val removed: List<WhiteboardStrokeEntity>,
        val added: List<WhiteboardStrokeEntity>
    ) : WhiteboardCmd
}

@Singleton
class WhiteboardRepository @Inject constructor(
    private val whiteboardDao: WhiteboardDao
) {
    private val undoStacks = mutableMapOf<String, ArrayDeque<WhiteboardCmd>>()
    private val redoStacks = mutableMapOf<String, ArrayDeque<WhiteboardCmd>>()

    fun observeItems(docHash: String): Flow<List<WhiteboardItemEntity>> =
        whiteboardDao.observeItems(docHash)

    fun observeStrokes(docHash: String): Flow<List<WhiteboardStrokeEntity>> =
        whiteboardDao.observeStrokes(docHash)

    suspend fun addExcerptItem(item: WhiteboardItemEntity) {
        whiteboardDao.upsertItem(item)
    }

    suspend fun addExcerptCard(
        docHash: String,
        pageIdx: Int,
        bboxJson: String,
        imagePath: String,
        worldX: Float,
        worldY: Float,
        worldWidth: Float,
        worldHeight: Float
    ): WhiteboardItemEntity {
        val item = WhiteboardItemEntity(
            itemId = java.util.UUID.randomUUID().toString(),
            docHash = docHash,
            pageIdx = pageIdx,
            bboxJson = bboxJson,
            imagePath = imagePath,
            worldX = worldX,
            worldY = worldY,
            worldWidth = worldWidth,
            worldHeight = worldHeight,
            createdAt = System.currentTimeMillis()
        )
        whiteboardDao.upsertItem(item)
        return item
    }

    suspend fun updateItem(item: WhiteboardItemEntity) {
        whiteboardDao.upsertItem(item)
    }

    suspend fun updateItemBounds(itemId: String, x: Float, y: Float, w: Float, h: Float) {
        whiteboardDao.updateItemBounds(itemId, x, y, w, h)
    }

    suspend fun deleteItem(itemId: String) {
        whiteboardDao.deleteItem(itemId)
    }

    suspend fun saveStroke(stroke: WhiteboardStrokeEntity) {
        whiteboardDao.upsertStroke(stroke)
        record(stroke.docHash, WhiteboardCmd.AddStroke(stroke))
    }

    suspend fun eraseStrokes(docHash: String, strokeIds: List<String>) {
        replaceStrokes(docHash, strokeIds, emptyList())
    }

    suspend fun replaceStrokes(
        docHash: String,
        removedIds: List<String>,
        added: List<WhiteboardStrokeEntity>
    ) {
        val existing = if (removedIds.isNotEmpty()) whiteboardDao.getStrokesByIds(removedIds) else emptyList()
        if (existing.isNotEmpty()) {
            whiteboardDao.deleteStrokesByIds(existing.map { it.strokeId })
        }
        if (added.isNotEmpty()) {
            whiteboardDao.upsertStrokes(added)
        }
        if (existing.isNotEmpty() || added.isNotEmpty()) {
            record(docHash, WhiteboardCmd.ReplaceStrokes(existing, added))
        }
    }

    suspend fun undo(docHash: String): Boolean {
        val undo = undoStacks[docHash] ?: return false
        if (undo.isEmpty()) return false
        val cmd = undo.removeLast()
        redoStacks.getOrPut(docHash) { ArrayDeque() }.addLast(cmd)
        when (cmd) {
            is WhiteboardCmd.AddStroke -> whiteboardDao.deleteStrokesByIds(listOf(cmd.stroke.strokeId))
            is WhiteboardCmd.ReplaceStrokes -> {
                if (cmd.added.isNotEmpty()) whiteboardDao.deleteStrokesByIds(cmd.added.map { it.strokeId })
                if (cmd.removed.isNotEmpty()) whiteboardDao.upsertStrokes(cmd.removed)
            }
        }
        return true
    }

    suspend fun redo(docHash: String): Boolean {
        val redo = redoStacks[docHash] ?: return false
        if (redo.isEmpty()) return false
        val cmd = redo.removeLast()
        undoStacks.getOrPut(docHash) { ArrayDeque() }.addLast(cmd)
        when (cmd) {
            is WhiteboardCmd.AddStroke -> whiteboardDao.upsertStroke(cmd.stroke)
            is WhiteboardCmd.ReplaceStrokes -> {
                if (cmd.removed.isNotEmpty()) whiteboardDao.deleteStrokesByIds(cmd.removed.map { it.strokeId })
                if (cmd.added.isNotEmpty()) whiteboardDao.upsertStrokes(cmd.added)
            }
        }
        return true
    }

    fun canUndo(docHash: String): Boolean = undoStacks[docHash]?.isNotEmpty() == true
    fun canRedo(docHash: String): Boolean = redoStacks[docHash]?.isNotEmpty() == true

    private fun record(docHash: String, cmd: WhiteboardCmd) {
        val stack = undoStacks.getOrPut(docHash) { ArrayDeque() }
        stack.addLast(cmd)
        while (stack.size > 80) stack.removeFirst()
        redoStacks[docHash]?.clear()
    }
}
