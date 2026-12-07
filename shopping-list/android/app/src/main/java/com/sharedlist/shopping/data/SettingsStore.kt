package com.sharedlist.shopping.data

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class Settings(
    /** e.g. https://abcdefgh.supabase.co */
    val supabaseUrl: String = "",
    /** The project's publishable (anon) key. Safe to ship in an app: RLS does the protecting. */
    val apiKey: String = "",
    val email: String = "",
    val userName: String = "",
    val accessToken: String = "",
    val refreshToken: String = "",
    val accessExpiresAtMillis: Long = 0L,
) {
    val hasProject: Boolean get() = supabaseUrl.isNotBlank() && apiKey.isNotBlank()
    val isSignedIn: Boolean get() = refreshToken.isNotBlank()
    val isConfigured: Boolean get() = hasProject && isSignedIn

    /** A link that sets up another phone with the same project: shoppinglist://setup?url=...&key=... */
    fun setupLink(): String = Uri.Builder()
        .scheme("shoppinglist")
        .authority("setup")
        .appendQueryParameter("url", supabaseUrl)
        .appendQueryParameter("key", apiKey)
        .build()
        .toString()

    companion object {
        /** Parses a setup link (as produced by [setupLink]); returns (url, key) or null. */
        fun fromSetupLink(text: String): Pair<String, String>? {
            val uri = runCatching { Uri.parse(text.trim()) }.getOrNull() ?: return null
            if (uri.scheme != "shoppinglist" || uri.host != "setup") return null
            val url = uri.getQueryParameter("url").orEmpty()
            val key = uri.getQueryParameter("key").orEmpty()
            return if (url.isNotBlank() && key.isNotBlank()) url to key else null
        }

        /** "abcdefgh.supabase.co/" or "https://abcdefgh.supabase.co/" → "https://abcdefgh.supabase.co" */
        /** Hosts that may use plain http: a Supabase running on this phone/PC or the emulator's host. */
        val LOCAL_HOSTS = setOf("localhost", "127.0.0.1", "10.0.2.2")

        /** https://anything, or http:// to a local development Supabase (`supabase start`). */
        fun looksLikeProjectUrl(url: String): Boolean {
            val u = normalizeUrl(url).toHttpUrlOrNull() ?: return false
            return (u.isHttps && u.host.contains('.')) || (!u.isHttps && u.host in LOCAL_HOSTS)
        }

        fun normalizeUrl(url: String): String {
            val u = url.trim().trimEnd('/')
            return if (u.isEmpty() || u.startsWith("https://") || u.startsWith("http://")) u else "https://$u"
        }
    }
}

/** Where the connection details and sign-in session live; an interface so tests can fake it. */
interface SettingsSource {
    suspend fun current(): Settings
    suspend fun saveSession(accessToken: String, refreshToken: String, expiresAtMillis: Long)
}

private val Context.dataStore by preferencesDataStore(name = "settings")

class SettingsStore(private val context: Context) : SettingsSource {
    private val urlKey = stringPreferencesKey("supabase_url")
    private val apiKeyKey = stringPreferencesKey("api_key")
    private val emailKey = stringPreferencesKey("email")
    private val nameKey = stringPreferencesKey("user_name")
    private val accessKey = stringPreferencesKey("access_token")
    private val refreshKey = stringPreferencesKey("refresh_token")
    private val expiresKey = longPreferencesKey("access_expires_at")

    val settings: Flow<Settings> = context.dataStore.data.map { p ->
        Settings(
            supabaseUrl = p[urlKey].orEmpty(),
            apiKey = p[apiKeyKey].orEmpty(),
            email = p[emailKey].orEmpty(),
            userName = p[nameKey].orEmpty(),
            accessToken = p[accessKey].orEmpty(),
            refreshToken = p[refreshKey].orEmpty(),
            accessExpiresAtMillis = p[expiresKey] ?: 0L,
        )
    }

    override suspend fun current(): Settings = settings.first()

    suspend fun save(settings: Settings) {
        context.dataStore.edit { p ->
            p[urlKey] = Settings.normalizeUrl(settings.supabaseUrl)
            p[apiKeyKey] = settings.apiKey.trim()
            p[emailKey] = settings.email.trim()
            p[nameKey] = settings.userName.trim()
            p[accessKey] = settings.accessToken
            p[refreshKey] = settings.refreshToken
            p[expiresKey] = settings.accessExpiresAtMillis
        }
    }

    override suspend fun saveSession(accessToken: String, refreshToken: String, expiresAtMillis: Long) {
        context.dataStore.edit { p ->
            p[accessKey] = accessToken
            p[refreshKey] = refreshToken
            p[expiresKey] = expiresAtMillis
        }
    }

    suspend fun signOut() {
        context.dataStore.edit { p ->
            p.remove(accessKey)
            p.remove(refreshKey)
            p.remove(expiresKey)
        }
    }
}
