package com.paperreader.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.paperreader.domain.model.SettingsConfig

@Composable
fun SettingsDialog(
    initialConfig: SettingsConfig,
    onDismiss: () -> Unit,
    onSave: (SettingsConfig) -> Unit
) {
    var mineruBaseUrl by remember(initialConfig) { mutableStateOf(initialConfig.mineruBaseUrl) }
    var mineruToken by remember(initialConfig) { mutableStateOf(initialConfig.mineruToken) }
    var mineruModelVersion by remember(initialConfig) { mutableStateOf(initialConfig.mineruModelVersion) }

    var translateBaseUrl by remember(initialConfig) { mutableStateOf(initialConfig.translateBaseUrl) }
    var translateApiKey by remember(initialConfig) { mutableStateOf(initialConfig.translateApiKey) }
    var translateModel by remember(initialConfig) { mutableStateOf(initialConfig.translateModel) }

    var chatBaseUrl by remember(initialConfig) { mutableStateOf(initialConfig.chatBaseUrl) }
    var chatApiKey by remember(initialConfig) { mutableStateOf(initialConfig.chatApiKey) }
    var chatModel by remember(initialConfig) { mutableStateOf(initialConfig.chatModel) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .widthIn(min = 480.dp, max = 680.dp)
                .padding(24.dp),
            shape = RoundedCornerShape(20.dp),
            tonalElevation = 8.dp
        ) {
            Column(
                modifier = Modifier
                    .padding(24.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "API 与模型配置 (BYOK)",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "所有密钥仅加密/本地存储于设备 DataStore 中，直接请求您指定的服务端点。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                HorizontalDivider()
                Text(
                    text = "1. MinerU 版面解析 API (v4)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                OutlinedTextField(
                    value = mineruBaseUrl,
                    onValueChange = { mineruBaseUrl = it },
                    label = { Text("MinerU Base URL") },
                    placeholder = { Text("https://mineru.net") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = mineruToken,
                    onValueChange = { mineruToken = it },
                    label = { Text("MinerU API Token") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = mineruModelVersion == "vlm",
                        onClick = { mineruModelVersion = "vlm" },
                        label = { Text("VLM 高精度模型") }
                    )
                    FilterChip(
                        selected = mineruModelVersion == "pipeline",
                        onClick = { mineruModelVersion = "pipeline" },
                        label = { Text("Pipeline 经典管线") }
                    )
                }

                HorizontalDivider()
                Text(
                    text = "2. 学术翻译模型（OpenAI 兼容 SSE 流式）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                OutlinedTextField(
                    value = translateBaseUrl,
                    onValueChange = { translateBaseUrl = it },
                    label = { Text("Translate Base URL") },
                    placeholder = { Text("https://api.openai.com/v1") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = translateApiKey,
                    onValueChange = { translateApiKey = it },
                    label = { Text("Translate API Key") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = translateModel,
                    onValueChange = { translateModel = it },
                    label = { Text("Translate Model Name") },
                    placeholder = { Text("gpt-4o-mini / deepseek-chat / qwen-plus") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "3. 论文问答 Agent 模型（需支持 Function Calling / Vision）",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = {
                            chatBaseUrl = translateBaseUrl
                            chatApiKey = translateApiKey
                        }
                    ) {
                        Text("复用翻译 Key")
                    }
                }
                OutlinedTextField(
                    value = chatBaseUrl,
                    onValueChange = { chatBaseUrl = it },
                    label = { Text("Chat Base URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = chatApiKey,
                    onValueChange = { chatApiKey = it },
                    label = { Text("Chat API Key") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = chatModel,
                    onValueChange = { chatModel = it },
                    label = { Text("Chat Model Name") },
                    placeholder = { Text("gpt-4o / claude-3-7-sonnet / gemini-2.5-pro") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("取消")
                    }
                    Button(
                        onClick = {
                            onSave(
                                SettingsConfig(
                                    mineruBaseUrl = mineruBaseUrl,
                                    mineruToken = mineruToken,
                                    mineruModelVersion = mineruModelVersion,
                                    translateBaseUrl = translateBaseUrl,
                                    translateApiKey = translateApiKey,
                                    translateModel = translateModel,
                                    chatBaseUrl = chatBaseUrl,
                                    chatApiKey = chatApiKey,
                                    chatModel = chatModel
                                )
                            )
                            onDismiss()
                        }
                    ) {
                        Text("保存配置")
                    }
                }
            }
        }
    }
}
