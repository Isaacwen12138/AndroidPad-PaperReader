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

    fun observePageStrokes(docHash: String, pageIdx: Int): Flow<List<InkStrokeEntity>> =
        inkStrokeDao.observePageStrokes(docHash, pageIdx)

    suspend fun saveStroke(stroke: InkStrokeEntity) {
        inkStrokeDao.upsert(stroke)
        undoRedoManager.record(stroke.docHash, stroke.pageIdx, InkHistoryCommand.AddStroke(stroke))
    }

    suspend fun eraseStrokes(docHash: String, pageIdx: Int, strokeIds: List<String>) {
        if (strokeIds.isEmpty()) return
        val existing = inkStrokeDao.getPageStrokes(docHash, pageIdx)
            .filter { it.strokeId in strokeIds }
        if (existing.isEmpty()) return
        inkStrokeDao.deleteByIds(existing.map { it.strokeId })
        undoRedoManager.record(docHash, pageIdx, InkHistoryCommand.EraseStrokes(existing))
    }

    suspend fun undo(docHash: String, pageIdx: Int): Boolean {
        val cmd = undoRedoManager.popUndo(docHash, pageIdx) ?: return false
        when (cmd) {
            is InkHistoryCommand.AddStroke -> inkStrokeDao.deleteById(cmd.stroke.strokeId)
            is InkHistoryCommand.EraseStrokes -> inkStrokeDao.upsertAll(cmd.erasedStrokes)
        }
        return true
    }

    suspend fun redo(docHash: String, pageIdx: Int): Boolean {
        val cmd = undoRedoManager.popRedo(docHash, pageIdx) ?: return false
        when (cmd) {
            is InkHistoryCommand.AddStroke -> inkStrokeDao.upsert(cmd.stroke)
            is InkHistoryCommand.EraseStrokes -> inkStrokeDao.deleteByIds(cmd.erasedStrokes.map { it.strokeId })
        }
        return true
    }

    fun canUndo(docHash: String, pageIdx: Int): Boolean = undoRedoManager.canUndo(docHash, pageIdx)

    fun canRedo(docHash: String, pageIdx: Int): Boolean = undoRedoManager.canRedo(docHash, pageIdx)
}
