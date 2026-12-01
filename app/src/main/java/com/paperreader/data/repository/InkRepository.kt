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

    suspend fun undo(docHash: String): Boolean {
        val cmd = undoRedoManager.popUndo(docHash) ?: return false
        when (cmd) {
            is InkHistoryCommand.AddStroke -> inkStrokeDao.deleteById(cmd.stroke.strokeId)
            is InkHistoryCommand.EraseStrokes -> inkStrokeDao.upsertAll(cmd.erasedStrokes)
        }
        return true
    }

    suspend fun redo(docHash: String): Boolean {
        val cmd = undoRedoManager.popRedo(docHash) ?: return false
        when (cmd) {
            is InkHistoryCommand.AddStroke -> inkStrokeDao.upsert(cmd.stroke)
            is InkHistoryCommand.EraseStrokes -> inkStrokeDao.deleteByIds(cmd.erasedStrokes.map { it.strokeId })
        }
        return true
    }

    fun canUndo(docHash: String): Boolean = undoRedoManager.canUndo(docHash)

    fun canRedo(docHash: String): Boolean = undoRedoManager.canRedo(docHash)
}
