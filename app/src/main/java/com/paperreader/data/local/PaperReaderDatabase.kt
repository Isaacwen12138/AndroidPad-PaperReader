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

        val FTS_CALLBACK = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                ensureFtsIndex(db)
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                ensureFtsIndex(db)
            }

            /**
             * 优先使用 FTS5；若设备系统 SQLite 未编译 FTS5 模块（大多数 Android/OriginOS 系统），
             * 自动无缝降级至 FTS4 (unicode61)，彻底避免启动时 SQLiteException: no such module: fts5 闪退。
             */
            private fun ensureFtsIndex(db: SupportSQLiteDatabase) {
                val createdFts5 = runCatching {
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
                }.isSuccess

                val ftsAvailable = if (createdFts5) {
                    true
                } else {
                    runCatching {
                        db.execSQL(
                            """
                            CREATE VIRTUAL TABLE IF NOT EXISTS paper_blocks_fts USING fts4(
                                blockId,
                                docHash,
                                pageIdx,
                                rawContent,
                                translatedContent,
                                tokenize=unicode61
                            )
                            """.trimIndent()
                        )
                    }.isSuccess
                }

                if (!ftsAvailable) return

                runCatching {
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
}
