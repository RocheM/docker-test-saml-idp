package com.sharedlist.shopping.data

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class Settings(
    val endpointUrl: String = "",
    val token: String = "",
    val userName: String = "",
) {
    val isConfigured: Boolean get() = endpointUrl.isNotBlank() && token.isNotBlank()

    /** A link that configures another phone: shoppinglist://setup?url=...&token=... */
    fun setupLink(): String = Uri.Builder()
        .scheme("shoppinglist")
        .authority("setup")
        .appendQueryParameter("url", endpointUrl)
        .appendQueryParameter("token", token)
        .build()
        .toString()

    companion object {
        /** Parses a setup link (as produced by [setupLink]); returns null if it isn't one. */
        fun fromSetupLink(text: String): Pair<String, String>? {
            val uri = runCatching { Uri.parse(text.trim()) }.getOrNull() ?: return null
            if (uri.scheme != "shoppinglist" || uri.host != "setup") return null
            val url = uri.getQueryParameter("url").orEmpty()
            val token = uri.getQueryParameter("token").orEmpty()
            return if (url.isNotBlank() && token.isNotBlank()) url to token else null
        }
    }
}

private val Context.dataStore by preferencesDataStore(name = "settings")

class SettingsStore(private val context: Context) {
    private val urlKey = stringPreferencesKey("endpoint_url")
    private val tokenKey = stringPreferencesKey("token")
    private val nameKey = stringPreferencesKey("user_name")

    val settings: Flow<Settings> = context.dataStore.data.map { p ->
        Settings(
            endpointUrl = p[urlKey].orEmpty(),
            token = p[tokenKey].orEmpty(),
            userName = p[nameKey].orEmpty(),
        )
    }

    suspend fun save(settings: Settings) {
        context.dataStore.edit { p ->
            p[urlKey] = settings.endpointUrl.trim()
            p[tokenKey] = settings.token.trim()
            p[nameKey] = settings.userName.trim()
        }
    }
}
