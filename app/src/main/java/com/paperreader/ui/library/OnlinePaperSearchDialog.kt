package com.paperreader.ui.library

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.paperreader.data.remote.OnlineSearchSource
import com.paperreader.domain.model.OnlinePaperItem
import java.net.URLEncoder

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OnlinePaperSearchDialog(
    query: String,
    source: OnlineSearchSource,
    results: List<OnlinePaperItem>,
    isSearching: Boolean,
    downloadingPaperId: String?,
    onQueryChange: (String) -> Unit,
    onSourceChange: (OnlineSearchSource) -> Unit,
    onSearch: () -> Unit,
    onDownloadAndImport: (OnlinePaperItem, openImmediately: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current

    fun openExternalUrl(url: String) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                modifier = Modifier
                    .widthIn(min = 520.dp, max = 820.dp)
                    .heightIn(min = 420.dp, max = 660.dp),
                shape = RoundedCornerShape(20.dp),
                tonalElevation = 8.dp
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Default.TravelExplore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "在线搜索论文并下载 PDF（arXiv / 学术库）",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "关闭")
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    // Search bar
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = onQueryChange,
                            modifier = Modifier.weight(1f),
                            placeholder = { Text("输入论文名、关键词或 arXiv ID（如 Attention Is All You Need / 1706.03762）") },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                            shape = RoundedCornerShape(12.dp)
                        )
                        Button(
                            onClick = onSearch,
                            enabled = query.isNotBlank() && !isSearching
                        ) {
                            if (isSearching) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                            } else {
                                Text("搜索")
                            }
                        }
                    }

                    // Source filter chips + direct Google Scholar search link
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OnlineSearchSource.entries.forEach { src ->
                                FilterChip(
                                    selected = source == src,
                                    onClick = { onSourceChange(src) },
                                    label = { Text(src.label) }
                                )
                            }
                        }
                        if (query.isNotBlank()) {
                            TextButton(
                                onClick = {
                                    val enc = URLEncoder.encode(query.trim(), "UTF-8")
                                    openExternalUrl("https://scholar.google.com/scholar?q=$enc")
                                }
                            ) {
                                Icon(Icons.AutoMirrored.Filled.OpenInNew, null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("在 Google Scholar 打开")
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    ) {
                        when {
                            isSearching -> {
                                Column(
                                    modifier = Modifier.align(Alignment.Center),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    CircularProgressIndicator()
                                    Text("正在检索 arXiv 与开放学术库…", style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                            results.isEmpty() -> {
                                Text(
                                    text = "输入论文标题或 arXiv 编号点击搜索，支持一键下载 PDF 并自动写入元信息到阅读器。",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .padding(24.dp)
                                )
                            }
                            else -> {
                                LazyColumn(
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                    contentPadding = PaddingValues(vertical = 4.dp)
                                ) {
                                    items(results, key = { it.id }) { item ->
                                        val isDownloading = downloadingPaperId == item.id
                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            tonalElevation = 2.dp,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(12.dp),
                                                verticalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Text(
                                                    text = item.title,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                                if (item.authors.isNotBlank()) {
                                                    Text(
                                                        text = item.authors,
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
                                                    OnlineBadge(item.source, MaterialTheme.colorScheme.primary)
                                                    if (item.year.isNotBlank()) OnlineBadge(item.year, MaterialTheme.colorScheme.secondary)
                                                    if (item.venue.isNotBlank()) OnlineBadge(item.venue, MaterialTheme.colorScheme.tertiary)
                                                    if (item.citationCount != null) OnlineBadge("引用 ${item.citationCount}", Color(0xFF0F766E))
                                                    if (item.pdfUrl != null) OnlineBadge("可直链下载 PDF", Color(0xFF15803D))
                                                }
                                                if (item.abstractText.isNotBlank()) {
                                                    Text(
                                                        text = item.abstractText,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.End,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    TextButton(
                                                        onClick = {
                                                            val enc = URLEncoder.encode(item.title, "UTF-8")
                                                            openExternalUrl("https://scholar.google.com/scholar?q=$enc")
                                                        }
                                                    ) {
                                                        Text("Google Scholar")
                                                    }
                                                    if (item.pdfUrl != null) {
                                                        Spacer(Modifier.width(6.dp))
                                                        OutlinedButton(
                                                            onClick = { onDownloadAndImport(item, false) },
                                                            enabled = downloadingPaperId == null
                                                        ) {
                                                            Text("加入文库")
                                                        }
                                                        Spacer(Modifier.width(6.dp))
                                                        Button(
                                                            onClick = { onDownloadAndImport(item, true) },
                                                            enabled = downloadingPaperId == null
                                                        ) {
                                                            if (isDownloading) {
                                                                CircularProgressIndicator(
                                                                    modifier = Modifier.size(16.dp),
                                                                    strokeWidth = 2.dp,
                                                                    color = MaterialTheme.colorScheme.onPrimary
                                                                )
                                                                Spacer(Modifier.width(6.dp))
                                                                Text("下载中…")
                                                            } else {
                                                                Icon(Icons.Default.Download, null, modifier = Modifier.size(16.dp))
                                                                Spacer(Modifier.width(4.dp))
                                                                Text("下载并阅读")
                                                            }
                                                        }
                                                    } else {
                                                        Spacer(Modifier.width(6.dp))
                                                        OutlinedButton(onClick = { openExternalUrl(item.webUrl) }) {
                                                            Icon(Icons.AutoMirrored.Filled.OpenInNew, null, modifier = Modifier.size(15.dp))
                                                            Spacer(Modifier.width(4.dp))
                                                            Text("打开来源页")
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OnlineBadge(text: String, color: Color) {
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
