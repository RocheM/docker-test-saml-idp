package com.sharedlist.shopping.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.atomic.AtomicInteger

/**
 * Supabase Realtime (Phoenix channels over a WebSocket), reduced to what the app needs: a signal
 * whenever `items` or `catalog` change, so the list refreshes the moment your partner or an
 * agent changes something. RLS applies, using the signed-in user's token.
 *
 * The flow reconnects with backoff on its own and also emits after each (re)connect, so changes
 * missed while disconnected are picked up. Cancel collection to disconnect.
 */
class RealtimeClient(
    private val http: OkHttpClient,
    private val sessions: SessionManager,
    private val heartbeatMillis: Long = 25_000,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun changes(): Flow<Unit> = channelFlow {
        var attempt = 0
        while (isActive) {
            val settings = sessions.current()
            val token = runCatching { sessions.accessToken() }.getOrNull()
            val url = socketUrl(settings)
            if (token == null || url == null) {
                delay(backoff(attempt++))
                continue
            }

            val ref = AtomicInteger(1)
            val closed = CompletableDeferred<Unit>()
            // Closing is ours to decide: don't wait for the server to acknowledge it.
            fun hangUp(ws: WebSocket, reason: String?) {
                ws.close(1000, reason)
                closed.complete(Unit)
            }
            val listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(joinMessage(token, ref.getAndIncrement().toString()).toString())
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val msg = runCatching { AppJson.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                    val event = msg["event"]?.jsonPrimitive?.contentOrNull
                    val topic = msg["topic"]?.jsonPrimitive?.contentOrNull
                    when {
                        event == "postgres_changes" -> trySend(Unit)
                        event == "phx_reply" && topic == TOPIC -> {
                            val status = msg["payload"]?.jsonObject?.get("status")?.jsonPrimitive?.contentOrNull
                            if (status == "ok") {
                                attempt = 0
                                trySend(Unit) // catch up on anything missed while disconnected
                            } else {
                                hangUp(webSocket, "join refused")
                            }
                        }
                        event == "phx_error" || event == "phx_close" -> hangUp(webSocket, null)
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    closed.complete(Unit)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    closed.complete(Unit)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    closed.complete(Unit)
                }
            }
            val socket = http.newWebSocket(Request.Builder().url(url).build(), listener)

            val heartbeat = launch {
                while (isActive) {
                    delay(heartbeatMillis)
                    socket.send(heartbeatMessage(ref.getAndIncrement().toString()).toString())
                }
            }
            // Reconnect with a fresh token shortly before the current one expires.
            val renew = launch {
                val s = sessions.current()
                delay((s.accessExpiresAtMillis - clock() - 120_000).coerceAtLeast(60_000))
                hangUp(socket, "token renewal")
            }
            try {
                closed.await()
            } finally {
                heartbeat.cancel()
                renew.cancel()
                socket.cancel()
            }
            delay(backoff(attempt++))
        }
    }

    private fun backoff(attempt: Int): Long = (1_000L shl attempt.coerceAtMost(5)).coerceAtMost(30_000L)

    companion object {
        const val TOPIC = "realtime:shopping-list"

        fun socketUrl(s: Settings): String? {
            val base = s.supabaseUrl.toHttpUrlOrNull() ?: return null
            val http = base.newBuilder()
                .addPathSegments("realtime/v1/websocket")
                .addQueryParameter("apikey", s.apiKey)
                .addQueryParameter("vsn", "1.0.0")
                .build()
                .toString()
            return http.replaceFirst("https://", "wss://").replaceFirst("http://", "ws://")
        }

        fun joinMessage(accessToken: String, ref: String): JsonObject = buildJsonObject {
            put("topic", TOPIC)
            put("event", "phx_join")
            putJsonObject("payload") {
                putJsonObject("config") {
                    putJsonObject("broadcast") { put("ack", false); put("self", false) }
                    putJsonObject("presence") { put("key", "") }
                    put(
                        "postgres_changes",
                        buildJsonArray {
                            for (table in listOf("items", "catalog")) {
                                add(
                                    buildJsonObject {
                                        put("event", "*")
                                        put("schema", "public")
                                        put("table", table)
                                    },
                                )
                            }
                        },
                    )
                    put("private", false)
                }
                put("access_token", accessToken)
            }
            put("ref", ref)
            put("join_ref", ref)
        }

        fun heartbeatMessage(ref: String): JsonObject = buildJsonObject {
            put("topic", "phoenix")
            put("event", "heartbeat")
            put("payload", JsonObject(emptyMap()))
            put("ref", JsonPrimitive(ref))
        }
    }
}
