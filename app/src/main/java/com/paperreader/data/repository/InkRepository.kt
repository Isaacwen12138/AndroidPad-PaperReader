package com.paperreader.data.repository

import com.paperreader.data.local.InkStrokeDao
import com.paperreader.data.local.InkStrokeEntity
import com.paperreader.domain.ink.InkHistoryCommand
import com.paperreader.domain.ink.InkUndoRedoManager
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class InkRepository @Inject constructor(
    private val inkStrokeDao: InkStrokeDao
) {
    private val undoRedoManager = InkUndoRedoManager()

    fun observeDocStrokes(docHash: String): Flow<List<InkStrokeEntity>> =
        inkStrokeDao.observeDocStrokes(docHash)

    fun observePageStrokes(docHash: String, pageIdx: Int): Flow<List<InkStrokeEntity>> =
        inkStrokeDao.observePageStrokes(docHash, pageIdx)

    suspend fun saveStroke(stroke: InkStrokeEntity) {
        inkStrokeDao.upsert(stroke)
        undoRedoManager.record(stroke.docHash, InkHistoryCommand.AddStroke(stroke))
    }

    suspend fun eraseStrokes(docHash: String, strokeIds: List<String>) {
        if (strokeIds.isEmpty()) return
        val existing = inkStrokeDao.getByIds(strokeIds)
        if (existing.isEmpty()) return
        inkStrokeDao.deleteByIds(existing.map { it.strokeId })
        undoRedoManager.record(docHash, InkHistoryCommand.EraseStrokes(existing))
    }

    /**
     * 局部擦除（Stroke Splitting）原子提交：删除旧笔迹并写入分裂后的子笔迹，一次擦除对应一步撤销
     */
    suspend fun replaceStrokes(
        docHash: String,
        removedStrokeIds: List<String>,
        addedStrokes: List<InkStrokeEntity>
    ) {
        if (removedStrokeIds.isEmpty() && addedStrokes.isEmpty()) return
        val existingRemoved = if (removedStrokeIds.isNotEmpty()) {
            inkStrokeDao.getByIds(removedStrokeIds)
        } else emptyList()

        if (existingRemoved.isNotEmpty()) {
            inkStrokeDao.deleteByIds(existingRemoved.map { it.strokeId })
        }
        if (addedStrokes.isNotEmpty()) {
            inkStrokeDao.upsertAll(addedStrokes)
        }
        if (existingRemoved.isNotEmpty() || addedStrokes.isNotEmpty()) {
            undoRedoManager.record(
                docHash,
                InkHistoryCommand.ReplaceStrokes(
                    removedStrokes = existingRemoved,
                    addedStrokes = addedStrokes
                )
            )
        }
    }

    suspend fun undo(docHash: String): Boolean {
        val cmd = undoRedoManager.popUndo(docHash) ?: return false
        when (cmd) {
            is InkHistoryCommand.AddStroke -> inkStrokeDao.deleteById(cmd.stroke.strokeId)
            is InkHistoryCommand.EraseStrokes -> inkStrokeDao.upsertAll(cmd.erasedStrokes)
            is InkHistoryCommand.ReplaceStrokes -> {
                if (cmd.addedStrokes.isNotEmpty()) {
                    inkStrokeDao.deleteByIds(cmd.addedStrokes.map { it.strokeId })
                }
                if (cmd.removedStrokes.isNotEmpty()) {
                    inkStrokeDao.upsertAll(cmd.removedStrokes)
                }
            }
        }
        return true
    }

    suspend fun redo(docHash: String): Boolean {
        val cmd = undoRedoManager.popRedo(docHash) ?: return false
        when (cmd) {
            is InkHistoryCommand.AddStroke -> inkStrokeDao.upsert(cmd.stroke)
            is InkHistoryCommand.EraseStrokes -> inkStrokeDao.deleteByIds(cmd.erasedStrokes.map { it.strokeId })
            is InkHistoryCommand.ReplaceStrokes -> {
                if (cmd.removedStrokes.isNotEmpty()) {
                    inkStrokeDao.deleteByIds(cmd.removedStrokes.map { it.strokeId })
                }
                if (cmd.addedStrokes.isNotEmpty()) {
                    inkStrokeDao.upsertAll(cmd.addedStrokes)
                }
            }
        }
        return true
    }

    fun canUndo(docHash: String): Boolean = undoRedoManager.canUndo(docHash)

    fun canRedo(docHash: String): Boolean = undoRedoManager.canRedo(docHash)
}
