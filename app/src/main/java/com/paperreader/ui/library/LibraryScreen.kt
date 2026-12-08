package com.paperreader.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.LibraryBooks
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.paperreader.data.local.CollectionEntity
import com.paperreader.data.local.DocumentEntity
import com.paperreader.data.local.ParseStatus
import com.paperreader.ui.workspace.LibraryFilter
import com.paperreader.ui.workspace.LibrarySortOrder
import com.paperreader.ui.workspace.WorkspaceUiState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LibraryScreen(
    state: WorkspaceUiState,
    onImportPdf: () -> Unit,
    onOpenOnlineSearch: () -> Unit,
    onOpenDocument: (DocumentEntity) -> Unit,
    onSelectInspected: (String?) -> Unit,
    onFilterChange: (LibraryFilter) -> Unit,
    onTagFilterClick: (String?) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSortOrderChange: (LibrarySortOrder) -> Unit,
    onCreateCollection: (String) -> Unit,
    onRenameCollection: (String, String) -> Unit,
    onDeleteCollection: (String) -> Unit,
    onToggleStarred: (DocumentEntity) -> Unit,
    onSaveMetadata: (
        docHash: String,
        title: String,
        authors: String,
        venue: String,
        year: String,
        doi: String,
        tags: List<String>,
        collectionId: String?,
        notes: String
    ) -> Unit,
    onAutoEnrichMetadata: (String) -> Unit,
    onDeleteDocument: (String) -> Unit,
    onSwitchEndpointProfile: (String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var renamingCollection by remember { mutableStateOf<CollectionEntity?>(null) }
    var deletingDocument by remember { mutableStateOf<DocumentEntity?>(null) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showEndpointMenu by remember { mutableStateOf(false) }

    val allTags = remember(state.documents) {
        state.documents
            .flatMap { parseTags(it.tagsJson) }
            .distinct()
            .sorted()
    }

    val collectionNameMap = remember(state.collections) {
        state.collections.associate { it.collectionId to it.name }
    }

    val filteredDocs = remember(
        state.documents,
        state.libraryFilter,
        state.selectedTagFilter,
        state.librarySearchQuery,
        state.librarySortOrder
    ) {
        val q = state.librarySearchQuery.trim().lowercase()
        state.documents
            .filter { doc ->
                val matchesFolder = when (val f = state.libraryFilter) {
                    LibraryFilter.All -> true
                    LibraryFilter.Starred -> doc.isStarred
                    LibraryFilter.Uncategorized -> doc.collectionId.isNullOrBlank()
                    is LibraryFilter.ByCollection -> doc.collectionId == f.collectionId
                }
                if (!matchesFolder) return@filter false

                val tags = parseTags(doc.tagsJson)
                if (!state.selectedTagFilter.isNullOrBlank() && state.selectedTagFilter !in tags) {
                    return@filter false
                }

                if (q.isEmpty()) true
                else {
                    doc.title.lowercase().contains(q) ||
                        doc.authors.lowercase().contains(q) ||
                        doc.venue.lowercase().contains(q) ||
                        doc.year.lowercase().contains(q) ||
                        doc.notes.lowercase().contains(q) ||
                        tags.any { it.lowercase().contains(q) }
                }
            }
            .let { list ->
                when (state.librarySortOrder) {
                    LibrarySortOrder.RECENT_READ -> list.sortedByDescending { it.updatedAt }
                    LibrarySortOrder.DATE_ADDED -> list.sortedByDescending { it.createdAt }
                    LibrarySortOrder.TITLE -> list.sortedBy { it.title.lowercase() }
                    LibrarySortOrder.YEAR -> list.sortedByDescending { it.year }
                }
            }
    }

    val inspectedDoc = remember(state.documents, state.inspectedDocHash) {
        state.documents.firstOrNull { it.docHash == state.inspectedDocHash }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Top Zotero-style Library Toolbar (background extends seamlessly behind status bar)
        Surface(
            tonalElevation = 3.dp,
            shadowElevation = 2.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    Icons.Default.LibraryBooks,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(26.dp)
                )
                Column {
                    Text(
                        text = "PaperReader 论文库",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "共 ${state.documents.size} 篇文献 · ${state.collections.size} 个文件夹",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(Modifier.width(8.dp))

                // Search Bar
                OutlinedTextField(
                    value = state.librarySearchQuery,
                    onValueChange = onSearchQueryChange,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("搜索标题、作者、期刊、标签或笔记…") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (state.librarySearchQuery.isNotEmpty()) {
                            IconButton(onClick = { onSearchQueryChange("") }) {
                                Icon(Icons.Default.Close, contentDescription = "清除搜索")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp)
                )

                // Sort Dropdown
                Box {
                    OutlinedButton(onClick = { showSortMenu = true }) {
                        Icon(Icons.Default.Sort, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(state.librarySortOrder.label)
                    }
                    DropdownMenu(
                        expanded = showSortMenu,
                        onDismissRequest = { showSortMenu = false }
                    ) {
                        LibrarySortOrder.entries.forEach { order ->
                            DropdownMenuItem(
                                text = { Text(order.label) },
                                onClick = {
                                    onSortOrderChange(order)
                                    showSortMenu = false
                                }
                            )
                        }
                    }
                }

                OutlinedButton(onClick = onOpenOnlineSearch) {
                    Icon(Icons.Default.TravelExplore, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("在线搜论文")
                }

                Button(onClick = onImportPdf) {
                    Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("导入 PDF")
                }

                if (state.settings.profiles.size > 1) {
                    Box {
                        OutlinedButton(onClick = { showEndpointMenu = true }) {
                            Icon(Icons.Default.Hub, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = state.settings.activeProfile?.name ?: "Endpoint",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                        DropdownMenu(
                            expanded = showEndpointMenu,
                            onDismissRequest = { showEndpointMenu = false }
                        ) {
                            state.settings.profiles.forEach { profile ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = if (profile.id == state.settings.activeProfileId) "✓ ${profile.name}" else profile.name,
                                            fontWeight = if (profile.id == state.settings.activeProfileId) FontWeight.Bold else FontWeight.Normal
                                        )
                                    },
                                    onClick = {
                                        onSwitchEndpointProfile(profile.id)
                                        showEndpointMenu = false
                                    }
                                )
                            }
                        }
                    }
                }

                IconButton(onClick = onOpenSettings) {
                    Icon(Icons.Default.Settings, contentDescription = "API 设置")
                }
            }
        }

        HorizontalDivider()

        // Main 3-Pane Responsive Zotero Layout: [Left Collections] | [Center Papers] | [Right Metadata Inspector]
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val leftWidth = (maxWidth * 0.19f).coerceIn(176.dp, 224.dp)
            val rightWidth = (maxWidth * 0.27f).coerceIn(260.dp, 316.dp)
            val showRightInspector = inspectedDoc != null && maxWidth >= 700.dp

            Row(modifier = Modifier.fillMaxSize()) {
                // 1. Left Collections & Tags Sidebar
                Column(
                    modifier = Modifier
                        .width(leftWidth)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.surface)
                        .navigationBarsPadding()
                        .verticalScroll(rememberScrollState())
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                Text(
                    text = "我的文库",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )

                SidebarNavItem(
                    icon = Icons.Default.LibraryBooks,
                    label = "全部文献",
                    count = state.documents.size,
                    selected = state.libraryFilter == LibraryFilter.All,
                    onClick = { onFilterChange(LibraryFilter.All) }
                )
                SidebarNavItem(
                    icon = Icons.Default.Star,
                    label = "星标收藏",
                    count = state.documents.count { it.isStarred },
                    selected = state.libraryFilter == LibraryFilter.Starred,
                    onClick = { onFilterChange(LibraryFilter.Starred) }
                )
                SidebarNavItem(
                    icon = Icons.Default.FolderOff,
                    label = "未分类",
                    count = state.documents.count { it.collectionId.isNullOrBlank() },
                    selected = state.libraryFilter == LibraryFilter.Uncategorized,
                    onClick = { onFilterChange(LibraryFilter.Uncategorized) }
                )

                Spacer(Modifier.height(8.dp))
                HorizontalDivider()
                Spacer(Modifier.height(4.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "文件夹 (Collections)",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    IconButton(
                        onClick = { showCreateFolderDialog = true },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            Icons.Default.CreateNewFolder,
                            contentDescription = "新建文件夹",
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                if (state.collections.isEmpty()) {
                    Text(
                        text = "点击右上角 + 创建分类文件夹",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                    )
                } else {
                    state.collections.forEach { col ->
                        val isSelected = (state.libraryFilter as? LibraryFilter.ByCollection)?.collectionId == col.collectionId
                        val count = state.documents.count { it.collectionId == col.collectionId }
                        CollectionSidebarRow(
                            name = col.name,
                            count = count,
                            selected = isSelected,
                            onClick = { onFilterChange(LibraryFilter.ByCollection(col.collectionId)) },
                            onRename = { renamingCollection = col },
                            onDelete = { onDeleteCollection(col.collectionId) }
                        )
                    }
                }

                if (allTags.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "标签筛选 (Tags)",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                    FlowRow(
                        modifier = Modifier.padding(horizontal = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        allTags.forEach { tag ->
                            FilterChip(
                                selected = state.selectedTagFilter == tag,
                                onClick = { onTagFilterClick(tag) },
                                label = { Text("#$tag", style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }
            }

            VerticalDivider()

            // 2. Center Papers List
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            ) {
                if (filteredDocs.isEmpty()) {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            Icons.Default.Description,
                            contentDescription = null,
                            modifier = Modifier.size(56.dp),
                            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                        )
                        Text(
                            text = if (state.documents.isEmpty()) "论文库为空，导入第一篇 PDF 开始研究" else "当前筛选条件下没有匹配的论文",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (state.documents.isEmpty()) {
                            Button(onClick = onImportPdf) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("导入本地 PDF")
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(filteredDocs, key = { it.docHash }) { doc ->
                            val isInspected = doc.docHash == state.inspectedDocHash
                            PaperLibraryCard(
                                doc = doc,
                                folderName = doc.collectionId?.let { collectionNameMap[it] },
                                selected = isInspected,
                                onSelect = { onSelectInspected(doc.docHash) },
                                onOpen = { onOpenDocument(doc) },
                                onToggleStar = { onToggleStarred(doc) }
                            )
                        }
                    }
                }
            }

            // 3. Right Zotero Metadata & Notes Inspector
            if (showRightInspector && inspectedDoc != null) {
                VerticalDivider()
                PaperInspectorPane(
                    doc = inspectedDoc,
                    collections = state.collections,
                    isEnrichingMetadata = state.enrichingMetadataDocHash == inspectedDoc.docHash,
                    onOpenDocument = { onOpenDocument(inspectedDoc) },
                    onAutoEnrichMetadata = { onAutoEnrichMetadata(inspectedDoc.docHash) },
                    onSaveMetadata = { title, authors, venue, year, doi, tags, colId, notes ->
                        onSaveMetadata(inspectedDoc.docHash, title, authors, venue, year, doi, tags, colId, notes)
                    },
                    onDeleteRequest = { deletingDocument = inspectedDoc },
                    modifier = Modifier
                        .width(rightWidth)
                        .fillMaxHeight()
                )
            }
            }
        }
    }

    if (showCreateFolderDialog) {
        FolderNameDialog(
            title = "新建分类文件夹",
            initialName = "",
            onConfirm = { name ->
                onCreateCollection(name)
                showCreateFolderDialog = false
            },
            onDismiss = { showCreateFolderDialog = false }
        )
    }

    renamingCollection?.let { target ->
        FolderNameDialog(
            title = "重命名文件夹",
            initialName = target.name,
            onConfirm = { newName ->
                onRenameCollection(target.collectionId, newName)
                renamingCollection = null
            },
            onDismiss = { renamingCollection = null }
        )
    }

    deletingDocument?.let { doc ->
        AlertDialog(
            onDismissRequest = { deletingDocument = null },
            title = { Text("确认删除论文？") },
            text = { Text("将从本地文库永久删除《${doc.title}》及其所有手写批注、译文缓存和问答记录。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteDocument(doc.docHash)
                        deletingDocument = null
                    }
                ) {
                    Text("确认删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingDocument = null }) {
                    Text("取消")
                }
            }
        )
    }
}

@Composable
private fun SidebarNavItem(
    icon: ImageVector,
    label: String,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun CollectionSidebarRow(
    name: String,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.Folder,
                contentDescription = null,
                modifier = Modifier.size(17.dp),
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            IconButton(onClick = onRename, modifier = Modifier.size(26.dp)) {
                Icon(Icons.Default.Edit, contentDescription = "重命名", modifier = Modifier.size(14.dp))
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(26.dp)) {
                Icon(Icons.Default.Delete, contentDescription = "删除文件夹", modifier = Modifier.size(14.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PaperLibraryCard(
    doc: DocumentEntity,
    folderName: String?,
    selected: Boolean,
    onSelect: () -> Unit,
    onOpen: () -> Unit,
    onToggleStar: () -> Unit
) {
    val tags = remember(doc.tagsJson) { parseTags(doc.tagsJson) }
    val statusBadge = when (doc.parseStatus) {
        ParseStatus.DONE -> "已解析" to Color(0xFF166534)
        ParseStatus.PARSING -> "解析中" to Color(0xFF1E40AF)
        ParseStatus.FAILED -> "解析失败" to Color(0xFF991B1B)
        else -> "未解析" to Color(0xFF64748B)
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        tonalElevation = if (selected) 4.dp else 1.dp,
        shadowElevation = if (selected) 2.dp else 0.dp,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f) else MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onSelect)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            IconButton(onClick = onToggleStar, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = if (doc.isStarred) Icons.Default.Star else Icons.Default.StarBorder,
                    contentDescription = "星标",
                    tint = if (doc.isStarred) Color(0xFFF59E0B) else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = doc.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                val subtitleParts = listOfNotNull(
                    doc.authors.takeIf { it.isNotBlank() },
                    doc.venue.takeIf { it.isNotBlank() },
                    doc.year.takeIf { it.isNotBlank() }
                )
                if (subtitleParts.isNotEmpty()) {
                    Text(
                        text = subtitleParts.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    SmallBadge("P.${doc.lastReadPage + 1}/${doc.pageCount}", MaterialTheme.colorScheme.primary)
                    SmallBadge(statusBadge.first, statusBadge.second)
                    if (!folderName.isNullOrBlank()) {
                        SmallBadge(folderName, MaterialTheme.colorScheme.tertiary)
                    }
                    tags.take(4).forEach { tag ->
                        SmallBadge("#$tag", MaterialTheme.colorScheme.secondary)
                    }
                }
            }

            Button(
                onClick = onOpen,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("阅读")
            }
        }
    }
}

@Composable
private fun SmallBadge(text: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = color.copy(alpha = 0.12f)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun PaperInspectorPane(
    doc: DocumentEntity,
    collections: List<CollectionEntity>,
    isEnrichingMetadata: Boolean,
    onOpenDocument: () -> Unit,
    onAutoEnrichMetadata: () -> Unit,
    onSaveMetadata: (
        title: String,
        authors: String,
        venue: String,
        year: String,
        doi: String,
        tags: List<String>,
        collectionId: String?,
        notes: String
    ) -> Unit,
    onDeleteRequest: () -> Unit,
    modifier: Modifier = Modifier
) {
    var title by remember(doc.docHash, doc.title) { mutableStateOf(doc.title) }
    var authors by remember(doc.docHash, doc.authors) { mutableStateOf(doc.authors) }
    var venue by remember(doc.docHash, doc.venue) { mutableStateOf(doc.venue) }
    var year by remember(doc.docHash, doc.year) { mutableStateOf(doc.year) }
    var doi by remember(doc.docHash, doc.doi) { mutableStateOf(doc.doi) }
    var tagsText by remember(doc.docHash, doc.tagsJson) { mutableStateOf(parseTags(doc.tagsJson).joinToString(", ")) }
    var selectedCollectionId by remember(doc.docHash, doc.collectionId) { mutableStateOf(doc.collectionId) }
    var notes by remember(doc.docHash, doc.notes) { mutableStateOf(doc.notes) }
    var showFolderDropdown by remember { mutableStateOf(false) }

    val selectedFolderLabel = collections.firstOrNull { it.collectionId == selectedCollectionId }?.name ?: "未分类"

    Column(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surface)
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "文献详情 (Info)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            IconButton(onClick = onDeleteRequest, modifier = Modifier.size(30.dp)) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = "删除文献",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        Button(
            onClick = onOpenDocument,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("打开双栏阅读与批注")
        }

        OutlinedButton(
            onClick = onAutoEnrichMetadata,
            enabled = !isEnrichingMetadata,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (isEnrichingMetadata) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text("正在联网获取元信息…")
            } else {
                Icon(Icons.Default.CloudSync, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("联网自动补全元信息")
            }
        }

        HorizontalDivider()

        OutlinedTextField(
            value = title,
            onValueChange = { title = it },
            label = { Text("论文标题") },
            modifier = Modifier.fillMaxWidth(),
            maxLines = 3
        )
        OutlinedTextField(
            value = authors,
            onValueChange = { authors = it },
            label = { Text("作者 (Authors)") },
            placeholder = { Text("如 Vaswani et al.") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = year,
                onValueChange = { year = it },
                label = { Text("年份") },
                placeholder = { Text("2025") },
                singleLine = true,
                modifier = Modifier.weight(0.42f)
            )
            OutlinedTextField(
                value = venue,
                onValueChange = { venue = it },
                label = { Text("期刊 / 会议") },
                placeholder = { Text("NeurIPS / CVPR") },
                singleLine = true,
                modifier = Modifier.weight(0.58f)
            )
        }
        OutlinedTextField(
            value = doi,
            onValueChange = { doi = it },
            label = { Text("DOI / arXiv ID") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        // Collection assignment dropdown
        Box(modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { showFolderDropdown = true },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text("所属文件夹：$selectedFolderLabel", modifier = Modifier.weight(1f))
            }
            DropdownMenu(
                expanded = showFolderDropdown,
                onDismissRequest = { showFolderDropdown = false }
            ) {
                DropdownMenuItem(
                    text = { Text("未分类") },
                    onClick = {
                        selectedCollectionId = null
                        showFolderDropdown = false
                    }
                )
                collections.forEach { col ->
                    DropdownMenuItem(
                        text = { Text(col.name) },
                        onClick = {
                            selectedCollectionId = col.collectionId
                            showFolderDropdown = false
                        }
                    )
                }
            }
        }

        OutlinedTextField(
            value = tagsText,
            onValueChange = { tagsText = it },
            label = { Text("标签（逗号分隔）") },
            placeholder = { Text("LLM, Multimodal, Survey") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = notes,
            onValueChange = { notes = it },
            label = { Text("阅读笔记 (Notes)") },
            minLines = 3,
            maxLines = 6,
            modifier = Modifier.fillMaxWidth()
        )

        Button(
            onClick = {
                val parsedTags = tagsText.split(",", "，").map { it.trim() }.filter { it.isNotEmpty() }
                onSaveMetadata(title, authors, venue, year, doi, parsedTags, selectedCollectionId, notes)
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("保存文献信息")
        }
    }
}

@Composable
private fun FolderNameDialog(
    title: String,
    initialName: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("文件夹名称") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { if (name.isNotBlank()) onConfirm(name) },
                enabled = name.isNotBlank()
            ) {
                Text("确定")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}

private fun parseTags(tagsJson: String): List<String> {
    if (tagsJson.isBlank()) return emptyList()
    return runCatching {
        Json.parseToJsonElement(tagsJson).jsonArray
            .map { it.jsonPrimitive.content.trim() }
            .filter { it.isNotEmpty() }
    }.getOrDefault(emptyList())
}
