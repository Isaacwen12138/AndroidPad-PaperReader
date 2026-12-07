package com.paperreader.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.paperreader.domain.model.ApiEndpointProfile
import com.paperreader.domain.model.SettingsConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "paper_reader_settings")

@Singleton
class SettingsDataStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val json: Json
) {
    private object Keys {
        val MINERU_BASE_URL = stringPreferencesKey("mineru_base_url")
        val MINERU_TOKEN = stringPreferencesKey("mineru_token")
        val MINERU_MODEL_VERSION = stringPreferencesKey("mineru_model_version")
        val TRANSLATE_BASE_URL = stringPreferencesKey("translate_base_url")
        val TRANSLATE_API_KEY = stringPreferencesKey("translate_api_key")
        val TRANSLATE_MODEL = stringPreferencesKey("translate_model")
        val CHAT_BASE_URL = stringPreferencesKey("chat_base_url")
        val CHAT_API_KEY = stringPreferencesKey("chat_api_key")
        val CHAT_MODEL = stringPreferencesKey("chat_model")
        val IS_PANE_SWAPPED = booleanPreferencesKey("is_pane_swapped")
        val ENDPOINT_PROFILES_JSON = stringPreferencesKey("endpoint_profiles_json")
        val ACTIVE_PROFILE_ID = stringPreferencesKey("active_profile_id")
    }

    val settingsFlow: Flow<SettingsConfig> = context.settingsDataStore.data.map { prefs ->
        val legacyTranslateUrl = prefs[Keys.TRANSLATE_BASE_URL] ?: SettingsConfig.DEFAULT_OPENAI_BASE_URL
        val legacyTranslateKey = prefs[Keys.TRANSLATE_API_KEY] ?: ""
        val legacyTranslateModel = prefs[Keys.TRANSLATE_MODEL] ?: "gpt-4o-mini"
        val legacyChatUrl = prefs[Keys.CHAT_BASE_URL] ?: legacyTranslateUrl
        val legacyChatKey = prefs[Keys.CHAT_API_KEY] ?: legacyTranslateKey
        val legacyChatModel = prefs[Keys.CHAT_MODEL] ?: "gpt-4o"

        val parsedProfiles = prefs[Keys.ENDPOINT_PROFILES_JSON]?.let { raw ->
            runCatching { json.decodeFromString<List<ApiEndpointProfile>>(raw) }.getOrNull()
        }.orEmpty()

        val profiles = if (parsedProfiles.isNotEmpty()) {
            parsedProfiles
        } else {
            listOf(
                ApiEndpointProfile(
                    id = "default",
                    name = "默认配置",
                    baseUrl = legacyTranslateUrl,
                    apiKey = legacyTranslateKey,
                    translateModel = legacyTranslateModel,
                    chatModel = legacyChatModel
                )
            )
        }

        val activeId = prefs[Keys.ACTIVE_PROFILE_ID]?.takeIf { id -> profiles.any { it.id == id } }
            ?: profiles.first().id
        val active = profiles.first { it.id == activeId }

        SettingsConfig(
            mineruBaseUrl = prefs[Keys.MINERU_BASE_URL] ?: SettingsConfig.DEFAULT_MINERU_BASE_URL,
            mineruToken = prefs[Keys.MINERU_TOKEN] ?: "",
            mineruModelVersion = prefs[Keys.MINERU_MODEL_VERSION] ?: "vlm",
            translateBaseUrl = if (parsedProfiles.isNotEmpty()) active.baseUrl else legacyTranslateUrl,
            translateApiKey = if (parsedProfiles.isNotEmpty()) active.apiKey else legacyTranslateKey,
            translateModel = if (parsedProfiles.isNotEmpty()) active.translateModel else legacyTranslateModel,
            chatBaseUrl = if (parsedProfiles.isNotEmpty()) active.baseUrl else legacyChatUrl,
            chatApiKey = if (parsedProfiles.isNotEmpty()) active.apiKey else legacyChatKey,
            chatModel = if (parsedProfiles.isNotEmpty()) active.chatModel else legacyChatModel,
            profiles = profiles,
            activeProfileId = activeId
        )
    }

    val isPaneSwappedFlow: Flow<Boolean> = context.settingsDataStore.data.map { prefs ->
        prefs[Keys.IS_PANE_SWAPPED] ?: false
    }

    suspend fun setPaneSwapped(swapped: Boolean) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.IS_PANE_SWAPPED] = swapped
        }
    }

    suspend fun getSettings(): SettingsConfig = settingsFlow.first()

    suspend fun switchActiveProfile(profileId: String) {
        val current = getSettings()
        val target = current.profiles.firstOrNull { it.id == profileId } ?: return
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.ACTIVE_PROFILE_ID] = target.id
            prefs[Keys.TRANSLATE_BASE_URL] = target.baseUrl.trim().trimEnd('/')
            prefs[Keys.TRANSLATE_API_KEY] = target.apiKey.trim()
            prefs[Keys.TRANSLATE_MODEL] = target.translateModel.trim()
            prefs[Keys.CHAT_BASE_URL] = target.baseUrl.trim().trimEnd('/')
            prefs[Keys.CHAT_API_KEY] = target.apiKey.trim()
            prefs[Keys.CHAT_MODEL] = target.chatModel.trim()
        }
    }

    suspend fun updateSettings(config: SettingsConfig) {
        val cleanedProfiles = config.profiles.map { p ->
            p.copy(
                name = p.name.trim().ifBlank { "未命名配置" },
                baseUrl = p.baseUrl.trim().trimEnd('/'),
                apiKey = p.apiKey.trim(),
                translateModel = p.translateModel.trim(),
                chatModel = p.chatModel.trim()
            )
        }.ifEmpty {
            listOf(
                ApiEndpointProfile(
                    id = "default",
                    name = "默认配置",
                    baseUrl = config.translateBaseUrl.trim().trimEnd('/'),
                    apiKey = config.translateApiKey.trim(),
                    translateModel = config.translateModel.trim(),
                    chatModel = config.chatModel.trim()
                )
            )
        }
        val activeId = config.activeProfileId?.takeIf { id -> cleanedProfiles.any { it.id == id } }
            ?: cleanedProfiles.first().id
        val active = cleanedProfiles.first { it.id == activeId }

        context.settingsDataStore.edit { prefs ->
            prefs[Keys.MINERU_BASE_URL] = config.mineruBaseUrl.trim().trimEnd('/')
            prefs[Keys.MINERU_TOKEN] = config.mineruToken.trim()
            prefs[Keys.MINERU_MODEL_VERSION] = config.mineruModelVersion.trim().ifEmpty { "vlm" }
            prefs[Keys.ENDPOINT_PROFILES_JSON] = json.encodeToString(cleanedProfiles)
            prefs[Keys.ACTIVE_PROFILE_ID] = activeId
            prefs[Keys.TRANSLATE_BASE_URL] = active.baseUrl
            prefs[Keys.TRANSLATE_API_KEY] = active.apiKey
            prefs[Keys.TRANSLATE_MODEL] = active.translateModel
            prefs[Keys.CHAT_BASE_URL] = active.baseUrl
            prefs[Keys.CHAT_API_KEY] = active.apiKey
            prefs[Keys.CHAT_MODEL] = active.chatModel
        }
    }
}
