package com.paperreader.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow

@Dao
interface CollectionDao {
    @Query("SELECT * FROM collections ORDER BY name COLLATE NOCASE ASC")
    fun observeAll(): Flow<List<CollectionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(collection: CollectionEntity)

    @Query("UPDATE collections SET name = :name WHERE collectionId = :collectionId")
    suspend fun rename(collectionId: String, name: String)

    @Query("DELETE FROM collections WHERE collectionId = :collectionId")
    suspend fun deleteById(collectionId: String)
}

@Dao
interface DocumentDao {
    @Query("SELECT * FROM documents ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<DocumentEntity>>

    @Query("SELECT * FROM documents WHERE docHash = :docHash LIMIT 1")
    fun observeByHash(docHash: String): Flow<DocumentEntity?>

    @Query("SELECT * FROM documents WHERE docHash = :docHash LIMIT 1")
    suspend fun getByHash(docHash: String): DocumentEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(document: DocumentEntity)

    @Query("UPDATE documents SET parseStatus = :status, mineruTaskId = :taskId, updatedAt = :updatedAt WHERE docHash = :docHash")
    suspend fun updateParseStatus(docHash: String, status: String, taskId: String?, updatedAt: Long)

    @Query("UPDATE documents SET glossaryJson = :glossaryJson, updatedAt = :updatedAt WHERE docHash = :docHash")
    suspend fun updateGlossary(docHash: String, glossaryJson: String, updatedAt: Long)

    @Query("UPDATE documents SET lastReadPage = :pageIdx, updatedAt = :updatedAt WHERE docHash = :docHash")
    suspend fun updateLastReadPage(docHash: String, pageIdx: Int, updatedAt: Long)

    @Query("UPDATE documents SET isStarred = :isStarred WHERE docHash = :docHash")
    suspend fun updateStarred(docHash: String, isStarred: Boolean)

    @Query("UPDATE documents SET collectionId = :collectionId WHERE docHash = :docHash")
    suspend fun updateCollection(docHash: String, collectionId: String?)

    @Query("UPDATE documents SET collectionId = NULL WHERE collectionId = :collectionId")
    suspend fun clearCollectionReference(collectionId: String)

    @Query(
        """
        UPDATE documents
        SET title = :title, authors = :authors, venue = :venue, year = :year,
            doi = :doi, tagsJson = :tagsJson, collectionId = :collectionId, notes = :notes
        WHERE docHash = :docHash
        """
    )
    suspend fun updateMetadata(
        docHash: String,
        title: String,
        authors: String,
        venue: String,
        year: String,
        doi: String,
        tagsJson: String,
        collectionId: String?,
        notes: String
    )

    @Query("DELETE FROM documents WHERE docHash = :docHash")
    suspend fun deleteByHash(docHash: String)
}

@Dao
interface PaperBlockDao {
    @Query("SELECT * FROM paper_blocks WHERE docHash = :docHash AND pageIdx = :pageIdx ORDER BY orderIdx ASC")
    fun observePageBlocks(docHash: String, pageIdx: Int): Flow<List<PaperBlockEntity>>

    @Query("SELECT * FROM paper_blocks WHERE docHash = :docHash AND pageIdx = :pageIdx ORDER BY orderIdx ASC")
    suspend fun getPageBlocks(docHash: String, pageIdx: Int): List<PaperBlockEntity>

    @Query("SELECT * FROM paper_blocks WHERE docHash = :docHash AND pageIdx BETWEEN :startPage AND :endPage ORDER BY pageIdx ASC, orderIdx ASC")
    suspend fun getBlocksInPageRange(docHash: String, startPage: Int, endPage: Int): List<PaperBlockEntity>

    @Query("SELECT * FROM paper_blocks WHERE docHash = :docHash ORDER BY pageIdx ASC, orderIdx ASC")
    suspend fun getAllBlocks(docHash: String): List<PaperBlockEntity>

    @Query("SELECT * FROM paper_blocks WHERE docHash = :docHash AND type = 'title' ORDER BY pageIdx ASC, orderIdx ASC")
    suspend fun getTitleBlocks(docHash: String): List<PaperBlockEntity>

    @Query("SELECT * FROM paper_blocks WHERE blockId = :blockId LIMIT 1")
    suspend fun getById(blockId: String): PaperBlockEntity?

    @Query("SELECT * FROM paper_blocks WHERE blockId IN (:blockIds)")
    suspend fun getByIds(blockIds: List<String>): List<PaperBlockEntity>

    @Query("SELECT COUNT(*) FROM paper_blocks WHERE docHash = :docHash")
    suspend fun countForDoc(docHash: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(blocks: List<PaperBlockEntity>)

    @Query("UPDATE paper_blocks SET translatedContent = :translatedContent WHERE blockId = :blockId")
    suspend fun updateTranslation(blockId: String, translatedContent: String)

    @Query("DELETE FROM paper_blocks WHERE docHash = :docHash")
    suspend fun deleteForDoc(docHash: String)

    @RawQuery
    suspend fun rawSearchBlocks(query: SupportSQLiteQuery): List<PaperBlockEntity>

    @Query(
        """
        SELECT * FROM paper_blocks
        WHERE docHash = :docHash
          AND (rawContent LIKE '%' || :keyword || '%' OR COALESCE(translatedContent, '') LIKE '%' || :keyword || '%')
        ORDER BY pageIdx ASC, orderIdx ASC
        LIMIT :limit
        """
    )
    suspend fun fallbackLikeSearch(docHash: String, keyword: String, limit: Int): List<PaperBlockEntity>
}

suspend fun PaperBlockDao.searchFullText(
    docHash: String,
    rawQuery: String,
    limit: Int = 12
): List<PaperBlockEntity> {
    val cleanedTokens = rawQuery
        .trim()
        .split(Regex("\\s+"))
        .map { it.replace("\"", "").trim() }
        .filter { it.isNotEmpty() }

    if (cleanedTokens.isEmpty()) return emptyList()

    val ftsExpression = cleanedTokens.joinToString(" OR ") { "\"$it\"" }

    // 1. Try FTS5 query (with bm25 ranking)
    val fts5Results = runCatching {
        val sql = SimpleSQLiteQuery(
            """
            SELECT pb.* FROM paper_blocks pb
            INNER JOIN paper_blocks_fts fts ON pb.blockId = fts.blockId
            WHERE pb.docHash = ? AND paper_blocks_fts MATCH ?
            ORDER BY bm25(paper_blocks_fts)
            LIMIT ?
            """.trimIndent(),
            arrayOf(docHash, ftsExpression, limit)
        )
        rawSearchBlocks(sql)
    }.getOrDefault(emptyList())
    if (fts5Results.isNotEmpty()) return fts5Results

    // 2. Fallback to FTS4 query (without bm25)
    val fts4Results = runCatching {
        val sql = SimpleSQLiteQuery(
            """
            SELECT pb.* FROM paper_blocks pb
            INNER JOIN paper_blocks_fts fts ON pb.blockId = fts.blockId
            WHERE pb.docHash = ? AND paper_blocks_fts MATCH ?
            ORDER BY pb.pageIdx ASC, pb.orderIdx ASC
            LIMIT ?
            """.trimIndent(),
            arrayOf(docHash, ftsExpression, limit)
        )
        rawSearchBlocks(sql)
    }.getOrDefault(emptyList())
    if (fts4Results.isNotEmpty()) return fts4Results

    // 3. Fallback to LIKE substring search (great for CJK terms)
    return fallbackLikeSearch(docHash, cleanedTokens.first(), limit)
}

@Dao
interface InkStrokeDao {
    @Query("SELECT * FROM ink_strokes WHERE docHash = :docHash ORDER BY pageIdx ASC, createdAt ASC")
    fun observeDocStrokes(docHash: String): Flow<List<InkStrokeEntity>>

    @Query("SELECT * FROM ink_strokes WHERE docHash = :docHash AND pageIdx = :pageIdx ORDER BY createdAt ASC")
    fun observePageStrokes(docHash: String, pageIdx: Int): Flow<List<InkStrokeEntity>>

    @Query("SELECT * FROM ink_strokes WHERE docHash = :docHash AND pageIdx = :pageIdx ORDER BY createdAt ASC")
    suspend fun getPageStrokes(docHash: String, pageIdx: Int): List<InkStrokeEntity>

    @Query("SELECT * FROM ink_strokes WHERE strokeId IN (:strokeIds)")
    suspend fun getByIds(strokeIds: List<String>): List<InkStrokeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(stroke: InkStrokeEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(strokes: List<InkStrokeEntity>)

    @Query("DELETE FROM ink_strokes WHERE strokeId = :strokeId")
    suspend fun deleteById(strokeId: String)

    @Query("DELETE FROM ink_strokes WHERE strokeId IN (:strokeIds)")
    suspend fun deleteByIds(strokeIds: List<String>)

    @Query("DELETE FROM ink_strokes WHERE docHash = :docHash AND pageIdx = :pageIdx")
    suspend fun deletePageStrokes(docHash: String, pageIdx: Int)

    @Query("DELETE FROM ink_strokes WHERE docHash = :docHash")
    suspend fun deleteForDoc(docHash: String)
}

@Dao
interface ChatMessageDao {
    @Query("SELECT * FROM chat_messages WHERE docHash = :docHash ORDER BY createdAt ASC")
    fun observeMessages(docHash: String): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages WHERE docHash = :docHash ORDER BY createdAt ASC")
    suspend fun getMessages(docHash: String): List<ChatMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(message: ChatMessageEntity)

    @Query("DELETE FROM chat_messages WHERE docHash = :docHash")
    suspend fun clearForDoc(docHash: String)
}

@Dao
interface WhiteboardDao {
    @Query("SELECT * FROM whiteboard_items WHERE docHash = :docHash ORDER BY zIndex ASC, createdAt ASC")
    fun observeItems(docHash: String): Flow<List<WhiteboardItemEntity>>

    @Query("SELECT * FROM whiteboard_strokes WHERE docHash = :docHash ORDER BY createdAt ASC")
    fun observeStrokes(docHash: String): Flow<List<WhiteboardStrokeEntity>>

    @Query("SELECT * FROM whiteboard_strokes WHERE strokeId IN (:strokeIds)")
    suspend fun getStrokesByIds(strokeIds: List<String>): List<WhiteboardStrokeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertItem(item: WhiteboardItemEntity)

    @Query("UPDATE whiteboard_items SET worldX = :worldX, worldY = :worldY, worldWidth = :worldWidth, worldHeight = :worldHeight WHERE itemId = :itemId")
    suspend fun updateItemBounds(itemId: String, worldX: Float, worldY: Float, worldWidth: Float, worldHeight: Float)

    @Query("DELETE FROM whiteboard_items WHERE itemId = :itemId")
    suspend fun deleteItem(itemId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStroke(stroke: WhiteboardStrokeEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStrokes(strokes: List<WhiteboardStrokeEntity>)

    @Query("DELETE FROM whiteboard_strokes WHERE strokeId IN (:strokeIds)")
    suspend fun deleteStrokesByIds(strokeIds: List<String>)

    @Query("DELETE FROM whiteboard_items WHERE docHash = :docHash")
    suspend fun clearItemsForDoc(docHash: String)

    @Query("DELETE FROM whiteboard_strokes WHERE docHash = :docHash")
    suspend fun clearStrokesForDoc(docHash: String)
}
