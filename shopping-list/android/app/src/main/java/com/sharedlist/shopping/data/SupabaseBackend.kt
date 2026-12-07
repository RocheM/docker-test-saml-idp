package com.sharedlist.shopping.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Why a request failed, which decides whether a queued change is retried or dropped. */
sealed class ApiException(message: String) : Exception(message) {
    /** Network trouble, server hiccup, signed out, not set up: keep the change and retry later. */
    class Retryable(message: String, val offline: Boolean = false) : ApiException(message)

    /** The server understood and refused this particular change: retrying won't help. */
    class Rejected(message: String) : ApiException(message)
}

/** What the repository needs from a server. */
interface Backend {
    suspend fun list(): ListResponse
    suspend fun send(op: PendingOp): OpResponse
}

fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .pingInterval(25, TimeUnit.SECONDS)
    .build()

private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

@Serializable
data class AuthSession(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String,
    @SerialName("expires_in") val expiresIn: Long = 3600,
)

@Serializable
private data class AuthError(
    val error: String? = null,
    @SerialName("error_description") val errorDescription: String? = null,
    val msg: String? = null,
    val message: String? = null,
)

/** Supabase Auth (GoTrue) over plain HTTP: password sign-in and token refresh. */
class SupabaseAuth(private val http: OkHttpClient) {
    suspend fun signIn(url: String, apiKey: String, email: String, password: String): AuthSession =
        token(url, apiKey, "password", buildJsonObject { put("email", email.trim()); put("password", password) })

    suspend fun refresh(url: String, apiKey: String, refreshToken: String): AuthSession =
        token(url, apiKey, "refresh_token", buildJsonObject { put("refresh_token", refreshToken) })

    private suspend fun token(url: String, apiKey: String, grant: String, body: JsonObject): AuthSession =
        withContext(Dispatchers.IO) {
            val base = Settings.normalizeUrl(url).toHttpUrlOrNull()
                ?: throw ApiException.Rejected("The project URL isn't valid")
            val request = Request.Builder()
                .url(base.newBuilder().addPathSegments("auth/v1/token").addQueryParameter("grant_type", grant).build())
                .header("apikey", apiKey.trim())
                .post(body.toString().toRequestBody(JSON_TYPE))
                .build()
            val (code, text) = try {
                http.newCall(request).execute().use { it.code to it.body?.string().orEmpty() }
            } catch (e: IOException) {
                throw ApiException.Retryable("Offline or Supabase unreachable (${e.message ?: e.javaClass.simpleName})", offline = true)
            }
            when {
                code in 200..299 -> try {
                    AppJson.decodeFromString<AuthSession>(text)
                } catch (e: SerializationException) {
                    throw ApiException.Retryable("Unexpected sign-in response")
                } catch (e: IllegalArgumentException) {
                    throw ApiException.Retryable("Unexpected sign-in response")
                }
                code in 400..499 -> {
                    val err = runCatching { AppJson.decodeFromString<AuthError>(text) }.getOrNull()
                    val detail = err?.errorDescription ?: err?.msg ?: err?.message ?: err?.error
                    throw ApiException.Rejected(
                        when {
                            code == 401 && detail == null -> "The publishable key was rejected"
                            grant == "refresh_token" -> "Your sign-in has expired — sign in again in Settings"
                            else -> detail ?: "Sign-in failed (HTTP $code)"
                        },
                    )
                }
                else -> throw ApiException.Retryable("Supabase returned HTTP $code")
            }
        }
}

/** Hands out a valid access token, refreshing (and persisting the new tokens) when needed. */
class SessionManager(
    private val settings: SettingsSource,
    private val auth: SupabaseAuth,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()

    suspend fun current(): Settings = settings.current()

    suspend fun accessToken(forceRefresh: Boolean = false): String = lock.withLock {
        val s = settings.current()
        if (!s.isConfigured) throw ApiException.Retryable("Sign in in Settings")
        val fresh = s.accessToken.isNotBlank() && s.accessExpiresAtMillis - clock() > 60_000
        if (fresh && !forceRefresh) return s.accessToken
        val session = try {
            auth.refresh(s.supabaseUrl, s.apiKey, s.refreshToken)
        } catch (e: ApiException.Rejected) {
            throw ApiException.Retryable(e.message ?: "Sign in again in Settings")
        }
        settings.saveSession(session.accessToken, session.refreshToken, clock() + session.expiresIn * 1000)
        session.accessToken
    }
}

/**
 * Talks to the Supabase project through the RPC functions defined in supabase/schema.sql.
 * Every call is POST /rest/v1/rpc/<function> with the publishable key and the user's token.
 */
class SupabaseBackend(
    private val http: OkHttpClient,
    private val sessions: SessionManager,
) : Backend {

    override suspend fun list(): ListResponse {
        val res: ListResponse = rpc("list_state", JsonObject(emptyMap()))
        if (!res.ok) throw ApiException.Retryable(res.error ?: "Couldn't load the list")
        return res
    }

    override suspend fun send(op: PendingOp): OpResponse {
        val (fn, body) = toRpc(op)
        val res: OpResponse = rpc(fn, body)
        if (!res.ok) {
            val msg = res.error ?: "Request failed"
            when (res.code) {
                "bad_request", "not_found" -> throw ApiException.Rejected(msg)
                else -> throw ApiException.Retryable(msg)
            }
        }
        return res
    }

    private suspend inline fun <reified T> rpc(fn: String, body: JsonObject): T {
        var (code, text) = post(fn, body, sessions.accessToken())
        if (code == 401) {
            // Token expired or revoked early: refresh once and retry.
            val r = post(fn, body, sessions.accessToken(forceRefresh = true))
            code = r.first
            text = r.second
        }
        when {
            code in 200..299 -> Unit
            code == 401 || code == 403 -> throw ApiException.Retryable("Not allowed — try signing in again in Settings")
            code == 404 -> throw ApiException.Retryable(
                "The database isn't set up yet — run supabase/schema.sql in the SQL editor (see the README)",
            )
            // The database refused this request's content (bad input, a constraint): sending it
            // again won't help, and keeping it would block every change queued behind it.
            code == 400 -> throw ApiException.Rejected(describeError(code, text))
            else -> throw ApiException.Retryable(describeError(code, text))
        }
        return try {
            AppJson.decodeFromString<T>(text)
        } catch (e: SerializationException) {
            throw ApiException.Retryable("Unexpected response from Supabase")
        } catch (e: IllegalArgumentException) {
            throw ApiException.Retryable("Unexpected response from Supabase")
        }
    }

    private suspend fun post(fn: String, body: JsonObject, accessToken: String): Pair<Int, String> =
        withContext(Dispatchers.IO) {
            val s = sessions.current()
            val base = s.supabaseUrl.toHttpUrlOrNull()
                ?: throw ApiException.Retryable("The project URL in Settings isn't valid")
            val request = Request.Builder()
                .url(base.newBuilder().addPathSegments("rest/v1/rpc/$fn").build())
                .header("apikey", s.apiKey)
                .header("Authorization", "Bearer $accessToken")
                .header("Accept", "application/json")
                .post(body.toString().toRequestBody(JSON_TYPE))
                .build()
            try {
                http.newCall(request).execute().use { it.code to it.body?.string().orEmpty() }
            } catch (e: IOException) {
                throw ApiException.Retryable("Offline or Supabase unreachable (${e.message ?: e.javaClass.simpleName})", offline = true)
            }
        }

    private fun describeError(code: Int, text: String): String {
        val message = runCatching {
            AppJson.parseToJsonElement(text).jsonObject["message"]?.jsonPrimitive?.content
        }.getOrNull()
        return if (message != null) "Supabase error: $message" else "Supabase returned HTTP $code"
    }

    companion object {
        /** Maps a queued change onto the matching function in schema.sql and its named arguments. */
        fun toRpc(op: PendingOp): Pair<String, JsonObject> = when (op) {
            is PendingOp.Add -> "add_item" to buildJsonObject {
                put("p_id", op.id)
                put("p_item", op.item)
                put("p_quantity", op.quantity)
                put("p_category", op.category)
                put("p_notes", op.notes)
                put("p_added_by", op.by)
            }
            is PendingOp.Update -> "update_item" to buildJsonObject {
                put("p_id", op.id)
                op.item?.let { put("p_item", it) }
                op.quantity?.let { put("p_quantity", it) }
                op.category?.let { put("p_category", it) }
                op.notes?.let { put("p_notes", it) }
                op.done?.let { put("p_done", it) }
            }
            is PendingOp.Delete -> "delete_item" to buildJsonObject { put("p_id", op.id) }
            is PendingOp.ClearDone -> "clear_done" to JsonObject(emptyMap())
            is PendingOp.Forget -> "forget_item" to buildJsonObject { put("p_item", op.item) }
        }
    }
}
