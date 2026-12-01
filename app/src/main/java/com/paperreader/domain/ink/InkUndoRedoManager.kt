package com.paperreader.domain.ink

import com.paperreader.data.local.InkStrokeEntity

sealed interface InkHistoryCommand {
    data class AddStroke(val stroke: InkStrokeEntity) : InkHistoryCommand
    data class EraseStrokes(val erasedStrokes: List<InkStrokeEntity>) : InkHistoryCommand
}

/**
 * 按页维护的触控笔批注撤销 / 重做栈（支持书写与橡皮擦除）
 */
class InkUndoRedoManager(private val maxHistoryPerPage: Int = 50) {

    private val undoStacks = mutableMapOf<String, ArrayDeque<InkHistoryCommand>>()
    private val redoStacks = mutableMapOf<String, ArrayDeque<InkHistoryCommand>>()

    private fun pageKey(docHash: String, pageIdx: Int): String = "${docHash}_$pageIdx"

    fun record(docHash: String, pageIdx: Int, command: InkHistoryCommand) {
        val key = pageKey(docHash, pageIdx)
        val undo = undoStacks.getOrPut(key) { ArrayDeque() }
        undo.addLast(command)
        while (undo.size > maxHistoryPerPage) {
            undo.removeFirst()
        }
        redoStacks[key]?.clear()
    }

    fun popUndo(docHash: String, pageIdx: Int): InkHistoryCommand? {
        val key = pageKey(docHash, pageIdx)
        val undo = undoStacks[key] ?: return null
        if (undo.isEmpty()) return null
        val cmd = undo.removeLast()
        redoStacks.getOrPut(key) { ArrayDeque() }.addLast(cmd)
        return cmd
    }

    fun popRedo(docHash: String, pageIdx: Int): InkHistoryCommand? {
        val key = pageKey(docHash, pageIdx)
        val redo = redoStacks[key] ?: return null
        if (redo.isEmpty()) return null
        val cmd = redo.removeLast()
        undoStacks.getOrPut(key) { ArrayDeque() }.addLast(cmd)
        return cmd
    }

    fun canUndo(docHash: String, pageIdx: Int): Boolean {
        return undoStacks[pageKey(docHash, pageIdx)]?.isNotEmpty() == true
    }

    fun canRedo(docHash: String, pageIdx: Int): Boolean {
        return redoStacks[pageKey(docHash, pageIdx)]?.isNotEmpty() == true
    }

    fun clearForDoc(docHash: String) {
        undoStacks.keys.removeAll { it.startsWith("${docHash}_") }
        redoStacks.keys.removeAll { it.startsWith("${docHash}_") }
    }
}
