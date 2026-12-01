package com.paperreader.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        DocumentEntity::class,
        PaperBlockEntity::class,
        InkStrokeEntity::class,
        ChatMessageEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class PaperReaderDatabase : RoomDatabase() {
    abstract fun documentDao(): DocumentDao
    abstract fun paperBlockDao(): PaperBlockDao
    abstract fun inkStrokeDao(): InkStrokeDao
    abstract fun chatMessageDao(): ChatMessageDao

    companion object {
        const val DB_NAME = "paper_reader.db"

        val FTS5_CALLBACK = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                ensureFts5(db)
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                ensureFts5(db)
            }

            private fun ensureFts5(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE VIRTUAL TABLE IF NOT EXISTS paper_blocks_fts USING fts5(
                        blockId UNINDEXED,
                        docHash UNINDEXED,
                        pageIdx UNINDEXED,
                        rawContent,
                        translatedContent,
                        tokenize='unicode61'
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS paper_blocks_ai AFTER INSERT ON paper_blocks BEGIN
                        INSERT INTO paper_blocks_fts(blockId, docHash, pageIdx, rawContent, translatedContent)
                        VALUES (new.blockId, new.docHash, new.pageIdx, new.rawContent, COALESCE(new.translatedContent, ''));
                    END
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS paper_blocks_ad AFTER DELETE ON paper_blocks BEGIN
                        DELETE FROM paper_blocks_fts WHERE blockId = old.blockId;
                    END
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS paper_blocks_au AFTER UPDATE ON paper_blocks BEGIN
                        DELETE FROM paper_blocks_fts WHERE blockId = old.blockId;
                        INSERT INTO paper_blocks_fts(blockId, docHash, pageIdx, rawContent, translatedContent)
                        VALUES (new.blockId, new.docHash, new.pageIdx, new.rawContent, COALESCE(new.translatedContent, ''));
                    END
                    """.trimIndent()
                )
            }
        }
    }
}
