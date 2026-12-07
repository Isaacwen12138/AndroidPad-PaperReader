package com.paperreader.ui.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.paperreader.domain.model.ApiEndpointProfile
import com.paperreader.domain.model.SettingsConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

@Composable
fun SettingsDialog(
    initialConfig: SettingsConfig,
    onFetchModels: suspend (baseUrl: String, apiKey: String) -> Result<List<String>>,
    onDismiss: () -> Unit,
    onSave: (SettingsConfig) -> Unit
) {
    var mineruBaseUrl by remember(initialConfig) { mutableStateOf(initialConfig.mineruBaseUrl) }
    var mineruToken by remember(initialConfig) { mutableStateOf(initialConfig.mineruToken) }
    var mineruModelVersion by remember(initialConfig) { mutableStateOf(initialConfig.mineruModelVersion) }

    val seedProfiles = remember(initialConfig) {
        initialConfig.profiles.ifEmpty {
            listOf(
                ApiEndpointProfile(
                    id = "default",
                    name = "默认配置",
                    baseUrl = initialConfig.translateBaseUrl,
                    apiKey = initialConfig.translateApiKey,
                    translateModel = initialConfig.translateModel,
                    chatModel = initialConfig.chatModel
                )
            )
        }
    }
    var profiles by remember(initialConfig) { mutableStateOf(seedProfiles) }
    var selectedProfileId by remember(initialConfig) {
        mutableStateOf(
            initialConfig.activeProfileId?.takeIf { id -> seedProfiles.any { it.id == id } }
                ?: seedProfiles.first().id
        )
    }

    val activeProfile = profiles.firstOrNull { it.id == selectedProfileId } ?: profiles.first()

    fun updateActiveProfile(transform: (ApiEndpointProfile) -> ApiEndpointProfile) {
        profiles = profiles.map { p -> if (p.id == activeProfile.id) transform(p) else p }
    }

    var fetchedModels by remember(activeProfile.id) { mutableStateOf<List<String>>(emptyList()) }
    var isFetchingModels by remember(activeProfile.id) { mutableStateOf(false) }
    var fetchMessage by remember(activeProfile.id) { mutableStateOf<String?>(null) }
    var showTranslateModelDropdown by remember { mutableStateOf(false) }
    var showChatModelDropdown by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    suspend fun triggerFetchModels(baseUrl: String, apiKey: String) {
        if (!baseUrl.startsWith("http://") && !baseUrl.startsWith("https://")) return
        if (apiKey.trim().length < 6) return
        isFetchingModels = true
        fetchMessage = "正在自动拉取模型列表…"
        val res = onFetchModels(baseUrl.trim(), apiKey.trim())
        isFetchingModels = false
        res.onSuccess { list ->
            fetchedModels = list
            fetchMessage = if (list.isNotEmpty()) "已自动获取 ${list.size} 个可用模型" else "接口返回空模型列表，可手动输入"
            if (list.isNotEmpty()) {
                updateActiveProfile { p ->
                    p.copy(
                        translateModel = p.translateModel.ifBlank { list.first() },
                        chatModel = p.chatModel.ifBlank { list.first() }
                    )
                }
            }
        }.onFailure { err ->
            fetchMessage = err.message ?: "获取模型列表失败，可手动输入模型名"
        }
    }

    // 输入 Endpoint 和 API Key 后防抖 700ms 自动获取模型列表
    LaunchedEffect(activeProfile.id, activeProfile.baseUrl, activeProfile.apiKey) {
        val url = activeProfile.baseUrl.trim()
        val key = activeProfile.apiKey.trim()
        if ((url.startsWith("http://") || url.startsWith("https://")) && key.length >= 8) {
            delay(700L)
            triggerFetchModels(url, key)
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
                    .widthIn(min = 480.dp, max = 720.dp)
                    .heightIn(max = 680.dp),
                shape = RoundedCornerShape(20.dp),
                tonalElevation = 8.dp
            ) {
                Column(
                    modifier = Modifier
                        .padding(22.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "API 与多 Endpoint 配置 (BYOK)",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "可保存多套 Endpoint 配置并在阅读器顶部一键切换；填写 Base URL 与 API Key 后自动拉取模型列表。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    HorizontalDivider()

                    // --- Multi-Endpoint Profiles Section ---
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "1. 大模型 Endpoint 配置（支持多套快速切换）",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                onClick = {
                                    val newProfile = ApiEndpointProfile(
                                        id = UUID.randomUUID().toString(),
                                        name = "配置 ${profiles.size + 1}",
                                        baseUrl = "https://api.openai.com/v1",
                                        apiKey = "",
                                        translateModel = "",
                                        chatModel = ""
                                    )
                                    profiles = profiles + newProfile
                                    selectedProfileId = newProfile.id
                                }
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("新增 Endpoint")
                            }
                            if (profiles.size > 1) {
                                IconButton(
                                    onClick = {
                                        val remaining = profiles.filterNot { it.id == activeProfile.id }
                                        profiles = remaining
                                        selectedProfileId = remaining.first().id
                                    }
                                ) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = "删除此配置",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Profile chips strip
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        profiles.forEach { profile ->
                            FilterChip(
                                selected = profile.id == activeProfile.id,
                                onClick = { selectedProfileId = profile.id },
                                label = { Text(profile.name.ifBlank { "未命名" }) }
                            )
                        }
                    }

                    OutlinedTextField(
                        value = activeProfile.name,
                        onValueChange = { v -> updateActiveProfile { it.copy(name = v) } },
                        label = { Text("配置名称（例如 OpenAI / DeepSeek / 硅基流动）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = activeProfile.baseUrl,
                        onValueChange = { v -> updateActiveProfile { it.copy(baseUrl = v) } },
                        label = { Text("Endpoint Base URL") },
                        placeholder = { Text("https://api.openai.com/v1") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = activeProfile.apiKey,
                        onValueChange = { v -> updateActiveProfile { it.copy(apiKey = v) } },
                        label = { Text("API Key") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    // Fetch models status + manual refresh button
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            if (isFetchingModels) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            }
                            Text(
                                text = fetchMessage ?: "输入 URL 与 Key 后自动拉取 /models",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch { triggerFetchModels(activeProfile.baseUrl, activeProfile.apiKey) }
                            },
                            enabled = !isFetchingModels && activeProfile.baseUrl.isNotBlank() && activeProfile.apiKey.isNotBlank()
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("刷新模型")
                        }
                    }

                    // Translate Model Selector
                    ModelPickerField(
                        label = "学术翻译模型 (Translate Model)",
                        value = activeProfile.translateModel,
                        onValueChange = { v -> updateActiveProfile { it.copy(translateModel = v) } },
                        models = fetchedModels,
                        expanded = showTranslateModelDropdown,
                        onExpandedChange = { showTranslateModelDropdown = it }
                    )

                    // Chat / Q&A Model Selector
                    ModelPickerField(
                        label = "论文问答模型 (Q&A Agent / Vision Model)",
                        value = activeProfile.chatModel,
                        onValueChange = { v -> updateActiveProfile { it.copy(chatModel = v) } },
                        models = fetchedModels,
                        expanded = showChatModelDropdown,
                        onExpandedChange = { showChatModelDropdown = it }
                    )

                    HorizontalDivider()

                    // --- MinerU Section ---
                    Text(
                        text = "2. MinerU 版面解析 API (v4)",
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

                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(onClick = onDismiss) {
                            Text("取消")
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = {
                                onSave(
                                    SettingsConfig(
                                        mineruBaseUrl = mineruBaseUrl,
                                        mineruToken = mineruToken,
                                        mineruModelVersion = mineruModelVersion,
                                        translateBaseUrl = activeProfile.baseUrl,
                                        translateApiKey = activeProfile.apiKey,
                                        translateModel = activeProfile.translateModel,
                                        chatBaseUrl = activeProfile.baseUrl,
                                        chatApiKey = activeProfile.apiKey,
                                        chatModel = activeProfile.chatModel,
                                        profiles = profiles,
                                        activeProfileId = activeProfile.id
                                    )
                                )
                                onDismiss()
                            }
                        ) {
                            Text("保存并启用")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelPickerField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    models: List<String>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit
) {
    val filtered = remember(models, value) {
        if (value.isBlank()) models
        else {
            val matched = models.filter { it.contains(value, ignoreCase = true) }
            if (matched.isNotEmpty()) matched else models
        }
    }

    Box(modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(label) },
            placeholder = { Text("输入模型名或点击右侧下拉选择") },
            singleLine = true,
            trailingIcon = {
                if (models.isNotEmpty()) {
                    IconButton(onClick = { onExpandedChange(!expanded) }) {
                        Icon(Icons.Default.ArrowDropDown, contentDescription = "选择模型")
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        DropdownMenu(
            expanded = expanded && filtered.isNotEmpty(),
            onDismissRequest = { onExpandedChange(false) },
            modifier = Modifier.heightIn(max = 260.dp)
        ) {
            filtered.take(60).forEach { modelId ->
                DropdownMenuItem(
                    text = { Text(modelId) },
                    onClick = {
                        onValueChange(modelId)
                        onExpandedChange(false)
                    }
                )
            }
        }
    }
}
