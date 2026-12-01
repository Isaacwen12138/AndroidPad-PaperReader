package com.paperreader.data.repository

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.paperreader.data.local.ChatMessageDao
import com.paperreader.data.local.CollectionDao
import com.paperreader.data.local.CollectionEntity
import com.paperreader.data.local.DocumentDao
import com.paperreader.data.local.DocumentEntity
import com.paperreader.data.local.InkStrokeDao
import com.paperreader.data.local.PaperBlockDao
import com.paperreader.data.local.PaperBlockEntity
import com.paperreader.data.local.ParseStatus
import com.paperreader.data.local.SettingsDataStore
import com.paperreader.data.remote.MinerUClient
import com.paperreader.ui.pdf.PdfPageRenderer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DocumentRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val collectionDao: CollectionDao,
    private val documentDao: DocumentDao,
    private val paperBlockDao: PaperBlockDao,
    private val inkStrokeDao: InkStrokeDao,
    private val chatMessageDao: ChatMessageDao,
    private val minerUClient: MinerUClient,
    private val pdfPageRenderer: PdfPageRenderer,
    private val settingsDataStore: SettingsDataStore,
    private val json: Json
) {
    fun observeAllCollections(): Flow<List<CollectionEntity>> = collectionDao.observeAll()

    fun observeAllDocuments(): Flow<List<DocumentEntity>> = documentDao.observeAll()

    fun observeDocument(docHash: String): Flow<DocumentEntity?> = documentDao.observeByHash(docHash)

    fun observePageBlocks(docHash: String, pageIdx: Int): Flow<List<PaperBlockEntity>> =
        paperBlockDao.observePageBlocks(docHash, pageIdx)

    suspend fun getDocument(docHash: String): DocumentEntity? = documentDao.getByHash(docHash)

    suspend fun getPageBlocks(docHash: String, pageIdx: Int): List<PaperBlockEntity> =
        paperBlockDao.getPageBlocks(docHash, pageIdx)

    suspend fun getBlockById(blockId: String): PaperBlockEntity? = paperBlockDao.getById(blockId)

    suspend fun updateLastReadPage(docHash: String, pageIdx: Int) {
        documentDao.updateLastReadPage(docHash, pageIdx, System.currentTimeMillis())
    }

    // --- Zotero-style Collections & Metadata ---

    suspend fun createCollection(name: String): CollectionEntity {
        val entity = CollectionEntity(
            collectionId = UUID.randomUUID().toString(),
            name = name.trim(),
            createdAt = System.currentTimeMillis()
        )
        collectionDao.upsert(entity)
        return entity
    }

    suspend fun renameCollection(collectionId: String, newName: String) {
        if (newName.isNotBlank()) {
            collectionDao.rename(collectionId, newName.trim())
        }
    }

    suspend fun deleteCollection(collectionId: String) {
        documentDao.clearCollectionReference(collectionId)
        collectionDao.deleteById(collectionId)
    }

    suspend fun toggleStarred(docHash: String, isStarred: Boolean) {
        documentDao.updateStarred(docHash, isStarred)
    }

    suspend fun assignToCollection(docHash: String, collectionId: String?) {
        documentDao.updateCollection(docHash, collectionId)
    }

    suspend fun updateDocumentMetadata(
        docHash: String,
        title: String,
        authors: String,
        venue: String,
        year: String,
        doi: String,
        tags: List<String>,
        collectionId: String?,
        notes: String
    ) {
        val cleanTags = tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        documentDao.updateMetadata(
            docHash = docHash,
            title = title.trim().ifBlank { "Untitled" },
            authors = authors.trim(),
            venue = venue.trim(),
            year = year.trim(),
            doi = doi.trim(),
            tagsJson = json.encodeToString(cleanTags),
            collectionId = collectionId,
            notes = notes
        )
    }

    suspend fun deleteDocument(docHash: String) = withContext(Dispatchers.IO) {
        chatMessageDao.clearForDoc(docHash)
        inkStrokeDao.deleteForDoc(docHash)
        paperBlockDao.deleteForDoc(docHash)
        documentDao.deleteByHash(docHash)
        runCatching {
            File(context.filesDir, "papers/$docHash").deleteRecursively()
        }
    }

    /**
     * 导入本地 PDF：
     * 1. 复制到应用私有存储并流式计算 SHA-256 哈希
     * 2. 若数据库已有缓存，直接复用（零重复解析）
     * 3. 读取真实页数并立即返回供阅读和批注
     */
    suspend fun importPdf(uri: Uri, targetCollectionId: String? = null): DocumentEntity =
        withContext(Dispatchers.IO) {
            val displayName = resolveDisplayName(uri) ?: "Untitled_Paper.pdf"
            val tempFile = File(context.cacheDir, "import_${System.currentTimeMillis()}.pdf")

            val sha256 = MessageDigest.getInstance("SHA-256")
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        sha256.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                }
            } ?: throw IllegalStateException("无法读取所选 PDF 文件")

            val docHash = sha256.digest().joinToString("") { "%02x".format(it) }
            val paperDir = File(context.filesDir, "papers/$docHash").apply { mkdirs() }
            val destFile = File(paperDir, "source.pdf")
            if (!destFile.exists() || destFile.length() == 0L) {
                tempFile.copyTo(destFile, overwrite = true)
            }
            tempFile.delete()

            val existing = documentDao.getByHash(docHash)
            if (existing != null) {
                val updated = existing.copy(
                    fileUri = destFile.absolutePath,
                    collectionId = existing.collectionId ?: targetCollectionId,
                    updatedAt = System.currentTimeMillis()
                )
                documentDao.upsert(updated)
                return@withContext updated
            }

            val pageCount = pdfPageRenderer.openDocument(destFile).coerceAtLeast(1)
            val cleanTitle = displayName.removeSuffix(".pdf").removeSuffix(".PDF")
            val now = System.currentTimeMillis()
            val entity = DocumentEntity(
                docHash = docHash,
                title = cleanTitle,
                fileUri = destFile.absolutePath,
                pageCount = pageCount,
                parseStatus = ParseStatus.PENDING,
                mineruTaskId = null,
                glossaryJson = null,
                lastReadPage = 0,
                updatedAt = now,
                collectionId = targetCollectionId,
                createdAt = now
            )
            documentDao.upsert(entity)
            entity
        }

    suspend fun parseDocumentWithMinerU(docHash: String, force: Boolean = false): Result<Int> {
        val doc = documentDao.getByHash(docHash) ?: return Result.failure(IllegalStateException("文档不存在"))
        if (!force && doc.parseStatus == ParseStatus.DONE && paperBlockDao.countForDoc(docHash) > 0) {
            return Result.success(paperBlockDao.countForDoc(docHash))
        }

        val settings = settingsDataStore.getSettings()
        if (!settings.isMinerUConfigured) {
            return Result.failure(IllegalStateException("未配置 MinerU Token，请在设置页填写后点击重新解析"))
        }

        val pdfFile = File(doc.fileUri)
        if (!pdfFile.exists()) {
            return Result.failure(IllegalStateException("本地 PDF 源文件缺失"))
        }

        documentDao.updateParseStatus(docHash, ParseStatus.PARSING, doc.mineruTaskId, System.currentTimeMillis())

        return runCatching {
            val parseResult = minerUClient.parsePdf(
                docHash = docHash,
                pdfFile = pdfFile,
                settings = settings,
                onTaskCreated = { batchId ->
                    documentDao.updateParseStatus(docHash, ParseStatus.PARSING, batchId, System.currentTimeMillis())
                }
            )
            paperBlockDao.deleteForDoc(docHash)
            paperBlockDao.insertAll(parseResult.blocks)
            documentDao.updateParseStatus(docHash, ParseStatus.DONE, parseResult.batchId, System.currentTimeMillis())
            parseResult.blocks.size
        }.onFailure {
            documentDao.updateParseStatus(docHash, ParseStatus.FAILED, doc.mineruTaskId, System.currentTimeMillis())
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        if (uri.scheme == "content") {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return c.getString(idx)
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }
}
