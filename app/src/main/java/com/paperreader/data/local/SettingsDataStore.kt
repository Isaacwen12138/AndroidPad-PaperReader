package com.paperreader.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.paperreader.domain.model.SettingsConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "paper_reader_settings")

@Singleton
class SettingsDataStore @Inject constructor(
    @ApplicationContext private val context: Context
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
    }

    val settingsFlow: Flow<SettingsConfig> = context.settingsDataStore.data.map { prefs ->
        SettingsConfig(
            mineruBaseUrl = prefs[Keys.MINERU_BASE_URL] ?: SettingsConfig.DEFAULT_MINERU_BASE_URL,
            mineruToken = prefs[Keys.MINERU_TOKEN] ?: "",
            mineruModelVersion = prefs[Keys.MINERU_MODEL_VERSION] ?: "vlm",
            translateBaseUrl = prefs[Keys.TRANSLATE_BASE_URL] ?: SettingsConfig.DEFAULT_OPENAI_BASE_URL,
            translateApiKey = prefs[Keys.TRANSLATE_API_KEY] ?: "",
            translateModel = prefs[Keys.TRANSLATE_MODEL] ?: "gpt-4o-mini",
            chatBaseUrl = prefs[Keys.CHAT_BASE_URL] ?: SettingsConfig.DEFAULT_OPENAI_BASE_URL,
            chatApiKey = prefs[Keys.CHAT_API_KEY] ?: "",
            chatModel = prefs[Keys.CHAT_MODEL] ?: "gpt-4o"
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

    suspend fun updateSettings(config: SettingsConfig) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.MINERU_BASE_URL] = config.mineruBaseUrl.trim().trimEnd('/')
            prefs[Keys.MINERU_TOKEN] = config.mineruToken.trim()
            prefs[Keys.MINERU_MODEL_VERSION] = config.mineruModelVersion.trim().ifEmpty { "vlm" }
            prefs[Keys.TRANSLATE_BASE_URL] = config.translateBaseUrl.trim().trimEnd('/')
            prefs[Keys.TRANSLATE_API_KEY] = config.translateApiKey.trim()
            prefs[Keys.TRANSLATE_MODEL] = config.translateModel.trim()
            prefs[Keys.CHAT_BASE_URL] = config.chatBaseUrl.trim().trimEnd('/')
            prefs[Keys.CHAT_API_KEY] = config.chatApiKey.trim()
            prefs[Keys.CHAT_MODEL] = config.chatModel.trim()
        }
    }
}
