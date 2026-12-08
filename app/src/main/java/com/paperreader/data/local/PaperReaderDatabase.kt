package com.paperreader.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        CollectionEntity::class,
        DocumentEntity::class,
        PaperBlockEntity::class,
        InkStrokeEntity::class,
        ChatMessageEntity::class,
        WhiteboardItemEntity::class,
        WhiteboardStrokeEntity::class
    ],
    version = 3,
    exportSchema = true
)
abstract class PaperReaderDatabase : RoomDatabase() {
    abstract fun collectionDao(): CollectionDao
    abstract fun documentDao(): DocumentDao
    abstract fun paperBlockDao(): PaperBlockDao
    abstract fun inkStrokeDao(): InkStrokeDao
    abstract fun chatMessageDao(): ChatMessageDao
    abstract fun whiteboardDao(): WhiteboardDao

    companion object {
        const val DB_NAME = "paper_reader.db"

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `whiteboard_items` (
                        `itemId` TEXT NOT NULL,
                        `docHash` TEXT NOT NULL,
                        `pageIdx` INTEGER NOT NULL,
                        `bboxJson` TEXT NOT NULL,
                        `imagePath` TEXT NOT NULL,
                        `caption` TEXT NOT NULL DEFAULT '',
                        `worldX` REAL NOT NULL,
                        `worldY` REAL NOT NULL,
                        `worldWidth` REAL NOT NULL,
                        `worldHeight` REAL NOT NULL,
                        `zIndex` INTEGER NOT NULL DEFAULT 0,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`itemId`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_whiteboard_items_docHash` ON `whiteboard_items` (`docHash`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `whiteboard_strokes` (
                        `strokeId` TEXT NOT NULL,
                        `docHash` TEXT NOT NULL,
                        `toolType` TEXT NOT NULL,
                        `colorArgb` INTEGER NOT NULL,
                        `brushSize` REAL NOT NULL,
                        `strokeDataBlob` BLOB NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`strokeId`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_whiteboard_strokes_docHash` ON `whiteboard_strokes` (`docHash`)")
            }
        }

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `collections` (
                        `collectionId` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`collectionId`)
                    )
                    """.trimIndent()
                )
                db.execSQL("ALTER TABLE `documents` ADD COLUMN `authors` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `documents` ADD COLUMN `venue` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `documents` ADD COLUMN `year` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `documents` ADD COLUMN `doi` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `documents` ADD COLUMN `tagsJson` TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE `documents` ADD COLUMN `collectionId` TEXT")
                db.execSQL("ALTER TABLE `documents` ADD COLUMN `isStarred` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `documents` ADD COLUMN `notes` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `documents` ADD COLUMN `createdAt` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE `documents` SET `createdAt` = `updatedAt` WHERE `createdAt` = 0")
            }
        }

        val FTS_CALLBACK = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                ensureFtsIndex(db)
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                ensureFtsIndex(db)
            }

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
