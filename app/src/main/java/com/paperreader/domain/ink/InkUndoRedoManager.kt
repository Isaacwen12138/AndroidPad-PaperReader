package com.paperreader.domain.ink

import com.paperreader.data.local.InkStrokeEntity

sealed interface InkHistoryCommand {
    data class AddStroke(val stroke: InkStrokeEntity) : InkHistoryCommand
    data class EraseStrokes(val erasedStrokes: List<InkStrokeEntity>) : InkHistoryCommand
    data class ReplaceStrokes(
        val removedStrokes: List<InkStrokeEntity>,
        val addedStrokes: List<InkStrokeEntity>
    ) : InkHistoryCommand
}

/**
 * 按文档维护的触控笔批注撤销 / 重做栈（适配多页连续滚动，跨页擦除也可一键撤销）
 */
class InkUndoRedoManager(private val maxHistoryPerDoc: Int = 80) {

    private val undoStacks = mutableMapOf<String, ArrayDeque<InkHistoryCommand>>()
    private val redoStacks = mutableMapOf<String, ArrayDeque<InkHistoryCommand>>()

    fun record(docHash: String, command: InkHistoryCommand) {
        val undo = undoStacks.getOrPut(docHash) { ArrayDeque() }
        undo.addLast(command)
        while (undo.size > maxHistoryPerDoc) {
            undo.removeFirst()
        }
        redoStacks[docHash]?.clear()
    }

    fun popUndo(docHash: String): InkHistoryCommand? {
        val undo = undoStacks[docHash] ?: return null
        if (undo.isEmpty()) return null
        val cmd = undo.removeLast()
        redoStacks.getOrPut(docHash) { ArrayDeque() }.addLast(cmd)
        return cmd
    }

    fun popRedo(docHash: String): InkHistoryCommand? {
        val redo = redoStacks[docHash] ?: return null
        if (redo.isEmpty()) return null
        val cmd = redo.removeLast()
        undoStacks.getOrPut(docHash) { ArrayDeque() }.addLast(cmd)
        return cmd
    }

    fun canUndo(docHash: String): Boolean = undoStacks[docHash]?.isNotEmpty() == true

    fun canRedo(docHash: String): Boolean = redoStacks[docHash]?.isNotEmpty() == true

    fun clearForDoc(docHash: String) {
        undoStacks.remove(docHash)
        redoStacks.remove(docHash)
    }
}
