package com.sharedlist.shopping.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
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
    /** Network trouble, server hiccup, bad config: keep the change and retry later. */
    class Retryable(message: String) : ApiException(message)

    /** The server understood and refused this particular change: retrying won't help. */
    class Rejected(message: String) : ApiException(message)
}

/**
 * Talks to the Apps Script web app. Apps Script answers POSTs with a 302 to
 * script.googleusercontent.com; OkHttp follows it with a GET, which is exactly what Google expects.
 */
class SheetApi(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build(),
) {
    suspend fun list(settings: Settings): ListResponse = withContext(Dispatchers.IO) {
        val url = settings.endpointUrl.trim().toHttpUrlOrNull()
            ?: throw ApiException.Retryable("The web app URL in Settings isn't a valid URL")
        val request = Request.Builder()
            .url(url.newBuilder().addQueryParameter("action", "list").addQueryParameter("token", settings.token).build())
            .get()
            .build()
        val res: ListResponse = execute(request)
        if (!res.ok) throw ApiException.Retryable(describe(res.code, res.error))
        res
    }

    suspend fun send(settings: Settings, op: PendingOp): OpResponse = withContext(Dispatchers.IO) {
        val url = settings.endpointUrl.trim().toHttpUrlOrNull()
            ?: throw ApiException.Retryable("The web app URL in Settings isn't a valid URL")
        val body = toJson(op, settings.token).toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val res: OpResponse = execute(Request.Builder().url(url).post(body).build())
        if (!res.ok) {
            val msg = describe(res.code, res.error)
            when (res.code) {
                "bad_request", "not_found" -> throw ApiException.Rejected(msg)
                else -> throw ApiException.Retryable(msg)
            }
        }
        res
    }

    private inline fun <reified T> execute(request: Request): T {
        val text = try {
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw ApiException.Retryable("Server returned HTTP ${response.code}")
                }
                text
            }
        } catch (e: IOException) {
            throw ApiException.Retryable("Offline or server unreachable (${e.message ?: e.javaClass.simpleName})")
        }
        return try {
            AppJson.decodeFromString<T>(text)
        } catch (e: SerializationException) {
            throw ApiException.Retryable(
                "The web app didn't return JSON. Check the deployment's access is set to \"Anyone\" " +
                    "and that you copied the /exec URL.",
            )
        } catch (e: IllegalArgumentException) {
            throw ApiException.Retryable("Unexpected response from the web app")
        }
    }

    private fun describe(code: String?, error: String?): String = when (code) {
        "unauthorized" -> "The token was rejected — check it in Settings"
        else -> error ?: "Request failed"
    }

    companion object {
        fun toJson(op: PendingOp, token: String): JsonObject = buildJsonObject {
            put("token", token)
            when (op) {
                is PendingOp.Add -> {
                    put("action", "add")
                    put("id", op.id)
                    put("item", op.item)
                    put("quantity", op.quantity)
                    put("category", op.category)
                    put("notes", op.notes)
                    put("by", op.by)
                }
                is PendingOp.Update -> {
                    put("action", "update")
                    put("id", op.id)
                    op.item?.let { put("item", it) }
                    op.quantity?.let { put("quantity", it) }
                    op.category?.let { put("category", it) }
                    op.notes?.let { put("notes", it) }
                    op.done?.let { put("done", it) }
                }
                is PendingOp.Delete -> {
                    put("action", "delete")
                    put("id", op.id)
                }
                is PendingOp.ClearDone -> put("action", "clearDone")
                is PendingOp.Forget -> {
                    put("action", "forget")
                    put("item", op.item)
                }
            }
        }
    }
}
