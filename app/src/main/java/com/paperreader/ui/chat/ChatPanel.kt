package com.paperreader.ui.chat

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.paperreader.data.local.ChatMessageEntity
import com.paperreader.domain.model.LassoAttachment
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatPanel(
    messages: List<ChatMessageEntity>,
    toolCallStatus: String?,
    isSending: Boolean,
    lassoAttachment: LassoAttachment?,
    onSendQuestion: (String) -> Unit,
    onClearLassoAttachment: () -> Unit,
    onClearChat: () -> Unit,
    onCitationPageClick: (pageIdx0Based: Int, blockId: String?) -> Unit,
    modifier: Modifier = Modifier
) {
    var inputText by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "论文深度问答（支持本地工具检索 + 溯源跳转）",
                    style = MaterialTheme.typography.labelLarge
                )
            }
            IconButton(onClick = onClearChat, enabled = messages.isNotEmpty() && !isSending) {
                Icon(Icons.Default.DeleteSweep, contentDescription = "清空对话", modifier = Modifier.size(20.dp))
            }
        }
        HorizontalDivider()

        // Messages list
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            state = listState,
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (messages.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "直接提问论文细节，或使用顶部「AI 套索」圈选公式/图表提问",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                "总结这篇论文的核心创新与贡献",
                                "论文的方法架构和关键公式是什么？",
                                "主要实验结论与消融实验结果如何？"
                            ).forEach { prompt ->
                                AssistChip(
                                    onClick = { onSendQuestion(prompt) },
                                    label = { Text(prompt) }
                                )
                            }
                        }
                    }
                }
            }

            items(messages, key = { it.messageId }) { msg ->
                ChatMessageBubble(
                    message = msg,
                    onCitationPageClick = onCitationPageClick
                )
            }
        }

        // Live Tool Calling status indicator bar
        if (!toolCallStatus.isNullOrBlank()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.secondaryContainer
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                    Text(
                        text = toolCallStatus,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
        }

        // AI Lasso Attachment Preview
        if (lassoAttachment != null) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                shape = RoundedCornerShape(10.dp),
                tonalElevation = 2.dp,
                color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f)
            ) {
                Column(modifier = Modifier.padding(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val previewBmp = remember(lassoAttachment.imagePath) {
                                runCatching { BitmapFactory.decodeFile(lassoAttachment.imagePath) }.getOrNull()
                            }
                            if (previewBmp != null) {
                                Image(
                                    bitmap = previewBmp.asImageBitmap(),
                                    contentDescription = "圈选截图",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(56.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                )
                                Spacer(Modifier.width(8.dp))
                            }
                            Column {
                                Text(
                                    text = "已附加第 ${lassoAttachment.pageIdx + 1} 页 AI 套索区域",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = lassoAttachment.matchedText.take(60).ifBlank { "包含高清区域截图" },
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        IconButton(onClick = onClearLassoAttachment) {
                            Icon(Icons.Default.Close, contentDescription = "移除选区", modifier = Modifier.size(18.dp))
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf("解释我圈选的公式/推导", "分析这个图表的结论", "翻译并拆解这段内容").forEach { quick ->
                            AssistChip(
                                onClick = { onSendQuestion(quick) },
                                label = { Text(quick, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider()

        // Input area
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("输入问题，例如：引用的 [12] 是什么？") },
                maxLines = 3,
                shape = RoundedCornerShape(14.dp)
            )
            IconButton(
                onClick = {
                    val q = inputText.trim()
                    if (q.isNotEmpty() && !isSending) {
                        inputText = ""
                        onSendQuestion(q)
                    }
                },
                enabled = inputText.isNotBlank() && !isSending
            ) {
                if (isSending) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(
                        Icons.AutoMirrored.Filled.Send,
                        contentDescription = "发送",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatMessageBubble(
    message: ChatMessageEntity,
    onCitationPageClick: (Int, String?) -> Unit
) {
    val isUser = message.role == "user"
    val containerColor = if (isUser) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
    }

    val pageRefs = remember(message.content, message.citedBlockIdsJson) {
        extractPageCitations(message.content, message.citedBlockIdsJson)
    }

    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = if (isUser) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(if (isUser) 0.86f else 0.96f),
            shape = RoundedCornerShape(14.dp),
            color = containerColor
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    text = if (isUser) "你" else "AI 学术助手",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(4.dp))

                if (!message.imageAttachmentPath.isNullOrBlank()) {
                    val bmp = remember(message.imageAttachmentPath) {
                        val f = File(message.imageAttachmentPath)
                        if (f.exists()) runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull() else null
                    }
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "提问选区",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(120.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surface)
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                }

                Text(
                    text = message.content,
                    style = MaterialTheme.typography.bodyMedium
                )

                if (!isUser && pageRefs.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        pageRefs.forEach { (page1Based, blockId) ->
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                                modifier = Modifier.clickable {
                                    onCitationPageClick((page1Based - 1).coerceAtLeast(0), blockId)
                                }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        Icons.Default.FindInPage,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = "Page $page1Based",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun extractPageCitations(content: String, citedBlockIdsJson: String?): List<Pair<Int, String?>> {
    val citedBlockIds = runCatching {
        if (citedBlockIdsJson.isNullOrBlank()) emptyList()
        else Json.parseToJsonElement(citedBlockIdsJson).jsonArray.map { it.jsonPrimitive.content }
    }.getOrDefault(emptyList())

    val explicitPages = Regex("""\[Page\s+(\d+)]""", RegexOption.IGNORE_CASE)
        .findAll(content)
        .mapNotNull { it.groupValues[1].toIntOrNull() }
        .distinct()
        .toList()

    if (explicitPages.isNotEmpty()) {
        return explicitPages.map { p1 ->
            val matchedBlock = citedBlockIds.firstOrNull { it.contains("_${p1 - 1}_") }
            p1 to matchedBlock
        }
    }

    // Fallback to pages from citedBlockIds
    val seen = linkedSetOf<Int>()
    val result = mutableListOf<Pair<Int, String?>>()
    for (bid in citedBlockIds) {
        val parts = bid.split("_")
        if (parts.size >= 3) {
            val pageIdx = parts[parts.size - 2].toIntOrNull() ?: continue
            val p1 = pageIdx + 1
            if (seen.add(p1)) {
                result.add(p1 to bid)
            }
        }
    }
    return result.take(6)
}
